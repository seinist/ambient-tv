from copy import deepcopy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from core_verified_candidates import collect, optimized_proof, trusted_runs, combine_page_proofs, select_independent_pages
from test_core_device_qualification import CATALOG, SHA, catalog_evidence, summary

class OptimizedProofTests(unittest.TestCase):
    def test_exact_paired_candidate(self):
        job = dict(core="mgba",abi="arm64-v8a",profile="optimized",commit="c"*40,fingerprint="f"*64)
        summary = dict(source_sha="a"*40,device_run_id="1",device_run_attempt=2,expected_page_size=16384,catalog_run_id="2",abi=job["abi"],complete=True,
                       results={"mgba":{"status":"pass","profiles":["baseline","optimized"],"state_validation":"verified",
                       "comparison":{"identity":{k:job[k] for k in ("core","abi","commit")},
                       "correctness_verified":True,"performance_acceptance":{"verified":True},"page_size":16384,
                       "profiles":{"optimized":{"binary_sha256":"b"*64,"runs":[{"build_report_sha256":"d"*64} for _ in range(3)]}}}}})
        self.assertEqual(optimized_proof(summary,"a"*40,"1",job,2)["binary_sha256"],"b"*64)
        for key,value in (("complete",False),("catalog_run_id",""),("source_sha","x"*40),("device_run_attempt",1),("expected_page_size",4096)):
            bad=deepcopy(summary);bad[key]=value
            with self.assertRaises(ValueError):
                optimized_proof(bad,"a"*40,"1",job,2)
        bad=deepcopy(summary);bad["results"]["mgba"]["comparison"]["performance_acceptance"]["verified"]=False
        with self.assertRaises(ValueError):
            optimized_proof(bad,"a"*40,"1",job,2)

    def test_trusted_runs_records_current_completed_attempt(self):
        repo = "owner/repo"
        workflow = "core-device-validation.yml"
        row = dict(id=1, run_attempt=2, event="workflow_dispatch", head_branch="main",
                   head_sha=SHA, status="completed", conclusion="success",
                   head_repository={"full_name":repo}, repository={"full_name":repo},
                   path=".github/workflows/"+workflow)
        rows = [row, dict(row, id=2, run_attempt=0), dict(row, id=3, status="in_progress"),
                dict(row, id=4, run_attempt=True), dict(row, id=5, head_sha="d"*40), dict(row, id=0)]
        with patch("core_verified_candidates.gh", return_value=json.dumps([{"workflow_runs":rows}])):
            self.assertEqual(trusted_runs(repo, SHA, workflow), {"1":2})

    def test_page_selection_falls_back_to_independent_older_run(self):
        def proof(page, run, trace):
            return {"page_size": page, "device_run_id": str(run),
                    "state_validation": "verified",
                    "qualification_evidence": {"profiles": {
                        "baseline": {"runs": [{"trace_sha256": trace}]},
                        "optimized": {"runs": [{"trace_sha256": f"candidate-{run}"}]}}}}
        required = {4096, 16384}
        newer = proof(16384, 5, "shared")
        first = proof(4096, 4, "shared")
        older = proof(16384, 3, "independent")
        for order in ((newer, first, older), (first, newer, older)):
            pages = {}
            self.assertIsNone(select_independent_pages(pages, required, order[0]))
            self.assertIsNone(select_independent_pages(pages, required, order[1]))
            selected = select_independent_pages(pages, required, order[2])
            self.assertEqual(selected, {4096: first, 16384: older})
            combined = combine_page_proofs(selected, required)
            self.assertEqual([p["device_run_id"] for p in combined["device_page_evidence"]], ["4", "3"])
        with self.assertRaisesRegex(ValueError, "Repeated trace artifact"):
            combine_page_proofs({4096: first, 16384: newer}, required)
        self.assertEqual(select_independent_pages({}, {4096}, first), {4096: first})

    def test_collection_binds_real_evidence_before_downloading_candidate(self):
        abi = "arm64-v8a"
        artifact = "candidate-optimized-all-" + abi
        job = dict(core="all", abi=abi, profile="optimized", commit="c"*40,
                   fingerprint="f"*64, artifact=artifact)
        binary, build, runner = b"core bytes", b"report bytes", b"runner bytes"
        sha = lambda data: hashlib.sha256(data).hexdigest()
        catalog_bytes = json.dumps(CATALOG).encode()
        evidence = catalog_evidence(CATALOG, catalog_bytes)
        evidence["builds"][artifact].update(binary_sha256=sha(binary), report_sha256=sha(build))
        device = summary(1, abi, 4096, ["all"])
        comparison = device["results"]["all"]["comparison"]
        comparison["identity"]["app_commit"] = sha(runner)
        candidate = comparison["profiles"]["optimized"]
        candidate["binary_sha256"] = sha(binary)
        for row in candidate["runs"]:
            row["build_report_sha256"] = sha(build)
        device16 = deepcopy(device)
        device16.update(device_run_id="2", expected_page_size=16384)
        device16["results"]["all"]["comparison"]["page_size"] = 16384
        independent = summary(2, abi, 16384, ["all"])["results"]["all"]["comparison"]
        for profile, data in device16["results"]["all"]["comparison"]["profiles"].items():
            for row, original in zip(data["runs"], independent["profiles"][profile]["runs"], strict=True):
                row["trace_sha256"] = original["trace_sha256"]
        workflows = {"core-catalog-validation.yml":{"10":2},
                     "core-benchmark-runner.yml":{"20":2},
                     "core-device-validation.yml":{"1":2,"2":2}}

        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            catalog = root / "catalog.json"
            catalog.write_bytes(catalog_bytes)
            def run_case(case, record, runner_data=runner, proof=evidence, other=device16,
                         expected_state=None, extra=None, expected_runs=("1", "2")):
                device_summaries = {"1": record, "2": other}
                if extra is not None:
                    device_summaries[extra["device_run_id"]] = extra
                case_workflows = dict(workflows, **{
                    "core-device-validation.yml": {run: 2 for run in device_summaries}})
                calls = []
                def download(*args):
                    self.assertEqual(args[:2], ("run", "download"))
                    run, name, target = args[2], args[6], Path(args[8])
                    calls.append((run, name))
                    target.mkdir(parents=True, exist_ok=True)
                    if name == "core-device-validation-summary-" + abi:
                        item = device_summaries[run]
                        if item is None:
                            raise FileNotFoundError("missing device summary")
                        (target/"summary.json").write_text(json.dumps(item))
                    elif name == "catalog-build-evidence":
                        (target/"catalog-build-evidence.json").write_text(json.dumps(proof))
                    elif name == "core-benchmark-runner-" + abi:
                        (target/"core-benchmark-runner").write_bytes(runner_data)
                    elif name == artifact:
                        (target/"build.json").write_bytes(build)
                        (target/"all_libretro_android.so").write_bytes(binary)
                        (target/"source.tar.gz").write_bytes(b"source")
                    else:
                        self.fail("Unexpected artifact " + name)
                with patch("core_verified_candidates.trusted_runs", side_effect=lambda r,s,w:case_workflows[w]), patch("core_verified_candidates.gh", side_effect=download):
                    if expected_state is not None:
                        result = collect("owner/repo", SHA, {"include":[job]}, root/case, catalog)
                        self.assertEqual(result[artifact]["runner_sha256"], sha(runner))
                        self.assertEqual(result[artifact]["device_run_attempt"], 2)
                        self.assertEqual(result[artifact]["qualified_page_sizes"], [4096, 16384])
                        self.assertEqual([p["device_run_id"] for p in result[artifact]["device_page_evidence"]], list(expected_runs))
                        combined = result[artifact]
                        self.assertEqual(combined["state_validation"], expected_state)
                        self.assertNotIn("qualification_evidence", combined)
                        pages = combined["device_page_evidence"]
                        reasons = []
                        for page, run in zip(pages, expected_runs, strict=True):
                            source = device_summaries[run]
                            original = source["results"]["all"]
                            workload = page["qualification_evidence"]
                            self.assertEqual(page["state_validation"], original["state_validation"])
                            self.assertEqual(workload["identity"]["device_fingerprint"], original["comparison"]["identity"]["device_fingerprint"])
                            self.assertEqual(workload["fixture_sha256"], original["comparison"]["fixture_sha256"])
                            self.assertEqual(workload["page_size"], page["page_size"])
                            self.assertEqual(workload["device_run_id"], page["device_run_id"])
                            self.assertEqual(set(workload["profiles"]), {"baseline", "optimized"})
                            self.assertEqual(workload["profiles"]["optimized"]["binary_sha256"], page["binary_sha256"])
                            if original["state_validation"] == "limited":
                                reasons.append(f'{page["page_size"]} bytes: {original["state_validation_limitation"]}')
                                self.assertNotIn("state_interchange_hashes", workload["profiles"]["optimized"])
                            else:
                                self.assertIn("state_interchange_hashes", workload["profiles"]["optimized"])
                        self.assertEqual(combined["state_validation_limitation"], "; ".join(reasons) if reasons else None)
                        self.assertEqual(calls.count(("10",artifact)), 1)
                        self.assertEqual(calls.count(("20","core-benchmark-runner-" + abi)), 1)
                        self.assertEqual(calls.count(("10","catalog-build-evidence")), 1)
                    else:
                        with self.assertRaisesRegex(ValueError, "Missing successful"):
                            collect("owner/repo", SHA, {"include":[job]}, root/case, catalog)
                        self.assertNotIn(("10",artifact), calls)
            run_case("valid", device, expected_state="verified")
            repeated = deepcopy(device16)
            for profile, data in repeated["results"]["all"]["comparison"]["profiles"].items():
                for row, old in zip(data["runs"], comparison["profiles"][profile]["runs"], strict=True):
                    row["trace_sha256"] = old["trace_sha256"]
            run_case("repeated-page-traces", device, other=repeated)
            # Newest 16 KiB evidence is a copy of the 4 KiB measurement.
            # The collector must continue to the independent older 16 KiB run.
            newest = deepcopy(repeated)
            newest["device_run_id"] = "3"
            run_case("older-independent-page", device, extra=newest, expected_state="verified")
            # Also exercise a conflicting newest 4 KiB run; an older 4 KiB
            # run remains usable with the independent 16 KiB measurement.
            newest4 = deepcopy(device)
            newest4["device_run_id"] = "3"
            for profile, data in newest4["results"]["all"]["comparison"]["profiles"].items():
                for row, original in zip(data["runs"], independent["profiles"][profile]["runs"], strict=True):
                    row["trace_sha256"] = original["trace_sha256"]
            run_case("older-independent-4k", device, extra=newest4, expected_state="verified")
            limited4 = deepcopy(device)
            limited4["results"]["all"].update(state_validation="limited", state_validation_limitation="4K fixture lacks states")
            limited16 = deepcopy(device16)
            limited16["results"]["all"].update(state_validation="limited", state_validation_limitation="16K fixture lacks states")
            limited16["results"]["all"]["comparison"]["identity"]["device_fingerprint"] = "different-device"
            limited16["results"]["all"]["comparison"]["fixture_sha256"] = "f"*64
            run_case("limited-4k", limited4, expected_state="limited")
            run_case("limited-16k", device, other=limited16, expected_state="limited")
            run_case("limited-both", limited4, other=limited16, expected_state="limited")
            run_case("missing-16k", device, other=None)
            run_case("missing-4k", None)
            duplicate_page = deepcopy(device)
            duplicate_page["device_run_id"] = "2"
            run_case("duplicate-page", device, other=duplicate_page)
            wrong_runner = deepcopy(device16)
            wrong_runner["runner_run_id"] = "99"
            run_case("untrusted-runner", device, other=wrong_runner)
            with self.assertRaisesRegex(ValueError, "duplicate planned"):
                collect("owner/repo", SHA, {"include":[job, job]}, root/"duplicate-job", catalog)
            stale = deepcopy(device)
            stale["device_run_attempt"] = 1
            run_case("stale", stale)
            run_case("runner-tampered", device, runner_data=b"wrong")
            altered = deepcopy(evidence)
            altered["builds"][artifact]["binary_sha256"] = "0"*64
            run_case("catalog-tampered", device, proof=altered)
            slow = deepcopy(device)
            slow["results"]["all"]["comparison"]["profiles"]["optimized"]["runs"][0]["p50_ms"] = 1.8
            run_case("regression", slow)
