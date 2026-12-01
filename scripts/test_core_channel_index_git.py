"""Exercise real EC signature verification and Git ref promotion locally."""
import base64
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_channel_index import PROFILES, publish


class ChannelIndexGitTest(unittest.TestCase):
    def setUp(self):
        for command in ("git", "openssl"):
            self.assertIsNotNone(shutil.which(command))
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "work"
        self.repo.mkdir()
        self.remote = self.root / "remote.git"
        self.run_command("git", "init", "--bare", "-q", str(self.remote))
        self.run_command("git", "init", "-q", str(self.repo))
        self.run_command("git", "-C", str(self.repo), "remote", "add", "origin", str(self.remote))
        previous = Path.cwd()
        os.chdir(self.repo)
        self.addCleanup(os.chdir, previous)
        self.key = self.root / "private.pem"
        (self.repo / "cores").mkdir()
        self.run_command("openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout",
                         "-out", str(self.key))
        self.run_command("openssl", "pkey", "-in", str(self.key), "-pubout",
                         "-out", "cores/signing-public.pem")
        self.release = self.repo / "release"
        self.release.mkdir()

    @staticmethod
    def run_command(*args, input=None):
        return subprocess.check_output(args, input=input, stderr=subprocess.PIPE).decode().strip()

    def signed_release(self, profile, number, stamp, cores=None):
        prefix = "cores-" if profile == "baseline" else "core-experiments-" + profile + "--"
        data = {"version": 1, "tag": prefix + f"20261130-{number}-1",
                "profile": profile, "created": stamp, "cores": cores or []}
        (self.release / "manifest.json").write_text(json.dumps(data) + "\n")
        self.run_command("openssl", "dgst", "-sha256", "-sign", str(self.key),
                         "-out", str(self.release / "manifest.json.sig"), str(self.release / "manifest.json"))
        return data

    def head(self, profile):
        return self.run_command("git", "--git-dir", str(self.remote), "rev-parse",
                                "refs/heads/core-index-" + profile)

    def test_three_channels_idempotent_monotonic_and_independent(self):
        first = {}
        for profile in PROFILES:
            self.signed_release(profile, 1, "2026-11-30T12:00:00Z")
            publish(self.release, profile)
            first[profile] = self.head(profile)
            publish(self.release, profile)
            self.assertEqual(self.head(profile), first[profile])
            self.signed_release(profile, 1, "2026-11-30T12:00:00Z", [{"core": "mgba", "abi": "arm64-v8a", "asset": "arm64-v8a--mgba_libretro_android.so.zip", "sha256": "a" * 64, "size": 1}])
            with self.assertRaisesRegex(ValueError, "same release tag"):
                publish(self.release, profile)
            self.assertEqual(self.head(profile), first[profile])
            self.signed_release(profile, 2, "2026-11-30T11:59:59Z")
            with self.assertRaisesRegex(ValueError, "backward"):
                publish(self.release, profile)
            self.assertEqual(self.head(profile), first[profile])
            self.signed_release(profile, 2, "2026-11-30T12:00:00Z")
            with self.assertRaisesRegex(ValueError, "backward"):
                publish(self.release, profile)
            self.assertEqual(self.head(profile), first[profile])
            self.signed_release(profile, 3, "2026-11-30T12:00:01Z")
            publish(self.release, profile)
            self.assertNotEqual(self.head(profile), first[profile])
            self.assertEqual(self.run_command("git", "--git-dir", str(self.remote), "rev-parse",
                                              self.head(profile) + "^"), first[profile])
        self.assertEqual(len({self.head(profile) for profile in PROFILES}), 3)

    def test_tampered_predecessor_fails_closed(self):
        profile = "baseline"
        self.signed_release(profile, 1, "2026-11-30T12:00:00Z")
        publish(self.release, profile)
        old = self.head(profile)
        self.run_command("git", "fetch", "-q", "origin", "refs/heads/core-index-baseline")
        payload = json.loads(self.run_command("git", "show", old + ":index.json"))
        data = json.loads(base64.b64decode(payload["manifest"]))
        data["created"] = "2026-11-30T11:00:00Z"
        payload["manifest"] = base64.b64encode(json.dumps(data).encode()).decode()
        blob = self.run_command("git", "hash-object", "-w", "--stdin",
                                input=json.dumps(payload).encode())
        tree = self.run_command("git", "mktree", input=f"100644 blob {blob}\tindex.json\n".encode())
        corrupt = self.run_command("git", "-c", "user.name=Test", "-c", "user.email=test@example.com",
                                   "commit-tree", tree, "-p", old, "-m", "corrupt predecessor")
        self.run_command("git", "push", "-q", "origin", corrupt + ":refs/heads/core-index-baseline")
        self.signed_release(profile, 2, "2026-11-30T12:00:01Z")
        with self.assertRaises(subprocess.CalledProcessError):
            publish(self.release, profile)
        self.assertEqual(self.head(profile), corrupt)

    def test_invalid_incoming_signature_never_creates_index(self):
        profile = "baseline"
        data = self.signed_release(profile, 1, "2026-11-30T12:00:00Z")
        data["created"] = "2026-11-30T12:00:01Z"
        (self.release / "manifest.json").write_text(json.dumps(data) + "\n")
        with self.assertRaises(subprocess.CalledProcessError):
            publish(self.release, profile)
        self.assertEqual(self.run_command("git", "--git-dir", str(self.remote), "for-each-ref",
                                          "refs/heads/core-index-baseline"), "")


    def test_competing_promotion_preserves_winner(self):
        from unittest.mock import patch
        import core_channel_index

        real_git = core_channel_index.git
        for profile, existing in (("baseline", False), ("optimized", True), ("optimized-a57", True)):
            with self.subTest(profile=profile, existing=existing):
                if existing:
                    self.signed_release(profile, 1, "2026-11-30T12:00:00Z")
                    publish(self.release, profile)
                original = self.head(profile) if existing else None
                self.signed_release(profile, 2, "2026-11-30T12:00:01Z")
                files = [self.release / name for name in ("manifest.json", "manifest.json.sig")]
                stale = [p.read_bytes() for p in files]
                winner = []

                def competing_git(*args, input=None):
                    if args[0] == "push":
                        self.signed_release(profile, 3, "2026-11-30T12:00:02Z")
                        with patch.object(core_channel_index, "git", real_git):
                            publish(self.release, profile)
                        winner.append(self.head(profile))
                    return real_git(*args, input=input)

                with patch.object(core_channel_index, "git", competing_git):
                    with self.assertRaises(subprocess.CalledProcessError):
                        publish(self.release, profile)
                self.assertEqual(len(winner), 1)
                self.assertEqual(self.head(profile), winner[0])
                payload = json.loads(self.run_command("git", "--git-dir", str(self.remote),
                                                      "show", winner[0] + ":index.json"))
                manifest = json.loads(base64.b64decode(payload["manifest"]))
                self.assertEqual(manifest["created"], "2026-11-30T12:00:02Z")
                parents = self.run_command("git", "--git-dir", str(self.remote), "rev-list",
                                           "--parents", "-n", "1", winner[0]).split()[1:]
                self.assertEqual(parents, [original] if original else [])
                for path, content in zip(files, stale):
                    path.write_bytes(content)
                with self.assertRaisesRegex(ValueError, "backward"):
                    publish(self.release, profile)
                self.assertEqual(self.head(profile), winner[0])


    def test_signed_noncanonical_identity_never_promoted(self):
        for profile in PROFILES:
            self.signed_release(profile, 1, "2026-11-30T12:00:00Z")
            publish(self.release, profile)
            old = self.head(profile)
            for field, value in (
                ("version", True), ("version", 1.0), ("version", "1"), ("version", None),
                ("created", "2026-12-1T1:2:3Z"), ("created", "2026-12-01T01:02:03z"),
                ("created", "2026-12-01t01:02:03Z"), ("created", "2026-12-01T01:02:03+00:00"),
                ("created", "2026-12-01T01:02:03.000Z"), ("created", "2026-12-32T01:02:03Z"),
                ("created", "2026-12-01T01:02:03Z\n"), ("created", None), ("created", 1),
            ):
                with self.subTest(profile=profile, field=field, value=value):
                    data = self.signed_release(profile, 2, "2026-12-01T01:02:03Z")
                    data[field] = value
                    (self.release / "manifest.json").write_text(json.dumps(data) + "\n")
                    self.run_command("openssl", "dgst", "-sha256", "-sign", str(self.key),
                                     "-out", str(self.release / "manifest.json.sig"), str(self.release / "manifest.json"))
                    with self.assertRaises(ValueError):
                        publish(self.release, profile)
                    self.assertEqual(self.head(profile), old)
            self.signed_release(profile, 2, "2026-12-01T01:02:03Z")
            publish(self.release, profile)
            self.assertNotEqual(self.head(profile), old)


    def test_signed_json_root_and_required_fields(self):
        from core_channel_index import verified_payload

        for profile in PROFILES:
            data = self.signed_release(profile, 1, "2026-11-30T12:00:00Z")
            publish(self.release, profile)
            old = self.head(profile)
            for value in (None, [], 1, True, "manifest", {"profile": profile},
                          dict(data, tag=None), dict(data, tag=1), dict(data, tag=[])):
                with self.subTest(profile=profile, value=value):
                    raw = json.dumps(value).encode()
                    (self.release / "manifest.json").write_bytes(raw)
                    self.run_command("openssl", "dgst", "-sha256", "-sign", str(self.key),
                                     "-out", str(self.release / "manifest.json.sig"), str(self.release / "manifest.json"))
                    envelope = {"manifest": base64.b64encode(raw).decode(),
                                "signature": base64.b64encode((self.release / "manifest.json.sig").read_bytes()).decode()}
                    with self.assertRaises(ValueError):
                        verified_payload(json.dumps(envelope), profile)
                    with self.assertRaises(ValueError):
                        publish(self.release, profile)
                    self.assertEqual(self.head(profile), old)
            for value in (None, [], 1, True, "index", {},
                          {"manifest": None, "signature": "abc"},
                          {"manifest": "abc", "signature": []},
                          {"manifest": "", "signature": "abc"},
                          {"manifest": "abc", "signature": ""}):
                with self.subTest(profile=profile, envelope=value):
                    with self.assertRaises(ValueError):
                        verified_payload(json.dumps(value), profile)


    def test_signed_invalid_core_entries_never_advance_public_ref(self):
        from core_channel_index import MAX_CORE_ZIP_BYTES
        for profile in PROFILES:
            self.signed_release(profile, 1, "2026-11-30T12:00:00Z")
            publish(self.release, profile)
            old = self.head(profile)
            entry = {"core": "mgba", "abi": "arm64-v8a", "asset": "arm64-v8a--mgba_libretro_android.so.zip",
                     "sha256": "a" * 64, "size": MAX_CORE_ZIP_BYTES}
            invalid = [None, {}, [entry, entry], [dict(entry, size=True)], [dict(entry, size=0)],
                       [dict(entry, size=MAX_CORE_ZIP_BYTES + 1)], [dict(entry, sha256="g" * 64)],
                       [dict(entry, asset="../core.zip")], [dict(entry, core="../mgba")],
                       [dict(entry, commit=None)], [dict(entry, repo=2)]]
            if profile == "optimized-a57":
                invalid.append([dict(entry, abi="x86", asset="x86--mgba_libretro_android.so.zip")])
            for cores in invalid:
                with self.subTest(profile=profile, cores=cores):
                    data = self.signed_release(profile, 2, "2026-11-30T12:00:01Z")
                    data["cores"] = cores
                    (self.release / "manifest.json").write_text(json.dumps(data))
                    self.run_command("openssl", "dgst", "-sha256", "-sign", str(self.key),
                                     "-out", str(self.release / "manifest.json.sig"), str(self.release / "manifest.json"))
                    with self.assertRaises(ValueError):
                        publish(self.release, profile)
                    self.assertEqual(self.head(profile), old)
            self.signed_release(profile, 2, "2026-11-30T12:00:01Z", [entry])
            publish(self.release, profile)
            self.assertNotEqual(self.head(profile), old)


if __name__ == "__main__":
    unittest.main()
