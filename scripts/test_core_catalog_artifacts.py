"""Exercise full-size Actions inventory reconciliation and retry identity."""
import copy
import hashlib
import unittest

from core_catalog_artifacts import MAX_ARTIFACT_ID, artifact_reference, bind_inventory, proof_ids


def pages(items):
    return [{"total_count": len(items), "artifacts": items[start:start + 100]}
            for start in range(0, len(items), 100)]


def server_item(name, artifact_id, run=1234):
    return {"name": name, "id": artifact_id, "expired": False,
            "size_in_bytes": 128 + artifact_id, "workflow_run": {"id": run},
            "digest": "sha256:" + hashlib.sha256(name.encode()).hexdigest()}


def fixture():
    builds, items = {}, []
    # The current catalog shape: 225 ABI pairs and 60 ARM64 A57 builds.
    for i in range(60):
        abis = ["arm64-v8a"]
        if i >= 2:
            abis.append("x86_64")
        if i >= 6:
            abis.append("armeabi-v7a")
        if i >= 7:
            abis.append("x86")
        for abi in abis:
            profiles = ("core", "candidate-optimized", "candidate-optimized-a57") if abi == "arm64-v8a" else ("core", "candidate-optimized")
            for profile in profiles:
                name = f"{profile}-test_{i}-{abi}"
                item = server_item(name, len(items) + 1)
                builds[name] = {"run_attempt": 1 if i % 2 else 2,
                                "artifact_ref": artifact_reference(item["id"], item["digest"])}
                items.extend([item, server_item("catalog-proof-" + name, len(items) + 2),
                              server_item("report-" + name, len(items) + 3)])
    # Plan artifacts and previous aggregate outputs are irrelevant to build identity.
    items.append(server_item("core-plan-baseline-1", len(items) + 1))
    items.append(server_item("catalog-build-evidence", len(items) + 1))
    return {"run_id": "1234", "build_count": len(builds), "builds": builds}, items


