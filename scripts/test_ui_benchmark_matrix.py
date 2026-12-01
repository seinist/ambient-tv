import csv
import tempfile
import sys
import json
import unittest
from pathlib import Path
from unittest.mock import patch
import benchmark_ui_matrix as bm


def sample(total=10., over=.10, budget=16666666):
    return {"home/right": {"budget_ns": budget, "total_ms_p95": total, "over_budget_rate": over}}


class BenchmarkMatrixTest(unittest.TestCase):
    def setUp(self):
        self.frozen = bm.freeze_noise([sample(10 + delta) for delta in (0, .02, -.02, .01, -.01)])

    def test_paired_benefit_without_regression(self):
        result = bm.evaluate_pairs(self.frozen, [(sample(), sample(9.))] * 5)
        self.assertEqual("diagnostic_benefit_no_detected_regression", result["verdict"])
        self.assertFalse(result["release_qualified"])

    def test_regression_cannot_be_hidden_by_other_improvement(self):
        result = bm.evaluate_pairs(self.frozen, [(sample(), sample(9., .2))] * 5)
        self.assertEqual("regression", result["verdict"])

    def test_two_adverse_pairs_are_inconclusive_even_if_median_improves(self):
        result = bm.evaluate_pairs(self.frozen, [(sample(), sample(10.2))] * 2 + [(sample(), sample(9.))] * 3)
        self.assertEqual("inconclusive", result["verdict"])

    def test_noise_and_baseline_drift(self):
        self.assertEqual("inconclusive", bm.evaluate_pairs(self.frozen, [(sample(), sample(9.99))] * 5)["verdict"])
        self.assertEqual("inconclusive", bm.evaluate_pairs(self.frozen, [(sample(11.), sample(9.))] * 5)["verdict"])
        with self.assertRaisesRegex(ValueError, "Unstable baseline"):
            bm.freeze_noise([sample(10.), sample(10.), sample(12.), sample(10.), sample(10.)])

    def test_missing_phase_metric_budget_and_pairs_fail_closed(self):
        for bad in ({}, {"home/right": {"budget_ns": 16666666}}, sample(budget=8333333)):
            with self.assertRaises(ValueError):
                bm.evaluate_pairs(self.frozen, [(sample(), bad)] * 5)
        with self.assertRaises(ValueError):
            bm.evaluate_pairs(self.frozen, [(sample(), sample())] * 4)
        with self.assertRaises(ValueError):
            bm.freeze_noise([sample()] * 4)

    def test_raw_csv_percentiles_and_invalid_rows(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "frames.csv"
            def write(dropped=0, budget=16666666, missing=False, count=20):
                columns = ["phase", "budget_ns", "dropped_reports", *bm.DURATIONS]
                with path.open("w", newline="") as stream:
                    writer = csv.DictWriter(stream, fieldnames=columns)
                    writer.writeheader()
                    for i in range(count):
                        row = {name: 1000000 * (i + 1) for name in bm.DURATIONS}
                        row.update(phase="home/right", budget_ns=budget, dropped_reports=dropped)
                        if missing:
                            row["draw_ns"] = -1
                        writer.writerow(row)
            write()
            metrics = bm.summarize_csv(path, 10)["home/right"]
            self.assertEqual(10., metrics["total_ms_p50"])
            self.assertEqual(19., metrics["total_ms_p95"])
            self.assertEqual(20., metrics["total_ms_p99"])
            self.assertEqual(.2, metrics["over_budget_rate"])
            for params in ({"dropped": 1}, {"budget": 0}, {"missing": True}, {"count": 9}):
                write(**params)
                with self.assertRaises(ValueError):
                    bm.summarize_csv(path, 10)

    def test_changed_apk_blocks_before_install(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            apk = root / "app.apk"
            apk.write_bytes(b"old")
            manifest = {"sha": bm.BASELINE, "artifacts": [{"path": str(apk), "sha256": bm.digest(apk)}]}
            apk.write_bytes(b"new")
            with patch.object(bm, "device_identity", return_value={}), patch.object(bm, "command") as cmd:
                with self.assertRaisesRegex(ValueError, "APK changed"):
                    bm.run_sample(["adb"], manifest, {}, root / "run", "balanced", "home", "cold", 10, 0)
                cmd.assert_not_called()

    def test_expected_scenario_coverage_cannot_disappear_in_both_builds(self):
        for scenario in ("all", "home", "home-depth", "library-grid-density"):
            with self.assertRaisesRegex(ValueError, "Missing required scenario phases"):
                bm.require_scenario_coverage({"home-depth/right": {}}, scenario)
        bm.require_scenario_coverage({"home-depth/right": {}, "home-depth-rapid/right": {},
                                      "home-depth-held/right": {}}, "home-depth")
        bm.require_scenario_coverage({"library-grid/down": {}}, "library-grid")

    def test_driver_freezes_noise_before_any_candidate_and_alternates_pairs(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / "results"
            candidate = "a" * 40
            calls = []
            args = ["benchmark", "--serial", "test", "--allow-reset-isolated-audit", "--baseline-worktree", str(root / "base"),
                    "--candidate-worktree", str(root / "cand"), "--candidate-sha", candidate,
                    "--output", str(output), "--settle-seconds", "0"]
            def fake_build(tree, sha, abi, dest):
                return {"sha": sha, "artifacts": []}
            def fake_sample(adb, manifest, identity, dest, *rest):
                sha = manifest["sha"]
                calls.append((dest.name, sha))
                if sha == candidate:
                    self.assertTrue((output / "frozen-noise.json").is_file())
                return sample(9. if sha == candidate else 10.)
            with patch.object(sys, "argv", args), patch.object(bm, "device_identity", return_value={"abi": "arm64-v8a"}), \
                    patch.object(bm, "build", side_effect=fake_build), patch.object(bm, "run_sample", side_effect=fake_sample):
                self.assertEqual(0, bm.main())
            self.assertEqual([bm.BASELINE] * 5, [sha for _, sha in calls[:5]])
            self.assertEqual([bm.BASELINE, candidate, candidate, bm.BASELINE, bm.BASELINE, candidate,
                              candidate, bm.BASELINE, bm.BASELINE, candidate], [sha for _, sha in calls[5:]])
            result = json.loads((output / "result.json").read_text())
            self.assertFalse(result["release_qualified"])


if __name__ == "__main__":
    unittest.main()
