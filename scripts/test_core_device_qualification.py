import copy
import json
from pathlib import Path
import tempfile
import unittest
from core_device_qualification import ABIS, expected_matrix, profiles_for, qualify, read_json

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
    return {"device_run_id": str(run), "source_sha": SHA, "catalog_run_id": "10", "runner_run_id": "20", "complete": True, "abi": abi, "requested_cores": cores, "results": {c: record(c, abi, page) for c in cores}}


class QualificationTest(unittest.TestCase):
    def complete(self):
        return [summary(1, ABIS[0], 4096, ["all"]), summary(2, ABIS[0], 4096, ["arm"]), summary(3, ABIS[0], 16384, ["all", "arm"]), *[summary(i+4, abi, 4096, ["all"]) for i, abi in enumerate(ABIS[1:])]]

    def qualify(self, summaries):
        return qualify(CATALOG, summaries, SHA, "10", "20")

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


if __name__ == "__main__":
    unittest.main()
