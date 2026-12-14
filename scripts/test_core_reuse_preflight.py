"""Reject malformed signed reuse records before staging any binary."""
import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from core_release_incremental import REUSE_BATCH_SIZE, stage_reuse


class CoreReusePreflightTest(unittest.TestCase):
    def test_bad_later_record_does_not_touch_disk_or_network(self):
        digest = hashlib.sha256(b"binary").hexdigest()
        source_digest = hashlib.sha256(b"source").hexdigest()
        records = [{"tag": "cores-1", "entry": {
            "core": f"test_{i}", "abi": "arm64-v8a",
            "asset": f"arm64-v8a--test_{i}_libretro_android.so.zip",
            "size": 6, "sha256": digest,
            "source_asset": f"source-{source_digest}.tar.gz",
            "source_tag": "cores-0", "source_size": 6,
            "source_sha256": source_digest,
        }} for i in range(REUSE_BATCH_SIZE + 1)]
        for field in ("size", "source_size", "sha256", "source_sha256",
                      "source_asset", "source_tag"):
            if field.endswith("size"):
                invalid = (None, True, 0, -1, 6.0, "6")
            elif field.endswith("sha256"):
                invalid = (None, 42, "", "g"*64, "a"*63, "a"*65)
            else:
                invalid = (None, 42, "", "../escape", "--bad")
            for value in invalid:
                for retain in (True, False):
                    with self.subTest(field=field, value=value, retain=retain), tempfile.TemporaryDirectory() as temp:
                        root = Path(temp) / "not-created"
                        bad = records[:-1] + [dict(records[-1], entry=dict(records[-1]["entry"], **{field: value}))]
                        with patch("core_release_incremental.gh") as gh:
                            with self.assertRaisesRegex(ValueError, "reuse asset"):
                                stage_reuse("owner/repo", bad, root, retain_binaries=retain)
                            gh.assert_not_called()
                        self.assertFalse(root.exists())

    def test_partial_source_metadata_is_rejected(self):
        entry = {"core": "test", "abi": "arm64-v8a",
                 "asset": "arm64-v8a--test_libretro_android.so.zip",
                 "size": 1, "sha256": "a"*64, "source_size": 1}
        with tempfile.TemporaryDirectory() as temp, patch("core_release_incremental.gh") as gh:
            root = Path(temp) / "not-created"
            with self.assertRaisesRegex(ValueError, "source reuse asset"):
                stage_reuse("owner/repo", [{"tag": "cores-1", "entry": entry}], root)
            gh.assert_not_called()
            self.assertFalse(root.exists())


if __name__ == "__main__":
    unittest.main()
