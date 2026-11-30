"""Exercise descriptor-bound release verification and staging identity changes."""
import hashlib
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import core_release_snapshot as snapshot
from core_release_incremental import stage_reuse


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def core_zip(core, payload):
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        archive.writestr(f"{core}_libretro_android.so", payload)
    return data.getvalue()


class ReleaseFileSnapshotTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_regular_files_exact_budget_and_special_file_rejection(self):
        raw = b"payload" * 10000
        path = self.root / "file"
        path.write_bytes(raw)
        self.assertEqual(snapshot.file_record(path, len(raw)), {"sha256": digest(raw), "size": len(raw)})
        self.assertEqual(snapshot.read_release_file(path, len(raw)), raw)
        with self.assertRaisesRegex(ValueError, "size limit"):
            snapshot.read_release_file(path, len(raw) - 1)
        for size in (0, len(raw) - 1, len(raw) + 1):
            with self.assertRaisesRegex(ValueError, "hash/size"):
                snapshot.file_record(path, size)
        alias = self.root / "alias"
        alias.symlink_to(path)
        fifo = self.root / "fifo"
        os.mkfifo(fifo)
        for invalid in (alias, fifo, self.root / "absent", self.root):
            with self.subTest(path=invalid), self.assertRaises(ValueError):
                snapshot.file_record(invalid)
        parent_alias = self.root / "parent-alias"
        parent_alias.symlink_to(self.root, target_is_directory=True)
        with self.assertRaises(ValueError):
            snapshot.read_release_file(parent_alias / "file", len(raw))
        for size in (len(raw) - 1, len(raw) + 1):
            with self.assertRaisesRegex(ValueError, "hash/size"):
                snapshot.digest_release_stream(io.BytesIO(raw), size, path.name)

    def test_mutated_file_or_parent_is_rejected_after_hash(self):
        root = self.root / "stage"
        root.mkdir()
        path = root / "file"
        raw = b"first"
        path.write_bytes(raw)
        original = snapshot.digest_release_stream

        def mutate(*args):
            result = original(*args)
            before = path.stat()
            path.write_bytes(b"other")
            os.utime(path, ns=(before.st_atime_ns, before.st_mtime_ns))
            return result

        with patch.object(snapshot, "digest_release_stream", side_effect=mutate):
            with self.assertRaisesRegex(ValueError, "changed"):
                snapshot.file_record(path)
        path.write_bytes(raw)

        def swap_root(*args):
            result = original(*args)
            root.rename(self.root / "old-stage")
            root.mkdir()
            path.write_bytes(raw)
            return result

        with patch.object(snapshot, "digest_release_stream", side_effect=swap_root):
            with self.assertRaisesRegex(ValueError, "changed"):
                snapshot.file_record(path)

    def test_zip_authenticates_outer_bytes_before_parsing_same_descriptor(self):
        path = self.root / "core.zip"
        payload = b"binary" * 20000
        raw = core_zip("fixture", payload)
        path.write_bytes(raw)
        self.assertEqual(snapshot.installable_binary_digest(path, "fixture", len(raw), digest(raw)), digest(payload))
        with patch.object(snapshot.zipfile, "ZipFile") as parse:
            with self.assertRaisesRegex(ValueError, "hash/size"):
                snapshot.installable_binary_digest(path, "fixture", len(raw), "0" * 64)
            parse.assert_not_called()
        original = zipfile.ZipFile
        before = path.stat()

        def replace_before_parse(stream):
            self.assertEqual(os.fstat(stream.fileno()).st_ino, before.st_ino)
            path.rename(self.root / "old.zip")
            path.write_bytes(raw)
            return original(stream)

        with patch.object(snapshot.zipfile, "ZipFile", side_effect=replace_before_parse):
            with self.assertRaisesRegex(ValueError, "changed"):
                snapshot.installable_binary_digest(path, "fixture", len(raw), digest(raw))

    def test_inventory_hashes_sources_only_after_zip_admission_and_rechecks_prior_files(self):
        from test_core_release_snapshot import ReleaseSnapshotTest
        fixture = ReleaseSnapshotTest()
        self.addCleanup(fixture.doCleanups)
        args = fixture.fixture("baseline", 2, total=3)
        with patch.object(snapshot, "file_record", wraps=snapshot.file_record) as records:
            inventory = snapshot.validate_snapshot(*args)
        source_names = {name for name in inventory if name.startswith("source-")}
        self.assertEqual({call.args[0].name for call in records.call_args_list}, source_names)
        self.assertEqual(records.call_count, len(source_names))
        first = args[0] / "arm64-v8a--core_0_libretro_android.so.zip"
        original = snapshot.installable_binary_digest

        def mutate_previous(*values):
            result = original(*values)
            if values[1] == "core_1":
                first.write_bytes(b"changed after its ZIP was verified")
            return result

        with patch.object(snapshot, "installable_binary_digest", side_effect=mutate_previous):
            with self.assertRaisesRegex(ValueError, "core_0"):
                snapshot.validate_snapshot(*args)

    def test_stale_cleanup_leaves_replacement_file_intact(self):
        path = self.root / "file"
        path.write_bytes(b"old")
        observed = {}
        directory = snapshot.release_directory_identity(self.root)
        snapshot.file_record(path, 3, observed.__setitem__)
        path.rename(self.root / "old")
        path.write_bytes(b"new")
        with self.assertRaisesRegex(ValueError, "changed"):
            snapshot.unlink_verified_release_file(path, observed[path], directory)
        self.assertEqual(path.read_bytes(), b"new")

    def reuse_fixture(self):
        records, assets = [], {}
        for index in range(2):
            core = f"fixture_{index}"
            payload = core.encode()
            name = f"arm64-v8a--{core}_libretro_android.so.zip"
            raw = core_zip(core, payload)
            assets[name] = raw
            records.append({"tag": f"cores-{index + 1}", "entry": {"core": core, "abi": "arm64-v8a",
                            "asset": name, "size": len(raw), "sha256": digest(raw),
                            "binary_sha256": digest(payload)}})
        return records, assets

    def test_reuse_detects_swapped_directory_and_symlink_download(self):
        records, assets = self.reuse_fixture()
        dest = self.root / "stage"
        external = self.root / "external"
        external.mkdir()
        dest.symlink_to(external, target_is_directory=True)
        with patch("core_release_incremental.gh") as gh:
            with self.assertRaises(ValueError):
                stage_reuse("owner/repo", records, dest)
            gh.assert_not_called()
        dest.unlink()
        for mode in ("alias", "root"):
            with tempfile.TemporaryDirectory(dir=self.root) as temp:
                dest = Path(temp) / "stage"

                def download(*args):
                    name = args[args.index("--pattern") + 1]
                    if mode == "root":
                        dest.rename(Path(temp) / "old")
                        dest.mkdir()
                        (dest / name).write_bytes(assets[name])
                    else:
                        outside = external / name
                        outside.write_bytes(assets[name])
                        (dest / name).symlink_to(outside)

                with patch("core_release_incremental.gh", side_effect=download):
                    with self.assertRaises(ValueError):
                        stage_reuse("owner/repo", records, dest)

    def test_reuse_final_identity_recheck_and_index_only_cleanup(self):
        records, assets = self.reuse_fixture()
        first = records[0]["entry"]["asset"]
        for retain in (True, False):
            with tempfile.TemporaryDirectory(dir=self.root) as temp:
                dest = Path(temp) / "stage"

                def download(*args):
                    name = args[args.index("--pattern") + 1]
                    (dest / name).write_bytes(assets[name])

                with patch("core_release_incremental.gh", side_effect=download):
                    result = stage_reuse("owner/repo", records, dest, retain_binaries=retain, verify_installable=True)
                self.assertEqual(result, [record["entry"] for record in records])
                self.assertEqual({p.name for p in dest.iterdir()}, set(assets) if retain else set())
        dest = self.root / "late-mutation"

        def download_and_mutate(*args):
            name = args[args.index("--pattern") + 1]
            (dest / name).write_bytes(assets[name])
            if name != first:
                (dest / first).write_bytes(b"changed")

        with patch("core_release_incremental.gh", side_effect=download_and_mutate):
            with self.assertRaisesRegex(ValueError, "fixture_0"):
                stage_reuse("owner/repo", records, dest)


    def test_zip_directory_budget_is_checked_before_zip_parser(self):
        import struct
        path = self.root / "core.zip"
        payload = b"binary"
        raw = core_zip("fixture", payload)
        end = raw.rindex(b"PK\x05\x06")
        for field, offset, value in (("disk", 4, 1), ("count", 10, 2), ("length", 12, 0x7fffffff),
                                     ("offset", 16, 0x7fffffff), ("comment", 20, 1)):
            corrupt = bytearray(raw)
            struct.pack_into("<I" if field in ("length", "offset") else "<H", corrupt, end + offset, value)
            path.write_bytes(corrupt)
            with self.subTest(field=field), patch.object(snapshot.zipfile, "ZipFile") as parse:
                with self.assertRaisesRegex(ValueError, "Invalid release ZIP contents"):
                    snapshot.installable_binary_digest(path, "fixture", len(corrupt), digest(corrupt))
                parse.assert_not_called()
        # A ZIP64 locator placed inside a central-entry comment must not
        # override the bounded EOCD directory length during ZipFile parsing.
        info = zipfile.ZipInfo("fixture_libretro_android.so")
        info.comment = b"PK\x06\x07" + bytes(16)
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr(info, payload)
        forged = path.read_bytes()
        with patch.object(snapshot.zipfile, "ZipFile") as parse:
            with self.assertRaisesRegex(ValueError, "Invalid release ZIP contents"):
                snapshot.installable_binary_digest(path, "fixture", len(forged), digest(forged))
            parse.assert_not_called()
        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            with zipfile.ZipFile(path, "w", compression=method) as archive:
                archive.writestr("fixture_libretro_android.so", payload)
                archive.comment = b"c" * 65535
            valid = path.read_bytes()
            self.assertEqual(snapshot.installable_binary_digest(path, "fixture", len(valid), digest(valid)), digest(payload))

    def test_index_repair_rejects_replaced_manifest_or_staging_directory(self):
        from core_release_incremental import prepare_index_repair
        records, _ = self.reuse_fixture()
        records = records[:1]
        tag = records[0]["tag"]
        manifest, signature = b"manifest", b"signature"
        identity = {"tag": tag, "manifest_sha256": digest(manifest), "signature_sha256": digest(signature)}
        external = self.root / "external-manifest"
        external.write_bytes(manifest)

        def history(repo, profile, desired, root, latest_identity):
            latest_identity.update(identity)
            return {next(iter(desired)): records[0]}, desired

        for mode in ("valid", "alias", "root"):
            dest = self.root / mode

            def download(*args):
                if mode == "root":
                    dest.rename(self.root / "old-root")
                    dest.mkdir()
                if mode == "alias":
                    (dest / "manifest.json").symlink_to(external)
                else:
                    (dest / "manifest.json").write_bytes(manifest)
                (dest / "manifest.json.sig").write_bytes(signature)

            with patch("core_release_incremental.signed_history", side_effect=history), \
                 patch("core_release_incremental.stage_reuse"), \
                 patch("core_release_incremental.gh", side_effect=download):
                if mode == "valid":
                    prepare_index_repair("owner/repo", "baseline", identity, records, dest)
                else:
                    with self.assertRaises(ValueError):
                        prepare_index_repair("owner/repo", "baseline", identity, records, dest)
        self.assertEqual(external.read_bytes(), manifest)


if __name__ == "__main__":
    unittest.main()
