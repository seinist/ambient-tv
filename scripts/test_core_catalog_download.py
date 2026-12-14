"""Regression coverage for the >1000-artifact catalog download path."""
import hashlib
import io
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from core_catalog_download import download_proofs, fetch_archive, WORKERS
from test_core_catalog_artifacts import fixture, pages


class CatalogDownloadTest(unittest.TestCase):
    def setUp(self):
        self.evidence, self.items = fixture()
        self.payloads = {}
        for item in self.items:
            if not item["name"].startswith("catalog-proof-"):
                continue
            stream = io.BytesIO()
            with zipfile.ZipFile(stream, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                archive.writestr("proof.json", ('{"id":%d}' % item["id"]).encode())
            data = stream.getvalue()
            item.update(size_in_bytes=len(data), digest="sha256:" + hashlib.sha256(data).hexdigest())
            self.payloads[item["id"]] = data

    def fake_fetch(self, repository, token, reference, destination):
        self.assertEqual(repository, "owner/repo")
        self.assertEqual(token, "fixture-token")
        destination.write_bytes(self.payloads[reference["id"]])

    def download(self, directory, items=None, fetch=None):
        return download_proofs(self.evidence["builds"], self.evidence["run_id"],
                               pages(self.items if items is None else items),
                               "owner/repo", "fixture-token", directory,
                               self.fake_fetch if fetch is None else fetch)

    def test_every_proof_downloaded_across_full_inventory(self):
        self.assertGreater(len(self.items), 1500)
        self.assertEqual(len(self.payloads), 510)
        self.assertLessEqual(WORKERS, 8)
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp) / "proofs"
            # Deliberately put expected artifacts past the previous listing cap.
            ordered = list(reversed(self.items))
            self.assertEqual(self.download(directory, ordered), 510)
            expected = {item["name"]: self.payloads[item["id"]] for item in self.items
                        if item["name"].startswith("catalog-proof-")}
            self.assertEqual({folder.name: (folder/"proof.zip").read_bytes()
                              for folder in directory.iterdir()}, expected)

    def test_incomplete_inventory_never_downloads(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp) / "proofs"
            items = [item for item in self.items if item["id"] != next(iter(self.payloads))]
            with self.assertRaisesRegex(ValueError, "Missing 1"):
                self.download(directory, items, lambda *_: self.fail("unexpected download"))
            self.assertFalse(directory.exists())

    def test_failed_or_corrupt_download_never_publishes_partial_set(self):
        victim = next(iter(self.payloads))
        for mode in ("error", "digest", "size"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp) / "proofs"

                def fetch(repository, token, reference, destination):
                    self.fake_fetch(repository, token, reference, destination)
                    if reference["id"] == victim:
                        if mode == "error":
                            raise ValueError("download failed")
                        data = destination.read_bytes()
                        destination.write_bytes(data[:-1] if mode == "size"
                                                else data[:-1] + bytes([data[-1] ^ 1]))

                with self.assertRaises(ValueError):
                    self.download(directory, fetch=fetch)
                self.assertFalse(directory.exists())
                self.assertEqual(list(Path(temp).iterdir()), [])

    def test_existing_destination_rejected_without_fetch(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp) / "proofs"
            directory.mkdir()
            keep = directory / "keep"
            keep.write_bytes(b"untouched")
            with self.assertRaisesRegex(ValueError, "already exists"):
                self.download(directory, fetch=lambda *_: self.fail("unexpected download"))
            self.assertEqual(keep.read_bytes(), b"untouched")

    def test_direct_id_transport_keeps_token_out_of_argv_and_disables_insecure_redirects(self):
        with tempfile.TemporaryDirectory() as temp:
            destination = Path(temp) / "raw.zip"
            ref = {"id": 123456789, "size_in_bytes": 100}
            with patch("core_catalog_download.subprocess.run") as run:
                run.return_value.returncode = 0
                fetch_archive("owner/repo", "fixture-token", ref, destination)
                args = run.call_args.args[0]
                self.assertEqual(args[-1], "https://api.github.com/repos/owner/repo/actions/artifacts/123456789/zip")
                self.assertNotIn("fixture-token", " ".join(args))
                self.assertNotIn("--location-trusted", args)
                self.assertEqual(args[args.index("--proto-redir")+1], "=https")
                self.assertEqual(args[args.index("--max-filesize")+1], "100")
                self.assertIn(b"Authorization: Bearer fixture-token\n", run.call_args.kwargs["input"])
                self.assertEqual(run.call_args.kwargs["stderr"], subprocess.DEVNULL)
                run.return_value.returncode = 22
                with self.assertRaisesRegex(ValueError, "download failed"):
                    fetch_archive("owner/repo", "fixture-token", ref, destination)
                run.side_effect = subprocess.TimeoutExpired("curl", 185)
                with self.assertRaisesRegex(ValueError, "timed out"):
                    fetch_archive("owner/repo", "fixture-token", ref, destination)


if __name__ == "__main__":
    unittest.main()
