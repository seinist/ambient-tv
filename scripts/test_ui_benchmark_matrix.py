import argparse
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import benchmark_ui_matrix as bm


class BenchmarkMatrixTest(unittest.TestCase):
    def test_scenario_coverage(self):
        for scenario in ("all", "home", "home-depth", "library-grid-density"):
            with self.assertRaises(ValueError):
                bm.require_scenario_coverage(["home-depth/right"], scenario)
        bm.require_scenario_coverage(["home-depth/right", "home-depth-rapid/right", "home-depth-held/right"], "home-depth")

    def test_wrapper_delegates_calibration_capture_and_compare(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            phases = root / "phases.json"
            phases.write_text('["library-grid/down"]')
            options = argparse.Namespace(output=root/"out", baseline_worktree=root/"base", candidate_worktree=root/"candidate",
                allow_reset_isolated_audit=True, rounds=5, calibrations=5, settle_seconds=0, baseline_sha=bm.BASELINE,
                candidate_sha="a"*40, phases=phases, scenario="library-grid", serial="device", aapt="aapt",
                profile="balanced", refresh_rate="60", fixture="v1", build_id="debug", cache="warm-disk")
            calls = []
            def fake_capture(args, dest):
                calls.append(args.mode)
                self.assertEqual("warm-disk", args.cache)
                if args.mode == "ab":
                    self.assertEqual({"noise": 1}, json.loads(args.frozen.read_text()))
                return dest / "manifest.json"
            with patch.object(bm, "command", return_value=b"arm64-v8a"), \
                 patch.object(bm, "build", return_value=(root/"app", root/"test")), \
                 patch.object(bm, "capture", side_effect=fake_capture), \
                 patch.object(bm, "freeze", return_value={"noise": 1}), \
                 patch.object(bm, "compare", return_value={"verdict": "partial_pass", "release_qualified": False}):
                self.assertEqual(0, bm.execute(options))
            self.assertEqual(["aa", "ab"], calls)
            self.assertFalse(json.loads((options.output/"result.json").read_text())["release_qualified"])
            options.allow_reset_isolated_audit = False
            with self.assertRaises(ValueError):
                bm.execute(options)


if __name__ == "__main__":
    unittest.main()
