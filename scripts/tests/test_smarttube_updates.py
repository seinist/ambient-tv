import contextlib
import io
from pathlib import Path
import shutil
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import update_external_libraries as updater

OLD_MSC, OLD_SHARED = "a" * 40, "c" * 40
NEW_MSC, NEW_SHARED = "b" * 40, "d" * 40
CURRENT = {"SMARTTUBE_MEDIA_SERVICE_REF": OLD_MSC, "SMARTTUBE_SHARED_MODULES_REF": OLD_SHARED}
RELEASES = [
    {"tag_name": "draft", "name": "Draft", "draft": True},
    {"tag_name": "32.86", "name": "32.86 Beta", "prerelease": True},
    {"tag_name": "32.80s", "name": "32.80 Stable"},
]


def fake_github(compare_status="ahead", releases=RELEASES):
    calls = []

    def github(path):
        calls.append(path)
        if path.startswith("/repos/yuliskov/SmartTube/releases"):
            return releases
        if path.startswith("/repos/yuliskov/SmartTube/git/trees/"):
            commit = path.rsplit("/", 1)[1]
            msc, shared = (NEW_MSC, NEW_SHARED) if commit == "commit-32.86" else (OLD_MSC, OLD_SHARED)
            return {"tree": [{"path": "MediaServiceCore", "sha": msc}, {"path": "SharedModules", "sha": shared}]}
        if "/compare/" in path:
            return {"status": compare_status}
        raise AssertionError(path)

    return github, calls


class SmartTubeEngineLatestTest(unittest.TestCase):
    def latest(self, current, **kwargs):
        github, calls = fake_github(**kwargs)
        with mock.patch.object(updater, "github", github), \
                mock.patch.object(updater, "resolve_tag_commit", lambda repo, tag: f"commit-{tag}"):
            return updater.smarttube_engine_latest(current), calls

    def test_engine_follows_newest_release_including_beta(self):
        pins, calls = self.latest(CURRENT)
        self.assertEqual(pins, {"SMARTTUBE_MEDIA_SERVICE_REF": NEW_MSC, "SMARTTUBE_SHARED_MODULES_REF": NEW_SHARED})
        self.assertIn(f"/repos/yuliskov/MediaServiceCore/compare/{OLD_MSC}...{NEW_MSC}", calls)

    def test_engine_never_moves_backwards(self):
        for status in ("behind", "diverged", "identical"):
            pins, _ = self.latest(CURRENT, compare_status=status)
            self.assertEqual(pins, CURRENT, status)

    def test_same_engine_needs_no_compare(self):
        current = {"SMARTTUBE_MEDIA_SERVICE_REF": NEW_MSC[:10], "SMARTTUBE_SHARED_MODULES_REF": NEW_SHARED}
        pins, calls = self.latest(current)
        self.assertEqual(pins, current)
        self.assertFalse(any("/compare/" in call for call in calls))

    def test_shared_modules_can_update_with_same_media_service_core(self):
        current = {"SMARTTUBE_MEDIA_SERVICE_REF": NEW_MSC[:10], "SMARTTUBE_SHARED_MODULES_REF": OLD_SHARED}
        pins, calls = self.latest(current)
        self.assertEqual(pins, {**current, "SMARTTUBE_SHARED_MODULES_REF": NEW_SHARED})
        self.assertFalse(any("/compare/" in call for call in calls))

    def test_stable_baseline_has_no_engine_pins(self):
        github, _ = fake_github()
        with mock.patch.object(updater, "latest_release", return_value=RELEASES[2]), \
                mock.patch.object(updater, "resolve_tag_commit", lambda repo, tag: f"commit-{tag}"):
            pins = updater.smarttube_latest()
        self.assertEqual(pins, {"SMARTTUBE_VERSION": "32.80 Stable", "SMARTTUBE_TAG": "32.80s",
                                "SMARTTUBE_REF": "commit-32.80s"})


class SmartTubeEngineApplyTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        (self.root / "gradle").mkdir()
        self.props = self.root / "gradle/external-versions.properties"
        self.catalog = self.root / "gradle/libs.versions.toml"
        shutil.copyfile(updater.PROPS, self.props)
        shutil.copyfile(updater.CATALOG, self.catalog)

    def run_apply(self, prepared, shared_only=False):
        with contextlib.ExitStack() as stack:
            stack.enter_context(mock.patch.object(updater, "ROOT", self.root))
            stack.enter_context(mock.patch.object(updater, "PROPS", self.props))
            stack.enter_context(mock.patch.object(updater, "CATALOG", self.catalog))
            props = updater.load_props()
            msc = props["SMARTTUBE_MEDIA_SERVICE_REF"] if shared_only else NEW_MSC
            new = {"SMARTTUBE_MEDIA_SERVICE_REF": msc, "SMARTTUBE_SHARED_MODULES_REF": NEW_SHARED}
            stack.enter_context(mock.patch.object(updater, "smarttube_latest", return_value={
                key: props[key] for key in ("SMARTTUBE_VERSION", "SMARTTUBE_TAG", "SMARTTUBE_REF")}))
            stack.enter_context(mock.patch.object(updater, "smarttube_engine_latest", return_value=new))
            stack.enter_context(mock.patch.object(updater, "mpv_latest", return_value={}))
            stack.enter_context(mock.patch.object(updater, "ffmpeg_latest", return_value={}))
            stack.enter_context(mock.patch.object(updater, "projectm_latest", return_value={}))
            stack.enter_context(mock.patch.object(updater, "rusty_latest", return_value={}))
            stack.enter_context(mock.patch.object(updater, "libvlc_latest_stable", side_effect=lambda current: current))
            stack.enter_context(mock.patch.object(updater, "svp_latest", return_value={}))
            stack.enter_context(mock.patch.object(updater, "monogram_latest", return_value={}))
            stack.enter_context(mock.patch.object(updater, "libretrodroid_latest", return_value={}))
            stack.enter_context(mock.patch.object(updater, "moonlight_latest", return_value={}))
            stack.enter_context(mock.patch.object(updater.svp, "verify"))
            stack.enter_context(mock.patch.object(updater.svp, "UPDATE_FILES", ()))
            prepare = stack.enter_context(mock.patch.object(updater, "prepare_smarttube", side_effect=[prepared, True]))
            stack.enter_context(mock.patch.object(sys, "argv", ["updater", "--apply"]))
            stack.enter_context(contextlib.redirect_stdout(io.StringIO()))
            self.assertEqual(updater.main(), 0)
            return props, updater.load_props(), prepare

    def test_new_engine_is_kept_when_patches_apply(self):
        _, after, prepare = self.run_apply(prepared=True)
        self.assertEqual(after["SMARTTUBE_MEDIA_SERVICE_REF"], NEW_MSC)
        self.assertEqual(after["SMARTTUBE_SHARED_MODULES_REF"], NEW_SHARED)
        self.assertEqual(prepare.call_count, 1)

    def test_engine_is_restored_when_patches_fail(self):
        before, after, prepare = self.run_apply(prepared=False)
        for key in updater.SMARTTUBE_ENGINE_KEYS:
            self.assertEqual(after[key], before[key])
        self.assertEqual(prepare.call_count, 2)

    def test_shared_modules_only_update_is_checked_and_rolled_back_on_failure(self):
        for prepared in (False, True):
            with self.subTest(prepared=prepared):
                before, after, prepare = self.run_apply(prepared=prepared, shared_only=True)
                self.assertEqual(after["SMARTTUBE_MEDIA_SERVICE_REF"], before["SMARTTUBE_MEDIA_SERVICE_REF"])
                expected_shared = NEW_SHARED if prepared else before["SMARTTUBE_SHARED_MODULES_REF"]
                self.assertEqual(after["SMARTTUBE_SHARED_MODULES_REF"], expected_shared)
                self.assertEqual(prepare.call_count, 1 if prepared else 2)


if __name__ == "__main__":
    unittest.main()