class CoreCatalogArtifactsTest(unittest.TestCase):
    def test_full_catalog_across_sixteen_pages(self):
        evidence, items = fixture()
        original = copy.deepcopy(evidence)
        self.assertEqual(len(items), 1532)
        self.assertEqual(len(pages(items)), 16)
        for ordering in (items, list(reversed(items)), items[::2] + items[1::2]):
            listing = pages(ordering)
            result = bind_inventory(evidence, listing)
            self.assertEqual(proof_ids(evidence["builds"], evidence["run_id"], listing),
                             [result["builds"][name]["proof_artifact_ref"]["id"]
                              for name in sorted(evidence["builds"])])
            self.assertEqual(result["build_count"], 510)
            self.assertEqual(result["artifact_inventory_count"], 1020)
            self.assertIs(result["artifact_inventory_bound"], True)
            self.assertEqual({row["run_attempt"] for row in result["builds"].values()}, {1, 2})
            self.assertEqual(len({row["artifact_ref"]["id"] for row in result["builds"].values()}), 510)
        self.assertEqual(evidence, original)

    def test_normalize_upload_action_identity(self):
        sha = "a" * 64
        for artifact_id in (1, "1", MAX_ARTIFACT_ID, str(MAX_ARTIFACT_ID)):
            for digest in (sha, "sha256:" + sha):
                self.assertEqual(artifact_reference(artifact_id, digest), {"id": int(artifact_id), "sha256": sha})
        for artifact_id in (None, True, 0, -1, 1.0, "01", " 1", "1\n", "+1", "9" * 30, MAX_ARTIFACT_ID + 1, str(MAX_ARTIFACT_ID + 1)):
            with self.subTest(artifact_id=artifact_id), self.assertRaises(ValueError):
                artifact_reference(artifact_id, sha)
        for digest in (None, 42, "", "g" * 64, "A" * 64, sha + "\n", "sha256:sha256:" + sha):
            with self.subTest(digest=digest), self.assertRaises(ValueError):
                artifact_reference(1, digest)

    def test_all_missing_page_and_single_artifact_cases(self):
        evidence, items = fixture()
        listing = pages(items)
        for index in range(len(listing)):
            with self.subTest(page=index), self.assertRaisesRegex(ValueError, "Incomplete paginated"):
                bind_inventory(evidence, listing[:index] + listing[index + 1:])
            with self.assertRaisesRegex(ValueError, "Incomplete paginated"):
                proof_ids(evidence["builds"], evidence["run_id"], listing[:index] + listing[index + 1:])
        for index, item in enumerate(items):
            if item["name"] in evidence["builds"] or item["name"].startswith("catalog-proof-"):
                with self.subTest(name=item["name"]), self.assertRaisesRegex(ValueError, "Missing 1"):
                    bind_inventory(evidence, pages(items[:index] + items[index + 1:]))

    def test_changed_expired_duplicate_and_wrong_run_metadata(self):
        evidence, items = fixture()
        for index in (0, 1):
            for field, value in (("expired", True), ("expired", 0), ("size_in_bytes", 0),
                                 ("size_in_bytes", True), ("digest", None), ("digest", "a" * 64),
                                 ("digest", "sha256:" + "x" * 64), ("workflow_run", {"id": 9876}),
                                 ("id", True)):
                modified = list(items)
                modified[index] = dict(items[index], **{field: value})
                with self.subTest(index=index, field=field, value=value), self.assertRaises(ValueError):
                    bind_inventory(evidence, pages(modified))
        for extra in (dict(items[0], id=99999), dict(items[1], id=99999), items[2],
                      server_item("core-unknown-arm64-v8a", 99999),
                      server_item("catalog-proof-unknown", 99999)):
            with self.subTest(extra=extra["name"]), self.assertRaises(ValueError):
                bind_inventory(evidence, pages(items + [extra]))
        listing = pages(items)
        listing[-1]["total_count"] += 1
        with self.assertRaisesRegex(ValueError, "changed during pagination"):
            bind_inventory(evidence, listing)

    def test_selective_rerun_rejects_stale_binary_upload(self):
        evidence, items = fixture()
        name = items[0]["name"]
        original = items[0]
        for replaced in (dict(original, id=99999), dict(original, digest="sha256:" + "b" * 64),
                         dict(original, id=99999, digest="sha256:" + "b" * 64)):
            items[0] = replaced
            with self.assertRaisesRegex(ValueError, "differs from worker proof"):
                bind_inventory(evidence, pages(items))
        evidence["builds"][name]["artifact_ref"] = artifact_reference(replaced["id"], replaced["digest"])
        bound = bind_inventory(evidence, pages(items))
        self.assertEqual(bound["builds"][name]["artifact_ref"]["id"], 99999)
        # Removing the proof reference is never allowed in production aggregation.
        evidence["builds"][name].pop("artifact_ref")
        with self.assertRaisesRegex(ValueError, "Missing uploaded binary"):
            bind_inventory(evidence, pages(items))

    def test_worker_and_aggregate_cli_with_real_zip_and_elf_fixtures(self):
        import io
        import json
        from pathlib import Path
        import sys
        import tempfile
        from unittest.mock import patch
        import zipfile

        from core_catalog_build_evidence import digest, main
        from test_core_catalog_build_evidence import CoreCatalogBuildEvidenceTest, elf_binary

        fixtures = CoreCatalogBuildEvidenceTest()
        fixtures.setUp()
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            catalog = root / "cores.json"
            catalog.write_bytes(fixtures.raw)
            proofs = root / "proofs"
            proofs.mkdir()
            inventory = root / "inventory.json"
            output = root / "result.json"
            items = []

            def run(action, *args, attempt=2):
                argv = ["evidence", action, "--catalog", str(catalog), "--head", "a" * 40,
                        "--run-id", "1234", "--attempt", str(attempt), "--ndk", fixtures.identity["ndk"], *map(str, args)]
                with patch.object(sys, "argv", argv):
                    main()

            def upload(name, files, destination=None):
                buffer = io.BytesIO()
                with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                    for path in files:
                        archive.write(path, path.name)
                data = buffer.getvalue()
                if destination is not None:
                    destination.write_bytes(data)
                item = dict(server_item(name, len(items) + 1), digest="sha256:" + digest(data),
                            size_in_bytes=len(data))
                items.append(item)
                return item

            for i, (name, job) in enumerate(fixtures.jobs.items()):
                binary = root / "core.so"
                payload = elf_binary(job["abi"])
                binary.write_bytes(payload)
                report = root / "build.json"
                report.write_text(json.dumps(dict(fixtures.report(job), binary_sha256=digest(payload),
                                                  binary_bytes=len(payload))))
                uploaded = upload(name, [binary, report])
                directory = proofs / ("catalog-proof-" + name)
                directory.mkdir()
                proof = root / "proof.json"
                run("proof", "--artifact", name, "--report", report, "--binary", binary,
                    "--artifact-id", uploaded["id"], "--artifact-digest", uploaded["digest"],
                    "--output", proof, attempt=1 if i % 2 else 2)
                upload(directory.name, [proof], destination=directory / "raw.zip")
            inventory.write_text(json.dumps(pages(items)))
            run("proof-ids", "--inventory", inventory, "--output", output)
            ids = [int(value) for value in output.read_text().strip().split(",")]
            self.assertEqual(len(ids), 510)
            self.assertEqual(set(ids), {item["id"] for item in items if item["name"].startswith("catalog-proof-")})
            run("reconcile", "--inventory", inventory, "--directory", proofs, "--output", output)
            result = json.loads(output.read_text())
            self.assertTrue(result["artifact_inventory_bound"])
            self.assertTrue(result["proof_zip_digests_verified"])
            self.assertEqual(result["artifact_inventory_sha256"], digest(inventory.read_bytes()))
            self.assertEqual(result["build_count"], 510)
            self.assertEqual(result["artifact_inventory_count"], 1020)
            self.assertEqual({row["run_attempt"] for row in result["builds"].values()}, {1, 2})
            for item in items:
                proof = item["name"].startswith("catalog-proof-")
                name = item["name"].removeprefix("catalog-proof-")
                reference = result["builds"][name]["proof_artifact_ref" if proof else "artifact_ref"]
                self.assertEqual(reference, {"id": item["id"], "sha256": item["digest"].removeprefix("sha256:"),
                                             "size_in_bytes": item["size_in_bytes"]})
            # Simulate a replaced upload and ensure no new aggregate is published.
            output.unlink()
            items[0] = dict(items[0], id=99999)
            inventory.write_text(json.dumps(pages(items)))
            with self.assertRaisesRegex(ValueError, "differs from worker proof"):
                run("reconcile", "--inventory", inventory, "--directory", proofs, "--output", output)
            self.assertFalse(output.exists())
            inventory.write_text('[{"total_count": 0, "total_count": 1, "artifacts": []}]')
            with self.assertRaisesRegex(ValueError, "Duplicate JSON key"):
                run("proof-ids", "--inventory", inventory, "--output", output)
            self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
