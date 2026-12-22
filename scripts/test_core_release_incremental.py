import json
import shutil
import hashlib
import struct
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from core_build_policy import plan
from core_release_incremental import fingerprint, key, select, stage_reuse, signed_history, assert_current_recipe, verify_build_artifacts


class IncrementalCoreReleaseTest(unittest.TestCase):
    def setUp(self):
        self.catalog = json.loads((Path(__file__).resolve().parents[1] / "cores/cores.json").read_text())
        self.ndk = "30.0.16248370"
        self.matrix = plan(self.catalog, "push", "refs/heads/main", False)
        self.records = {key(j): {"tag": "cores-1", "entry": {
            "core": j["core"], "abi": j["abi"], "fingerprint": fingerprint(j, self.ndk),
        }} for j in self.matrix["include"]}
        self.keys = set(self.records)

    def test_literal_hotpath_append_fingerprints_and_unknown_mutations(self):
        from core_release_incremental import hotpath_fingerprint
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            scripts = root / "scripts"
            scripts.mkdir()
            (scripts / "core_hotpath_patches.py").write_text(
                "from core_hotpath_remaining import PATCHES\n"
                'SUPPORTED = {"bsnes"} | set(PATCHES)\n'
                "def prepare_hotpaths(root, core):\n    pass\n")
            recipe = scripts / "core_hotpath_remaining.py"
            initial = 'PATCHES = {"opera": [["a", "x", "y"]], "mgba": [["b", "m", "n"]]}\n'
            executor = "def prepare_remaining(root, core):\n    return PATCHES[core]\n"
            names = ("opera", "mgba", "bsnes", "picodrive")
            def fingerprints(text):
                recipe.write_text(text)
                return {core: hotpath_fingerprint(core, root) for core in names}
            before = fingerprints(initial + executor)
            appended = initial + executor + 'PATCHES["opera"] += [["c", "o", "p"]]\n'
            after = fingerprints(appended)
            self.assertEqual({core for core in names if before[core] != after[core]}, {"opera"})
            inline = initial.replace('[["a", "x", "y"]]', '[["a", "x", "y"], ["c", "o", "p"]]')
            self.assertEqual(after, fingerprints(inline + executor))
            self.assertEqual(after, fingerprints(appended + 'PATCHES["opera"] += []\n'))
            changed = fingerprints(appended.replace('"o", "p"', '"o", "changed"'))
            self.assertEqual({core for core in names if after[core] != changed[core]}, {"opera"})
            unknown = fingerprints(initial + executor + 'PATCHES.update({"mgba": []})\n')
            self.assertTrue(all(before[core] != unknown[core] for core in names))
            recipe.write_text(initial + executor + 'PATCHES["missing"] += []\n')
            with self.assertRaisesRegex(ValueError, "Invalid appended core patch recipe"):
                hotpath_fingerprint("opera", root)

    def test_default_profile_tracks_mandatory_compatibility_patches(self):
        from core_release_incremental import SHARED, compatibility_hotpath_cores
        source = Path(__file__).resolve().parents[1]
        jobs = {j["core"]: j for j in plan(self.catalog, "workflow_dispatch", "refs/heads/main", False,
                cores="o2em,noods,mgba", abis="arm64-v8a", profile="baseline")["include"]}
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / ".github/workflows").mkdir(parents=True)
            (root / "scripts").mkdir()
            shutil.copyfile(source / ".github/workflows/cores-build-shard.yml",
                            root / ".github/workflows/cores-build-shard.yml")
            for name in (*SHARED, "core_hotpath_patches.py", "core_hotpath_remaining.py"):
                shutil.copyfile(source / "scripts" / name, root / "scripts" / name)
            self.assertTrue({"noods", "o2em"} <= compatibility_hotpath_cores(root))
            before = {core: fingerprint(job, self.ndk, root) for core, job in jobs.items()}
            patches = root / "scripts/core_hotpath_remaining.py"
            original = patches.read_text()
            marker = "static void update_input_virtual_keyboard("
            self.assertIn(marker, original)
            # Change only a literal source patch, not the compatibility
            # predicate that is shared across the patch executor.
            changed = original.replace(marker, marker + "/*changed*/", 1)
            patches.write_text(changed)
            self.assertEqual({core for core, job in jobs.items() if fingerprint(job, self.ndk, root) != before[core]},
                             {"o2em"})
            patches.write_text(original)
            # Changing an opt-in O2EM audio hotpath must not rebuild Default.
            optimized = next(j for j in plan(self.catalog, "workflow_dispatch", "refs/heads/main", False,
                             cores="o2em", abis="arm64-v8a", profile="optimized")["include"])
            optimized_before = fingerprint(optimized, self.ndk, root)
            audio = "static void upate_audio(void)"
            self.assertIn(audio, original)
            patches.write_text(original.replace(audio, audio + "/*changed*/", 1))
            self.assertEqual(before, {core: fingerprint(job, self.ndk, root) for core, job in jobs.items()})
            self.assertNotEqual(optimized_before, fingerprint(optimized, self.ndk, root))
            patches.write_text(original)
            policy = root / "scripts/core_build_policy.py"
            policy_original = policy.read_text()
            registry = compatibility_hotpath_cores(root)
            line = next(line for line in policy_original.splitlines()
                        if line.startswith("COMPATIBILITY_HOTPATH_CORES = "))
            policy.write_text(policy_original.replace(line, "COMPATIBILITY_HOTPATH_CORES = " +
                                                       repr(registry | {"mgba"}), 1))
            self.assertEqual(compatibility_hotpath_cores(root), registry | {"mgba"})
            policy.write_text(policy_original.replace(line, "COMPATIBILITY_HOTPATH_CORES = dynamic_registry()", 1))
            self.assertIsNone(compatibility_hotpath_cores(root))
            before = {core: fingerprint(job, self.ndk, root) for core, job in jobs.items()}
            patches.write_text(changed)
            self.assertTrue(all(fingerprint(job, self.ndk, root) != before[core] for core, job in jobs.items()))

    def test_dynamic_recipe_registries_cannot_reuse_old_fingerprints(self):
        from core_release_incremental import compatibility_hotpath_cores, hotpath_fingerprint
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            scripts = root / "scripts"
            scripts.mkdir()
            policy = scripts / "core_build_policy.py"
            initial = 'COMPATIBILITY_HOTPATH_CORES = {"o2em"}\n'
            policy.write_text(initial)
            self.assertEqual(compatibility_hotpath_cores(root), {"o2em"})
            for mutation in ('COMPATIBILITY_HOTPATH_CORES.add("mgba")\n',
                             'COMPATIBILITY_HOTPATH_CORES |= {"mgba"}\n',
                             'COMPATIBILITY_HOTPATH_CORES = {"mgba"}\n',
                             'alias = COMPATIBILITY_HOTPATH_CORES\nalias.add("mgba")\n'):
                policy.write_text(initial + mutation)
                self.assertIsNone(compatibility_hotpath_cores(root))
            policy.write_text(initial + 'def run():\n    return COMPATIBILITY_HOTPATH_CORES\n')
            self.assertEqual(compatibility_hotpath_cores(root), {"o2em"})

            primary = scripts / "core_hotpath_patches.py"
            (scripts / "core_hotpath_remaining.py").write_text(
                'PATCHES = {"mgba": [["a", "old", "new"]]}\n')
            original = ('from core_hotpath_remaining import PATCHES\n'
                        'SUPPORTED = {"bsnes", "mesen"} | set(PATCHES)\n'
                        'BSNES_INPUT = "old"\nMESEN_NEW = "new"\n')
            primary.write_text(original)
            names = ("mgba", "bsnes", "mesen")
            before = {name: hotpath_fingerprint(name, root) for name in names}
            primary.write_text(original.replace('{"bsnes", "mesen"}', '{"mesen"}'))
            self.assertNotEqual(before["bsnes"], hotpath_fingerprint("bsnes", root))
            for name in ("mgba", "mesen"):
                self.assertEqual(before[name], hotpath_fingerprint(name, root))
            for mutation in ('SUPPORTED.remove("mgba")\n',
                             'SUPPORTED -= {"mgba"}\n',
                             'alias = SUPPORTED\nalias.remove("mgba")\n',
                             'PATCHES["mgba"] = []\n'):
                primary.write_text(original + mutation)
                self.assertTrue(all(before[name] != hotpath_fingerprint(name, root)
                                    for name in names))
            primary.write_text(original.replace('set(PATCHES)', '(set(PATCHES) - {"mgba"})'))
            self.assertNotEqual(before["mgba"], hotpath_fingerprint("mgba", root))

    def test_vulkan_dispatch_wrappers_and_ambiguous_mappings_invalidate(self):
        from core_release_incremental import cached_vulkan_fingerprint
        import ast
        initial = ('def prepare_a(root):\n    return "a"\n'
                   'def prepare_b(root):\n    return "b"\n'
                   'CORE_SOURCES = {"a": {"a.c"}, "b": {"b.c"}}\n'
                   'def prepare_vulkan_frame_contract(root, core):\n'
                   '    if core == "a":\n        prepare_a(root)\n'
                   '    elif core == "b":\n        prepare_b(root)\n')
        def hashes(source):
            tree = ast.parse(source)
            return {name: cached_vulkan_fingerprint(name, tree) for name in ("a", "b", "c")}
        before = hashes(initial)
        changed = hashes(initial.replace('return "a"', 'return "different"'))
        self.assertEqual({name for name in before if before[name] != changed[name]}, {"a"})
        for variant in (
                initial.replace('def prepare_vulkan_frame_contract', '@wrap\ndef prepare_vulkan_frame_contract'),
                initial.replace('{"a": {"a.c"}, "b": {"b.c"}}', '{"a": {"old.c"}, "a": {"a.c"}, "b": {"b.c"}}'),
                initial + 'def prepare_a(root):\n    return "redefined"\n'):
            after = hashes(variant)
            self.assertTrue(all(before[name] != after[name] for name in before))

    def test_build_recovery_fingerprints_are_core_specific(self):
        source = Path(__file__).resolve().parents[1]
        from core_release_incremental import SHARED
        jobs = self.matrix["include"]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / ".github/workflows").mkdir(parents=True)
            (root / "scripts").mkdir()
            workflow = root / ".github/workflows/cores-build-shard.yml"
            original = (source / ".github/workflows/cores-build-shard.yml").read_text()
            workflow.write_text(original)
            for name in (*SHARED, "core_hotpath_patches.py", "core_hotpath_remaining.py", "core_melonds_gles.py"):
                (root / "scripts" / name).write_bytes((source / "scripts" / name).read_bytes())
            shutil.copytree(source / "scripts/native_melonds", root / "scripts/native_melonds")
            before = {key(j): fingerprint(j, self.ndk, root) for j in jobs}
            for old, new, core in ((".SECONDARY:", ".PRECIOUS:", "sameboy"),
                                   ("30 * attempt", "60 * attempt", "cemu")):
                self.assertIn(old, original)
                workflow.write_text(original.replace(old, new))
                changed = {j["core"] for j in jobs if fingerprint(j, self.ndk, root) != before[key(j)]}
                self.assertEqual(changed, {core})

    def test_melonds_fingerprint_follows_its_port(self):
        source = Path(__file__).resolve().parents[1]
        from core_release_incremental import SHARED
        jobs = [j for j in self.matrix["include"] if j["core"] in {"melondsds", "noods"}]
        self.assertEqual({j["core"] for j in jobs}, {"melondsds", "noods"})
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / ".github/workflows").mkdir(parents=True)
            (root / "scripts").mkdir()
            shutil.copyfile(source / ".github/workflows/cores-build-shard.yml",
                            root / ".github/workflows/cores-build-shard.yml")
            for name in (*SHARED, "core_hotpath_patches.py", "core_hotpath_remaining.py", "core_melonds_gles.py"):
                shutil.copyfile(source / "scripts" / name, root / "scripts" / name)
            shutil.copytree(source / "scripts/native_melonds", root / "scripts/native_melonds")
            before = {key(j): fingerprint(j, self.ndk, root) for j in jobs}
            # The patcher, a header it names and one only another header includes; not the Vulkan candidate.
            for relative, changed in (("core_melonds_gles.py", {"melondsds"}),
                                      ("native_melonds/ambient_gles_contract.h", {"melondsds"}),
                                      ("native_melonds/ambient_ds_capture_range.h", {"melondsds"}),
                                      ("native_melonds/ambient_vulkan_raster.h", set())):
                path = root / "scripts" / relative
                original = path.read_bytes()
                path.write_bytes(original + b"\n")
                self.assertEqual({j["core"] for j in jobs if fingerprint(j, self.ndk, root) != before[key(j)]},
                                 changed, relative)
                path.write_bytes(original)

    def test_fingerprint_is_stable_when_planner_attaches_it(self):
        job = self.matrix["include"][0]
        fp = fingerprint(job, self.ndk)
        self.assertEqual(fp, fingerprint(dict(job, fingerprint=fp), self.ndk))

    def test_update_branch_is_not_a_binary_build_input(self):
        from copy import deepcopy
        catalog = deepcopy(self.catalog)
        catalog["cores"][0]["update_ref"] = "refs/heads/another-branch"
        changed = plan(catalog, "push", "refs/heads/main", False)
        self.assertEqual(changed, self.matrix)
        job = self.matrix["include"][0]
        self.assertEqual(fingerprint(job, self.ndk),
                         fingerprint(dict(job, update_ref="refs/heads/another-branch"), self.ndk))

    def test_no_changes_skips_entire_release(self):
        result = select(self.matrix, self.records, self.keys, "baseline", self.ndk)
        self.assertFalse(result["publish"])
        self.assertEqual(result["rebuilt"], 0)
        self.assertEqual(len(result["reuse"]), len(self.keys))

    def test_duplicate_release_identity_rejected_before_fingerprint_or_reuse(self):
        for profile in ("baseline", "optimized", "optimized-a57"):
            jobs = plan(self.catalog, "push", "refs/heads/main", False, profile=profile)["include"]
            records = {key(j): {"tag": "old", "entry": {"fingerprint": j["commit"]}}
                       for j in jobs}
            for duplicate in (jobs[0], dict(jobs[0], artifact="different-artifact")):
                matrix = {"include": jobs + [duplicate]}
                for force in (False, True):
                    for history in ({}, records):
                        with self.subTest(profile=profile, force=force, history=bool(history)), \
                                patch("core_release_incremental.fingerprint") as compute:
                            with self.assertRaisesRegex(ValueError, "Duplicate planned core/ABI identity"):
                                select(matrix, history, set(history), profile, self.ndk, force=force)
                            compute.assert_not_called()

    def test_single_pin_change_builds_only_affected_core(self):
        changed = {"include": [dict(j, commit="0" * 40) if j["core"] == "mgba" else j
                               for j in self.matrix["include"]]}
        result = select(changed, self.records, self.keys, "baseline", self.ndk)
        self.assertTrue(result["publish"])
        self.assertEqual({j["core"] for j in result["matrix"]["include"]}, {"mgba"})
        self.assertEqual(result["rebuilt"], len(self.catalog["abis"]))
        self.assertEqual(len(result["reuse"]) + result["rebuilt"], len(self.keys))

    def test_scoped_fingerprint_migration_reuses_exact_legacy_builds(self):
        for profile in ("baseline", "optimized", "optimized-a57"):
            jobs = plan(self.catalog, "push", "refs/heads/main", False, profile=profile)["include"]
            # Use two jobs to exercise both exact and stale signed v2 records.
            jobs = jobs[:2]
            matrix = {"include": jobs}
            records = {key(j): {"tag": "old", "entry": {
                "fingerprint": fingerprint(j, self.ndk, legacy=True)}} for j in jobs}
            result = select(matrix, records, set(records), profile, self.ndk)
            self.assertTrue(result["publish"])
            self.assertEqual(result["rebuilt"], 0)
            migrated = dict(zip((key(j) for j in jobs), result["reuse"]))
            for j in jobs:
                entry = migrated[key(j)]["entry"]
                self.assertEqual(entry["fingerprint"], records[key(j)]["entry"]["fingerprint"])
                self.assertEqual(entry["incremental_fingerprint"], fingerprint(j, self.ndk))
            self.assertFalse(select(matrix, migrated, set(records), profile, self.ndk)["publish"])
            stale = dict(records)
            stale[key(jobs[0])] = {"tag": "old", "entry": {"fingerprint": "0"*64}}
            self.assertEqual(select(matrix, stale, set(records), profile, self.ndk)["rebuilt"], 1)
            self.assertEqual(select(matrix, migrated, set(records), profile, self.ndk, force=True)["rebuilt"], 2)

    def test_engine_only_update_rebuilds_melonds_in_all_public_profiles(self):
        from copy import deepcopy
        for profile in ("baseline", "optimized", "optimized-a57"):
            with self.subTest(profile=profile):
                old = plan(self.catalog, "push", "refs/heads/main", False, profile=profile)
                records = {key(j): {"entry": {"fingerprint": fingerprint(j, self.ndk)}}
                           for j in old["include"]}
                catalog = deepcopy(self.catalog)
                engine = next(c for c in catalog["cores"] if c["core"] == "melondsds")["melonds_engine"]
                engine["update_ref"] = "refs/heads/future-engine"
                self.assertEqual(old, plan(catalog, "push", "refs/heads/main", False, profile=profile))
                engine["commit"] = "b"*40
                new = plan(catalog, "push", "refs/heads/main", False, profile=profile)
                result = select(new, records, set(records), profile, self.ndk)
                self.assertEqual({j["core"] for j in result["matrix"]["include"]}, {"melondsds"})
                self.assertEqual(result["rebuilt"], 1 if profile == "optimized-a57" else 3)
                self.assertEqual(len(result["reuse"]) + result["rebuilt"], len(records))

    def test_failed_or_missing_build_is_retried(self):
        missing = dict(self.records)
        k = ("mgba", "arm64-v8a")
        missing[k] = None
        result = select(self.matrix, missing, self.keys, "baseline", self.ndk)
        self.assertEqual([key(j) for j in result["matrix"]["include"]], [k])

    def test_force_ndk_change_and_legacy_manifest(self):
        for records, ndk, force in ((self.records, self.ndk, True),
                                    (self.records, "new-ndk", False),
                                    ({k: {"entry": {}} for k in self.keys}, self.ndk, False)):
            with self.subTest(ndk=ndk, force=force):
                result = select(self.matrix, records, self.keys, "baseline", ndk, force)
                self.assertEqual(result["rebuilt"], len(self.keys))
                self.assertEqual(result["reuse"], [])

    def test_removal_only_publishes_complete_remaining_snapshot(self):
        matrix = {"include": [j for j in self.matrix["include"] if j["core"] != "mgba"]}
        result = select(matrix, self.records, self.keys, "baseline", self.ndk)
        self.assertTrue(result["publish"])
        self.assertEqual(result["rebuilt"], 0)
        self.assertEqual(len(result["reuse"]), len(matrix["include"]))

    def test_experimental_only_publishes_changed_assets(self):
        matrix = plan(self.catalog, "workflow_dispatch", "refs/heads/main", False,
                      "mgba,snes9x", "arm64-v8a", "core-hotpaths")
        records = {key(j): {"tag": "experiment", "entry": {"fingerprint": fingerprint(j, self.ndk)}}
                   for j in matrix["include"] if j["core"] == "mgba"}
        result = select(matrix, records, set(records), "core-hotpaths", self.ndk)
        self.assertEqual([j["core"] for j in result["matrix"]["include"]], ["snes9x"])
        self.assertEqual(result["reuse"], [])

    def test_signed_history_does_not_skip_missing_latest_experimental_asset(self):
        profile = "core-hotpaths"
        tag = f"core-experiments-{profile}--20261126-2-1"
        older = f"core-experiments-{profile}--20261126-1-1"
        entry = {"core": "mgba", "abi": "arm64-v8a",
                 "asset": "arm64-v8a--mgba_libretro_android.so.zip",
                 "sha256": "a" * 64, "size": 20}
        releases = [
            {"tag_name": tag, "id": 2, "draft": False, "prerelease": True,
             "published_at": "2026-11-26T20:00:00Z", "assets": []},
            {"tag_name": older, "id": 1, "draft": False, "prerelease": True,
             "published_at": "2026-11-26T19:00:00Z",
             "assets": [{"name": entry["asset"], "size": 20}]},
        ]
        def fake_gh(*args):
            if args[0] == "api":
                return json.dumps([releases])
            self.assertEqual(args[2], tag)
            directory = Path(args[args.index("--dir") + 1])
            (directory / "manifest.json").write_text(json.dumps({
                "version": 1, "tag": tag, "profile": profile, "cores": [entry]}))
            return ""
        with patch("core_release_incremental.gh", side_effect=fake_gh), \
                patch("core_release_incremental.subprocess.run") as verify:
            records, latest = signed_history("owner/repo", profile, {key(entry)})
        self.assertEqual(records, {key(entry): None})
        self.assertEqual(latest, {key(entry)})
        verify.assert_called_once()

    def test_signed_history_rebuilds_corrupt_binary_or_source_without_downgrade(self):
        profile = "optimized"
        tag = "core-experiments-optimized--20261130-2-1"
        older = "core-experiments-optimized--20261130-1-1"
        entry = {"core": "mgba", "abi": "arm64-v8a",
                 "asset": "arm64-v8a--mgba_libretro_android.so.zip",
                 "sha256": "a"*64, "size": 20,
                 "source_asset": "source-" + "b"*64 + ".tar.gz",
                 "source_sha256": "b"*64, "source_size": 30, "source_tag": tag}
        good_binary = {"name": entry["asset"], "size": 20, "digest": "sha256:" + "a"*64}
        good_source = {"name": entry["source_asset"], "size": 30, "digest": "sha256:" + "b"*64}
        bad_digest = "sha256:" + "c"*64
        cases = [
            (good_binary, good_source, True),
            (dict(good_binary, digest=None), good_source, True),
            (good_binary, dict(good_source, digest=None), True),
            (dict(good_binary, digest=bad_digest), good_source, False),
            (good_binary, dict(good_source, digest=bad_digest), False),
            (dict(good_binary, size=21), good_source, False),
            (good_binary, dict(good_source, size=31), False),
            (None, good_source, False),
            (good_binary, None, False),
        ]
        for binary, source, expected in cases:
            with self.subTest(binary=binary, source=source):
                releases = [
                    {"tag_name": tag, "id": 2, "draft": False, "prerelease": True,
                     "published_at": "2026-11-30T20:00:00Z",
                     "assets": [a for a in (binary, source) if a is not None]},
                    {"tag_name": older, "id": 1, "draft": False, "prerelease": True,
                     "published_at": "2026-11-30T19:00:00Z",
                     "assets": [good_binary, good_source]},
                ]
                def fake_gh(*args):
                    if args[0] == "api":
                        return json.dumps([releases])
                    # A missing/damaged latest asset must never cause fallback
                    # to the previously signed binary for that same core/ABI.
                    self.assertEqual(args[2], tag)
                    directory = Path(args[args.index("--dir") + 1])
                    (directory / "manifest.json").write_text(json.dumps({
                        "version": 1, "tag": tag, "profile": profile, "cores": [entry]}))
                    return ""
                with patch("core_release_incremental.gh", side_effect=fake_gh), \
                        patch("core_release_incremental.subprocess.run") as verify:
                    records, latest = signed_history("owner/repo", profile, {key(entry)})
                self.assertEqual(records[key(entry)] is not None, expected)
                self.assertEqual(latest, {key(entry)})
                verify.assert_called_once()

    def test_history_rejects_ambiguous_historical_source_assets_and_duplicate_tags(self):
        profile = "baseline"
        tag, source_tag = "cores-2", "cores-1"
        entry = {"core": "mgba", "abi": "arm64-v8a",
                 "asset": "arm64-v8a--mgba_libretro_android.so.zip",
                 "sha256": "a"*64, "size": 20,
                 "source_asset": "source-" + "b"*64 + ".tar.gz",
                 "source_sha256": "b"*64, "source_size": 30, "source_tag": source_tag}
        asset = {"name": entry["asset"], "size": 20}
        source_asset = {"name": entry["source_asset"], "size": 30}
        latest = {"tag_name": tag, "id": 2, "draft": False, "prerelease": False,
                  "published_at": "2026-11-30T20:00:00Z", "assets": [asset]}
        older = {"tag_name": source_tag, "id": 1, "draft": False, "prerelease": False,
                 "published_at": "2026-11-30T19:00:00Z", "assets": [source_asset, source_asset]}
        releases = [latest, older]
        def fake_gh(*args):
            if args[0] == "api":
                return json.dumps([releases])
            self.assertEqual(args[2], tag)
            directory = Path(args[args.index("--dir") + 1])
            (directory / "manifest.json").write_text(json.dumps({
                "version": 1, "tag": tag, "profile": profile, "cores": [entry]}))
            return ""
        with patch("core_release_incremental.gh", side_effect=fake_gh), \
                patch("core_release_incremental.subprocess.run"):
            records, _ = signed_history("owner/repo", profile, {key(entry)})
            self.assertIsNone(records[key(entry)])
            older["assets"] = [source_asset]
            records, _ = signed_history("owner/repo", profile, {key(entry)})
            self.assertIsNotNone(records[key(entry)])
            releases.append(latest)
            with self.assertRaisesRegex(ValueError, "Duplicate published release tags"):
                signed_history("owner/repo", profile, {key(entry)})

    def test_public_optimized_history_accepts_signed_build_without_device_proof(self):
        for profile in ("optimized", "optimized-a57", "citra-arm64-jit"):
            tag = f"core-experiments-{profile}--20261130-1-1"
            entry = {"core": "mgba", "abi": "arm64-v8a",
                     "asset": "arm64-v8a--mgba_libretro_android.so.zip",
                     "sha256": "a" * 64, "size": 20,
                     "source_asset": "source-" + "b" * 64 + ".tar.gz",
                     "source_sha256": "b" * 64, "source_size": 30,
                     "source_tag": tag, "device_proof_sha256": None}
            releases = [{"tag_name": tag, "id": 1, "draft": False, "prerelease": True,
                         "published_at": "2026-11-30T00:00:00Z",
                         "assets": [{"name": entry["asset"], "size": 20},
                                    {"name": entry["source_asset"], "size": 30}]}]
            def fake_gh(*args):
                if args[0] == "api":
                    return json.dumps([releases])
                directory = Path(args[args.index("--dir") + 1])
                (directory / "manifest.json").write_text(json.dumps({
                    "version": 1, "tag": tag, "profile": profile, "cores": [entry]}))
                return ""
            with patch("core_release_incremental.gh", side_effect=fake_gh), \
                    patch("core_release_incremental.subprocess.run"):
                records, _ = signed_history("owner/repo", profile, {key(entry)})
            self.assertEqual(records[key(entry)] is not None, profile != "citra-arm64-jit")

    def test_fingerprint_ignores_catalog_order_and_release_metadata(self):
        matrix = plan(self.catalog, "push", "refs/heads/main", False)
        job = matrix["include"][0]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / ".github/workflows").mkdir(parents=True)
            (root / "scripts").mkdir()
            source = Path(__file__).resolve().parents[1]
            from core_release_incremental import SHARED
            for name in (*SHARED, "core_hotpath_patches.py", "core_hotpath_remaining.py", "core_melonds_gles.py"):
                (root / "scripts" / name).write_bytes((source / "scripts" / name).read_bytes())
            shutil.copytree(source / "scripts/native_melonds", root / "scripts/native_melonds")
            workflow = root / ".github/workflows/cores-build-shard.yml"
            workflow.write_text((source / ".github/workflows/cores-build-shard.yml").read_text())
            before = fingerprint(job, self.ndk, root)
            workflow.write_text(workflow.read_text() + "\\n# release title only\\n")
            self.assertEqual(before, fingerprint(job, self.ndk, root))
            workflow.write_text(workflow.read_text().replace("android-29", "android-30"))
            self.assertNotEqual(before, fingerprint(job, self.ndk, root))

    def test_all_profiles_reuse_unchanged_and_rebuild_only_changed_core(self):
        for profile in ("baseline", "optimized", "optimized-a57"):
            matrix = plan(self.catalog, "push", "refs/heads/main", False, profile=profile)
            records = {key(j): {"entry": {"fingerprint": fingerprint(j, self.ndk)}} for j in matrix["include"]}
            self.assertFalse(select(matrix, records, set(records), profile, self.ndk)["publish"])
            changed = {"include": [dict(j, commit="0" * 40) if j["core"] == "mgba" else j for j in matrix["include"]]}
            result = select(changed, records, set(records), profile, self.ndk)
            self.assertEqual({j["core"] for j in result["matrix"]["include"]}, {"mgba"})
            self.assertEqual(result["rebuilt"], 1 if profile == "optimized-a57" else 4)
            self.assertEqual(len(result["reuse"]) + result["rebuilt"], len(records))
            if profile != "baseline":
                partial = set(records) - {next(iter(records))}
                snapshot = select(matrix, records, partial, profile, self.ndk)
                self.assertTrue(snapshot["publish"])
                self.assertEqual(snapshot["rebuilt"], 0)
                self.assertEqual(len(snapshot["reuse"]), len(records))

    def test_fixed_state_graphics_constants_are_core_scoped(self):
        import ast
        from core_release_incremental import hotpath_fingerprint
        source = Path(__file__).resolve().parent
        names = ("mednafen_ngp", "mednafen_wswan", "mednafen_vb", "mednafen_lynx")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "scripts").mkdir()
            for filename in ("core_hotpath_patches.py", "core_hotpath_remaining.py"):
                (root / "scripts" / filename).write_bytes((source / filename).read_bytes())
            path = root / "scripts/core_hotpath_patches.py"
            original = path.read_text()
            before = {name: hotpath_fingerprint(name, root) for name in names}
            for core, constant in (("mednafen_wswan", "WSWAN_ROTATE_NEW"),
                                   ("mednafen_vb", "VB_BRIGHT_NEW"),
                                   ("mednafen_vb", "VB_PRESCALE_NEW"),
                                   ("mednafen_ngp", "NGP_DRAW_NEW")):
                # Change the literal itself, not the shared patcher.
                node = next(n for n in ast.parse(original).body
                            if isinstance(n, ast.Assign) and isinstance(n.targets[0], ast.Name)
                            and n.targets[0].id == constant)
                self.assertIsInstance(node.value, ast.Constant)
                lines = original.splitlines(keepends=True)
                lines[node.lineno-1:node.end_lineno] = [constant + " = " + repr(node.value.value + "\n/* changed */") + "\n"]
                path.write_text("".join(lines))
                self.assertEqual({name for name in names if hotpath_fingerprint(name, root) != before[name]},
                                 {core}, constant)

    def test_core_specific_recipe_and_patch_fingerprints(self):
        source = Path(__file__).resolve().parents[1]
        from core_release_incremental import SHARED
        jobs = {j["core"]: j for j in plan(self.catalog, "push", "refs/heads/main", False,
                profile="optimized-a57")["include"]}
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / ".github/workflows").mkdir(parents=True)
            (root / "scripts").mkdir()
            (root / ".github/workflows/cores-build-shard.yml").write_bytes((source / ".github/workflows/cores-build-shard.yml").read_bytes())
            for name in (*SHARED, "core_hotpath_patches.py", "core_hotpath_remaining.py", "core_melonds_gles.py"):
                (root / "scripts" / name).write_bytes((source / "scripts" / name).read_bytes())
            shutil.copytree(source / "scripts/native_melonds", root / "scripts/native_melonds")
            before = {core: fingerprint(j, self.ndk, root) for core, j in jobs.items()}
            policy = root / "scripts/core_build_policy.py"
            original = policy.read_text()
            policy.write_text(original.replace("test -s $(ASM_DEFINES_NASM)", "test -f $(ASM_DEFINES_NASM)"))
            self.assertEqual({core for core, j in jobs.items() if fingerprint(j, self.ndk, root) != before[core]},
                             {"mupen64plus_next_gles3"})
            policy.write_text(original)
            policy.write_text(original.replace("Panda3DS IPO recipe changed", "Panda3DS IPO recipe updated"))
            self.assertEqual({core for core, j in jobs.items() if fingerprint(j, self.ndk, root) != before[core]},
                             {"panda3ds"})
            policy.write_text(original)
            policy.write_text(original.replace("PPSSPP per-frame lifetime proof", "PPSSPP revised lifetime proof"))
            self.assertEqual({core for core, j in jobs.items() if fingerprint(j, self.ndk, root) != before[core]}, {"ppsspp"})
            policy.write_text(original)
            vulkan = root / "scripts/core_vulkan_frame_contract.py"
            original_vulkan = vulkan.read_text()
            vulkan.write_text(original_vulkan.replace("ParaLLEl VI image ownership", "ParaLLEl revised ownership"))
            self.assertEqual({core for core, j in jobs.items() if fingerprint(j, self.ndk, root) != before[core]}, {"parallel_n64"})
            vulkan.write_text(original_vulkan)
            for core, before_text, after_text in (
                    ("prboom", "I_SafeExit(0);", "I_SafeExit(1);"),
                    ("pokemini", "normal LCD blit overwrites every pixel", "normal LCD blit writes every pixel"),
                    ("tyrquake", "fb.pitch <= SIZE_MAX / (size_t)height", "fb.pitch < SIZE_MAX / (size_t)height")):
                self.assertIn(before_text, original_vulkan)
                vulkan.write_text(original_vulkan.replace(before_text, after_text))
                self.assertEqual({name for name, j in jobs.items() if fingerprint(j, self.ndk, root) != before[name]},
                                 {core})
            vulkan.write_text(original_vulkan)
            patches = root / "scripts/core_hotpath_remaining.py"
            patches.write_text(patches.read_text().replace("idle stick needs neither sqrt nor atan2", "idle stick skips sqrt and atan2"))
            changed = {core for core, j in jobs.items() if fingerprint(j, self.ndk, root) != before[core]}
            # Non-patched cores use a conservative fallback, but unrelated
            # published patched recipes are unaffected.
            self.assertEqual(changed, {"mupen64plus_next_gles3"})
            patches.write_bytes((source / "scripts/core_hotpath_remaining.py").read_bytes())
            original_patches = patches.read_text()
            marker = "Keep the final pixel scalar so a vector load never reaches past the last"
            self.assertIn(marker, original_patches)
            patches.write_text(original_patches.replace(marker, "Keep the final pixel scalar for the bounded vector read"))
            self.assertEqual({core for core, j in jobs.items() if fingerprint(j, self.ndk, root) != before[core]},
                             {"opera"})
            # An empty literal augmentation must not change any recipe.
            from core_release_incremental import hotpath_fingerprint
            old_opera = hotpath_fingerprint("opera", root)
            patches.write_text(patches.read_text() + '\nPATCHES["opera"] += []\n')
            self.assertEqual(old_opera, hotpath_fingerprint("opera", root))
            patches.write_text(original_patches)
            for core, marker in (
                    ("vecx", "const uint16_t ambient_pad0 = ambient_masks"),
                    ("o2em", "#define AMBIENT_O2EM_NEON 1"),
                    ("gearcoleco", "The usual no-overscan path is a contiguous palette lookup")):
                self.assertIn(marker, original_patches)
                patches.write_text(original_patches.replace(marker, marker + "_changed"))
                self.assertEqual({name for name, j in jobs.items() if fingerprint(j, self.ndk, root) != before[name]},
                                 {core})
            patches.write_text(original_patches)
            audit = root / "scripts/core_acceleration_audit.py"
            original = audit.read_text()
            audit.write_text(original.replace('"src/core/cpu_core.cpp"', '"src/core/cpu_core_revised.cpp"'))
            changed = {core for core, j in jobs.items() if fingerprint(j, self.ndk, root) != before[core]}
            self.assertEqual(changed, {"swanstation"})
            audit.write_text(original.replace("missing compiled acceleration evidence", "missing linked acceleration evidence"))
            self.assertEqual({core for core, j in jobs.items() if fingerprint(j, self.ndk, root) != before[core]},
                             set(jobs))

    def test_publish_freshness_ignores_workflow_cleanup_but_rejects_build_changes(self):
        source = Path(__file__).resolve().parents[1]
        from core_release_incremental import SHARED
        paths = ("cores/cores.json", "cores/signing-public.pem",
                 ".github/workflows/cores.yml", ".github/workflows/cores-all.yml",
                 ".github/workflows/cores-build-shard.yml",
                 *("scripts/" + name for name in (*SHARED, "core_hotpath_patches.py",
                   "core_hotpath_remaining.py", "core_release_incremental.py", "core_channel_index.py",
                   "core_verified_candidates.py", "core_matrix_shards.py", "core_release_snapshot.py",
                   *("native_core_candidates/" + path.name
                     for path in (source / "scripts/native_core_candidates").iterdir() if path.is_file()),
                   "core_melonds_gles.py", *("native_melonds/" + path.name
                     for path in (source / "scripts/native_melonds").iterdir() if path.is_file()))))
        with tempfile.TemporaryDirectory() as tmp:
            current = Path(tmp)
            for path in paths:
                (current / path).parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source / path, current / path)
            workflow = current / ".github/workflows/cores.yml"
            original = workflow.read_text()
            workflow.write_text(original.replace("required: true", "required: false", 1)
                                .replace("cancel-in-progress: ${{ github.event_name == 'pull_request' }}", "cancel-in-progress: false"))
            caller = current / ".github/workflows/cores-all.yml"
            caller.write_text(caller.read_text() + "\n# temporary validation removed\n")
            policy = current / "scripts/core_build_policy.py"
            previous = policy.read_text()
            policy.write_text(previous.replace('    if event == "pull_request":',
                                               '    if event == "pull_request" and cores and profile in PUBLIC_EXPERIMENTS:\n'
                                               '        jobs = [(core, abi, profile) for core in chosen_cores for abi in chosen_abis]\n'
                                               '    elif event == "pull_request":'))
            for profile in ("baseline", "optimized", "optimized-a57"):
                assert_current_recipe(source, current, profile, self.ndk)
            # A change in one core recipe invalidates only the profiles affected.
            policy.write_text(previous.replace("test -s $(ASM_DEFINES_NASM)", "test -f $(ASM_DEFINES_NASM)"))
            assert_current_recipe(source, current, "baseline", self.ndk)
            with self.assertRaisesRegex(ValueError, "mupen64plus_next_gles3/arm64-v8a"):
                assert_current_recipe(source, current, "optimized-a57", self.ndk)
            policy.write_text(previous)
            catalog = current / "cores/cores.json"
            changed = json.loads(catalog.read_text())
            next(row for row in changed["cores"] if row["core"] == "mgba")["commit"] = "0" * 40
            catalog.write_text(json.dumps(changed))
            with self.assertRaisesRegex(ValueError, "mgba/"):
                assert_current_recipe(source, current, "baseline", self.ndk)
            shutil.copyfile(source / "cores/cores.json", catalog)
            workflow.write_text(original.replace(self.ndk, "99.0.0"))
            with self.assertRaisesRegex(ValueError, "NDK version"):
                assert_current_recipe(source, current, "baseline", self.ndk)
            workflow.write_text(original.replace("gh release edit", "gh release delete"))
            with self.assertRaisesRegex(ValueError, "signing/publication"):
                assert_current_recipe(source, current, "baseline", self.ndk)
            workflow.write_text(original)
            worker = current / ".github/workflows/cores-build-shard.yml"
            worker_original = worker.read_text()
            worker.write_text(worker_original.replace("max-parallel: 10", "max-parallel: 20"))
            with self.assertRaisesRegex(ValueError, "trust/planning"):
                assert_current_recipe(source, current, "baseline", self.ndk)
            worker.write_text(worker_original)
            snapshot = current / "scripts/core_release_snapshot.py"
            snapshot_original = snapshot.read_text()
            snapshot.write_text(snapshot_original + "\n# changed publication gate\n")
            with self.assertRaisesRegex(ValueError, "trust/planning.*core_release_snapshot"):
                assert_current_recipe(source, current, "baseline", self.ndk)
            snapshot.write_text(snapshot_original)
            (current / "cores/signing-public.pem").write_text("different key")
            with self.assertRaisesRegex(ValueError, "trust/planning"):
                assert_current_recipe(source, current, "baseline", self.ndk)

    def test_only_all_profiles_has_automatic_core_trigger(self):
        root = Path(__file__).resolve().parents[1] / ".github/workflows"
        single = (root / "cores.yml").read_text()
        all_profiles = (root / "cores-all.yml").read_text()
        self.assertNotIn("\n  push:", single)
        # Catalog changes must build on PRs, but automatic publication stays on main.
        self.assertIn("\n  pull_request:\n    paths:\n      - cores/cores.json\n", single)
        publication = single.split("\n  publish:\n", 1)[1].split("\n    steps:", 1)[0]
        self.assertIn("github.ref == 'refs/heads/main'", publication)
        self.assertIn("needs.plan.outputs.publish == 'true'", publication)
        self.assertNotIn("pull_request", publication)
        self.assertIn("\n  push:", all_profiles)
        self.assertNotIn("\n  pull_request:", all_profiles)
        self.assertNotIn("mupen-validation", all_profiles)
        self.assertNotIn("cores: mupen64plus_next_gles3", all_profiles)
        self.assertIn("profile: [baseline, optimized, optimized-a57]", all_profiles)
        self.assertNotIn("github.event_name == 'push' &&", all_profiles)
        self.assertIn("release-plan/matrix.json", single)
        self.assertIn("release-plan/reuse.json", single)
        self.assertIn('--matrix-file "$EXPECTED_MATRIX"', single)
        self.assertIn('--records-file "$REUSE"', single)
        self.assertNotIn("if: needs.plan.outputs.count != '0' && !inputs.publish_experimental", single)
        self.assertNotIn("artifact_pattern", single)
        self.assertIn('gh run download "$GITHUB_RUN_ID" --repo "$GITHUB_REPOSITORY"', single)
        self.assertNotIn("format('candidate-{0}-*'", single)
        self.assertIn("force_rebuild: ${{ inputs.force_rebuild || false }}", all_profiles)
        self.assertFalse((root / "cores-experimental.yml").exists())

    def test_exact_artifact_download_batches(self):
        import os
        import subprocess
        import sys
        import textwrap

        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/cores.yml").read_text()
        block = workflow.split("      - name: Download exact planned core artifacts\n", 1)[1]
        script = textwrap.dedent(block.split("        run: |\n", 1)[1].split("\n      - name:", 1)[0])
        fake = """import json, os, pathlib, sys
args = sys.argv[1:]
assert args[:5] == ['run', 'download', '123', '--repo', 'owner/repo']
assert args[5] == '--dir'
dest = pathlib.Path(args[6])
names = args[8::2]
assert args[7::2] == ['--name'] * len(names)
assert 1 <= len(names) <= 32
with open('calls.jsonl', 'a') as f:
    f.write(json.dumps(names) + '\\n')
for name in names:
    if name == os.getenv('OMIT') or (name == os.getenv('MISS_ONCE') and len(names) > 1):
        continue
    folder = dest if len(names) == 1 else dest / name
    folder.mkdir(parents=True, exist_ok=True)
    (folder / 'build.json').write_text(name)
    (folder / (name + '_libretro_android.so')).write_bytes(b'core')
    (folder / 'source.tar.gz').write_bytes(b'source')
"""
        def run(names, count=None, omit="", miss_once="", success=True):
            with tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                (root / "release-plan").mkdir()
                (root / "release-plan/matrix.json").write_text(json.dumps({
                    "include": [{"artifact": name, "core": name} for name in names]}))
                gh = root / "gh"
                gh.write_text("#!" + sys.executable + "\n" + fake)
                gh.chmod(0o755)
                sleep = root / "sleep"
                sleep.write_text("#!/bin/sh\nexit 0\n")
                sleep.chmod(0o755)
                env = dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"],
                           COUNT=str(len(names) if count is None else count),
                           GITHUB_RUN_ID="123", GITHUB_REPOSITORY="owner/repo", OMIT=omit, MISS_ONCE=miss_once)
                result = subprocess.run(["bash", "-c", script], cwd=root, env=env,
                                        capture_output=True, text=True, timeout=60)
                if not success:
                    self.assertNotEqual(result.returncode, 0)
                    return
                self.assertEqual(result.returncode, 0, result.stderr)
                batches = [json.loads(line) for line in (root / "calls.jsonl").read_text().splitlines()]
                self.assertEqual([name for batch in batches for name in batch], names + ([miss_once] if miss_once else []))
                self.assertEqual(len(batches), (len(names) + 31) // 32 + bool(miss_once))
                for name in names:
                    self.assertEqual((root / "artifacts" / name / "build.json").read_text(), name)

        for count in (1, 32, 33, 257):
            with self.subTest(count=count):
                run([f"candidate-optimized-core_{i}-arm64-v8a" for i in range(count)])
        for names in ([], ["x", "x"], ["../x"], ["x\n"], ["x" * 256], [None]):
            with self.subTest(names=names):
                run(names, success=False)
        run(["x"], count=2, success=False)
        run(["x"], omit="x", success=False)
        run(["x", "y"], omit="y", success=False)
        run(["x", "y"], miss_once="y")

    def test_elf_program_header_bounds_and_congruence(self):
        from check_elf_pages import load_alignments
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "core.so"
            for elfclass, header_size, ph_size, code in ((2, 64, 56, "IIQQQQQQ"), (1, 52, 32, "IIIIIIII")):
                for endian, tag in (("<", 1), (">", 2)):
                    header = bytearray(header_size)
                    header[:7] = b"\x7fELF" + bytes((elfclass, tag, 1))
                    if elfclass == 2:
                        struct.pack_into(endian+"Q", header, 32, header_size)
                        struct.pack_into(endian+"HH", header, 54, ph_size, 1)
                        def entry(offset=0, address=0, filesz=32, memsz=32, align=16384):
                            return struct.pack(endian+code, 1, 5, offset, address, 0, filesz, memsz, align)
                    else:
                        struct.pack_into(endian+"I", header, 28, header_size)
                        struct.pack_into(endian+"HH", header, 42, ph_size, 1)
                        def entry(offset=0, address=0, filesz=32, memsz=32, align=16384):
                            return struct.pack(endian+code, 1, offset, address, 0, filesz, memsz, 5, align)
                    path.write_bytes(header + entry())
                    self.assertEqual(load_alignments(path), [16384])
                    for bad in (entry(address=4096), entry(align=24576), entry(filesz=4096, memsz=4096),
                                entry(filesz=32, memsz=16), entry()[:-1]):
                        path.write_bytes(header + bad)
                        with self.assertRaises(ValueError):
                            load_alignments(path)

    def test_publication_rechecks_downloaded_binary_and_report(self):
        from core_build_policy import REQUIRED_EXPORTS
        job = next(j for j in self.matrix["include"] if j["abi"] == "arm64-v8a")
        job = dict(job, fingerprint=fingerprint(job, self.ndk))
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            folder = directory / job["artifact"]
            folder.mkdir()
            binary = folder / (job["core"] + "_libretro_android.so")
            # Minimal synthetic ELF header with a 16 KiB PT_LOAD. Exports
            # and link evidence are normally supplied by the actual build.
            elf = bytearray(120)
            elf[:7] = b"\x7fELF\x02\x01\x01"
            struct.pack_into("<HHI", elf, 16, 3, 183, 1)
            struct.pack_into("<Q", elf, 32, 64)
            struct.pack_into("<HH", elf, 54, 56, 1)
            struct.pack_into("<I", elf, 64, 1)
            struct.pack_into("<QQQ", elf, 96, len(elf), len(elf), 16384)
            binary.write_bytes(elf)
            report = {k: job[k] for k in ("core", "abi", "commit", "profile", "fingerprint")}
            report.update(ndk=self.ndk, elf_class=64, elf_machine=183,
                          binary_sha256=hashlib.sha256(elf).hexdigest(),
                          binary_bytes=len(elf), export_count=len(REQUIRED_EXPORTS),
                          linked_compile_commands=1, unresolved_local_inputs=[], needed_libraries=["libc.so"])
            path = folder / "build.json"
            path.write_text(json.dumps(report))
            matrix = {"include": [job]}
            result = verify_build_artifacts(matrix, directory, self.ndk)
            self.assertEqual(result[job["artifact"]]["binary_sha256"], report["binary_sha256"])
            self.assertEqual(result[job["artifact"]]["report_json"].encode(), path.read_bytes())
            self.assertEqual(result[job["artifact"]]["build_report_sha256"], hashlib.sha256(path.read_bytes()).hexdigest())
            candidate = folder / "candidate.json"
            candidate.write_text(json.dumps({"publishable": False, "candidate": "melonds-vulkan-raster"}))
            with self.assertRaisesRegex(ValueError, "Unpublished GPU candidate"):
                verify_build_artifacts(matrix, directory, self.ndk)
            candidate.unlink()
            candidate.symlink_to(folder / "missing-candidate.json")
            with self.assertRaisesRegex(ValueError, "Unpublished GPU candidate"):
                verify_build_artifacts(matrix, directory, self.ndk)
            candidate.unlink()
            self.assertEqual(verify_build_artifacts(matrix, directory, self.ndk), result)
            with patch("core_build_policy.exports",return_value=set()), patch("core_build_policy.dynamic_dependencies",return_value=["libc.so"]):
                with self.assertRaisesRegex(ValueError,"export"):
                    verify_build_artifacts(matrix,directory,self.ndk,"nm","readelf")
            with patch("core_build_policy.exports",return_value=REQUIRED_EXPORTS), patch("core_build_policy.dynamic_dependencies",return_value=["libm.so"]):
                with self.assertRaisesRegex(ValueError,"dependency"):
                    verify_build_artifacts(matrix,directory,self.ndk,"nm","readelf")
            for changed in (dict(profile="optimized"), dict(fingerprint="0"*64),
                            dict(unresolved_local_inputs=["bad.o"]), dict(needed_libraries=["unknown.so"])):
                path.write_text(json.dumps({**report, **changed}))
                with self.assertRaises(ValueError):
                    verify_build_artifacts(matrix, directory, self.ndk)
            path.write_text(json.dumps(report))
            binary.write_bytes(elf + b"bad")
            with self.assertRaisesRegex(ValueError, "hash/size"):
                verify_build_artifacts(matrix, directory, self.ndk)
            binary.write_bytes(elf)
            path.unlink()
            with self.assertRaisesRegex(ValueError, "missing binary or build report"):
                verify_build_artifacts(matrix, directory, self.ndk)

    def test_public_optimized_artifacts_require_source_but_not_device_proof(self):
        from core_build_policy import REQUIRED_EXPORTS
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            for profile in ("optimized", "optimized-a57", "citra-arm64-jit", "yabause-arm64-jit"):
                core, abi = "mgba", "arm64-v8a"
                artifact = f"candidate-{profile}-{core}-{abi}"
                job = dict(core=core, abi=abi, profile=profile, artifact=artifact,
                           commit="1"*40, fingerprint="2"*64)
                folder = directory / artifact
                folder.mkdir()
                elf = bytearray(120)
                elf[:7] = b"\x7fELF\x02\x01\x01"
                struct.pack_into("<HHI", elf, 16, 3, 183, 1)
                struct.pack_into("<Q", elf, 32, 64)
                struct.pack_into("<HH", elf, 54, 56, 1)
                struct.pack_into("<I", elf, 64, 1)
                struct.pack_into("<QQQ", elf, 96, len(elf), len(elf), 16384)
                (folder / f"{core}_libretro_android.so").write_bytes(elf)
                source = folder / "source.tar.gz"
                source.write_bytes(b"fixture source")
                report = {k: job[k] for k in ("core", "abi", "commit", "profile", "fingerprint")}
                report.update(ndk=self.ndk, elf_class=64, elf_machine=183,
                              binary_sha256=hashlib.sha256(elf).hexdigest(),
                              binary_bytes=len(elf), export_count=len(REQUIRED_EXPORTS),
                              linked_compile_commands=1, unresolved_local_inputs=[], needed_libraries=["libc.so"],
                              source_size=source.stat().st_size,
                              source_sha256=hashlib.sha256(source.read_bytes()).hexdigest(),
                              source_license_files=["LICENSE"])
                (folder / "build.json").write_text(json.dumps(report))
                matrix = {"include": [job]}
                if profile.endswith("-jit"):
                    with self.assertRaisesRegex(ValueError, "JIT release"):
                        verify_build_artifacts(matrix, directory, self.ndk, require_source=True)
                else:
                    evidence = verify_build_artifacts(matrix, directory, self.ndk, require_source=True)
                    self.assertIsNone(evidence[artifact]["device_proof_sha256"])
                    source.unlink()
                    with self.assertRaisesRegex(ValueError, "source distribution"):
                        verify_build_artifacts(matrix, directory, self.ndk, require_source=True)

    def test_reuse_rejects_tampered_asset(self):
        record = {"tag": "cores-1", "entry": {"core": "mgba", "abi": "arm64-v8a",
                  "asset": "arm64-v8a--mgba_libretro_android.so.zip", "sha256": "0"*64, "size": 3}}
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            (directory / record["entry"]["asset"]).write_bytes(b"bad")
            with patch("core_release_incremental.gh"):
                with self.assertRaisesRegex(ValueError, "hash/size"):
                    stage_reuse("owner/repo", [record], directory)


if __name__ == "__main__":
    unittest.main()
