"""Verify the actual raw Actions proof ZIPs and the production catalog CLI."""
import hashlib
import io
import json
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import core_catalog_artifacts as artifacts
from core_catalog_build_evidence import digest, make_proof
import test_core_catalog_build_evidence as fixtures


def zip_bytes(entries, compression=zipfile.ZIP_DEFLATED):
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", compression=compression) as archive:
        for entry, payload in entries:
            archive.writestr(entry, payload)
    return output.getvalue()


def reference(data):
    return {"size_in_bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


class CatalogProofZipTest(unittest.TestCase):
    def test_exact_bytes_and_single_regular_member(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)/"downloaded"
            payload = b'{"proof":true}'
            for compression in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
                data = zip_bytes([("proof.json", payload)], compression)
                path.write_bytes(data)
                self.assertEqual(artifacts.read_proof_zip(path, reference(data)), payload)
                for changed in (dict(reference(data), size_in_bytes=len(data)+1),
                                dict(reference(data), sha256="0"*64)):
                    with self.assertRaises(ValueError):
                        artifacts.read_proof_zip(path, changed)
                path.write_bytes(data[:-1]+bytes([data[-1]^1]))
                with self.assertRaisesRegex(ValueError, "digest mismatch"):
                    artifacts.read_proof_zip(path, reference(data))
            link = path.with_name("link")
            link.symlink_to(path)
            with self.assertRaises(ValueError):
                artifacts.read_proof_zip(link, reference(path.read_bytes()))

    def test_rejects_bad_member_graph_and_budgets(self):
        symlink = zipfile.ZipInfo("proof.json")
        symlink.create_system = 3
        symlink.external_attr = (stat.S_IFLNK | 0o777) << 16
        directory = zipfile.ZipInfo("proof.json")
        directory.create_system = 0
        directory.external_attr = 0x10
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)/"downloaded"
            for entries in ([], [("other.json", b"x")], [("../proof.json", b"x")],
                            [("proof.json", b"x"), ("extra", b"x")],
                            [("proof.json", b"")], [(symlink, b"target")],
                            [(directory, b"x")]):
                with self.subTest(entries=entries):
                    data = zip_bytes(entries)
                    path.write_bytes(data)
                    with self.assertRaises(ValueError):
                        artifacts.read_proof_zip(path, reference(data))
            data = zip_bytes([("proof.json", b"x"*4096)])
            path.write_bytes(data)
            with patch.object(artifacts, "MAX_PROOF_BYTES", 1024):
                with self.assertRaises(ValueError):
                    artifacts.read_proof_zip(path, reference(data))
            with patch.object(artifacts, "MAX_PROOF_BYTES", 10):
                with self.assertRaises(ValueError):
                    artifacts.read_proof_zip(path, reference(data))
            path.write_bytes(b"not a zip")
            with self.assertRaises(ValueError):
                artifacts.read_proof_zip(path, reference(path.read_bytes()))

    def test_late_zip_replacement_or_in_place_write_is_rejected(self):
        for case in ("replace", "write"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as temp:
                path = Path(temp)/"proof.zip"
                data = zip_bytes([("proof.json", b"valid")])
                path.write_bytes(data)
                original = zipfile.ZipFile

                def mutate(*args, **kwargs):
                    archive = original(*args, **kwargs)
                    if case == "replace":
                        path.rename(path.with_name("old"))
                        path.write_bytes(data)
                    else:
                        with path.open("ab") as output:
                            output.write(b"x")
                    return archive

                with patch.object(artifacts.zipfile, "ZipFile", side_effect=mutate):
                    with self.assertRaises(ValueError):
                        artifacts.read_proof_zip(path, reference(data))

    def test_full_catalog_raw_zip_cli_and_selective_rerun(self):
        fixture = fixtures.CoreCatalogBuildEvidenceTest()
        fixture.setUp()
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            catalog = root/"catalog.json"
            catalog.write_bytes(fixture.raw)
            directory = root/"downloads"
            directory.mkdir()
            rows = []
            build_report, binary = root/"build.json", root/"core.so"
            victim = None
            for index, (name, job) in enumerate(sorted(fixture.jobs.items()), 1):
                payload = fixtures.elf_binary(job["abi"])
                binary.write_bytes(payload)
                build_report.write_text(json.dumps(dict(fixture.report(job),
                                                        binary_sha256=digest(payload), binary_bytes=len(payload))))
                identity = dict(fixture.identity, run_attempt=1 if index % 2 else 2)
                proof = make_proof(fixture.raw, identity, name, build_report, binary)
                binary_ref = {"id": index*2-1, "sha256": hashlib.sha256(payload).hexdigest()}
                proof["artifact_ref"] = binary_ref
                data = zip_bytes([("proof.json", json.dumps(proof).encode())])
                folder = directory/("catalog-proof-"+name)
                folder.mkdir()
                archive = folder/"raw-download.zip"
                archive.write_bytes(data)
                if victim is None:
                    victim = archive
                for item_name, ident, size, sha in (
                        (name, binary_ref["id"], len(payload), binary_ref["sha256"]),
                        ("catalog-proof-"+name, index*2, len(data), digest(data))):
                    rows.append(dict(name=item_name, id=ident, size_in_bytes=size,
                                     digest="sha256:"+sha, expired=False,
                                     workflow_run={"id":1234}))
            inventory = root/"inventory.json"
            pages = [dict(total_count=len(rows), artifacts=rows[i:i+100])
                     for i in range(0,len(rows),100)]
            inventory.write_text(json.dumps(pages))
            output, ids = root/"result.json", root/"ids.txt"
            script = Path(__file__).with_name("core_catalog_build_evidence.py")
            common = ["--catalog", str(catalog), "--head", "a"*40, "--run-id", "1234",
                      "--attempt", "2", "--ndk", fixture.identity["ndk"],
                      "--inventory", str(inventory)]
            def invoke(action, *args, check=True):
                return subprocess.run([sys.executable, str(script), action, *common, *args],
                                      capture_output=True, check=check, timeout=30)
            invoke("proof-ids", "--output", str(ids))
            self.assertEqual(len(ids.read_text().strip().split(",")), 510)
            invoke("reconcile", "--directory", str(directory), "--output", str(output))
            result = json.loads(output.read_bytes())
            self.assertEqual(result["build_count"], 510)
            self.assertEqual(result["artifact_inventory_count"], 1020)
            self.assertTrue(result["proof_zip_digests_verified"])
            self.assertTrue(result["artifact_inventory_bound"])
            self.assertEqual({row["run_attempt"] for row in result["builds"].values()}, {1,2})
            before = output.read_bytes()
            data = victim.read_bytes()
            victim.write_bytes(data[:-1]+bytes([data[-1]^1]))
            failed = invoke("reconcile", "--directory", str(directory), "--output", str(output),
                            check=False)
            self.assertNotEqual(failed.returncode, 0)
            self.assertIn(b"digest mismatch", failed.stderr)
            self.assertEqual(output.read_bytes(), before)
            victim.write_bytes(data)
            # An extracted fixture is not a valid production ZIP.
            victim.write_bytes(b'{"proof":true}')
            failed = invoke("reconcile", "--directory", str(directory), "--output", str(output),
                            check=False)
            self.assertNotEqual(failed.returncode, 0)
            self.assertEqual(output.read_bytes(), before)


if __name__ == "__main__":
    unittest.main()
