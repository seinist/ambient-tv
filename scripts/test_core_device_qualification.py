import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from core_device_qualification import ABIS, bind_catalog_builds, bind_runner_artifacts, expected_matrix, profiles_for, qualify, read_json

SHA = "a" * 40
HASH = "b" * 64
PIN = "c" * 40
CATALOG = {"abis": list(ABIS), "cores": [{"core": "all", "commit": PIN}, {"core": "arm", "commit": PIN, "abis": ["arm64-v8a"]}]}


def proof(loaded):
    return {"audio_hash": "a" * 16, "video_hash": "b" * 16, "state_loaded": loaded, "rewind_checked": 4, "rewind_history_frames": 4}


def record(core, abi, page):
    profiles = list(profiles_for(abi))
    row = {"trace_sha256": HASH, "thermal_sha256": HASH, "build_report_sha256": HASH, "p50_ms": 1, "p95_ms": 2, "p99_ms": 3, "overruns": 0}
    return {"status": "pass", "profiles": profiles, "state_validation": "verified", "comparison": {
        "page_size": page, "identity": {"core": core, "abi": abi, "commit": PIN, "content_sha256": HASH, "input_sha256": HASH, "settings_sha256": HASH, "app_commit": HASH, "device_fingerprint": "test", "renderer": "auto", "ndk": "30"},
        "fixture_sha256": HASH, "app_fixture_sha256": HASH, "runner_mode": True, "correctness_verified": True, "performance_acceptance": {"verified": True},
        "rounds": [1, 2, 3], "measured_frames": 60, "warmup_frames": 0,
        "profiles": {p: {"binary_sha256": HASH, "runs": [dict(row) for _ in range(3)]} for p in profiles},
        "output_correctness": {p: proof(False) for p in profiles}, "state_interchange": {p: proof(True) for p in profiles},
        "reverse_state_interchange": {p: {"baseline": proof(True), p: proof(True)} for p in profiles[1:]}}}


def summary(run, abi, page, cores):
    results = {c: record(c, abi, page) for c in cores}
    for core, entry in results.items():
        for profile, data in entry["comparison"]["profiles"].items():
            for i, row in enumerate(data["runs"]):
                row["trace_sha256"] = hashlib.sha256(f"{run}/{abi}/{page}/{core}/{profile}/{i}".encode()).hexdigest()
    return {"device_run_id": str(run), "device_run_attempt": 2, "expected_page_size": page, "source_sha": SHA, "catalog_run_id": "10", "runner_run_id": "20", "complete": True, "abi": abi, "requested_cores": cores, "results": results}


def catalog_evidence(catalog, catalog_bytes, sha=SHA, attempt=2):
    pins, cells = expected_matrix(catalog)
    builds = {}
    for core, abi, _ in cells:
        for profile in profiles_for(abi):
            name = ("core" if profile == "baseline" else "candidate-" + profile) + f"-{core}-{abi}"
            builds[name] = {"core": core, "abi": abi, "profile": profile, "commit": pins[core], "binary_sha256": HASH, "report_sha256": HASH, "binary_bytes": 1024, "pt_load_alignments": [16384], "run_attempt": 1}
    return {"schema": 1, "head_sha": sha, "run_id": "10", "run_attempt": attempt, "catalog_sha256": hashlib.sha256(catalog_bytes).hexdigest(), "ndk": "30", "core_count": len(pins), "build_count": len(builds), "builds": builds}


