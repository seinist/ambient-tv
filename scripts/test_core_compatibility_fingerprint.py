"""Check safe compatibility fingerprint narrowing against the real patch filter."""
import ast
from pathlib import Path
import unittest

from core_build_policy import COMPATIBILITY_HOTPATH_CORES
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch
from core_release_incremental import compatibility_patch_nodes

ROOT = Path(__file__).resolve().parents[1]


class CoreCompatibilityFingerprintTest(unittest.TestCase):
    def setUp(self):
        self.executor = ast.parse((ROOT / "scripts/core_hotpath_remaining.py").read_text()).body

    @staticmethod
    def entry(patches):
        return ast.parse(repr(patches), mode="eval").body

    def test_scoped_patches_match_production_predicate(self):
        for core in sorted(COMPATIBILITY_HOTPATH_CORES):
            with self.subTest(core=core):
                patches = PATCHES[core]
                expected = [p for p in patches if remaining_compatibility_patch(core, p[0], p[1])]
                self.assertTrue(expected)
                if core in {"noods", "o2em", "pokemini", "sameboy"}:
                    self.assertLess(len(expected), len(patches))
                actual = compatibility_patch_nodes(core, self.entry(patches), self.executor)
                self.assertEqual(ast.literal_eval(actual), expected)

    def test_unknown_predicate_shape_retains_all_patches(self):
        patches = self.entry(PATCHES["o2em"])
        for replacement in (
                "def remaining_compatibility_patch(core, relative, old):\n"
                "    return core == 'never' and unknown_call(old)\n",
                "def remaining_compatibility_patch(core, relative, old):\n"
                "    return old.endswith('unknown')\n",
                "def remaining_compatibility_patch(core, relative, old):\n"
                "    temporary = True\n    return temporary\n"):
            executor = [n for n in self.executor if not (
                isinstance(n, ast.FunctionDef) and n.name == "remaining_compatibility_patch")]
            executor += ast.parse(replacement).body
            with self.subTest(replacement=replacement):
                self.assertIs(compatibility_patch_nodes("o2em", patches, executor), patches)


if __name__ == "__main__":
    unittest.main()
