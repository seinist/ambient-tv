import hashlib
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from core_artifact_snapshot import (MAX_METADATA_BYTES, MAX_CATALOG_BYTES,
                                    MAX_RUNNER_RECEIPT_BYTES, read_snapshot, sha256_snapshot, snapshot)


class ArtifactSnapshotBudgetTest(unittest.TestCase):
    def test_exact_limit_and_invalid_budgets(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "metadata.json"
            path.write_bytes(b"abc")
            self.assertEqual(read_snapshot(path, max_bytes=3), b"abc")
            self.assertEqual(read_snapshot(path), b"abc")
            with self.assertRaisesRegex(ValueError, "metadata budget"):
                read_snapshot(path, max_bytes=2)
            for budget in (True, False, None, 0, -1, 1.5, MAX_METADATA_BYTES + 1):
                with self.subTest(budget=budget), self.assertRaisesRegex(ValueError, "Invalid artifact metadata budget"):
                    read_snapshot(path, max_bytes=budget)

    def test_sparse_oversized_metadata_does_not_read_payload(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "oversized.json"
            for budget in (MAX_RUNNER_RECEIPT_BYTES, MAX_CATALOG_BYTES, MAX_METADATA_BYTES):
                with path.open("wb") as stream:
                    stream.truncate(budget + 1)
                with self.subTest(budget=budget), self.assertRaisesRegex(ValueError, "exceeds metadata budget"):
                    read_snapshot(path, max_bytes=budget)
            # Native binaries are not subject to the metadata allocation cap.
            with snapshot(path) as (stream, size):
                self.assertEqual(size, MAX_METADATA_BYTES + 1)
                self.assertEqual(stream.read(1), b"\0")

    def test_growth_between_open_and_read_is_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "metadata.json"
            path.write_bytes(b"abc")
            real_fdopen = os.fdopen

            def grow(*args, **kwargs):
                stream = real_fdopen(*args, **kwargs)
                with path.open("ab") as writer:
                    writer.write(b"d")
                return stream

            with patch("core_artifact_snapshot.os.fdopen", side_effect=grow):
                with self.assertRaisesRegex(ValueError, "changed before preflight"):
                    read_snapshot(path, max_bytes=3)

    def test_nonregular_and_empty_metadata_remain_invalid(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            empty = root / "empty"
            empty.touch()
            alias = root / "alias"
            alias.symlink_to(empty)
            fifo = root / "fifo"
            os.mkfifo(fifo)
            for path in (empty, alias, fifo, root):
                with self.subTest(path=path.name), self.assertRaises(ValueError):
                    read_snapshot(path)
            with snapshot(empty, allow_empty=True) as (stream, size):
                self.assertEqual(size, 0)
                self.assertEqual(stream.read(), b"")

    def test_digest_matches_reference_and_bounds_every_read(self):
        class ShortStream(io.BytesIO):
            def read(self, size=-1):
                if not 0 < size <= 1024 * 1024:
                    raise AssertionError("Unbounded digest read")
                return super().read(min(size, 977))

        for size in (0, 1, 977, 978, 1024 * 1024 + 17):
            payload = bytes(range(256)) * (size // 256) + bytes(range(size % 256))
            with self.subTest(size=size):
                self.assertEqual(sha256_snapshot(ShortStream(payload), size), hashlib.sha256(payload).hexdigest())
                with self.assertRaisesRegex(ValueError, "size changed"):
                    sha256_snapshot(ShortStream(payload + b"x"), size)
                if size:
                    with self.assertRaisesRegex(ValueError, "size changed"):
                        sha256_snapshot(ShortStream(payload[:-1]), size)
        for size in (True, -1, None, 1.5):
            with self.assertRaisesRegex(ValueError, "Invalid artifact size"):
                sha256_snapshot(ShortStream(b""), size)

    def test_digest_rejects_growth_without_reading_new_extent(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "core.so"
            path.write_bytes(b"abc")
            with self.assertRaisesRegex(ValueError, "size changed"):
                with snapshot(path) as (stream, size):
                    with path.open("ab") as writer:
                        writer.truncate(128 * 1024 * 1024)
                    sha256_snapshot(stream, size)


if __name__ == "__main__":
    unittest.main()
