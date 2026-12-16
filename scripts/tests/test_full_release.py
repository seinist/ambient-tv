"""./build.sh full-release: network retries, module selection and the finalize preflight."""
import json
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import full_release  # noqa: E402

SHA = "a" * 40


def result(code, stderr=""):
    return subprocess.CompletedProcess([], code, stdout="ok" if code == 0 else "", stderr=stderr)


class RetryTests(unittest.TestCase):
    def test_transient_errors_are_recognised(self):
        for text in ("HTTP 429: Too Many Requests", "HTTP 502", "read: connection reset by peer",
                     "dial tcp: i/o timeout", "unexpected EOF", "could not resolve host: api.github.com"):
            self.assertTrue(full_release.is_transient(text), text)
        for text in ("HTTP 404: Not Found", "HTTP 422: Validation Failed", "release not found", ""):
            self.assertFalse(full_release.is_transient(text), text)

    def test_network_errors_retry_with_growing_pause(self):
        calls, pauses = [], []
        answers = [result(1, "HTTP 503"), result(1, "connection reset"), result(0)]
        def runner(command, **kwargs):
            calls.append(command)
            return answers.pop(0)
        self.assertEqual("ok", full_release.run(["gh", "api", "x"], sleep=pauses.append, runner=runner))
        self.assertEqual(3, len(calls))
        self.assertEqual([5, 10], pauses)

    def test_other_errors_fail_at_once(self):
        pauses = []
        runner = mock.Mock(return_value=result(1, "HTTP 404: Not Found"))
        with self.assertRaises(RuntimeError):
            full_release.run(["gh", "api", "x"], sleep=pauses.append, runner=runner)
        self.assertEqual(1, runner.call_count)
        self.assertEqual([], pauses)

    def test_retries_are_bounded(self):
        runner = mock.Mock(return_value=result(1, "HTTP 429"))
        with self.assertRaises(RuntimeError):
            full_release.run(["gh"], attempts=3, sleep=lambda _: None, runner=runner)
        self.assertEqual(3, runner.call_count)


class DispatchTests(unittest.TestCase):
    def test_dispatch_returns_the_run_it_started(self):
        now = full_release.datetime.datetime(2026, 12, 16, 18, 0, tzinfo=full_release.datetime.timezone.utc)
        old = {"databaseId": 100, "createdAt": "2026-12-16T17:59:50Z", "headSha": SHA}
        other = {"databaseId": 102, "createdAt": "2026-12-16T18:00:05Z", "headSha": "b" * 40}
        mine = {"databaseId": 101, "createdAt": "2026-12-16T18:00:03Z", "headSha": SHA}
        listings = [[old], [old], [old, other, mine]]
        commands = []
        def fake_run(command, **kwargs):
            commands.append(command)
            if command[:3] == ["gh", "run", "list"]:
                return json.dumps(listings.pop(0))
            return ""
        with mock.patch.object(full_release, "run", side_effect=fake_run):
            run_id = full_release.dispatch("o/r", SHA, "release-id.yml", {"commit": SHA},
                                           sleep=lambda _: None, now=lambda: now)
        self.assertEqual("101", run_id)
        started = next(c for c in commands if c[:3] == ["gh", "workflow", "run"])
        self.assertEqual(["-f", f"commit={SHA}"], started[-2:])
        self.assertIn("main", started)


class ModuleSelectionTests(unittest.TestCase):
    def apk(self, root, *libs):
        path = Path(root) / "ambient-tv-full-arm64-1.0.1.apk"
        with zipfile.ZipFile(path, "w") as apk:
            for lib in libs:
                apk.writestr(f"lib/arm64-v8a/{lib}", b"elf")
        return path

    def test_engines_missing_from_the_build_are_left_out(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = self.apk(temp, "libmpv.so", "libambientmpv.so", "libmonogram_mtproto.so")
            self.assertTrue(full_release.module_included("mpv", apk))
            self.assertTrue(full_release.module_included("monogram", apk))
            self.assertFalse(full_release.module_included("spotify", apk))
            self.assertFalse(full_release.module_included("vlc", apk))

    def test_smarttube_stays_blocked(self):
        self.assertIn("smarttube", full_release.BLOCKED_MODULES)


class FinalizeCheckTests(unittest.TestCase):
    def releases(self, **overrides):
        app = ["ambient-tv-full-%s-1.0.5.apk" % abi for abi in ("arm64", "armv7", "x86", "x86_64")]
        app += ["ambient-tv-modular-%s-1.0.5.apk" % abi for abi in ("arm64", "armv7", "x86", "x86_64")]
        app += ["update.json", "update-modular.json"]
        rows = {
            "v1.0.5": {"draft": True, "target_commitish": SHA, "assets": app},
            "lang-packs-0123456789ab": {"draft": True, "target_commitish": SHA, "assets": ["lang-packs.json", "fr.zip"]},
            "modules-20261216-1797": {"draft": True, "target_commitish": SHA,
                                       "assets": ["manifest.json", "mpv--arm64-v8a--baseline.zip"]},
            "modules-20261215-1700": {"draft": False, "target_commitish": SHA,
                                      "assets": ["manifest.json", "manifest.json.sig"]},
        }
        rows.update(overrides)
        return {tag: {"tag_name": tag, "draft": row["draft"], "target_commitish": row["target_commitish"],
                      "assets": [{"name": name, "state": "uploaded"} for name in row["assets"]]}
                for tag, row in rows.items()}

    def check(self, releases, engines="modules-20261216-1797", lang="lang-packs-0123456789ab"):
        with tempfile.TemporaryDirectory() as temp, mock.patch.object(full_release, "releases", return_value=releases):
            output = Path(temp) / "out"
            args = mock.Mock(repo="o/r", app_tag="v1.0.5", commit=SHA, engines=engines, lang_release=lang,
                             github_output=str(output))
            full_release.check(args)
            return dict(line.split("=", 1) for line in output.read_text().splitlines())

    def test_pending_drafts_and_already_published_parts(self):
        out = self.check(self.releases())
        self.assertEqual({"engines": "modules-20261216-1797", "lang_release": "lang-packs-0123456789ab",
                          "app": "draft"}, out)
        # Published by an interrupted earlier run: nothing left to sign.
        self.assertEqual("", self.check(self.releases(), engines="modules-20261215-1700")["engines"])

    def test_incomplete_or_foreign_drafts_stop_the_release(self):
        broken = [
            {"v1.0.5": {"draft": True, "target_commitish": SHA, "assets": ["update.json"]}},
            {"v1.0.5": {"draft": True, "target_commitish": "b" * 40, "assets": []}},
            {"modules-20261216-1797": {"draft": True, "target_commitish": SHA,
                                       "assets": ["manifest.json", "smarttube--x86--baseline.zip"]}},
        ]
        for override in broken:
            with self.assertRaises(SystemExit):
                self.check(self.releases(**override))
        with self.assertRaises(SystemExit):
            self.check(self.releases(**{"modules-20261215-1700": {"draft": False, "target_commitish": SHA,
                                                                  "assets": ["manifest.json"]}}),
                       engines="modules-20261215-1700")
        with self.assertRaises(SystemExit):
            self.check(self.releases(), engines="modules-mpv-v1797")


if __name__ == "__main__":
    unittest.main()