class QualificationTest(unittest.TestCase):
    def complete(self):
        return [summary(1, ABIS[0], 4096, ["all"]), summary(2, ABIS[0], 4096, ["arm"]), summary(3, ABIS[0], 16384, ["all", "arm"]), *[summary(i+4, abi, 4096, ["all"]) for i, abi in enumerate(ABIS[1:])]]

    def qualify(self, summaries):
        return qualify(CATALOG, summaries, SHA, "10", "20")

    def test_runner_artifact_binding(self):
        full = self.complete()
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            for abi in ABIS:
                data = ("runner-" + abi).encode()
                (root / abi).mkdir()
                (root / abi / "core-benchmark-runner").write_bytes(data)
                for item in full:
                    if item["abi"] == abi:
                        for entry in item["results"].values():
                            entry["comparison"]["identity"]["app_commit"] = hashlib.sha256(data).hexdigest()
            report = self.qualify(full)
            bound = bind_runner_artifacts(report, root, 2)
            self.assertTrue(bound["runner_artifacts_bound"])
            self.assertEqual(bound["runner_run_attempt"], 2)
            self.assertEqual(set(bound["runner_sha256_by_abi"]), set(ABIS))
            for abi in ABIS:
                binary = root / abi / "core-benchmark-runner"
                data = binary.read_bytes()
                binary.write_bytes(data + b"x")
                with self.assertRaises(ValueError):
                    bind_runner_artifacts(self.qualify(full), root, 2)
                binary.unlink()
                with self.assertRaises(ValueError):
                    bind_runner_artifacts(self.qualify(full), root, 2)
                binary.write_bytes(data)
            with self.assertRaises(ValueError):
                bind_runner_artifacts(self.qualify(full), root, 0)
            self.assertTrue(bind_runner_artifacts(self.qualify(full[:1]), root, 2)["runner_artifacts_bound"])

    def test_requested_page_and_attempt_are_required(self):
        full = self.complete()
        report = self.qualify(full)
        self.assertEqual(report["device_run_attempts"], {str(i): 2 for i in range(1, 7)})
        for field, invalid in (("device_run_attempt", 0), ("device_run_attempt", True),
                               ("expected_page_size", 16384), ("expected_page_size", "4096")):
            with self.subTest(field=field, invalid=invalid):
                bad = copy.deepcopy(full)
                bad[0][field] = invalid
                with self.assertRaises(ValueError):
                    self.qualify(bad)
        for field in ("device_run_attempt", "expected_page_size"):
            bad = copy.deepcopy(full)
            bad[0].pop(field)
            with self.assertRaises(ValueError):
                self.qualify(bad)

    def test_partial_and_full_catalog(self):
        full = self.complete()
        report = self.qualify(full)
        self.assertEqual((report["required_cells"], report["covered_cells"]), (7, 7))
        self.assertEqual((report["required_profile_cells"], report["covered_profile_cells"]), (18, 18))
        self.assertTrue(report["shell_matrix_complete"])
        self.assertTrue(report["full_state_coverage"])
        for i in range(len(full)):
            with self.subTest(i=i):
                partial = self.qualify(full[:i] + full[i+1:])
                self.assertFalse(partial["shell_matrix_complete"])
                self.assertFalse(partial["full_state_coverage"])
                self.assertTrue(partial["missing"])

    def test_limited_state_and_additional_verified_run(self):
        full = self.complete()
        entry = full[0]["results"]["all"]
        entry["state_validation"] = "limited"
        entry["state_validation_limitation"] = "Core cannot serialize this content"
        self.assertTrue(self.qualify(full)["shell_matrix_complete"])
        self.assertFalse(self.qualify(full)["full_state_coverage"])
        full.append(summary(90, ABIS[0], 4096, ["all"]))
        self.assertTrue(self.qualify(full)["full_state_coverage"])
        self.assertTrue(self.qualify(reversed(full))["full_state_coverage"])

    def test_run_evidence_retains_distinct_workloads_and_validated_proofs(self):
        full = self.complete()
        first = full[0]["results"]["all"]
        first["comparison"]["identity"]["fps"] = 59.94
        first["state_validation"] = "limited"
        first["state_validation_limitation"] = "Unsupported state"
        later = summary(90, ABIS[0], 4096, ["all"])
        comparison = later["results"]["all"]["comparison"]
        comparison["identity"].update(device_fingerprint="other-device", renderer="vulkan",
                                      content_sha256="d"*64, fps=60)
        comparison["fixture_sha256"] = "e"*64
        comparison["profiles"]["optimized"]["runs"][1]["trace_sha256"] = "f"*64
        full.append(later)
        report = self.qualify(full)
        self.assertEqual(report, self.qualify(reversed(full)))
        cell = next(c for c in report["coverage"] if (c["core"], c["abi"], c["page_size"]) == ("all", ABIS[0], 4096))
        self.assertEqual(cell["runs"], ["1", "90"])
        self.assertTrue(cell["state_verified"])
        self.assertEqual(cell["limitations"], ["Unsupported state"])
        limited, verified = cell["run_evidence"]
        self.assertEqual(limited["identity"]["fps"], 59.94)
        self.assertEqual(limited["state_validation_limitation"], "Unsupported state")
        self.assertNotIn("state_interchange_hashes", limited["profiles"]["optimized"])
        self.assertEqual(verified["identity"]["device_fingerprint"], "other-device")
        self.assertEqual(verified["identity"]["renderer"], "vulkan")
        self.assertEqual(verified["identity"]["content_sha256"], "d"*64)
        self.assertEqual(verified["fixture_sha256"], "e"*64)
        self.assertEqual(verified["device_run_attempt"], 2)
        self.assertEqual(verified["page_size"], 4096)
        optimized = verified["profiles"]["optimized"]
        self.assertEqual([r["round"] for r in optimized["runs"]], [1, 2, 3])
        self.assertEqual(optimized["runs"][1]["trace_sha256"], "f"*64)
        self.assertEqual(optimized["rewind_checked"], 4)
        self.assertEqual(set(optimized["reverse_state_interchange_hashes"]), {"baseline", "optimized"})
        # The report owns its evidence, including nested hashes and timing rows.
        comparison["profiles"]["optimized"]["runs"][1]["trace_sha256"] = "0"*64
        self.assertEqual(optimized["runs"][1]["trace_sha256"], "f"*64)
        for fps in (True, float("nan"), float("inf"), 0, 241, "60"):
            with self.subTest(fps=fps):
                comparison["identity"]["fps"] = fps
                with self.assertRaises(ValueError):
                    self.qualify(full)

    def test_mixed_identity_and_binary_rejected(self):
        for field, value in (("source_sha", "d"*40), ("catalog_run_id", "999"), ("runner_run_id", "999"), ("complete", False), ("device_run_id", "2")):
            with self.subTest(field=field):
                full = self.complete()
                full[0][field] = value
                with self.assertRaises(ValueError):
                    self.qualify(full)
        for field in ("binary_sha256", "build_report_sha256"):
            full = self.complete()
            profile = full[2]["results"]["all"]["comparison"]["profiles"]["baseline"]
            if field == "binary_sha256":
                profile[field] = "d"*64
            else:
                for row in profile["runs"]:
                    row[field] = "d"*64
            with self.assertRaises(ValueError):
                self.qualify(full)

    def test_repeated_trace_cannot_count_as_independent_evidence(self):
        full = self.complete()
        self.assertTrue(self.qualify(full)["shell_matrix_complete"])
        for target in ((0, "all", "baseline", 1), (0, "all", "optimized", 0),
                       (1, "arm", "baseline", 0), (2, "all", "baseline", 0),
                       (3, "all", "optimized", 2)):
            with self.subTest(target=target):
                bad = copy.deepcopy(full)
                run, core, profile, index = target
                first = bad[0]["results"]["all"]["comparison"]["profiles"]["baseline"]["runs"][0]
                row = bad[run]["results"][core]["comparison"]["profiles"][profile]["runs"][index]
                row["trace_sha256"] = first["trace_sha256"]
                # Changing thermal data must not make a copied trace independent.
                row["thermal_sha256"] = "d"*64
                for ordered in (bad, list(reversed(bad))):
                    with self.assertRaisesRegex(ValueError, "Repeated trace artifact"):
                        self.qualify(ordered)

    def test_incomplete_or_forged_evidence(self):
        mutations = [
            lambda r: r.update(status="failed"),
            lambda r: r["comparison"].update(fixture_sha256="bad"),
            lambda r: r["comparison"]["identity"].update(app_commit="d"*64),
            lambda r: r["profiles"].remove("optimized-a57"),
            lambda r: r["comparison"].update(page_size=65536),
            lambda r: r["comparison"]["identity"].update(commit=SHA),
            lambda r: r["comparison"].update(correctness_verified=False),
            lambda r: r["comparison"]["performance_acceptance"].update(verified=False),
            lambda r: r["comparison"].update(rounds=[1, 1, 2]),
            lambda r: r["comparison"]["profiles"]["baseline"]["runs"].pop(),
            lambda r: r["comparison"]["profiles"]["baseline"]["runs"][0].update(p95_ms=float("inf")),
            lambda r: r["comparison"]["output_correctness"]["optimized"].update(video_hash="d"*16),
            lambda r: r["comparison"]["state_interchange"]["optimized"].update(state_loaded=False),
            lambda r: r["comparison"]["output_correctness"]["optimized"].update(rewind_checked=3),
            lambda r: r.update(state_validation="limited", state_validation_limitation=" "),
        ]
        for i, mutate in enumerate(mutations):
            with self.subTest(i=i):
                full = self.complete()
                mutate(full[0]["results"]["all"])
                with self.assertRaises(ValueError):
                    self.qualify(full)

    def test_performance_is_recomputed_from_paired_runs(self):
        def changed(metric, values):
            def mutate(comparison):
                for row, value in zip(comparison["profiles"]["optimized"]["runs"], values):
                    row[metric] = value
            return mutate

        mutations = [
            changed("p50_ms", [1.12, 1.12, 1.12]),
            changed("p95_ms", [2.22, 2.22, 2.22]),
            changed("p99_ms", [3.48, 3.48, 3.48]),
            changed("p50_ms", [1, 1, 1.26]),
            changed("p95_ms", [2, 2, 2.62]),
            changed("p99_ms", [3, 3, 4.23]),
            changed("p50_ms", [0.6, 1, 1]),
            changed("overruns", [2, 2, 2]),
            changed("overruns", [0, 0, 3]),
            lambda c: c.update(rounds=[2, 1, 3]),
        ]
        for i, mutate in enumerate(mutations):
            with self.subTest(case=i):
                full = self.complete()
                comparison = full[0]["results"]["all"]["comparison"]
                mutate(comparison)
                self.assertTrue(comparison["performance_acceptance"]["verified"])
                with self.assertRaises(ValueError):
                    self.qualify(full)

        # Paired ratios must not be replaced by a ratio of unpaired medians.
        full = self.complete()
        comparison = full[0]["results"]["all"]["comparison"]
        for profile in comparison["profiles"].values():
            for scale, row in zip((1, 2, 4), profile["runs"]):
                for key in ("p50_ms", "p95_ms", "p99_ms"):
                    row[key] *= scale
        for row in comparison["profiles"]["optimized"]["runs"]:
            row["p50_ms"] *= 1.09
        self.assertTrue(self.qualify(full)["shell_matrix_complete"])

    def test_optional_jit_cannot_bypass_performance_checks(self):
        catalog = {"abis": list(ABIS), "cores": [
            {"core": "citra2018", "commit": PIN, "abis": [ABIS[0]]}]}
        item = summary(1, ABIS[0], 4096, ["citra2018"])
        entry = item["results"]["citra2018"]
        comparison = entry["comparison"]
        jit = "citra-arm64-jit"
        entry["profiles"].append(jit)
        comparison["profiles"][jit] = copy.deepcopy(comparison["profiles"]["optimized"])
        for i, row in enumerate(comparison["profiles"][jit]["runs"]):
            row["trace_sha256"] = hashlib.sha256(f"jit/{i}".encode()).hexdigest()
        comparison["output_correctness"][jit] = proof(False)
        comparison["state_interchange"][jit] = proof(True)
        comparison["reverse_state_interchange"][jit] = {"baseline": proof(True), jit: proof(True)}
        report = qualify(catalog, [item], SHA, "10", "20")
        self.assertEqual(report["covered_profile_cells"], 3)
        self.assertEqual(len(report["binaries"]), 3)
        for field in ("state_interchange", "reverse_state_interchange"):
            bad = copy.deepcopy(item)
            bad["results"]["citra2018"]["comparison"][field].pop(jit)
            with self.assertRaises((ValueError, KeyError)):
                qualify(catalog, [bad], SHA, "10", "20")
        bad = copy.deepcopy(item)
        bad["results"]["citra2018"]["comparison"]["output_correctness"][jit]["rewind_checked"] = 3
        with self.assertRaises(ValueError):
            qualify(catalog, [bad], SHA, "10", "20")
        comparison["profiles"][jit]["runs"][0]["p50_ms"] = 1.9
        with self.assertRaises(ValueError):
            qualify(catalog, [item], SHA, "10", "20")

    def test_catalog_scale_and_strict_json(self):
        catalog = {"abis": list(ABIS), "cores": [{"core": "core_"+str(i), "commit": PIN} for i in range(100)]}
        self.assertEqual(len(expected_matrix(catalog)[1]), 500)
        report = qualify(catalog, [], SHA, "10", "20")
        self.assertEqual(report["required_profile_cells"], 1200)
        self.assertEqual(len(report["missing"]), 500)
        bad = copy.deepcopy(catalog)
        bad["cores"].append(bad["cores"][0])
        with self.assertRaises(ValueError):
            expected_matrix(bad)
        with tempfile.TemporaryDirectory() as root:
            path = Path(root)/"summary.json"
            for content in ('{"a":1,"a":2}', '{"a":NaN}', '{"a":Infinity}'):
                path.write_text(content)
                with self.assertRaises(ValueError):
                    read_json(path)
            path.write_text(json.dumps({"a":1}))
            self.assertEqual(read_json(path), {"a":1})

    def test_catalog_build_binding(self):
        data = json.dumps(CATALOG).encode()
        sha = hashlib.sha256(data).hexdigest()
        evidence = catalog_evidence(CATALOG, data)
        report = self.qualify(self.complete())
        bound = bind_catalog_builds(copy.deepcopy(report), CATALOG, evidence, sha, HASH, 2)
        self.assertTrue(bound["catalog_builds_bound"])
        self.assertEqual(bound["catalog_run_attempt"], 2)
        for field, value in (("head_sha", "d"*40), ("run_attempt", 1), ("catalog_sha256", HASH), ("build_count", 1), ("ndk", "29")):
            with self.subTest(field=field):
                invalid = dict(evidence, **{field: value})
                with self.assertRaises(ValueError):
                    bind_catalog_builds(copy.deepcopy(report), CATALOG, invalid, sha, HASH, 2)
        for field, value in (("binary_sha256", "d"*64), ("report_sha256", "d"*64), ("commit", "d"*40), ("pt_load_alignments", [4096]), ("run_attempt", 3)):
            with self.subTest(field=field):
                invalid = copy.deepcopy(evidence)
                invalid["builds"]["core-all-arm64-v8a"][field] = value
                with self.assertRaises(ValueError):
                    bind_catalog_builds(copy.deepcopy(report), CATALOG, invalid, sha, HASH, 2)
        invalid = copy.deepcopy(evidence)
        invalid["builds"].pop("core-all-arm64-v8a")
        with self.assertRaises(ValueError):
            bind_catalog_builds(copy.deepcopy(report), CATALOG, invalid, sha, HASH, 2)

    def test_repository_catalog_all_profiles_and_page_sizes(self):
        import hashlib
        catalog = read_json(Path(__file__).resolve().parents[1] / "cores/cores.json")
        runs, binary_keys = [], set()
        for abi in ABIS:
            entries = [c for c in catalog["cores"] if abi in c.get("abis", catalog["abis"])]
            for page in ((4096, 16384) if abi == "arm64-v8a" else (4096,)):
                for offset in range(0, len(entries), 10):
                    batch = entries[offset:offset+10]
                    item = summary(len(runs)+1, abi, page, [c["core"] for c in batch])
                    for entry in batch:
                        core = entry["core"]
                        comparison = item["results"][core]["comparison"]
                        comparison["identity"]["commit"] = entry["commit"]
                        for profile, data in comparison["profiles"].items():
                            key = (core, abi, profile)
                            binary_keys.add(key)
                            data["binary_sha256"] = hashlib.sha256("/".join(key).encode()).hexdigest()
                    runs.append(item)
        report = qualify(catalog, runs, SHA, "10", "20")
        self.assertTrue(report["shell_matrix_complete"])
        self.assertTrue(report["full_state_coverage"])
        self.assertEqual(len(report["binaries"]), len(binary_keys))
        self.assertEqual(report["required_profile_cells"], sum(len(record["profiles"]) for item in runs for record in item["results"].values()))
        catalog_bytes = (Path(__file__).resolve().parents[1] / "cores/cores.json").read_bytes()
        evidence = catalog_evidence(catalog, catalog_bytes)
        for item in evidence["builds"].values():
            key = (item["core"], item["abi"], item["profile"])
            item["binary_sha256"] = hashlib.sha256("/".join(key).encode()).hexdigest()
        self.assertTrue(bind_catalog_builds(report, catalog, evidence, hashlib.sha256(catalog_bytes).hexdigest(), HASH, 2)["catalog_builds_bound"])
        for i in range(len(runs)):
            partial = qualify(catalog, runs[:i] + runs[i+1:], SHA, "10", "20")
            self.assertFalse(partial["shell_matrix_complete"])
            self.assertEqual(len(partial["missing"]), len(runs[i]["requested_cores"]))

