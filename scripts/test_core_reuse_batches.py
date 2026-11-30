"""Bound disk and command-line use while verifying signed reusable assets."""
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from core_release_incremental import REUSE_BATCH_SIZE, stage_reuse


class CoreReuseBatchTest(unittest.TestCase):
    def setUp(self):
        self.payload = b"fixture binary"
        self.records = [{"tag": "cores-1", "entry": {
            "core": f"test_{i}", "abi": "arm64-v8a",
            "asset": f"arm64-v8a--test_{i}_libretro_android.so.zip",
            "size": len(self.payload), "sha256": hashlib.sha256(self.payload).hexdigest(),
        }} for i in range(2 * REUSE_BATCH_SIZE + 3)]

    def test_normal_release_keeps_all_binaries_in_bounded_batches(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            counts = []
            def download(*args):
                self.assertEqual(args[:3], ("release", "download", "cores-1"))
                names = [args[i+1] for i, arg in enumerate(args) if arg == "--pattern"]
                counts.append(len(names))
                for name in names:
                    (root / name).write_bytes(self.payload)
            with patch("core_release_incremental.gh", side_effect=download):
                result = stage_reuse("owner/repo", self.records, root)
            self.assertEqual(counts, [REUSE_BATCH_SIZE, REUSE_BATCH_SIZE, 3])
            self.assertEqual(result, [record["entry"] for record in self.records])
            self.assertEqual(len(list(root.iterdir())), len(self.records))

    def test_index_repair_releases_verified_binary_before_next_download(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            seen = []
            def download(*args):
                self.assertEqual(list(root.iterdir()), [])
                names = [args[i+1] for i, arg in enumerate(args) if arg == "--pattern"]
                self.assertEqual(len(names), 1)
                seen.extend(names)
                (root / names[0]).write_bytes(self.payload)
            with patch("core_release_incremental.gh", side_effect=download):
                result = stage_reuse("owner/repo", self.records, root, retain_binaries=False)
            self.assertEqual(result, [record["entry"] for record in self.records])
            self.assertEqual(seen, [record["entry"]["asset"] for record in self.records])
            self.assertEqual(list(root.iterdir()), [])

    def test_duplicate_and_unsafe_names_fail_before_network(self):
        with tempfile.TemporaryDirectory() as temp, patch("core_release_incremental.gh") as gh:
            root = Path(temp)
            record = self.records[0]
            for records in ([record, dict(record, tag="cores-2")],
                            [dict(record, tag="--bad")],
                            [dict(record, entry=dict(record["entry"], core="*",
                                asset="arm64-v8a--*_libretro_android.so.zip"))],
                            [dict(record, entry=dict(record["entry"], abi="other",
                                asset="other--test_0_libretro_android.so.zip"))]):
                with self.assertRaisesRegex(ValueError, "reuse asset"):
                    stage_reuse("owner/repo", records, root)
            gh.assert_not_called()

    def test_shared_source_is_verified_once_across_batches(self):
        source = b"shared legacy source"
        digest = hashlib.sha256(source).hexdigest()
        source_name = "source-" + digest + ".tar.gz"
        records = [dict(record, entry=dict(record["entry"], source_asset=source_name,
                        source_tag="cores-0", source_sha256=digest, source_size=len(source)))
                   for record in self.records]
        for retain in (True, False):
            for server_digest in (None, "sha256:" + digest):
                with self.subTest(retain=retain, server_digest=server_digest), tempfile.TemporaryDirectory() as temp:
                    root = Path(temp)
                    counts = {"metadata": 0, "source": 0}
                    def download(*args):
                        if args[0] == "api":
                            counts["metadata"] += 1
                            return json.dumps({"draft": False, "assets": [{
                                "name": source_name, "size": len(source), "digest": server_digest}]})
                        target = Path(args[args.index("--dir") + 1])
                        names = [args[i+1] for i, arg in enumerate(args) if arg == "--pattern"]
                        if args[2] == "cores-0":
                            self.assertEqual(names, [source_name])
                            counts["source"] += 1
                            (target / source_name).write_bytes(source)
                        else:
                            for name in names:
                                (target / name).write_bytes(self.payload)
                    with patch("core_release_incremental.gh", side_effect=download):
                        result = stage_reuse("owner/repo", records, root, retain_binaries=retain)
                    self.assertEqual(counts, {"metadata": 1, "source": int(server_digest is None)})
                    self.assertEqual(result, [record["entry"] for record in records])
                    self.assertEqual(len(list(root.iterdir())), len(records) if retain else 0)

    def test_index_repair_detects_corrupt_binary_before_following_download(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            def download(*args):
                (root / args[-1]).write_bytes(b"tampered")
            with patch("core_release_incremental.gh", side_effect=download) as gh:
                with self.assertRaisesRegex(ValueError, "hash/size"):
                    stage_reuse("owner/repo", self.records, root, retain_binaries=False)
                gh.assert_called_once()


if __name__ == "__main__":
    unittest.main()
