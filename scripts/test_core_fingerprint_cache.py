"""Content-keyed caching must never hide changes to a core build recipe."""
import ast
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import core_release_incremental as release


class FingerprintCacheTest(unittest.TestCase):
    def setUp(self):
        for cache in (release.parse_recipe, release.cached_hotpath_fingerprint,
                      release.cached_vulkan_fingerprint, release.cached_policy_fingerprint,
                      release.acceleration_recipe):
            cache.cache_clear()
            self.addCleanup(cache.cache_clear)
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.scripts = self.root / "scripts"
        self.scripts.mkdir()
        (self.scripts / "core_hotpath_patches.py").write_text(
            "from core_hotpath_remaining import PATCHES\n"
            'SUPPORTED = {"bsnes"} | set(PATCHES)\n'
            "def replace_once(a, b, c): return a.replace(b, c)\n")
        self.patches = self.scripts / "core_hotpath_remaining.py"
        self.patches.write_text(
            'PATCHES = {"sameboy": [["libretro/libretro.c", "fix", "new"], '
            '["libretro/libretro.c", "optional", "fast"]], '
            '"other": [["other.c", "old", "new"]]}\n'
            'def noods_compatibility_patch(relative, old): return False\n'
            'def remaining_compatibility_patch(core, relative, old): return old == "fix"\n')
        self.vulkan = self.scripts / "core_vulkan_frame_contract.py"
        self.vulkan.write_text(
            'CORE_SOURCES = {"sameboy": {"frame.c"}}\n'
            'def prepare_frame(root): return "old"\n'
            'def prepare_vulkan_frame_contract(root, core):\n'
            '    if core == "sameboy": prepare_frame(root)\n')

    def test_hotpath_cache_preserves_semantics_and_compatibility_scope(self):
        first = release.hotpath_fingerprint("sameboy", self.root)
        baseline = release.hotpath_fingerprint("sameboy", self.root, True)
        self.assertNotEqual(first, baseline)
        for _ in range(4):
            self.assertEqual(first, release.hotpath_fingerprint("sameboy", self.root))
            self.assertEqual(baseline, release.hotpath_fingerprint("sameboy", self.root, True))
        self.assertEqual(release.cached_hotpath_fingerprint.cache_info().hits, 8)
        self.assertEqual(release.cached_hotpath_fingerprint.cache_info().misses, 2)
        old = self.patches.read_text()
        stamp = self.patches.stat()
        changed = old.replace('"fast"', '"slow"')
        self.assertEqual(len(old), len(changed))
        self.patches.write_text(changed)
        os.utime(self.patches, ns=(stamp.st_atime_ns, stamp.st_mtime_ns))
        self.assertNotEqual(first, release.hotpath_fingerprint("sameboy", self.root))
        self.assertEqual(baseline, release.hotpath_fingerprint("sameboy", self.root, True))
        self.patches.write_text(old)
        self.assertEqual(first, release.hotpath_fingerprint("sameboy", self.root))

    def test_known_readonly_aliases_keep_scope_but_unknown_access_fails_closed(self):
        primary = self.scripts / "core_hotpath_patches.py"
        original = primary.read_text()
        aliases = ('_, SAMEBOY_AUDIO_OLD, SAMEBOY_AUDIO_NEW = PATCHES["sameboy"][0]\n'
                   '_, SAMEBOY_OLD, SAMEBOY_NEW = PATCHES["sameboy"][1]\n')
        recipe = self.patches.read_text()
        names = ("sameboy", "other", "bsnes")
        def fingerprints():
            return {name: release.hotpath_fingerprint(name, self.root) for name in names}
        before = fingerprints()
        primary.write_text(original + aliases)
        self.assertEqual(before, fingerprints())
        baseline = release.hotpath_fingerprint("sameboy", self.root, True)
        self.patches.write_text(recipe.replace('"fast"', '"slow"'))
        after = fingerprints()
        self.assertEqual({name for name in names if before[name] != after[name]}, {"sameboy"})
        self.assertEqual(baseline, release.hotpath_fingerprint("sameboy", self.root, True))
        self.patches.write_text(recipe)
        for unsafe in (
            aliases.replace('PATCHES["sameboy"][1]', 'PATCHES["other"][0]'),
            aliases + 'PATCHES["sameboy"] = []\n',
            aliases + 'def replace_once(a,b,c): return SAMEBOY_NEW\n',
            aliases + 'another = PATCHES["sameboy"]\n',
        ):
            with self.subTest(unsafe=unsafe):
                primary.write_text(original + unsafe)
                conservative = fingerprints()
                self.assertNotEqual(before["other"], conservative["other"])
                self.patches.write_text(recipe.replace('"fast"', '"slow"'))
                self.assertNotEqual(conservative["other"], fingerprints()["other"])
                self.patches.write_text(recipe)

    def test_vulkan_cache_uses_content_not_path_and_does_not_mutate_tree(self):
        first = release.vulkan_fingerprint("sameboy", self.root)
        untouched = release.vulkan_fingerprint("other", self.root)
        before = ast.dump(release.recipe_tree(self.vulkan))
        for _ in range(4):
            self.assertEqual(first, release.vulkan_fingerprint("sameboy", self.root))
        self.assertEqual(release.cached_vulkan_fingerprint.cache_info().hits, 4)
        self.assertEqual(ast.dump(release.recipe_tree(self.vulkan)), before)
        second = self.root / "copy"
        (second / "scripts").mkdir(parents=True)
        other = second / "scripts" / self.vulkan.name
        other.write_bytes(self.vulkan.read_bytes())
        self.assertEqual(first, release.vulkan_fingerprint("sameboy", second))
        other.write_text(other.read_text().replace('"old"', '"new"'))
        self.assertNotEqual(first, release.vulkan_fingerprint("sameboy", second))
        self.assertEqual(untouched, release.vulkan_fingerprint("other", second))
        self.assertEqual(first, release.vulkan_fingerprint("sameboy", self.root))

    def test_parser_cache_is_bounded_and_reads_changed_contents(self):
        with patch("core_release_incremental.ast.parse", wraps=ast.parse) as parse:
            for _ in range(8):
                release.syntax(self.patches)
            self.assertEqual(parse.call_count, 1)
            for index in range(20):
                self.patches.write_text(f"PATCHES = {{'core{index}': []}}\n")
                release.syntax(self.patches)
            self.assertEqual(parse.call_count, 21)
        self.assertLessEqual(release.parse_recipe.cache_info().currsize, 12)


    def test_policy_cache_separates_legacy_profile_and_effective_flags(self):
        path = self.scripts / "core_build_policy.py"
        path.write_text('def prepare_mupen_offsets(): return "offsets"\n'
                        'def prepare_ppsspp_direct_vulkan_source(): return "frame"\n'
                        'def common(): return "shared"\n')
        job = {"core": "mupen64plus_next_gles3", "profile": "optimized", "cflags": "-O3 -flto=thin"}
        a = release.policy_fingerprint(job, self.root)
        b = release.policy_fingerprint(dict(job, cflags="-O3"), self.root)
        self.assertNotEqual(a, b)
        self.assertEqual(a, release.policy_fingerprint(dict(job, abi="arm64-v8a"), self.root))
        self.assertEqual(a, release.policy_fingerprint(dict(job, abi="armeabi-v7a"), self.root))
        self.assertEqual(a, release.policy_fingerprint(dict(job, cflags="-O2 -flto=thin"), self.root))
        self.assertEqual(release.cached_policy_fingerprint.cache_info().hits, 3)
        ppsspp = dict(job, core="ppsspp")
        self.assertNotEqual(release.policy_fingerprint(ppsspp, self.root),
                            release.policy_fingerprint(ppsspp, self.root, legacy=True))
        path.write_text(path.read_text().replace('"offsets"', '"updated"'))
        self.assertNotEqual(a, release.policy_fingerprint(job, self.root))
        self.assertEqual(b, release.policy_fingerprint(dict(job, cflags="-O3"), self.root))

    def test_acceleration_cache_reexecutes_rules_for_each_abi(self):
        path = self.scripts / "core_acceleration_audit.py"
        path.write_text('AUDITED = {"core"}\n'
                        'def requirements(core, abi, profile):\n'
                        '    first = "core" in AUDITED\n'
                        '    AUDITED.discard("core")\n'
                        '    return {"rule": (abi + profile, (first,))}\n'
                        'def parser(): return "old"\n')
        job = {"core": "core", "abi": "arm64-v8a", "profile": "optimized"}
        a = release.acceleration_fingerprint(job, self.root)
        b = release.acceleration_fingerprint(dict(job, abi="x86"), self.root)
        self.assertNotEqual(a, b)
        self.assertEqual(a, release.acceleration_fingerprint(job, self.root))
        self.assertEqual(release.acceleration_recipe.cache_info().misses, 1)
        self.assertEqual(release.acceleration_recipe.cache_info().hits, 2)
        path.write_text(path.read_text().replace('"old"', '"new"'))
        self.assertNotEqual(a, release.acceleration_fingerprint(job, self.root))
        self.assertEqual(release.acceleration_recipe.cache_info().misses, 2)
        path.write_text('def requirements(core, abi, profile): return {}\n')
        with self.assertRaisesRegex(ValueError, "Unexpected acceleration rules"):
            release.acceleration_fingerprint(job, self.root)


if __name__ == "__main__":
    unittest.main()
