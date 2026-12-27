import contextlib
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import core_update_build as builder

ROOT = Path(__file__).resolve().parents[1]


class CoreUpdateBuildTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="core-update-build-")
        self.addCleanup(temporary.cleanup)
        self.cache = Path(temporary.name) / "ambient-tv-cores"
        self.catalog = json.loads((ROOT / "cores/cores.json").read_text())
        self.builds = []
        self.fail = set()

    def worker(self, script, directory, env, label):
        if "source checkout" in label:
            (directory / "src").mkdir()
            return
        self.assertTrue((directory / "src").is_dir())
        self.assertEqual(env["CCACHE_BASEDIR"], str(directory))
        self.assertEqual(env["CCACHE_DIR"], str(self.cache / "ccache"))
        self.builds.append((label, str(directory)))
        if label in self.fail:
            raise ValueError(label)
        (directory / "reports").mkdir()
        (directory / "reports/build.json").write_text("{}")

    def validate(self, *names, full=False):
        self.builds = []
        with mock.patch.dict(os.environ, XDG_CACHE_HOME=str(self.cache.parent)), \
                mock.patch.object(builder, "ndk_for_ci", return_value=(Path("/ndk"), "1")), \
                mock.patch.object(builder, "run_worker", side_effect=self.worker), \
                contextlib.redirect_stdout(io.StringIO()):
            builder.validate_core_builds(ROOT, self.catalog, set(names), full=full)
        return [label for label, _ in self.builds]

    def test_default_builds_one_variant_and_full_adds_only_the_rest(self):
        self.assertEqual(self.validate("vecx"), ["vecx/arm64-v8a/optimized"])
        self.assertEqual(self.validate("vecx"), [])
        rest = self.validate("vecx", full=True)
        self.assertEqual(len(rest), 8)
        self.assertNotIn("vecx/arm64-v8a/optimized", rest)
        self.assertEqual(self.validate("vecx", full=True), [])

    def test_changed_commit_rebuilds_at_the_same_path(self):
        self.validate("vecx")
        first = self.builds
        next(c for c in self.catalog["cores"] if c["core"] == "vecx")["commit"] = "b" * 40
        self.validate("vecx")
        self.assertEqual(self.builds, first)

    def test_failed_or_damaged_results_are_never_reused(self):
        self.fail = {"vecx/arm64-v8a/optimized"}
        with self.assertRaises(ValueError):
            self.validate("vecx")
        self.assertFalse((self.cache / "work/vecx").exists())
        self.fail = set()
        self.assertEqual(len(self.validate("vecx")), 1)
        receipt, = (self.cache / "passed").iterdir()
        receipt.write_text("{")
        self.assertEqual(len(self.validate("vecx")), 1)

    def test_parallel_update_is_rejected(self):
        with builder.exclusive_cache(self.cache), self.assertRaises(builder.CoreToolchainError):
            self.validate("vecx")


if __name__ == "__main__":
    unittest.main()
