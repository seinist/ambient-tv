import argparse
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import benchmark_ui_matrix as bm


class BuildProvenanceTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.worktree = self.root / "tree"
        self.worktree.mkdir()
        self.output = self.root / "archive"
        self.paths = [
            self.worktree / "app/build/outputs/apk/debug/app-arm64-v8a-debug.apk",
            self.worktree / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
        ]
        for path in self.paths:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(b"old")
        self.tracked = ""
        self.dirty = ""

    def git(self, args, **kwargs):
        self.assertEqual(self.worktree, kwargs["cwd"])
        if args[1] == "rev-parse":
            return bm.BASELINE
        if args[1] == "status":
            return self.dirty
        if args[1] == "ls-files":
            return self.tracked
        self.fail(f"Unexpected git command: {args}")

    def run_build(self, gradle):
        with patch.object(bm.subprocess, "check_output", side_effect=self.git), \
             patch.object(bm.subprocess, "run", side_effect=gradle) as runner:
            try:
                return bm.build(self.worktree, bm.BASELINE, "arm64-v8a", self.output)
            finally:
                self.runner = runner

    def test_build_replaces_stale_ignored_apks_and_records_fresh_hashes(self):
        def gradle(args, **kwargs):
            self.assertIn("--rerun-tasks", args)
            self.assertIn("--no-build-cache", args)
            self.assertTrue(all(not path.exists() for path in self.paths))
            for index, path in enumerate(self.paths):
                path.write_bytes(f"new-{index}".encode())
        saved = self.run_build(gradle)
        self.assertEqual([b"new-0", b"new-1"], [path.read_bytes() for path in saved])
        metadata = json.loads((self.output / "build.json").read_text())
        self.assertEqual(bm.BASELINE, metadata["sha"])
        self.assertEqual([bm.digest(path) for path in saved],
                         [entry["sha256"] for entry in metadata["artifacts"]])

    def test_missing_or_empty_output_cannot_be_archived_as_fresh(self):
        def gradle(args, **kwargs):
            self.assertTrue(all(not path.exists() for path in self.paths))
            self.paths[0].write_bytes(b"")
        with self.assertRaisesRegex(ValueError, "both fresh audit APKs"):
            self.run_build(gradle)
        self.assertFalse((self.output / "build.json").exists())
        self.assertFalse((self.output / "app.apk").exists())

    def test_tracked_outputs_are_not_removed(self):
        self.tracked = str(self.paths[1].relative_to(self.worktree))
        with self.assertRaisesRegex(ValueError, "tracked by Git"):
            self.run_build(lambda *args, **kwargs: self.fail("Gradle must not run"))
        self.runner.assert_not_called()
        self.assertEqual([b"old", b"old"], [path.read_bytes() for path in self.paths])

    def test_symlink_output_is_not_removed(self):
        outside = self.root / "outside.apk"
        outside.write_bytes(b"keep")
        self.paths[1].unlink()
        self.paths[1].symlink_to(outside)
        with self.assertRaisesRegex(ValueError, "symlink"):
            self.run_build(lambda *args, **kwargs: self.fail("Gradle must not run"))
        self.runner.assert_not_called()
        self.assertEqual(b"keep", outside.read_bytes())
        self.assertEqual(b"old", self.paths[0].read_bytes())

    def test_dirty_worktree_after_build_blocks_archival(self):
        def gradle(args, **kwargs):
            for path in self.paths:
                path.write_bytes(b"new")
            self.dirty = " M app/build.gradle.kts"
        with self.assertRaisesRegex(ValueError, "Dirty worktree"):
            self.run_build(gradle)
        self.assertFalse((self.output / "build.json").exists())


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
