import csv
import json
import tempfile
import unittest
from pathlib import Path
from ui_performance_ab import FIELDS, VSYNC_FIELDS, compare, freeze, manifest


class PairedGateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.seq = 0
        self.config = dict.fromkeys(("device", "firmware", "scenario", "profile", "resolution",
                                     "refresh_rate", "cache", "fixture", "build"), "fixture")
        self.phases = ["home-depth/down", "home-depth/up"]
        self.calibration = self.make_manifest("aa", [10] * 5)
        self.frozen = self.root / "frozen.json"
        self.frozen.write_text(json.dumps(freeze(self.calibration)))

    def make_csv(self, delta, *, phase_delta=0, dropped=0, phases=None, count=20):
        self.seq += 1
        path = self.root / f"run-{self.seq}.csv"
        with path.open("w", newline="") as dest:
            writer = csv.DictWriter(dest, fieldnames=["phase", "budget_ns", "dropped_reports", *VSYNC_FIELDS, *FIELDS])
            writer.writeheader()
            for index, phase in enumerate(self.phases if phases is None else phases):
                for i in range(count):
                    row = dict.fromkeys(FIELDS, 1000 + i + delta)
                    if phase.endswith("/up"):
                        row["draw_ns"] += phase_delta
                    vsync = self.seq * 1_000_000 + index * 10_000 + i * 10
                    writer.writerow(dict(row, phase=phase, budget_ns=2000, dropped_reports=dropped,
                                         intended_vsync_ns=vsync, actual_vsync_ns=vsync + 1))
        return path.name

    def make_manifest(self, mode, deltas, *, baseline_delta=0, **kwargs):
        pairs = []
        for i, delta in enumerate(deltas):
            order = "ab" if i % 2 == 0 else "ba"
            pair = {"order": order}
            for side in order:
                pair[side] = self.make_csv(baseline_delta) if side == "a" else self.make_csv(delta, **kwargs)
            pairs.append(pair)
        path = self.root / f"{mode}-{self.seq}.json"
        path.write_text(json.dumps(dict(mode=mode, baseline_sha="a" * 40,
            other_sha=("a" if mode == "aa" else "b") * 40, configuration=self.config,
            expected_phases=self.phases, pairs=pairs)))
        return path

    def test_partial_pass_requires_improvement(self):
        self.assertEqual("partial_pass", compare(self.make_manifest("ab", [-20]*5), self.frozen)["verdict"])
        self.assertEqual("inconclusive", compare(self.make_manifest("ab", [0]*5), self.frozen)["verdict"])

    def test_regression_in_one_metric_cannot_be_averaged_away(self):
        result = compare(self.make_manifest("ab", [-20]*5, phase_delta=50), self.frozen)
        self.assertEqual("regression", result["verdict"])
        self.assertTrue(any(r["phase"].endswith("/up") and r["metric"] == "draw_ns.p95" and r["status"] == "regression" for r in result["results"]))

    def test_single_bad_pair_is_not_silently_passed(self):
        self.assertEqual("inconclusive", compare(self.make_manifest("ab", [-20]*4+[11]), self.frozen)["verdict"])

    def test_reject_incomplete_or_dropped_reports(self):
        for kwargs in (dict(phases=[self.phases[0]]), dict(dropped=1), dict(count=19)):
            with self.assertRaises(ValueError):
                compare(self.make_manifest("ab", [-20]*5, **kwargs), self.frozen)

    def test_reject_fewer_pairs_mismatched_configuration_and_duplicate_paths(self):
        with self.assertRaises(ValueError):
            manifest(self.make_manifest("aa", [0]*4), "aa")
        path = self.make_manifest("ab", [-20]*5)
        data = json.loads(path.read_text())
        data["configuration"]["refresh_rate"] = "different"
        path.write_text(json.dumps(data))
        with self.assertRaises(ValueError):
            compare(path, self.frozen)
        data["pairs"][1]["a"] = data["pairs"][0]["a"]
        path.write_text(json.dumps(data))
        with self.assertRaises(ValueError):
            manifest(path, "ab")

    def test_renamed_copies_and_edited_overlapping_captures_rejected(self):
        path = self.make_manifest("ab", [-20] * 5)
        data = json.loads(path.read_text())
        source = self.root / data["pairs"][0]["a"]
        target = self.root / data["pairs"][1]["a"]
        target.write_bytes(source.read_bytes())
        with self.assertRaisesRegex(ValueError, "Reused raw capture content"):
            manifest(path, "ab")
        target.write_bytes(source.read_bytes() + b"\n")
        with self.assertRaisesRegex(ValueError, "Overlapping VSYNC"):
            manifest(path, "ab")

    def test_declared_order_must_match_capture_clock(self):
        path = self.make_manifest("ab", [-20] * 5)
        data = json.loads(path.read_text())
        pair = data["pairs"][1]
        pair["a"], pair["b"] = pair["b"], pair["a"]
        path.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "out-of-order"):
            manifest(path, "ab")

    def test_edited_calibration_capture_cannot_be_reused(self):
        path = self.make_manifest("ab", [-20] * 5)
        data = json.loads(path.read_text())
        calibration = json.loads(self.calibration.read_text())
        source = self.root / calibration["pairs"][0]["a"]
        target = self.root / data["pairs"][0]["a"]
        target.write_bytes(source.read_bytes() + b"\n")
        with self.assertRaisesRegex(ValueError, "Overlapping VSYNC"):
            compare(path, self.frozen)

    def test_missing_and_invalid_vsync_rejected(self):
        path = self.make_manifest("ab", [-20] * 5)
        data = json.loads(path.read_text())
        target = self.root / data["pairs"][0]["a"]
        original = target.read_text()
        target.write_text(original.replace("intended_vsync_ns", "missing"))
        with self.assertRaisesRegex(ValueError, "Missing CSV columns"):
            manifest(path, "ab")
        target.write_text(original.replace("11000000", "0", 1))
        # This fixture starts A/B after ten calibration captures.
        with self.assertRaisesRegex(ValueError, "Unavailable VSYNC timestamp"):
            manifest(path, "ab")

    def test_unstable_calibration_and_baseline_drift(self):
        with self.assertRaisesRegex(ValueError, "Unstable baseline"):
            freeze(self.make_manifest("aa", [1_000_000]*5))
        path = self.make_manifest("ab", [-20]*5, baseline_delta=100)
        result = compare(path, self.frozen)
        self.assertEqual("inconclusive", result["verdict"])
        self.assertTrue(any(row["status"] == "unstable_baseline" for row in result["results"]))

    def test_frame_budget_changes_fail_closed(self):
        path = self.make_manifest("ab", [-20]*5)
        data = json.loads(path.read_text())
        for pair in data["pairs"]:
            for side in ("a", "b"):
                file = self.root / pair[side]
                file.write_text(file.read_text().replace(",2000,", ",1000,"))
        with self.assertRaisesRegex(ValueError, "Frame budget changed since calibration"):
            compare(path, self.frozen)
        path = self.make_manifest("ab", [-20]*5)
        data = json.loads(path.read_text())
        file = self.root / data["pairs"][0]["a"]
        file.write_text(file.read_text().replace(",2000,", ",1000,", 1))
        with self.assertRaisesRegex(ValueError, "Variable frame budget"):
            compare(path, self.frozen)

    def test_calibration_reuse_and_wrong_baseline_rejected(self):
        data = json.loads(self.calibration.read_text())
        data.update(mode="ab", other_sha="b"*40)
        path = self.root / "reuse.json"
        path.write_text(json.dumps(data))
        with self.assertRaises(ValueError):
            compare(path, self.frozen)
        data["baseline_sha"] = "c"*40
        path.write_text(json.dumps(data))
        with self.assertRaises(ValueError):
            compare(path, self.frozen)


if __name__ == "__main__":
    unittest.main()
