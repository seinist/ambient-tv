"""Exercise full catalog reconciliation, selective reruns and failure gates."""
import copy
from contextlib import nullcontext
import hashlib
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch

import core_catalog_build_evidence as evidence

from core_catalog_build_evidence import (ABIS, PROFILES, context, digest,
                                        expected_jobs, make_proof, reconcile)


def elf_binary(abi, alignment=16384):
    elf_class, machine = ABIS[abi]
    is64 = elf_class == 64
    header_size, entry_size = (64, 56) if is64 else (52, 32)
    blob = bytearray(header_size + entry_size)
    blob[:7] = b"\x7fELF" + bytes((elf_class // 32, 1, 1))
    struct.pack_into("<HHI", blob, 16, 3, machine, 1)
    if is64:
        struct.pack_into("<Q", blob, 0x20, header_size)
        struct.pack_into("<HH", blob, 0x36, entry_size, 1)
        struct.pack_into("<IIQQQQQQ", blob, header_size, 1, 5, 0, 0, 0,
                         len(blob), len(blob), alignment)
    else:
        struct.pack_into("<I", blob, 0x1C, header_size)
        struct.pack_into("<HH", blob, 0x2A, entry_size, 1)
        struct.pack_into("<IIIIIIII", blob, header_size, 1, 0, 0, 0,
                         len(blob), len(blob), 5, alignment)
    return bytes(blob)


class CoreCatalogBuildEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.catalog = {"abis": list(ABIS), "cores": [
            {"core": f"core_{i}", "commit": f"{i:040x}",
             **({"abis": ["arm64-v8a"]} if i < 2 else
                {"abis": ["arm64-v8a", "x86_64"]} if i < 6 else
                {"abis": ["arm64-v8a", "armeabi-v7a", "x86_64"]} if i == 6 else {})}
            for i in range(60)
        ]}
        self.raw = json.dumps(self.catalog).encode()
        self.identity = context(self.raw, "a"*40, "1234", 2, "30.0.16248370")
        self.jobs = expected_jobs(self.catalog)

    def report(self, job):
        abi, profile = job["abi"], job["profile"]
        elf_class, elf_machine = ABIS[abi]
        cflags, ldflags = PROFILES[profile]
        return dict(job, ndk=self.identity["ndk"], elf_class=elf_class, elf_machine=elf_machine,
                    binary_sha256=digest(b"binary"), binary_bytes=6, export_count=25,
                    linked_compile_commands=2, unresolved_local_inputs=[],
                    patched_source_evidence={"source.c": True}, needed_libraries=["libc.so"],
                    requested_cflags=cflags, requested_ldflags=ldflags,
                    compile_commands=2, shared_link_commands=1, native_offset_helpers=0,
                    native_simd_sources=[], optimization_levels={"-O3": 2},
                    thinlto_compiles=2, thinlto_links=1, cortex_a57_compiles=2)

    def populate(self, root):
        for i, (artifact, job) in enumerate(self.jobs.items()):
            directory = root / ("catalog-proof-" + artifact)
            directory.mkdir()
            report = json.dumps(self.report(job))
            proof = dict(schema=1, **self.identity, artifact=artifact, pt_load_alignments=[16384],
                         report_sha256=digest(report.encode()), report_json=report)
            proof["run_attempt"] = 1 if i % 2 else 2
            (directory / "proof.json").write_text(json.dumps(proof))
        return root

    def test_entire_510_build_catalog_and_selective_rerun(self):
        with tempfile.TemporaryDirectory() as temp:
            root = self.populate(Path(temp))
            report = reconcile(self.raw, self.identity, root)
            self.assertEqual(report["core_count"], 60)
            self.assertEqual(report["profiles"], {"baseline": 225, "optimized": 225, "optimized-a57": 60})
            self.assertEqual(report["build_count"], 510)
            self.assertEqual(report["abi_profiles"], {
                "arm64-v8a": {"baseline": 60, "optimized": 60, "optimized-a57": 60},
                "armeabi-v7a": {"baseline": 54, "optimized": 54, "optimized-a57": 0},
                "x86_64": {"baseline": 58, "optimized": 58, "optimized-a57": 0},
                "x86": {"baseline": 53, "optimized": 53, "optimized-a57": 0},
            })
            self.assertEqual(set(report["builds"]), set(self.jobs))
            self.assertEqual({row["run_attempt"] for row in report["builds"].values()}, {1, 2})

    def test_missing_extra_and_unexpected_proof_contents(self):
        with tempfile.TemporaryDirectory() as temp:
            root = self.populate(Path(temp))
            artifact = next(iter(self.jobs))
            path = root / ("catalog-proof-" + artifact)
            hidden = root / "hidden"
            path.rename(hidden)
            with self.assertRaisesRegex(ValueError, "Unexpected evidence"):
                reconcile(self.raw, self.identity, root)
            outside = Path(temp).parent / (Path(temp).name + "-saved")
            hidden.rename(outside)
            try:
                with self.assertRaisesRegex(ValueError, "Missing 1"):
                    reconcile(self.raw, self.identity, root)
            finally:
                outside.rename(path)
            extra = path / "extra"
            extra.write_text("unexpected")
            with self.assertRaisesRegex(ValueError, "contents"):
                reconcile(self.raw, self.identity, root)

    def test_cross_run_and_report_mutations_fail_closed(self):
        with tempfile.TemporaryDirectory() as temp:
            root = self.populate(Path(temp))
            artifact = next(name for name, job in self.jobs.items() if job["profile"] == "optimized-a57")
            path = root / ("catalog-proof-" + artifact) / "proof.json"
            original = json.loads(path.read_text())
            for key, value in (("head_sha", "b"*40), ("run_id", "5678"), ("run_attempt", 3),
                               ("run_attempt", True), ("catalog_sha256", "0"*64),
                               ("artifact", "other"), ("report_sha256", "0"*64),
                               ("pt_load_alignments", []), ("pt_load_alignments", [4096]),
                               ("pt_load_alignments", [16385]), ("pt_load_alignments", [True])):
                with self.subTest(key=key, value=value):
                    path.write_text(json.dumps(dict(original, **{key: value})))
                    with self.assertRaises(ValueError):
                        reconcile(self.raw, self.identity, root)
            for key, value in (("commit", "b"*40), ("ndk", "1.2.3"), ("profile", "baseline"),
                               ("elf_machine", 3), ("export_count", 24), ("binary_bytes", True),
                               ("unresolved_local_inputs", ["missing.o"]), ("thinlto_compiles", 1),
                               ("cortex_a57_compiles", 1), ("thinlto_links", True),
                               ("patched_source_evidence", {"src.c": False})):
                with self.subTest(key=key, value=value):
                    report = json.loads(original["report_json"])
                    report[key] = value
                    raw = json.dumps(report)
                    path.write_text(json.dumps(dict(original, report_json=raw,
                                                    report_sha256=digest(raw.encode()))))
                    with self.assertRaises(ValueError):
                        reconcile(self.raw, self.identity, root)
            path.write_text(json.dumps(original))
            self.assertEqual(reconcile(self.raw, self.identity, root)["build_count"], 510)

    def test_worker_checks_actual_binary_bytes_and_report(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            report = root / "build.json"
            binary = root / "core.so"
            for abi in ABIS:
                artifact, job = next((name, row) for name, row in self.jobs.items()
                                     if row["abi"] == abi)
                with self.subTest(abi=abi):
                    payload = elf_binary(abi)
                    report.write_text(json.dumps(dict(self.report(job), binary_sha256=digest(payload),
                                                      binary_bytes=len(payload))))
                    binary.write_bytes(payload)
                    proof = make_proof(self.raw, self.identity, artifact, report, binary)
                    self.assertEqual(proof["report_sha256"], hashlib.sha256(report.read_bytes()).hexdigest())
                    self.assertEqual(proof["pt_load_alignments"], [16384])
                    for corrupted in (b"tamper", payload + b"x", b""):
                        binary.write_bytes(corrupted)
                        with self.assertRaisesRegex(ValueError, "Actual build binary"):
                            make_proof(self.raw, self.identity, artifact, report, binary)
                    other = next(value for value in ABIS if value != abi)
                    for invalid, message in ((elf_binary(other), "ELF identity"),
                                             (elf_binary(abi, 4096), "16 KiB")):
                        binary.write_bytes(invalid)
                        report.write_text(json.dumps(dict(self.report(job), binary_sha256=digest(invalid),
                                                          binary_bytes=len(invalid))))
                        with self.assertRaisesRegex(ValueError, message):
                            make_proof(self.raw, self.identity, artifact, report, binary)

    def test_worker_rejects_late_binary_or_report_mutation(self):
        for abi in ABIS:
            artifact, job = next((name, row) for name, row in self.jobs.items() if row["abi"] == abi)
            for case in ("binary", "report", "replacement", "symlink"):
                with self.subTest(abi=abi, case=case), tempfile.TemporaryDirectory() as temp:
                    root = Path(temp)
                    report, binary = root/"build.json", root/"core.so"
                    payload = elf_binary(abi)
                    binary.write_bytes(payload)
                    report.write_text(json.dumps(dict(self.report(job), binary_sha256=digest(payload),
                                                      binary_bytes=len(payload))))
                    original = evidence.stream_load_alignments

                    def mutate(stream, path):
                        alignments = original(stream, path)
                        if case == "replacement" or case == "symlink":
                            old = root/"old.so"
                            binary.rename(old)
                            if case == "symlink":
                                binary.symlink_to(old)
                            else:
                                binary.write_bytes(payload)
                        else:
                            target = binary if case == "binary" else report
                            with target.open("ab") as output:
                                output.write(b"x")
                        return alignments

                    with patch.object(evidence, "stream_load_alignments", side_effect=mutate):
                        with self.assertRaises((ValueError, OSError)):
                            make_proof(self.raw, self.identity, artifact, report, binary)

    def test_aggregate_rechecks_earlier_proofs_and_directory(self):
        for case in ("proof", "folder", "root"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)/"builds"
                root.mkdir()
                self.populate(root)
                first = sorted(root.iterdir())[0]
                victim = first/"proof.json"
                original = evidence.read_snapshot
                count = 0

                def mutate(path):
                    nonlocal count
                    raw = original(path)
                    count += 1
                    if count == 2:
                        if case == "proof":
                            with victim.open("ab") as output:
                                output.write(b" ")
                        elif case == "folder":
                            (first/"extra").touch()
                        else:
                            (root/"extra").mkdir()
                    return raw

                with patch.object(evidence, "read_snapshot", side_effect=mutate):
                    with self.assertRaises(ValueError):
                        reconcile(self.raw, self.identity, root)

    def test_aggregate_rejects_symlink_root_and_catalog_identity_mismatch(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            real = root/"proofs"
            real.mkdir()
            self.populate(real)
            alias = root/"alias"
            alias.symlink_to(real, target_is_directory=True)
            with self.assertRaises(ValueError):
                reconcile(self.raw, self.identity, alias)
            with self.assertRaisesRegex(ValueError, "Catalog digest"):
                reconcile(self.raw, dict(self.identity, catalog_sha256="0"*64), real)

    def test_atomic_output_keeps_old_result_on_late_mutation(self):
        for case in ("input", "output", "stage", "replace_error"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                source, output = root/"input.json", root/"result.json"
                source.write_bytes(b"input")
                output.write_bytes(b"old")
                observed = {}
                evidence.remember_path(observed, source)
                original = evidence.recheck_paths

                def mutate(paths):
                    if case == "input":
                        source.write_bytes(b"changed")
                    elif case == "output":
                        output.write_bytes(b"foreign")
                    elif case == "stage":
                        stage, = root.glob(".catalog-evidence-*")
                        stage.rename(root/"old-stage")
                        stage.write_bytes(b"foreign")
                    original(paths)

                replace_failure = (patch.object(evidence.os, "replace", side_effect=OSError("replace failed"))
                                   if case == "replace_error" else nullcontext())
                with patch.object(evidence, "recheck_paths", side_effect=mutate), replace_failure:
                    with self.assertRaises((ValueError, OSError)):
                        evidence.publish_output(output, b"new", observed)
                self.assertEqual(output.read_bytes(), b"foreign" if case == "output" else b"old")
                stages = list(root.glob(".catalog-evidence-*"))
                if case == "stage":
                    self.assertEqual(len(stages), 1)
                    self.assertEqual(stages[0].read_bytes(), b"foreign")
                else:
                    self.assertEqual(stages, [])

    def test_atomic_output_rejects_overlaps_and_publishes_success(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            inputs = root/"inputs"
            inputs.mkdir()
            source = inputs/"source.json"
            source.write_bytes(b"input")
            observed = {}
            evidence.remember_path(observed, inputs)
            evidence.remember_path(observed, source)
            for target in (source, inputs/"new"):
                with self.assertRaisesRegex(ValueError, "overlaps"):
                    evidence.publish_output(target, b"new", observed)
            alias = root/"alias"
            alias.symlink_to(source)
            with self.assertRaises(ValueError):
                evidence.publish_output(alias, b"new", observed)
            output = root/"result.json"
            output.write_bytes(b"old")
            evidence.publish_output(output, b"new", observed)
            self.assertEqual(output.read_bytes(), b"new")
            self.assertEqual(source.read_bytes(), b"input")

    def test_report_rejects_float_elf_and_optimization_counts(self):
        job = next(row for row in self.jobs.values() if row["profile"] == "optimized")
        for changed in ({"elf_class": float(ABIS[job["abi"]][0])},
                        {"elf_machine": float(ABIS[job["abi"]][1])},
                        {"optimization_levels": {"-O3": 2.0}}):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                evidence.verify_report(dict(self.report(job), **changed), job, self.identity["ndk"])

    def test_report_accepts_only_the_documented_level_exceptions(self):
        base = next(row for row in self.jobs.values() if row["profile"] == "optimized")
        ndk = self.identity["ndk"]
        scummvm = dict(base, core="scummvm")
        evidence.verify_report(dict(self.report(scummvm), optimization_levels={"-O1": 2}), scummvm, ndk)
        with self.assertRaises(ValueError):
            evidence.verify_report(dict(self.report(scummvm)), scummvm, ndk)
        with self.assertRaises(ValueError):
            evidence.verify_report(dict(self.report(base), optimization_levels={"-O1": 2}), base, ndk)
        citra = dict(base, core="citra")
        evidence.verify_report(dict(self.report(citra), optimization_levels={"-O3": 1},
                                    security_o0_compiles=1), citra, ndk)
        for changed in ({"optimization_levels": {"-O3": 1}, "security_o0_compiles": 2},
                        {"optimization_levels": {"-O3": 1}, "security_o0_compiles": 1.0},
                        {"optimization_levels": {"-O3": 1}}):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                evidence.verify_report(dict(self.report(citra), **changed), citra, ndk)
        with self.assertRaises(ValueError):
            evidence.verify_report(dict(self.report(base), optimization_levels={"-O3": 1},
                                        security_o0_compiles=1), base, ndk)

    def test_catalog_duplicates_and_abi_restrictions(self):
        for invalid in (["arm64-v8a", "arm64-v8a"], ["other"], []):
            bad = copy.deepcopy(self.catalog)
            bad["cores"][0]["abis"] = invalid
            with self.assertRaises(ValueError):
                expected_jobs(bad)
        bad = copy.deepcopy(self.catalog)
        bad["cores"].append(bad["cores"][0])
        with self.assertRaises(ValueError):
            expected_jobs(bad)



class CoreCatalogPlannerIntegrationTest(unittest.TestCase):
    def test_real_catalog_matches_every_public_planner_shard(self):
        # The evidence gate intentionally derives its expected matrix separately
        # from the build planner. Reconcile both against the actual checkout.
        from core_build_policy import plan

        root = Path(__file__).resolve().parents[1]
        catalog = json.loads((root / "cores/cores.json").read_text())
        expected = expected_jobs(catalog)
        actual = {}
        for profile in PROFILES:
            for abi in catalog["abis"]:
                if profile == "optimized-a57" and abi != "arm64-v8a":
                    continue
                jobs = plan(catalog, "workflow_dispatch", "refs/heads/main", False,
                            abis=abi, profile=profile)["include"]
                for job in jobs:
                    artifact = job["artifact"]
                    self.assertNotIn(artifact, actual)
                    actual[artifact] = {key: job[key] for key in ("core", "abi", "commit", "profile")}
                    self.assertEqual(job["cflags"].split(), PROFILES[profile][0])
                    self.assertEqual(job["ldflags"].split(), PROFILES[profile][1])
        self.assertEqual(actual, expected)

    def test_catalog_gate_is_read_only_and_requires_all_jobs(self):
        root = Path(__file__).resolve().parents[1] / ".github/workflows"
        catalog = (root / "core-catalog-validation.yml").read_text()
        worker = (root / "cores-build-shard.yml").read_text()
        caller = (root / "cores.yml").read_text()
        self.assertIn("catalog_validation: true", catalog)
        self.assertIn("needs: [core-policy, catalog]", catalog)
        self.assertIn('test "$POLICY_RESULT" = success', catalog)
        self.assertIn('test "$CATALOG_RESULT" = success', catalog)
        self.assertIn("gh api --paginate --slurp", catalog)
        self.assertIn("--inventory catalog-artifacts.json", catalog)
        # Proofs are fetched by immutable REST ID from the one complete inventory:
        # download-artifact's run listing stops at 1000 of the >1500 artifacts.
        self.assertIn("python3 scripts/core_catalog_download.py", catalog)
        self.assertNotIn("actions/download-artifact", catalog)
        self.assertLess(catalog.index("gh api --paginate --slurp"),
                        catalog.index("python3 scripts/core_catalog_download.py"))
        self.assertLess(catalog.index("python3 scripts/core_catalog_download.py"),
                        catalog.index("core_catalog_build_evidence.py reconcile"))
        self.assertIn("id: core-upload", worker)
        self.assertIn("steps.core-upload.outputs.artifact-id", worker)
        self.assertIn("steps.core-upload.outputs.artifact-digest", worker)
        self.assertEqual(worker.count("overwrite: ${{ inputs.catalog_validation }}"), 2)
        self.assertIn("proof_zip_digests_verified", catalog)
        self.assertIn("core_catalog_build_evidence.py reconcile", catalog)
        self.assertIn("catalog_validation: ${{ inputs.catalog_validation || false }}", caller)
        self.assertIn("if: inputs.catalog_validation", worker)
        self.assertIn("core_catalog_build_evidence.py proof", worker)
        self.assertIn("name: catalog-proof-${{ matrix.artifact }}", worker)
        self.assertNotIn("contents: write", worker)


if __name__ == "__main__":
    unittest.main()