class WorkflowTest(unittest.TestCase):
    def test_trusted_workflow_with_local_git_and_mock_github(self):
        import os
        import shutil
        import subprocess
        import textwrap

        workflow = Path(__file__).resolve().parents[1] / ".github/workflows/core-device-qualification.yml"
        source = workflow.read_text()
        self.assertIn("if: github.ref == 'refs/heads/main'", source)
        self.assertIn("runs-on: ubuntu-latest", source)
        self.assertNotIn("self-hosted", source)
        command = textwrap.dedent(source.split("        run: |\n", 1)[1].split("      - uses:", 1)[0])
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            repo, fixtures, bin_dir, temp = [root / name for name in ("repo", "fixtures", "bin", "temp")]
            for path in (repo, fixtures, bin_dir, temp):
                path.mkdir()
            (repo / "cores").mkdir()
            (repo / "scripts").mkdir()
            (repo / "cores/cores.json").write_text(json.dumps(CATALOG))
            shutil.copyfile(Path(__file__).with_name("core_device_qualification.py"), repo / "scripts/core_device_qualification.py")
            subprocess.run(["git", "init", "-q", str(repo)], check=True)
            subprocess.run(["git", "-C", str(repo), "add", "cores/cores.json"], check=True)
            subprocess.run(["git", "-C", str(repo), "-c", "user.name=test", "-c", "user.email=test@example.invalid", "commit", "-qm", "catalog"], check=True)
            sha = subprocess.check_output(["git", "-C", str(repo), "rev-parse", "HEAD"], text=True).strip()
            gh = bin_dir / "gh"
            gh.write_text(textwrap.dedent('''\
                #!/usr/bin/env bash
                set -euo pipefail
                if [[ "$1" == api && "$2" == --paginate ]]; then
                    run="${3%/artifacts}"
                    cat "$FIXTURES/${run##*/}.names"
                elif [[ "$1" == api ]]; then
                    cat "$FIXTURES/${2##*/}.meta"
                elif [[ "$1" == run && "$2" == download ]]; then
                    mkdir "$7"
                    if [[ "$5" == catalog-build-evidence ]]; then
                        cp "$FIXTURES/$3.evidence" "$7/catalog-build-evidence.json"
                    elif [[ "$5" == core-benchmark-runner-* ]]; then
                        cp "$FIXTURES/$5" "$7/core-benchmark-runner"
                    else
                        cp "$FIXTURES/$3.json" "$7/summary.json"
                    fi
                else
                    exit 2
                fi
                '''))
            gh.chmod(0o755)
            summaries = QualificationTest().complete()
            # The trusted workflow requires current runner receipts (see core_device_qualification).
            from test_core_device_receipts import attach_receipts
            for item in summaries:
                for core, entry in item["results"].items():
                    attach_receipts(entry["comparison"], entry["profiles"], f"{item['device_run_id']}/{core}")
            def metadata(workflow_name):
                return {"head_branch": "main", "run_attempt": 2, "status": "completed", "conclusion": "success", "event": "workflow_dispatch", "head_sha": sha, "head_repository": {"full_name": "owner/repo"}, "repository": {"full_name": "owner/repo"}, "path": ".github/workflows/" + workflow_name}
            for run, workflow_name in (("10", "core-catalog-validation.yml"), ("20", "core-benchmark-runner.yml")):
                (fixtures / (run + ".meta")).write_text(json.dumps(metadata(workflow_name)))
            (fixtures / "10.evidence").write_text(json.dumps(catalog_evidence(CATALOG, (repo / "cores/cores.json").read_bytes(), sha)))
            for abi in ABIS:
                (fixtures / ("core-benchmark-runner-" + abi)).write_bytes(("runner-" + abi).encode())
            for item in summaries:
                runner = fixtures / ("core-benchmark-runner-" + item["abi"])
                for entry in item["results"].values():
                    entry["comparison"]["identity"]["app_commit"] = hashlib.sha256(runner.read_bytes()).hexdigest()
                run = item["device_run_id"]
                item["source_sha"] = sha
                (fixtures / (run + ".meta")).write_text(json.dumps(metadata("core-device-validation.yml")))
                (fixtures / (run + ".json")).write_text(json.dumps(item))
                (fixtures / (run + ".names")).write_text("core-device-validation-summary-" + item["abi"] + "\n")
            base_env = dict(os.environ, PATH=str(bin_dir) + os.pathsep + os.environ["PATH"], FIXTURES=str(fixtures), RUNNER_TEMP=str(temp), SOURCE_SHA=sha, CATALOG_RUN="10", RUNNER_RUN="20", GITHUB_REPOSITORY="owner/repo", GITHUB_RUN_ID="99", DEVICE_RUNS="1,2,3,4,5,6")
            def execute(attempt, **changes):
                env = dict(base_env, GITHUB_RUN_ATTEMPT=str(attempt), **changes)
                result = subprocess.run(["bash", "-c", command], cwd=repo, env=env, text=True, capture_output=True, timeout=30)
                report = temp / ("core-qualification-99-" + str(attempt)) / "qualification.json"
                return result, json.loads(report.read_text()) if report.exists() else None
            result, report = execute(1)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertTrue(report["full_state_coverage"])
            self.assertTrue(report["catalog_builds_bound"])
            self.assertTrue(report["runner_artifacts_bound"])
            self.assertEqual(report["runner_run_attempt"], 2)
            result, report = execute(2, DEVICE_RUNS="1,2,3,4,5")
            self.assertNotEqual(result.returncode, 0)
            self.assertFalse(report["shell_matrix_complete"])
            result, report = execute(3, DEVICE_RUNS="1,1")
            self.assertNotEqual(result.returncode, 0)
            self.assertIsNone(report)
            for attempt, (field, invalid) in enumerate((("head_sha", "d"*40), ("head_branch", "feature"), ("path", ".github/workflows/untrusted.yml"), ("conclusion", "failure"), ("event", "pull_request")), start=4):
                path = fixtures / "1.meta"
                valid = metadata("core-device-validation.yml")
                path.write_text(json.dumps(dict(valid, **{field: invalid})))
                result, report = execute(attempt)
                self.assertNotEqual(result.returncode, 0)
                self.assertIsNone(report)
                path.write_text(json.dumps(valid))
            result, report = execute(9, SOURCE_SHA="d"*40)
            self.assertNotEqual(result.returncode, 0)
            self.assertIsNone(report)
            names = fixtures / "1.names"
            valid_names = names.read_text()
            names.write_text(valid_names + valid_names)
            result, report = execute(10)
            self.assertNotEqual(result.returncode, 0)
            self.assertIsNone(report)
            names.write_text(valid_names)
            path = fixtures / "1.json"
            invalid = json.loads(path.read_text())
            invalid["device_run_id"] = "99"
            path.write_text(json.dumps(invalid))
            result, report = execute(11)
            self.assertNotEqual(result.returncode, 0)
            self.assertIsNone(report)
            invalid["device_run_id"] = "1"
            invalid["device_run_attempt"] = 1
            path.write_text(json.dumps(invalid))
            result, report = execute(14)
            self.assertNotEqual(result.returncode, 0)
            self.assertIsNone(report)
            invalid["device_run_attempt"] = 2
            path.write_text(json.dumps(invalid))
            runner = fixtures / "core-benchmark-runner-arm64-v8a"
            valid_runner = runner.read_bytes()
            runner.write_bytes(valid_runner + b"tampered")
            result, report = execute(13)
            self.assertNotEqual(result.returncode, 0)
            self.assertIsNone(report)
            runner.write_bytes(valid_runner)
            proof = fixtures / "10.evidence"
            bad = json.loads(proof.read_text())
            bad["builds"]["core-all-arm64-v8a"]["binary_sha256"] = "d"*64
            proof.write_text(json.dumps(bad))
            result, report = execute(12)
            self.assertNotEqual(result.returncode, 0)
            self.assertIsNone(report)


if __name__ == "__main__":
    unittest.main()
