"""Exercise the release planner, reuse, sharding and index recovery as one contract.

Only the GitHub API and recipe fingerprint calculation are modeled. Signatures,
the Git index, filesystem staging, hashes, selection and shards are real.
No production release or Android binaries are created by this test.
"""
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import zipfile
from unittest.mock import patch

import core_release_incremental as release
from core_channel_index import PROFILES, publish
from core_matrix_shards import partition


class ReleaseRoundtripTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        previous = Path.cwd()
        os.chdir(self.root)
        self.addCleanup(os.chdir, previous)
        self.run_cmd("git", "init", "-q")
        self.run_cmd("git", "init", "--bare", "-q", "remote.git")
        self.run_cmd("git", "remote", "add", "origin", str(self.root / "remote.git"))
        Path("cores").mkdir()
        self.run_cmd("openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", "private.pem")
        self.run_cmd("openssl", "pkey", "-in", "private.pem", "-pubout", "-out", "cores/signing-public.pem")
        self.releases = {}
        self.files = {}
        self.source = b"historical source fixture"
        self.source_sha = release.digest(self.source)
        self.source_name = f"source-{self.source_sha}.tar.gz"

    @staticmethod
    def run_cmd(*args):
        return subprocess.check_output(args, stderr=subprocess.PIPE).decode().strip()

    def sign(self, folder, data):
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "manifest.json").write_bytes(data)
        self.run_cmd("openssl", "dgst", "-sha256", "-sign", "private.pem",
                     "-out", str(folder / "manifest.json.sig"), str(folder / "manifest.json"))
        return (folder / "manifest.json.sig").read_bytes()

    def add_release(self, profile, tag, number, entries, files, raw=None):
        data = raw if raw is not None else json.dumps(
            {"version": 1, "tag": tag, "profile": profile, "created": f"2026-11-30T12:00:{number:02d}Z",
             "cores": entries}, separators=(",", ":")).encode()
        folder = self.root / tag
        signature = self.sign(folder, data)
        files = dict(files, **{"manifest.json": data, "manifest.json.sig": signature})
        self.files[tag] = files
        self.releases[tag] = {"tag_name": tag, "id": number, "draft": False,
                              "prerelease": profile != "baseline",
                              "published_at": f"2026-11-30T12:00:{number:02d}Z",
                              "assets": [{"name": n, "size": len(b), "digest": "sha256:" + release.digest(b)}
                                         for n, b in files.items()]}
        return folder

    def gh(self, *args):
        if args[:3] == ("api", "--paginate", "--slurp"):
            return json.dumps([list(self.releases.values())])
        if args[:2] == ("api", "-H"):
            sha = args[-1].split("ref=")[-1]
            return self.run_cmd("git", "--git-dir", "remote.git", "show", sha + ":index.json")
        if args[0] == "api" and "/git/matching-refs/" in args[-1]:
            ref = args[-1].split("/git/matching-refs/")[-1]
            ref = "refs/" + ref
            rows = self.run_cmd("git", "--git-dir", "remote.git", "for-each-ref",
                                "--format=%(objectname) %(refname)", ref)
            return json.dumps([{"ref": row.split()[1], "object": {"sha": row.split()[0]}}
                               for row in rows.splitlines()])
        if args[0] == "api" and "/releases/tags/" in args[-1]:
            return json.dumps(self.releases[args[-1].split("/")[-1]])
        if args[:2] == ("release", "download"):
            tag = args[2]
            destination = Path(args[args.index("--dir") + 1])
            for i, arg in enumerate(args):
                if arg == "--pattern":
                    name = args[i + 1]
                    (destination / name).write_bytes(self.files[tag][name])
            return ""
        self.fail(f"Unexpected GitHub request: {args}")

    def jobs(self, profile):
        prefix = "core" if profile == "baseline" else "candidate-" + profile
        return [{"core": f"fixture_{i}", "abi": "arm64-v8a", "profile": profile,
                 "artifact": f"{prefix}-fixture_{i}-arm64-v8a",
                 "commit": hashlib.sha256(str(i).encode()).hexdigest()} for i in range(260)]

    def snapshot(self, profile, jobs):
        prefix = "cores-" if profile == "baseline" else f"core-experiments-{profile}--"
        old, tag = prefix + "old", prefix + "new"
        self.add_release(profile, old, 1, [], {self.source_name: self.source})
        entries, files = [], {}
        for job in jobs:
            name = f"{job['abi']}--{job['core']}_libretro_android.so.zip"
            binary = job["core"].encode()
            archive = io.BytesIO()
            with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as zipped:
                zipped.writestr(f"{job['core']}_libretro_android.so", binary)
            files[name] = archive.getvalue()
            entries.append({"core": job["core"], "abi": job["abi"], "asset": name,
                            "size": len(files[name]), "sha256": release.digest(files[name]),
                            "binary_sha256": release.digest(binary),
                            "fingerprint": job["commit"], "source_tag": old,
                            "source_asset": self.source_name, "source_size": len(self.source),
                            "source_sha256": self.source_sha})
        folder = self.add_release(profile, tag, 2, entries, files)
        return tag, folder, entries

    def head(self, profile):
        return self.run_cmd("git", "--git-dir", "remote.git", "rev-parse", "refs/heads/core-index-" + profile)

    def test_complete_profile_release_roundtrip(self):
        with patch.object(release, "gh", side_effect=self.gh), \
                patch.object(release, "ROOT", self.root), \
                patch.object(release, "fingerprint", side_effect=lambda job, *a, **k: job["commit"]):
            for profile in sorted(PROFILES):
                with self.subTest(profile=profile):
                    jobs = self.jobs(profile)
                    tag, folder, entries = self.snapshot(profile, jobs)
                    desired = {release.key(j) for j in jobs}
                    identity = {}
                    records, latest = release.signed_history("owner/repo", profile, desired, self.root, identity)
                    self.assertEqual(latest, desired)
                    self.assertEqual(len(records), 260)
                    self.assertTrue(all(records.values()))
                    unchanged = release.select({"include": jobs}, records, latest, profile, "test")
                    self.assertFalse(unchanged["publish"])
                    self.assertEqual(partition(unchanged["matrix"]), [])
                    self.assertEqual(len(unchanged["reuse"]), 260)
                    # Verify every binary and historical source, recover a missing ref.
                    recovery = release.plan_index_repair("owner/repo", profile, unchanged, identity)
                    self.assertEqual(recovery["repair_index"], identity)
                    destination = self.root / (profile + "-repair")
                    release.prepare_index_repair("owner/repo", profile, identity, unchanged["reuse"], destination, self.root)
                    self.assertEqual(set(p.name for p in destination.iterdir()), {"manifest.json", "manifest.json.sig"})
                    publish(destination, profile)
                    head = self.head(profile)
                    self.assertFalse(release.plan_index_repair("owner/repo", profile, unchanged, identity)["publish"])
                    # Re-sign identical bytes; the valid old signature remains equivalent.
                    raw = self.files[tag]["manifest.json"]
                    prior = self.files[tag]["manifest.json.sig"]
                    replacement = self.sign(folder, raw)
                    self.assertNotEqual(prior, replacement)
                    self.files[tag]["manifest.json.sig"] = replacement
                    identity = {}
                    records, latest = release.signed_history("owner/repo", profile, desired, self.root, identity)
                    self.assertTrue(release.index_matches_release("owner/repo", profile, identity))
                    self.assertFalse(release.plan_index_repair("owner/repo", profile, unchanged, identity)["publish"])
                    publish(folder, profile)
                    self.assertEqual(self.head(profile), head)
                    # One recipe change is one build, not a full catalog rebuild.
                    changed = [dict(jobs[0], commit="f" * 64), *jobs[1:]]
                    delta = release.select({"include": changed}, records, latest, profile, "test")
                    self.assertEqual(delta["rebuilt"], 1)
                    self.assertEqual(len(delta["reuse"]), 259)
                    self.assertEqual(len(partition(delta["matrix"])), 1)
                    reused = release.stage_reuse("owner/repo", delta["reuse"], self.root / (profile + "-reuse"))
                    self.assertEqual({release.key(e) for e in reused}, desired - {release.key(jobs[0])})
                    full = release.select({"include": jobs}, records, latest, profile, "test", force=True)
                    self.assertEqual(full["rebuilt"], 260)
                    self.assertEqual(full["reuse"], [])
                    self.assertEqual([j for batch in partition(full["matrix"]) for j in batch], full["matrix"]["include"])
                    # Removed binary must be rebuilt, not silently sourced from older history.
                    missing = entries[0]["asset"]
                    self.releases[tag]["assets"] = [a for a in self.releases[tag]["assets"] if a["name"] != missing]
                    records, latest = release.signed_history("owner/repo", profile, desired, self.root)
                    self.assertIsNone(records[release.key(jobs[0])])
                    self.assertEqual(release.select({"include": jobs}, records, latest, profile, "test")["rebuilt"], 1)

    def test_authenticated_malformed_history_rejected_before_reuse(self):
        profile = "baseline"
        tag = "cores-malformed"
        entry = {"core": "fixture", "abi": "arm64-v8a", "asset": "arm64-v8a--fixture_libretro_android.so.zip",
                 "sha256": "a" * 64, "size": 1}
        good = {"version": 1, "profile": profile, "tag": tag, "cores": [entry]}
        malformed = [dict(good, version=True), dict(good, version=1.0), dict(good, cores={}),
                     dict(good, cores=[entry, entry]), dict(good, cores=[dict(entry, abi="unknown")]),
                     dict(good, cores=[dict(entry, size=True)]), dict(good, cores=[dict(entry, sha256=None)]),
                     dict(good, cores=[dict(entry, core="../fixture")]), dict(good, cores=[dict(entry, asset="other.zip")])]
        raws = [json.dumps(m).encode() for m in malformed]
        raws.extend([json.dumps(good).encode("utf-16"),
                     json.dumps(good).replace('"version": 1', '"version": 2, "version": 1').encode()])
        with patch.object(release, "gh", side_effect=self.gh):
            for raw in raws:
                with self.subTest(raw=raw):
                    self.add_release(profile, tag, 2, [], {}, raw=raw)
                    identity = {}
                    # Even entries outside the desired set must be unambiguous.
                    with self.assertRaises(ValueError):
                        release.signed_history("owner/repo", profile, set(), self.root, identity)
                    self.assertEqual(identity, {})


    def test_public_history_oversize_rebuilds_only_the_affected_core(self):
        from core_release_snapshot import MAX_CORE_ZIP_BYTES

        with patch.object(release, "gh", side_effect=self.gh), \
                patch.object(release, "fingerprint", side_effect=lambda job, *a, **k: job["commit"]):
            for profile in sorted(PROFILES):
                jobs = self.jobs(profile)[:2]
                tag, _, entries = self.snapshot(profile, jobs)
                files = dict(self.files[tag])
                files.pop("manifest.json")
                files.pop("manifest.json.sig")
                entries[0]["size"] = MAX_CORE_ZIP_BYTES + 1
                self.add_release(profile, tag, 2, entries, files)
                for asset in self.releases[tag]["assets"]:
                    if asset["name"] == entries[0]["asset"]:
                        asset["size"] = entries[0]["size"]
                desired = {release.key(j) for j in jobs}
                records, latest = release.signed_history("owner/repo", profile, desired, self.root)
                self.assertIsNone(records[release.key(jobs[0])])
                result = release.select({"include": jobs}, records, latest, profile, "test")
                self.assertEqual([release.key(j) for j in result["matrix"]["include"]], [release.key(jobs[0])])
                self.assertEqual(len(result["reuse"]), 1)

    def test_index_repair_cannot_promote_noninstallable_signed_zip(self):
        with patch.object(release, "gh", side_effect=self.gh), \
                patch.object(release, "fingerprint", side_effect=lambda job, *a, **k: job["commit"]):
            for profile in sorted(PROFILES):
                jobs = self.jobs(profile)[:2]
                tag, _, entries = self.snapshot(profile, jobs)
                files = dict(self.files[tag])
                files.pop("manifest.json")
                files.pop("manifest.json.sig")
                # The outer signed digest is correct, but the file is not an installable ZIP.
                raw = b"not a zip"
                files[entries[0]["asset"]] = raw
                entries[0].update(size=len(raw), sha256=release.digest(raw))
                self.add_release(profile, tag, 2, entries, files)
                desired = {release.key(j) for j in jobs}
                identity = {}
                records, latest = release.signed_history("owner/repo", profile, desired, self.root, identity)
                result = release.select({"include": jobs}, records, latest, profile, "test")
                self.assertFalse(result["publish"])
                target = self.root / (profile + "-invalid-repair")
                with self.assertRaisesRegex(ValueError, "Invalid release ZIP contents"):
                    release.prepare_index_repair("owner/repo", profile, identity, result["reuse"], target, self.root)
                self.assertFalse(target.exists())


if __name__ == "__main__":
    unittest.main()
