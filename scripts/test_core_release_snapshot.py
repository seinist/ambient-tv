"""Validate complete mixed, reused-only and newly built release snapshots."""
import copy
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import textwrap
import unittest
import zipfile

from core_channel_index import PROFILES
from core_release_snapshot import validate_snapshot, verify_upload


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


class ReleaseSnapshotTest(unittest.TestCase):
    def fixture(self, profile, built_count, total=3):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        folder = Path(temp.name)
        prefix = "cores-" if profile == "baseline" else f"core-experiments-{profile}--"
        tag = prefix + "new"
        wanted, built, reuse, entries, reports = [], [], [], [], {}
        source = b"shared source archive"
        source_sha = digest(source)
        source_name = f"source-{source_sha}.tar.gz"
        if built_count:
            (folder / source_name).write_bytes(source)
        for i in range(total):
            core = f"core_{i}"
            abi = "arm64-v8a"
            artifact = ("core" if profile == "baseline" else "candidate-" + profile) + f"-{core}-{abi}"
            job = {"core": core, "abi": abi, "artifact": artifact, "profile": profile,
                   "commit": "a" * 40, "repo": "owner/core"}
            wanted.append(job)
            asset = f"{abi}--{core}_libretro_android.so.zip"
            binary = core.encode()
            with zipfile.ZipFile(folder / asset, "w") as archive:
                archive.writestr(f"{core}_libretro_android.so", binary)
            raw = (folder / asset).read_bytes()
            entry = {"core": core, "abi": abi, "asset": asset, "sha256": digest(raw), "size": len(raw),
                     "commit": job["commit"], "repo": job["repo"], "fingerprint": "b" * 64,
                     "source_asset": source_name, "source_sha256": source_sha, "source_size": len(source),
                     "source_tag": tag if i < built_count else prefix + "old"}
            if i < built_count:
                built.append(dict(job, fingerprint="b" * 64))
                report_json = json.dumps({"core": core, "binary_sha256": digest(binary)})
                report = {"binary_sha256": digest(binary), "build_report_sha256": digest(report_json.encode()),
                          "source_sha256": source_sha, "source_size": len(source), "device_proof_sha256": None,
                          "report_json": report_json}
                reports[artifact] = report
                entry.update({k: report[k] for k in ("binary_sha256", "build_report_sha256", "device_proof_sha256")})
            else:
                reuse.append({"tag": prefix + "old", "entry": dict(entry)})
            entries.append(entry)
        evidence = {"version": 1, "builds": reports, "reused": reuse, "device_validation": None}
        evidence_raw = json.dumps(evidence).encode()
        (folder / "build-evidence.json").write_bytes(evidence_raw)
        manifest = {"version": 1, "profile": profile, "tag": tag, "created": "2026-11-30T12:00:00Z", "cores": entries,
                    "build_evidence_sha256": digest(evidence_raw)}
        (folder / "manifest.json").write_text(json.dumps(manifest))
        (folder / "manifest.json.sig").write_bytes(b"fixture signature")
        return folder, {"include": built}, reuse, {"include": wanted}, profile, tag

    @staticmethod
    def modify_manifest(folder, mutate):
        path = folder / "manifest.json"
        manifest = json.loads(path.read_bytes())
        mutate(manifest)
        path.write_text(json.dumps(manifest))

    def test_all_public_profiles_and_build_subsets(self):
        for profile in PROFILES:
            for count in (0, 1, 3):
                with self.subTest(profile=profile, count=count):
                    args = self.fixture(profile, count)
                    inventory = validate_snapshot(*args)
                    self.assertEqual(set(inventory), {p.name for p in args[0].iterdir()})
                    self.assertEqual(len(inventory), 6 + bool(count))
        # Cross the Actions matrix ceiling with one actual source archive reused
        # by all newly built fixtures; the complete plan remains a single snapshot.
        args = self.fixture("baseline", 129, total=260)
        inventory = validate_snapshot(*args)
        self.assertEqual(len(inventory), 264)

    def test_exact_catalog_manifest_and_evidence_contract(self):
        for field in ("core", "abi", "asset", "fingerprint", "commit", "source_tag", "binary_sha256", "build_report_sha256"):
            with self.subTest(field=field):
                args = self.fixture("optimized", 1)
                self.modify_manifest(args[0], lambda manifest: manifest["cores"][0].update({field: "wrong"}))
                with self.assertRaises(ValueError):
                    validate_snapshot(*args)
        for mutate in (lambda m: m["cores"].pop(), lambda m: m["cores"].append(m["cores"][0]),
                       lambda m: m["cores"][1].update({"fingerprint": "c" * 64}),
                       lambda m: m.update({"build_evidence_sha256": "0" * 64})):
            args = self.fixture("baseline", 1)
            self.modify_manifest(args[0], mutate)
            with self.assertRaises(ValueError):
                validate_snapshot(*args)
        args = self.fixture("optimized-a57", 1)
        args[1]["include"][0]["commit"] = "0" * 40
        with self.assertRaisesRegex(ValueError, "recipe differs"):
            validate_snapshot(*args)
        args = self.fixture("baseline", 1)
        args[2].pop()
        with self.assertRaisesRegex(ValueError, "full catalog"):
            validate_snapshot(*args)

    def test_actual_file_and_verified_binary_hashes(self):
        for filename, operation in (("manifest.json.sig", "remove"), ("build-evidence.json", "alter"),
                                    ("arm64-v8a--core_1_libretro_android.so.zip", "alter"),
                                    ("arm64-v8a--core_1_libretro_android.so.zip", "symlink"),
                                    ("extra.bin", "extra")):
            with self.subTest(filename=filename, operation=operation):
                args = self.fixture("baseline", 1)
                path = args[0] / filename
                if operation == "remove":
                    path.unlink()
                elif operation == "symlink":
                    other = args[0].parent / (args[0].name + "-target")
                    other.write_bytes(path.read_bytes())
                    self.addCleanup(other.unlink)
                    path.unlink()
                    path.symlink_to(other)
                else:
                    path.write_bytes(b"tampered")
                with self.assertRaises(ValueError):
                    validate_snapshot(*args)
        args = self.fixture("baseline", 1)
        archive = args[0] / "arm64-v8a--core_0_libretro_android.so.zip"
        with zipfile.ZipFile(archive, "w") as zipped:
            zipped.writestr("core_0_libretro_android.so", b"wrong binary")
        raw = archive.read_bytes()
        self.modify_manifest(args[0], lambda manifest: manifest["cores"][0].update(sha256=digest(raw), size=len(raw)))
        with self.assertRaisesRegex(ValueError, "verified binary"):
            validate_snapshot(*args)
        args = self.fixture("baseline", 1)
        source = next(args[0].glob("source-*.tar.gz"))
        source.write_bytes(b"wrong source")
        with self.assertRaisesRegex(ValueError, "hash/size"):
            validate_snapshot(*args)

    def test_paginated_upload_verification(self):
        args = self.fixture("optimized", 129, total=260)
        inventory = validate_snapshot(*args)
        tag = args[-1]
        metadata = {"id": 71, "tag_name": tag, "draft": True, "prerelease": True}
        assets = [{"name": name, "size": record["size"], "digest": "sha256:" + record["sha256"],
                   "state": "uploaded"} for name, record in inventory.items()]
        pages = [assets[i:i + 100] for i in range(0, len(assets), 100)]
        self.assertEqual(len(pages), 3)
        verify_upload(inventory, metadata, pages, tag, True, True, 71)
        verify_upload(inventory, dict(metadata, draft=False), pages, tag, False, True, 71)
        for field, value in (("id", 72), ("draft", False), ("prerelease", False), ("tag_name", "other")):
            with self.subTest(field=field), self.assertRaises(ValueError):
                verify_upload(inventory, dict(metadata, **{field: value}), pages, tag, True, True, 71)
        for field, value in (("size", 0), ("size", True), ("digest", None), ("digest", "sha256:" + "0" * 64),
                             ("state", "starter"), ("name", "unexpected")):
            with self.subTest(field=field):
                invalid = copy.deepcopy(pages)
                invalid[-1][-1][field] = value
                with self.assertRaises(ValueError):
                    verify_upload(inventory, metadata, invalid, tag, True, True, 71)
        with self.assertRaises(ValueError):
            verify_upload(inventory, metadata, pages[:-1], tag, True, True, 71)
        with self.assertRaises(ValueError):
            verify_upload(inventory, metadata, pages + [pages[0]], tag, True, True, 71)


    def test_workflow_draft_and_published_asset_gates(self):
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github/workflows/cores.yml").read_text()
        start = workflow.index('          release_id=$(gh release view "$tag"')
        end = workflow.index('          echo "::error::Published core release $tag is missing or incomplete"', start)
        fragment = textwrap.dedent(workflow[start:end]) + "\nexit 9\n"
        args = self.fixture("baseline", 1)
        inventory = validate_snapshot(*args)
        tag = args[-1]
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        directory = Path(temp.name)
        (directory / "inventory.json").write_text(json.dumps(inventory))
        assets = [{"name": name, "size": row["size"], "digest": "sha256:" + row["sha256"],
                   "state": "uploaded"} for name, row in inventory.items()]
        (directory / "good.json").write_text(json.dumps([assets]))
        bad = copy.deepcopy(assets)
        bad[-1]["digest"] = "sha256:" + "0" * 64
        (directory / "bad.json").write_text(json.dumps([bad]))
        for draft in (True, False):
            (directory / ("draft.json" if draft else "published.json")).write_text(json.dumps(
                {"id": 71, "tag_name": tag, "draft": draft, "prerelease": False}))
        stubs = r"""
            set -euo pipefail
            PROFILE=baseline
            EXPERIMENT=false
            GITHUB_REPOSITORY=fixture/repo
            inventory="$RUNNER_TEMP/inventory.json"
            state=draft
            upload_calls=0
            gh() {
              case "$1 $2" in
                "release view") echo 71 ;;
                "release upload")
                  [[ "$state" == draft ]] || return 98
                  upload_calls=$((upload_calls + 1))
                  if [[ "$UPLOAD_FAIL" == 1 && "$upload_calls" == 1 ]]; then return 42; fi
                  if [[ "$UPLOAD_FAIL" == 2 ]]; then return 42; fi
                  if [[ "$upload_calls" -gt 1 && "$UPLOAD_FAIL" == 1 ]]; then
                    [[ "$*" == *--clobber* ]] || return 97
                  fi ;;
                "release edit") state=published; echo visible ;;
                "api --paginate")
                  if [[ "$state" == draft && "$BAD_DRAFT" == 1 ]] || [[ "$state" == published && "$BAD_PUBLISHED" == 1 ]]; then
                    cat "$RUNNER_TEMP/bad.json"
                  else cat "$RUNNER_TEMP/good.json"; fi ;;
                "api repos/fixture/repo/releases/71") cat "$RUNNER_TEMP/$state.json" ;;
                *) return 99 ;;
              esac
            }
            python3() {
              if [[ "$1" == scripts/core_channel_index.py ]]; then echo promoted; return; fi
              shift
              "$PYTHON_EXECUTABLE" "$SNAPSHOT_HELPER" "$@"
            }
            sleep() { :; }
            assert_current_recipe() {
              if [[ "$state" == draft && "$STALE_DRAFT" == 1 ]] || [[ "$state" == published && "$STALE_PUBLISHED" == 1 ]]; then return 7; fi
              echo checked
            }
        """
        for bad_draft, bad_published, stale_draft, stale_published, code, output in (
                (0, 0, 0, 0, 0, "checked\nvisible\nchecked\npromoted\n"),
                (1, 0, 0, 0, 1, "::error::Draft core assets failed integrity verification\n"),
                (0, 1, 0, 0, 9, "checked\nvisible\n"),
                (0, 0, 1, 0, 7, ""),
                (0, 0, 0, 1, 7, "checked\nvisible\n")):
            with self.subTest(bad_draft=bad_draft, bad_published=bad_published,
                              stale_draft=stale_draft, stale_published=stale_published):
                run = subprocess.run(["bash", "-c", textwrap.dedent(stubs) + "\n" + fragment],
                                     env=dict(os.environ, RUNNER_TEMP=str(directory), tag=tag,
                                              PYTHON_EXECUTABLE=sys.executable,
                                              SNAPSHOT_HELPER=str(root / "scripts/core_release_snapshot.py"),
                                              UPLOAD_FAIL="0", BAD_DRAFT=str(bad_draft), BAD_PUBLISHED=str(bad_published),
                                              STALE_DRAFT=str(stale_draft), STALE_PUBLISHED=str(stale_published)),
                                     capture_output=True, text=True)
                self.assertEqual((run.returncode, run.stdout), (code, output), run.stderr)

        for upload_fail in (1, 2):
            with self.subTest(upload_fail=upload_fail):
                run = subprocess.run(["bash", "-c", textwrap.dedent(stubs) + "\n" + fragment],
                                     env=dict(os.environ, RUNNER_TEMP=str(directory), tag=tag,
                                              PYTHON_EXECUTABLE=sys.executable,
                                              SNAPSHOT_HELPER=str(root / "scripts/core_release_snapshot.py"),
                                              UPLOAD_FAIL=str(upload_fail), BAD_DRAFT="0", BAD_PUBLISHED="0",
                                              STALE_DRAFT="0", STALE_PUBLISHED="0"),
                                     capture_output=True, text=True)
                self.assertIn("Core release upload failed", run.stdout)
                if upload_fail == 1:
                    self.assertEqual(run.returncode, 0, run.stderr)
                    self.assertTrue(run.stdout.endswith("checked\nvisible\nchecked\npromoted\n"))
                else:
                    self.assertNotEqual(run.returncode, 0)
                    self.assertNotIn("visible", run.stdout)
                    self.assertNotIn("promoted", run.stdout)



    def test_android_installation_budgets_for_new_and_reused_cores(self):
        from unittest.mock import patch
        import core_release_snapshot as snapshot

        for built_count in (0, 1):
            for profile in PROFILES:
                args = self.fixture(profile, built_count, total=1)
                folder = args[0]
                manifest = json.loads((folder / "manifest.json").read_bytes())
                entry = manifest["cores"][0]
                binary_size = len(b"core_0")
                with patch.object(snapshot, "MAX_CORE_ZIP_BYTES", entry["size"]), \
                     patch.object(snapshot, "MAX_CORE_BINARY_BYTES", binary_size):
                    validate_snapshot(*args)
                with patch.object(snapshot, "MAX_CORE_ZIP_BYTES", entry["size"] - 1):
                    with self.assertRaisesRegex(ValueError, "ZIP exceeds Android"):
                        validate_snapshot(*args)
                with patch.object(snapshot, "MAX_CORE_BINARY_BYTES", binary_size - 1):
                    with self.assertRaisesRegex(ValueError, "binary exceeds Android"):
                        validate_snapshot(*args)

        args = self.fixture("baseline", 0, total=1)
        path = args[0] / "arm64-v8a--core_0_libretro_android.so.zip"
        for members in ({"core_0_libretro_android.so": b""}, {"unexpected.so": b"data"},
                        {"core_0_libretro_android.so": b"data", "extra": b"x"}):
            with zipfile.ZipFile(path, "w") as archive:
                for name, binary in members.items():
                    archive.writestr(name, binary)
            raw = path.read_bytes()
            self.modify_manifest(args[0], lambda m: m["cores"][0].update(sha256=digest(raw), size=len(raw)))
            with self.assertRaisesRegex(ValueError, "Android installation limit|Invalid release ZIP contents"):
                validate_snapshot(*args)


    def test_android_local_zip_layout_and_actual_deflate_stream(self):
        import struct
        import zlib
        from core_release_snapshot import installable_binary_digest

        args = self.fixture("baseline", 0, total=1)
        path = args[0] / "arm64-v8a--core_0_libretro_android.so.zip"
        member = "core_0_libretro_android.so"
        payload = b"ABCD" * 100000
        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            with zipfile.ZipFile(path, "w", compression=method) as archive:
                archive.writestr(member, payload)
            raw = path.read_bytes()
            self.assertEqual(installable_binary_digest(path, "core_0", len(raw)), digest(payload))
            central = raw.index(b"PK\x01\x02")
            # A central-directory-only reader can miss a contradictory local size.
            corrupt = bytearray(raw)
            struct.pack_into("<I", corrupt, 22, len(payload) - 1)
            path.write_bytes(corrupt)
            with self.assertRaisesRegex(ValueError, "headers differ"):
                installable_binary_digest(path, "core_0", len(corrupt))

            # Forge both headers and CRC to describe only a valid prefix.
            # The actual data still expands to the original, larger payload.
            corrupt = bytearray(raw)
            short = 16
            crc = zlib.crc32(payload[:short])
            struct.pack_into("<I", corrupt, 14, crc)
            struct.pack_into("<I", corrupt, 22, short)
            struct.pack_into("<I", corrupt, central + 16, crc)
            struct.pack_into("<I", corrupt, central + 24, short)
            path.write_bytes(corrupt)
            with self.assertRaisesRegex(ValueError, "binary exceeds Android"):
                installable_binary_digest(path, "core_0", len(corrupt))

            # A second local entry can be hidden from the central inventory.
            extra = raw[:central]
            corrupt = bytearray(raw[:central] + extra + raw[central:])
            eocd = corrupt.rindex(b"PK\x05\x06")
            struct.pack_into("<I", corrupt, eocd + 16, central + len(extra))
            path.write_bytes(corrupt)
            with self.assertRaisesRegex(ValueError, "local entry extent"):
                installable_binary_digest(path, "core_0", len(corrupt))


    def test_android_index_admission_precedes_release_visibility(self):
        for profile in PROFILES:
            for field, value in (("created", None), ("created", "2026-11-30T12:00:00+00:00"),
                                 ("extra", "\ud800"), ("extra", {"k" * 1025: 1})):
                args = self.fixture(profile, 1, total=1)
                self.modify_manifest(args[0], lambda m: m.update({field: value}))
                with self.assertRaises(ValueError):
                    validate_snapshot(*args)
        from unittest.mock import patch
        args = self.fixture("baseline", 1, total=1)
        with patch("core_channel_index.MAX_INDEX_BYTES", 1024):
            self.modify_manifest(args[0], lambda m: m.update(extra="a" * 2048))
            with self.assertRaisesRegex(ValueError, "size limit"):
                validate_snapshot(*args)


    def test_signature_inventory_uses_admitted_bytes(self):
        from unittest.mock import patch
        import core_release_snapshot as snapshot
        args = self.fixture("baseline", 1, total=1)
        original = snapshot.installable_binary_digest

        def replace_signature(*values):
            result = original(*values)
            (args[0] / "manifest.json.sig").write_bytes(b"changed signature")
            return result

        with patch.object(snapshot, "installable_binary_digest", side_effect=replace_signature):
            with self.assertRaisesRegex(ValueError, "manifest.json.sig"):
                validate_snapshot(*args)


if __name__ == "__main__":
    unittest.main()
