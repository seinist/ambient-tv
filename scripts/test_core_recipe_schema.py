"""Regression coverage for the catalog-to-Actions recipe boundary."""
from copy import deepcopy
import json
from pathlib import Path
import unittest

from core_build_policy import (MATRIX_RECIPE_FIELDS, plan, unique_catalog_object,
                               validate_catalog)


class CoreRecipeSchemaTest(unittest.TestCase):
    def setUp(self):
        self.catalog = json.loads(
            (Path(__file__).resolve().parents[1] / "cores/cores.json").read_text(encoding="utf-8"),
            object_pairs_hook=unique_catalog_object)

    def test_reserved_and_unknown_fields_are_rejected(self):
        for key in ("profile", "artifact", "cflags", "ldflags", "abi", "makevars",
                    "unexpected", "commmit"):
            candidate = deepcopy(self.catalog)
            candidate["cores"][0][key] = "unexpected"
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate_catalog(candidate)
        for key, value in (("unexpected", True), ("comment", [])):
            candidate = deepcopy(self.catalog)
            candidate[key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate_catalog(candidate)

    def test_duplicate_fields_rejected_at_every_json_level(self):
        for raw in ('{"abis":[],"abis":[]}', '{"cores":[{"core":"a","core":"b"}]}',
                    '{"cores":[{"abi_args":{"x86":"a","x86":"b"}}]}',
                    '{"cores":[{"melonds_engine":{"commit":"a","commit":"b"}}]}'):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                json.loads(raw, object_pairs_hook=unique_catalog_object)

    def test_updater_rejects_duplicate_fields_before_network(self):
        import tempfile
        from unittest.mock import patch
        import update_cores

        raw = json.dumps(self.catalog).replace('"cores":', '"cores": [], "cores":', 1)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "cores.json"
            path.write_text(raw, encoding="utf-8")
            for mode in ("--check", "--apply", "--audit-pins"):
                with self.subTest(mode=mode), patch.object(update_cores, "cores_path", return_value=path), \
                        patch.object(update_cores.sys, "argv", ["update_cores.py", mode]), \
                        patch.object(update_cores, "cores_latest") as latest, \
                        patch.object(update_cores, "audit_core_pins") as audit:
                    with self.assertRaisesRegex(ValueError, "Duplicate core catalog JSON field"):
                        update_cores.main()
                    latest.assert_not_called()
                    audit.assert_not_called()
                    self.assertEqual(path.read_text(encoding="utf-8"), raw)

    def test_engine_dependency_is_not_an_optional_null_field(self):
        for core in ("melondsds", next(c["core"] for c in self.catalog["cores"]
                                       if c["core"] != "melondsds")):
            candidate = deepcopy(self.catalog)
            next(c for c in candidate["cores"] if c["core"] == core)["melonds_engine"] = None
            with self.subTest(core=core), self.assertRaises(ValueError):
                validate_catalog(candidate)

    def test_public_profiles_project_exact_supported_cells(self):
        runtime_fields = {"abi", "profile", "artifact", "cflags", "ldflags", "makevars"}
        for profile in ("baseline", "optimized", "optimized-a57"):
            jobs = plan(self.catalog, "push", "refs/heads/main", False, profile=profile)["include"]
            expected = {(c["core"], abi) for c in self.catalog["cores"]
                        for abi in c.get("abis", self.catalog["abis"])
                        if profile != "optimized-a57" or abi == "arm64-v8a"}
            with self.subTest(profile=profile):
                self.assertEqual(len(jobs), len(expected))
                self.assertEqual({(j["core"], j["abi"]) for j in jobs}, expected)
                self.assertEqual(len({j["artifact"] for j in jobs}), len(jobs))
                for job in jobs:
                    self.assertLessEqual(set(job), MATRIX_RECIPE_FIELDS | runtime_fields)
                    self.assertLessEqual(runtime_fields, set(job))
                    self.assertEqual(job["profile"], profile)
                    if job["core"] == "melondsds":
                        engine = next(c["melonds_engine"] for c in self.catalog["cores"]
                                      if c["core"] == "melondsds")
                        self.assertIn("-DMELONDS_REPOSITORY_TAG=" + engine["commit"], job["args"])


if __name__ == "__main__":
    unittest.main()
