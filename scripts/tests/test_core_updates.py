import contextlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import types
import unittest
from unittest import mock

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import update_cores as updater

NEW = "b" * 40


class CoreUpdateTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="libretro-update-test-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        (self.root / "cores").mkdir()
        self.cores = self.root / "cores/cores.json"
        shutil.copyfile(updater.ROOT / "cores/cores.json", self.cores)

    def run_updater(self, mode, heads, compatible=lambda core, revision: True, selected="", pair_preflight=None,
                    build_validation=None):
        def head(repo, ref="HEAD"):
            return heads(repo, ref)
        with contextlib.ExitStack() as stack:
            stack.enter_context(mock.patch.object(updater, "ROOT", self.root))
            stack.enter_context(mock.patch.object(updater, "remote_head", side_effect=head))
            stack.enter_context(mock.patch.object(updater, "core_candidate_compatible", side_effect=compatible))
            stack.enter_context(mock.patch.object(updater, "preflight_melonds_pair", side_effect=pair_preflight))
            stack.enter_context(mock.patch.object(updater, "validate_core_builds", side_effect=build_validation))
            stack.enter_context(mock.patch.object(sys, "argv", ["updater", mode] + ([selected] if selected else [])))
            self.output = io.StringIO()
            stack.enter_context(contextlib.redirect_stdout(self.output))
            return updater.main()

    def test_native_build_failure_blocks_pin_write(self):
        original = self.cores.read_bytes()
        retained = next(core for core in json.loads(original)["cores"] if core["core"] == "sameboy")

        def heads(repo, ref="HEAD"):
            return retained["commit"] if repo == retained["repo"] else self.new_head(repo, ref)

        def fail_build(root, catalog, selected, full):
            self.assertEqual(root, self.root)
            self.assertFalse(full)
            self.assertEqual(selected, {"pcsx_rearmed"})
            core = next(core for core in catalog["cores"] if core["core"] == "pcsx_rearmed")
            self.assertEqual(core["commit"], NEW)
            raise ValueError("missing compiled acceleration evidence: gpu_acceleration")

        self.assertEqual(self.run_updater("--apply", heads, selected="pcsx_rearmed,sameboy",
                                          build_validation=fail_build), 1)
        self.assertEqual(self.cores.read_bytes(), original)

    def test_failed_core_does_not_block_or_discard_other_pins(self):
        before = {c["core"]: c["commit"] for c in json.loads(self.cores.read_text())["cores"]}
        calls = []

        def build(root, catalog, selected, full):
            # Earlier successes must already be on disk; siblings move together.
            on_disk = {c["core"]: c["commit"] for c in json.loads(self.cores.read_text())["cores"]}
            for done in calls:
                for name in done - {"pcsx_rearmed"}:
                    self.assertNotEqual(on_disk[name], before[name])
            for name in selected:
                self.assertEqual(on_disk[name], before[name])
            calls.append(set(selected))
            if "pcsx_rearmed" in selected:
                raise ValueError("compiler error")

        self.assertEqual(self.run_updater("--apply", self.new_head, selected="sameboy,pcsx_rearmed,vitaquake2",
                                          build_validation=build), 1)
        self.assertCountEqual(calls, [{"sameboy"}, {"pcsx_rearmed"},
            {"vitaquake2", "vitaquake2_rogue", "vitaquake2_xatrix", "vitaquake2_zaero"}])
        after = {c["core"]: c["commit"] for c in json.loads(self.cores.read_text())["cores"]}
        self.assertEqual({name for name in after if after[name] != before[name]}, set().union(*calls) - {"pcsx_rearmed"})
        self.assertIn("Native build failed (pins retained): pcsx_rearmed", self.output.getvalue())

    def test_unusable_toolchain_aborts_after_first_group(self):
        original = self.cores.read_bytes()
        build = mock.Mock(side_effect=updater.CoreToolchainError("no NDK"))
        with self.assertRaises(updater.CoreToolchainError):
            self.run_updater("--apply", self.new_head, selected="sameboy,pcsx_rearmed", build_validation=build)
        build.assert_called_once()
        self.assertEqual(self.cores.read_bytes(), original)

    def test_unchanged_pin_runs_source_audit_without_native_build(self):
        original = self.cores.read_bytes()
        core = next(core for core in json.loads(original)["cores"] if core["core"] == "pcsx_rearmed")
        validate = mock.Mock()
        self.assertEqual(self.run_updater("--apply", lambda repo, ref: core["commit"],
                                          selected="pcsx_rearmed", build_validation=validate), 0)
        validate.assert_not_called()
        self.assertIn("Pinned Libretro core source audit:", self.output.getvalue())
        self.assertEqual(self.cores.read_bytes(), original)

    @staticmethod
    def new_head(repo, ref="HEAD"):
        return "d"*40 if ref == "refs/heads/yabasanshiro" else NEW

    def test_build_sh_dispatches_independent_updaters(self):
        # Exercise the actual shell entrypoint with stub Python scripts:
        # no network, Gradle invocation or source checkout is needed.
        shutil.copyfile(updater.ROOT / "build.sh", self.root / "build.sh")
        scripts = self.root / "scripts"
        scripts.mkdir()
        for name in ("update_cores.py", "update_external_libraries.py", "update_maven_dependencies.py"):
            (scripts / name).write_text(
                "import json, sys; from pathlib import Path; print(json.dumps([Path(__file__).name, *sys.argv[1:]]))\n")
        cases = [
            (["cores-check"], ["update_cores.py", "--check"]),
            (["cores-audit"], ["update_cores.py", "--audit-pins"]),
            (["cores-audit", "melondsds,freeintv"], ["update_cores.py", "--audit-pins", "melondsds,freeintv"]),
            (["cores-update"], ["update_cores.py", "--apply"]),
            (["cores-update", "dolphin,prboom,freeintv"], ["update_cores.py", "--apply", "dolphin,prboom,freeintv"]),
            (["cores-update", "--full"], ["update_cores.py", "--apply", "--full"]),
            (["cores-update", "--full", "ppsspp"], ["update_cores.py", "--apply", "--full", "ppsspp"]),
            (["cores-update", "ppsspp,citra2018"], ["update_cores.py", "--apply", "ppsspp,citra2018"]),
            (["libs-check"], ["update_external_libraries.py", "--check"]),
            (["libs-update", "libretro"], ["update_external_libraries.py", "--apply", "--only", "libretro"]),
            (["deps-check", "media3"], ["update_maven_dependencies.py", "--check", "media3"]),
            (["deps-update"], ["update_maven_dependencies.py", "--apply", "--validate"]),
            (["update-deps", "media3"], ["update_maven_dependencies.py", "--apply", "--validate", "media3"]),
            (["libs-check", "cores"], ["update_cores.py", "--check"]),
            (["build-deps"], ["update_maven_dependencies.py", "--apply", "--validate"]),
            (["check-deps"], ["update_maven_dependencies.py", "--check"]),
            (["libs-update", "cores"], ["update_cores.py", "--apply"]),
        ]
        for argv, expected in cases:
            with self.subTest(argv=argv):
                result = subprocess.run(["bash", str(self.root / "build.sh"), *argv],
                                        text=True, capture_output=True, check=True)
                output = next(line for line in result.stdout.splitlines() if line.startswith("["))
                self.assertEqual(json.loads(output), expected)

    def test_pgo_cli_dispatch_is_artifact_only_and_requires_identity(self):
        shutil.copyfile(updater.ROOT / "build.sh", self.root / "build.sh")
        stub = self.root / "gh"
        stub.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
        stub.chmod(0o755)
        env = {**os.environ, "PATH": str(self.root) + os.pathsep + os.environ["PATH"]}
        def run(*args):
            return subprocess.run(["bash", str(self.root / "build.sh"), "cores", *args],
                                  env=env, text=True, capture_output=True)
        common = ("mgba", "--abis", "arm64-v8a")
        generation = run(*common, "--profile", "pgo-generate")
        self.assertEqual(generation.returncode, 0, generation.stderr)
        self.assertIn("profile=pgo-generate", generation.stdout)
        self.assertIn("publish=false", generation.stdout)
        use = run(*common, "--profile", "pgo-use", "--pgo-run-id", "123", "--pgo-sha256", "a"*64)
        self.assertEqual(use.returncode, 0, use.stderr)
        self.assertIn("pgo_run_id=123", use.stdout)
        self.assertIn("pgo_sha256="+"a"*64, use.stdout)
        for args in (("--profile", "pgo-generate"), (*common, "--profile", "pgo-use"),
                     (*common, "--profile", "pgo-generate", "--publish-experimental"),
                     (*common, "--profile", "optimized", "--pgo-run-id", "123")):
            self.assertNotEqual(run(*args).returncode, 0)

    def test_check_is_read_only(self):
        before = self.cores.read_bytes()
        self.assertEqual(self.run_updater("--check", self.new_head), 0)
        self.assertEqual(before, self.cores.read_bytes())

    def test_apply_moves_every_core_and_keeps_format(self):
        original = json.loads(self.cores.read_text())
        self.assertEqual(self.run_updater("--apply", self.new_head), 0)
        updated = json.loads(self.cores.read_text())
        for before, after in zip(original["cores"], updated["cores"]):
            expected = {**before, "commit": self.new_head(before["repo"], before.get("update_ref", "HEAD"))}
            if "melonds_engine" in before:
                engine = before["melonds_engine"]
                expected["melonds_engine"] = {**engine, "commit": self.new_head(engine["repo"], engine["update_ref"])}
            self.assertEqual(expected, after)
        self.assertEqual(self.cores.read_text(), json.dumps(updated, indent=2, ensure_ascii=False) + "\n")

    def test_unchanged_cores_are_not_rewritten(self):
        # A remote HEAD has one value per repository. Normalize the fixture
        # first: the production catalog may deliberately pin shared repos
        # to different revisions, which is not an unchanged-HEAD scenario.
        data = json.loads(self.cores.read_text())
        pins = {(c["repo"], c.get("update_ref", "HEAD")): c["commit"] for c in data["cores"]}
        self.cores.write_bytes(updater.render_cores(data, {
            c["core"]: pins[c["repo"], c.get("update_ref", "HEAD")] for c in data["cores"]
        }))
        for core in data["cores"]:
            if "melonds_engine" in core:
                engine = core["melonds_engine"]
                pins[engine["repo"], engine["update_ref"]] = engine["commit"]
        before = self.cores.read_bytes()
        self.assertEqual(self.run_updater("--apply", lambda repo, ref="HEAD": pins[repo, ref]), 0)
        self.assertEqual(before, self.cores.read_bytes())
        self.assertIn("Pinned Libretro core source audit:", self.output.getvalue())

    def test_apply_blocks_catalog_write_when_retained_core_patch_fails(self):
        data = json.loads(self.cores.read_text())
        core = next(c for c in data["cores"] if c["core"] == "snes9x2010")
        before = self.cores.read_bytes()

        def heads(repo, ref="HEAD"):
            return core["commit"] if repo == core["repo"] else self.new_head(repo, ref)

        self.assertEqual(self.run_updater("--apply", heads,
            compatible=lambda entry, revision: entry["core"] != core["core"],
            selected="snes9x2010,sameboy"), 1)
        self.assertEqual(before, self.cores.read_bytes())
        self.assertIn("Retained core source audit failed", self.output.getvalue())

    def test_melonds_engine_only_update_and_pair_rollback(self):
        original = json.loads(self.cores.read_text())
        ds = next(c for c in original["cores"] if c["core"] == "melondsds")
        engine = ds["melonds_engine"]
        def engine_only(repo, ref="HEAD"):
            if repo == engine["repo"]:
                self.assertEqual(ref, engine["update_ref"])
                return NEW
            self.assertEqual(repo, ds["repo"])
            return ds["commit"]
        pair = mock.Mock()
        self.assertEqual(self.run_updater("--check", engine_only, selected="melondsds", pair_preflight=pair), 0)
        pair.assert_called_once_with(ds, ds["commit"], NEW)
        self.assertEqual(json.loads(self.cores.read_text()), original)
        validate = mock.Mock()
        self.assertEqual(self.run_updater("--apply", engine_only, selected="melondsds",
                                          build_validation=validate), 0)
        expected = json.loads(json.dumps(original))
        next(c for c in expected["cores"] if c["core"] == "melondsds")["melonds_engine"]["commit"] = NEW
        validate.assert_called_once_with(self.root, expected, {"melondsds"}, full=False)
        self.assertEqual(json.loads(self.cores.read_text()), expected)
        self.cores.write_text(json.dumps(original))

        def candidate_pair_drift(_core, wrapper_revision, engine_revision):
            if (wrapper_revision, engine_revision) != (ds["commit"], engine["commit"]):
                raise ValueError("candidate pair drift")

        self.assertEqual(self.run_updater("--apply", engine_only, selected="melondsds",
                                         pair_preflight=candidate_pair_drift), 0)
        self.assertEqual(json.loads(self.cores.read_text()), original)
        self.assertIn("0 compatible core updates, 1 blocked, 0 unavailable, 0 current", self.output.getvalue())
        self.assertIn("Manual review required (pins retained): melondsds", self.output.getvalue())
        self.assertEqual(self.run_updater("--apply", self.new_head, selected="melondsds",
                                         pair_preflight=candidate_pair_drift), 0)
        self.assertEqual(json.loads(self.cores.read_text()), original)
        def unavailable(repo, ref="HEAD"):
            if repo == engine["repo"]:
                raise RuntimeError("unavailable")
            return NEW
        self.assertEqual(self.run_updater("--apply", unavailable, selected="melondsds"), 1)
        self.assertEqual(json.loads(self.cores.read_text()), original)
        skipped = mock.Mock()
        self.assertEqual(self.run_updater("--apply", self.new_head,
            compatible=lambda core, rev: rev != NEW,
            selected="melondsds", pair_preflight=skipped), 0)
        skipped.assert_called_once_with(ds, ds["commit"], engine["commit"])
        self.assertEqual(json.loads(self.cores.read_text()), original)
        def wrapper_unavailable(repo, ref="HEAD"):
            if repo == ds["repo"]:
                raise RuntimeError("wrapper unavailable")
            return NEW
        skipped.reset_mock()
        self.assertEqual(self.run_updater("--apply", wrapper_unavailable,
            selected="melondsds", pair_preflight=skipped), 1)
        skipped.assert_called_once_with(ds, ds["commit"], engine["commit"])
        self.assertEqual(json.loads(self.cores.read_text()), original)

    def test_shared_repository_resolved_once(self):
        cores = [
            {"core": "first", "repo": "https://github.com/a/shared", "commit": "a" * 40},
            {"core": "second", "repo": "https://github.com/a/shared", "commit": "c" * 40},
        ]
        with mock.patch.object(updater, "remote_head", return_value=NEW) as head:
            self.assertEqual(updater.cores_latest(cores), {"first": "a" * 40, "second": "c" * 40})
            head.assert_called_once_with(cores[0]["repo"])

    def test_incompatible_shared_candidate_preserves_all_variants(self):
        cores = [
            {"core": "first", "repo": "https://github.com/a/shared", "commit": "a" * 40},
            {"core": "second", "repo": "https://github.com/a/shared", "commit": "a" * 40},
            {"core": "other", "repo": "https://github.com/a/other", "commit": "c" * 40},
        ]
        with mock.patch.object(updater, "remote_head", return_value=NEW), mock.patch.object(
                updater, "core_candidate_compatible", side_effect=lambda core, rev: core["core"] != "second"):
            self.assertEqual(updater.cores_latest(cores),
                             {"first": "a"*40, "second": "a"*40, "other": NEW})

    def test_native_jit_candidates_require_production_patch_preflight(self):
        for core in ("citra2018", "yabause"):
            candidate = {"core": core, "commit": "a"*40}
            with mock.patch.object(updater, "preflight_jit_core") as preflight:
                self.assertTrue(updater.core_candidate_compatible(candidate, NEW))
                preflight.assert_called_once_with(candidate, NEW)
            with mock.patch.object(updater, "preflight_jit_core", side_effect=ValueError("changed anchor")):
                self.assertFalse(updater.core_candidate_compatible(candidate, NEW))

    def test_missing_native_jit_patcher_retains_pin_without_blocking_others(self):
        for name, module in (("citra2018", "core_citra_arm64"), ("yabause", "core_yabause_arm64")):
            core = {"core": name, "repo": "https://github.com/a/b", "commit": "a"*40}
            with self.subTest(core=name), mock.patch.dict(sys.modules, {module: None}), mock.patch(
                    "subprocess.check_output") as checkout:
                self.assertFalse(updater.core_candidate_compatible(core, NEW))
                checkout.assert_not_called()

    def test_jit_preflight_loads_only_requested_patcher_and_skips_unavailable_hotpaths(self):
        for name, module, other in (("citra2018", "core_citra_arm64", "core_yabause_arm64"),
                                    ("yabause", "core_yabause_arm64", "core_citra_arm64")):
            core = {"core": name, "repo": "https://github.com/a/b", "commit": "a"*40, "jni": "."}
            fake = types.ModuleType(module)
            fake.prepare = mock.Mock()
            with self.subTest(core=name), mock.patch.dict(sys.modules, {module: fake, other: None}), mock.patch(
                    "subprocess.check_output", side_effect=["", "", "", "", NEW, "", "", ""]), mock.patch(
                    "core_hotpath_patches.SUPPORTED", set()), mock.patch(
                    "core_hotpath_patches.prepare_hotpaths") as hotpaths, mock.patch(
                    "core_build_policy.prepare_cmake") as cmake, mock.patch(
                    "core_build_policy.prepare_ndk") as ndk, mock.patch(
                    "core_build_policy.ndk_flags") as ndk_flags, mock.patch.object(
                    updater, "public_profiles", return_value=["baseline"]), mock.patch.object(
                    updater, "prepare_public_source") as public_source:
                self.assertTrue(updater.core_candidate_compatible(core, NEW))
                public_source.assert_called_once_with(mock.ANY, core, "baseline")
                fake.prepare.assert_called_once()
                hotpaths.assert_not_called()
                if name == "citra2018":
                    cmake.assert_called_once_with(mock.ANY, name, "citra-arm64-jit")
                else:
                    cmake.assert_not_called()
                    ndk.assert_called_once_with(mock.ANY, name, "yabause-arm64-jit")
                    ndk_flags.assert_called_once_with(mock.ANY, "yabause-arm64-jit", "")

    def test_selected_core_updates_only_its_source_group(self):
        before = json.loads(self.cores.read_text())
        self.assertEqual(self.run_updater("--apply", self.new_head, selected="vice_x64"), 0)
        after = json.loads(self.cores.read_text())
        for old, new in zip(before["cores"], after["cores"]):
            self.assertEqual(new["commit"], NEW if old["core"].startswith("vice_") else old["commit"])

    def test_branch_specific_updates(self):
        cores = [
            {"core": "yabause", "repo": "https://github.com/libretro/yabause", "commit": "a"*40,
             "update_ref": "refs/heads/master"},
            {"core": "yabasanshiro", "repo": "https://github.com/libretro/yabause", "commit": "c"*40,
             "update_ref": "refs/heads/yabasanshiro"},
        ]
        with mock.patch.object(updater, "remote_head", side_effect=self.new_head) as head, \
                mock.patch.object(updater, "core_candidate_compatible", return_value=True):
            self.assertEqual(updater.cores_latest(cores), {"yabause": NEW, "yabasanshiro": "d"*40})
            self.assertEqual(head.call_count, 2)

    def test_invalid_catalog_fails_before_network(self):
        from copy import deepcopy
        original = json.loads(self.cores.read_text())
        for fields in ({"repo": "file:///tmp/evil"}, {"update_ref": "refs/heads/a..b"},
                       {"commit": "HEAD"}, {"abis": ["invalid"]}, {"build": "unknown"}):
            catalog = deepcopy(original)
            catalog["cores"][-1].update(fields)
            self.cores.write_text(json.dumps(catalog))
            with mock.patch.object(updater, "ROOT", self.root), mock.patch.object(
                    updater, "remote_head") as remote, mock.patch.object(
                    sys, "argv", ["updater", "--check", original["cores"][0]["core"]]):
                with self.assertRaises(ValueError):
                    updater.main()
                remote.assert_not_called()

    def test_blocked_candidates_are_reported_separately(self):
        cores = [{"core": "first", "repo": "https://github.com/a/b", "commit": "a"*40}]
        withheld = {}
        with mock.patch.object(updater, "remote_head", return_value=NEW), mock.patch.object(
                updater, "core_candidate_compatible", return_value=False):
            self.assertEqual(updater.cores_latest(cores, withheld), {"first": "a"*40})
        self.assertEqual(withheld, {"first": NEW})

    def test_build_system_preflight_runs_production_helpers(self):
        for name, jni, required, helper in (
                ("mupen64plus_next_gles3", "libretro", {"libretro/jni/Android.mk", "libretro-common/libco/amd64.c", "mupen64plus-video-paraLLEl/rdp.cpp"}, "prepare_ndk"),
                ("snes9x2010", ".", {"jni/Android.mk", "build/Makefile.common"}, "prepare_ndk"),
                ("swanstation", ".", {"CMakeLists.txt"}, "prepare_cmake"),
                ("melondsds", ".", {"src/libretro/render/software.cpp", "src/libretro/render/software.hpp"}, "prepare_cmake"),
                ("noods", "src/libretro", {"src/libretro/libretro.cpp"}, "prepare_ndk")):
            core = {"core": name, "jni": jni, "repo": "https://github.com/a/b", "commit": "a"*40}
            with mock.patch.object(updater, "get_bytes", return_value=b"source") as fetch, mock.patch(
                    "core_hotpath_patches.prepare_hotpaths") as hotpaths, mock.patch(
                    "core_build_policy."+helper, side_effect=ValueError("incompatible build recipe")) as prepare:
                self.assertFalse(updater.core_candidate_compatible(core, NEW))
                self.assertTrue(required <= {call.args[0].split(NEW+"/", 1)[1] for call in fetch.call_args_list})
                prepare.assert_called_once()
                hotpaths.assert_called_once()

    def test_threaded_snes_preflight_validates_hotpaths_and_threaded_build(self):
        from core_hotpath_remaining import PATCHES
        core = {"core": "snes9x2010", "jni": ".", "repo": "https://github.com/a/b", "commit": "a"*40}
        required = {path for path, _, _ in PATCHES["snes9x2010"]}
        required.update({"jni/Android.mk", "build/Makefile.common"})
        with mock.patch.object(updater, "get_bytes", return_value=b"source") as fetch, mock.patch(
                "core_hotpath_patches.prepare_hotpaths") as hotpaths, mock.patch(
                "core_build_policy.prepare_ndk") as prepare:
            self.assertTrue(updater.core_candidate_compatible(core, NEW))
            hotpaths.assert_called_once()
            self.assertEqual(hotpaths.call_args.args[1], "snes9x2010")
            self.assertEqual({call.args[0].split(NEW+"/", 1)[1] for call in fetch.call_args_list}, required)
            prepare.assert_called_once()


    def test_snes9x2010_checks_real_threading_and_hotpath_recipes(self):
        from core_hotpath_remaining import PATCHES
        core = {"core": "snes9x2010", "jni": ".", "repo": "https://github.com/a/b", "commit": "a"*40}
        sources = {
            "jni/Android.mk": b"include $(CORE_DIR)/build/Makefile.common\nLOCAL_CFLAGS := $(COREFLAGS)\n",
            "build/Makefile.common": b"ifneq ($(HAVE_THREADS),0)\nrthreads/retro_eventcount.c rthreads/rthreads.c\nendif\n",
        }
        for path, old, _ in PATCHES["snes9x2010"]:
            sources[path] = sources.get(path, b"") + old.encode()
        def fetch(url):
            return sources[url.split(NEW + "/", 1)[1]]
        with mock.patch.object(updater, "get_bytes", side_effect=fetch) as get:
            self.assertTrue(updater.core_candidate_compatible(core, NEW))
            self.assertEqual({call.args[0].split(NEW+"/", 1)[1] for call in get.call_args_list}, set(sources))
            sources["build/Makefile.common"] = b"changed recipe"
            self.assertFalse(updater.core_candidate_compatible(core, NEW))

    def test_unpatched_core_has_no_artificial_patch_preflight(self):
        for name in ("unpatched_fixture",):
            core = {"core": name, "jni": ".", "repo": "https://github.com/a/b", "commit": "a"*40}
            with mock.patch.object(updater, "get_bytes") as fetch:
                self.assertTrue(updater.core_candidate_compatible(core, NEW))
                fetch.assert_not_called()

    def test_new_core_updates_validate_real_patch_and_android_recipe(self):
        from core_hotpath_remaining import PATCHES
        from core_vulkan_frame_contract import (CORE_SOURCES, SOFTWARE_CORE_PATCHES,
                                                VITAQUAKE2_FRAME_PATCHES, VITAQUAKE2_GLES_PATCHES,
                                                VITAQUAKE2_GENERATED, TYRQUAKE_ANDROID_PATCHES,
                                                FREEINTV_CLEAR_OLD, FREEINTV_PRESENT_OLD)
        catalog = json.loads(self.cores.read_text())
        for name in ("prboom", "tyrquake", "vitaquake2", "pokemini", "freeintv", "virtualjaguar", "opera"):
            core = next(c for c in catalog["cores"] if c["core"] == name)
            sources = {"jni/Android.mk": b"include $(BUILD_SHARED_LIBRARY)",
                       "jni/Application.mk": b"APP_ABI := all"}
            for path, old, _ in PATCHES[name]:
                sources[path] = sources.get(path, b"") + old.encode() + b"\n"
            # Probe an actual replacement anchor in every hotpath source TU,
            # including Opera's separately appended NEON scanline recipe.
            drift = list({path: old for path, old, new in PATCHES[name] if old != new}.items())
            if name in SOFTWARE_CORE_PATCHES:
                path, = CORE_SOURCES[name]
                for old, _ in SOFTWARE_CORE_PATCHES[name]:
                    sources[path] = sources.get(path, b"") + old.encode() + b"\n"
                drift.append((path, SOFTWARE_CORE_PATCHES[name][-1][0]))
            elif name == "tyrquake":
                # Keep independent upstream anchor fixtures for every lifecycle
                # translation unit. Neither a mere source-path mock nor a
                # successful framebuffer patch checks the fatal/quit recipe.
                anchors = json.loads((Path(__file__).parent / "fixtures/tyrquake_update_anchors.json").read_text())
                for path, fragments in anchors.items():
                    sources[path] = sources.get(path, b"") + "\n".join(fragments).encode() + b"\n"
                    drift.extend((path, old) for old in fragments)
                sources["jni/Android.mk"] = "\n".join(old for old, _ in TYRQUAKE_ANDROID_PATCHES).encode()
                drift.extend(("jni/Android.mk", old) for old, _ in TYRQUAKE_ANDROID_PATCHES)
                sources["common/zone.c"] = (b'Sys_Error("fixture");\n' * 38 +
                                            b'Sys_Error ("fixture");\n')
                drift.extend(("common/zone.c", old) for old in ("Sys_Error(", "Sys_Error ("))
                for prefix, count in (("      ", 3), ("\t", 1)):
                    marker = prefix + 'Sys_Error("%s: bad coordinates", __func__);'
                    sources["common/draw.c"] += (marker.encode() + b"\n") * count
                    drift.append(("common/draw.c", marker))
            elif name == "vitaquake2":
                for path, changes in VITAQUAKE2_FRAME_PATCHES.items():
                    sources[path] = sources.get(path, b"") + "\n".join(old for old, _ in changes).encode()
                    drift.append((path, changes[-1][0]))
                for path, changes in VITAQUAKE2_GLES_PATCHES.items():
                    # Anchors already produced or kept by the framebuffer recipe appear once only.
                    present = "\n".join(new for _, new in VITAQUAKE2_FRAME_PATCHES.get(path, ()))
                    olds = [old for old, _ in changes if old not in present]
                    sources[path] = b"" if path == "jni/Android.mk" else sources.get(path, b"") + b"\n"
                    sources[path] += "\n".join(olds).encode()
                    drift.append((path, olds[-1]))
                sources["libretro/libretro.c"] += (
                    b"\n#define GL_FUNCS_NUM 44\n\ntypedef struct api_entry{\n   void *ptr;\n} api_entry;\n\n"
                    b"api_entry funcs[GL_FUNCS_NUM];\nstatic bool initialize_gl()\n{\n   return true;\n}\n")
            elif name == "freeintv":
                path = "src/libretro.c"
                scale = [(old, new) for relative, old, new in PATCHES[name]
                         if relative == path and "ambient_freeintv_scale2x" in new]
                self.assertEqual(len(scale), 2)
                header, game_screen = [old for old, _ in scale]
                # Compose the real header and game-screen loop in the same
                # function. The loop accounts for two of 19 workspace writes.
                fixture = (header + "\r\n{\r\n    unsigned int* multi_buffer;\r\n" +
                           FREEINTV_CLEAR_OLD + game_screen +
                           "    multi_buffer[y * WORKSPACE_WIDTH + x] = 0;\r\n" * 17 +
                           "if (y >= WORKSPACE_HEIGHT) continue;\r\n"
                           "                for (x = h->x\r\n}\r\n" + FREEINTV_PRESENT_OLD)
                self.assertEqual(sources[path].count(header.encode()), 1)
                self.assertEqual(sources[path].count(game_screen.encode()), 1)
                sources[path] = sources[path].replace(game_screen.encode(), b"", 1)
                sources[path] = sources[path].replace(header.encode(), fixture.encode(), 1)
                drift.extend((path, anchor) for anchor in (header, game_screen, FREEINTV_PRESENT_OLD))
            # The real build-policy and framebuffer patchers run sequentially
            # on these fixtures, just like the optimized Android build.
            generated = VITAQUAKE2_GENERATED if name == "vitaquake2" else set()
            self.assertTrue(CORE_SOURCES.get(name, set()) - generated <= sources.keys())
            def fetch(url):
                path = url.split(NEW + "/", 1)[1]
                if path not in sources:
                    raise OSError(f"missing upstream source: {path}")
                return sources[path]
            with self.subTest(core=name), mock.patch.object(updater, "get_bytes", side_effect=fetch) as get:
                self.assertTrue(updater.core_candidate_compatible(core, NEW))
                self.assertEqual({call.args[0].split(NEW + "/", 1)[1] for call in get.call_args_list},
                                 set(sources))
                for path, old in drift:
                    original = sources[path]
                    sources[path] = original.replace(old.encode(), b"changed renderer anchor")
                    self.assertFalse(updater.core_candidate_compatible(core, NEW))
                    sources[path] = original
                if name == "tyrquake":
                    for path in CORE_SOURCES[name]:
                        with self.subTest(missing=path):
                            original = sources.pop(path)
                            try:
                                self.assertFalse(updater.core_candidate_compatible(core, NEW))
                            finally:
                                sources[path] = original
                sources["jni/Android.mk"] = b""
                self.assertFalse(updater.core_candidate_compatible(core, NEW))
                with mock.patch.object(updater, "get_bytes", side_effect=OSError("missing Android recipe")):
                    self.assertFalse(updater.core_candidate_compatible(core, NEW))

    def test_engine_shutdown_updates_require_all_lifecycle_sources(self):
        from core_hotpath_remaining import PATCHES
        from core_vulkan_frame_contract import CORE_SOURCES
        catalog = {c["core"]: c for c in json.loads(self.cores.read_text())["cores"]}
        fixtures = json.loads((Path(__file__).parent / "fixtures/engine_lifecycle_anchors.json").read_text())
        for name, anchors in fixtures.items():
            core = catalog[name]
            jni = Path(core["jni"]) / "jni"
            sources = {(jni / "Android.mk").as_posix(): b"include $(BUILD_SHARED_LIBRARY)"}
            if name == "openlara":
                sources[(jni / "Application.mk").as_posix()] = b"APP_ABI := all\nAPP_PLATFORM := android-18\n"
            for path, old, _ in PATCHES[name]:
                sources[path] = sources.get(path, b"") + old.encode() + b"\n"
            for path, fragments in anchors.items():
                sources[path] = sources.get(path, b"") + "\n".join(fragments).encode() + b"\n"
            self.assertEqual(set(anchors), CORE_SOURCES[name])
            def fetch(url):
                path = url.split(NEW + "/", 1)[1]
                if path not in sources:
                    raise OSError("missing " + path)
                return sources[path]
            with self.subTest(core=name), mock.patch.object(updater, "get_bytes", side_effect=fetch) as get:
                self.assertTrue(updater.core_candidate_compatible(core, NEW))
                self.assertEqual({call.args[0].split(NEW + "/", 1)[1] for call in get.call_args_list}, set(sources))
                for path, fragments in anchors.items():
                    original = sources[path]
                    for old in fragments:
                        sources[path] = original.replace(old.encode(), b"changed lifecycle anchor")
                        self.assertFalse(updater.core_candidate_compatible(core, NEW), path)
                    del sources[path]
                    self.assertFalse(updater.core_candidate_compatible(core, NEW), path)
                    sources[path] = original

    def test_vulkan_update_preflight_uses_production_contract_files(self):
        from core_vulkan_frame_contract import CORE_SOURCES, VITAQUAKE2_GENERATED
        catalog = json.loads(self.cores.read_text())
        for name, paths in CORE_SOURCES.items():
            core = next(c for c in catalog["cores"] if c["core"] == name)
            helper = "prepare_ndk" if core["build"] == "ndk" else "prepare_cmake"
            with self.subTest(core=name), mock.patch.object(updater, "get_bytes", return_value=b"source") as get, \
                    mock.patch("core_hotpath_patches.prepare_hotpaths"), \
                    mock.patch("core_build_policy." + helper, side_effect=ValueError("Vulkan anchor drift")) as prepare:
                self.assertFalse(updater.core_candidate_compatible(core, NEW))
                upstream = paths - VITAQUAKE2_GENERATED if name.startswith("vitaquake2") else paths
                self.assertTrue(upstream <= {call.args[0].split(NEW + "/", 1)[1] for call in get.call_args_list})
                # A file the recipe adds itself must never be requested from upstream.
                self.assertFalse(VITAQUAKE2_GENERATED & {call.args[0].split(NEW + "/", 1)[1] for call in get.call_args_list})
                prepare.assert_called_once()

    def test_second_cohort_requires_complete_android_recipe_at_catalog_root(self):
        from core_hotpath_remaining import PATCHES
        from core_vulkan_frame_contract import CORE_SOURCES
        catalog = {c["core"]: c for c in json.loads(self.cores.read_text())["cores"]}
        for name, jni, repo in (("vecx", ".", "libretro/libretro-vecx"),
                                ("o2em", ".", "libretro/libretro-o2em"),
                                ("gearcoleco", "platforms/libretro", "drhelius/Gearcoleco")):
            core = catalog[name]
            self.assertEqual(core["jni"], jni)
            self.assertEqual(core["repo"], "https://github.com/" + repo)
            root = Path(jni)
            build_paths = {(root / "jni/Android.mk").as_posix(),
                           (root / "jni/Application.mk").as_posix(),
                           (root / "Makefile.common").as_posix()}
            sources = dict.fromkeys(build_paths | CORE_SOURCES.get(name, set()), b"source")
            changes = PATCHES[name]
            drift = []
            for index, (path, old, new) in enumerate(changes):
                # Gearcoleco's palette prefix is part of the longer overscan
                # anchor; its IsReady() call is produced by a preceding patch.
                # Neither is a second independent upstream fragment.
                if name == "gearcoleco" and (
                        any(other_path == path and old != other_old and old in other_old
                            for other_path, other_old, _ in changes)
                        or any(previous_path == path and old in previous_new
                               for previous_path, _, previous_new in changes[:index])):
                    continue
                sources[path] = sources.get(path, b"") + old.encode() + b"\n"
                if old != new:
                    drift.append((path, old))
            # Every independent source anchor matters; several mandatory
            # O2EM compatibility fixes share one translation unit.
            self.assertTrue(drift)
            def fetch(url):
                path = url.split(NEW + "/", 1)[1]
                if path not in sources:
                    raise OSError("missing " + path)
                return sources[path]
            # Real hotpath and NDK policy; future frame contracts have
            # their own standalone fixtures and registry coverage.
            with self.subTest(core=name), mock.patch.object(updater, "get_bytes", side_effect=fetch) as get, \
                    mock.patch("core_build_policy.prepare_vulkan_frame_contract") as prepare:
                self.assertTrue(updater.core_candidate_compatible(core, NEW))
                self.assertEqual({call.args[0].split(NEW + "/", 1)[1] for call in get.call_args_list},
                                 set(sources))
                self.assertEqual(prepare.call_args.args[1], name)
                if jni != ".":
                    self.assertEqual(prepare.call_args.args[0].parts[-len(root.parts):], root.parts)
                for path, old in drift:
                    original = sources[path]
                    sources[path] = original.replace(old.encode(), b"changed hotpath anchor")
                    self.assertFalse(updater.core_candidate_compatible(core, NEW))
                    sources[path] = original
                for missing in build_paths:
                    old = sources.pop(missing)
                    self.assertFalse(updater.core_candidate_compatible(core, NEW))
                    sources[missing] = old

    def test_future_catalog_core_runs_production_build_preflight(self):
        from core_vulkan_frame_contract import CORE_SOURCES
        for kind, jni, entrypoint, helper in (
                ("ndk", "port", "port/jni/Android.mk", "prepare_ndk"),
                ("cmake", ".", "CMakeLists.txt", "prepare_cmake")):
            core = {"core": "future_core", "build": kind, "jni": jni,
                    "repo": "https://github.com/a/b", "commit": "a"*40}
            with self.subTest(kind=kind), mock.patch.dict(CORE_SOURCES, {"future_core": {"renderer.cpp"}}), \
                    mock.patch.object(updater, "get_bytes", return_value=b"source") as get, \
                    mock.patch("core_build_policy." + helper, side_effect=ValueError("new renderer anchor drift")) as prepare:
                self.assertFalse(updater.core_candidate_compatible(core, NEW))
                self.assertEqual({call.args[0].split(NEW + "/", 1)[1] for call in get.call_args_list},
                                 {entrypoint, "renderer.cpp"})
                prepare.assert_called_once()
                self.assertEqual(prepare.call_args.args[1:], ("future_core", "optimized"))
                prepare.side_effect = None
                self.assertTrue(updater.core_candidate_compatible(core, NEW))

    def test_non_table_graphics_preflight_uses_link_evidence(self):
        from core_hotpath_patches import patched_sources
        catalog = {c["core"]: c for c in json.loads(self.cores.read_text())["cores"]}
        for name, graphics in (("mednafen_ngp", "mednafen/ngp/gfx.c"),
                               ("mednafen_vb", "mednafen/vb/vip.c"),
                               ("mednafen_wswan", "mednafen/wswan/tcache.c"),
                               ("mednafen_wswan", "mednafen/wswan/gfx.c"),
                               ("mednafen_lynx", "mednafen/lynx/mikie.cpp"),
                               ("mednafen_lynx", "mednafen/lynx/susie.cpp"),
                               ("mednafen_supergrafx", "mednafen/pce_fast/vdc.cpp"),
                               ("mednafen_supergrafx", "mednafen/pce_fast/vpc_mix_inner.inc"),
                               ("mednafen_pce_fast", "mednafen/pce_fast/vdc.c"),
                               ("mesen", "Core/DefaultVideoFilter.cpp")):
            core = catalog[name]
            required = patched_sources(name, "arm64-v8a", "optimized")
            self.assertIn(graphics, required)
            entrypoint = (Path(core["jni"]) / "jni/Android.mk").as_posix()
            sources = dict.fromkeys(required | {entrypoint}, b"fixture")
            def fetch(url):
                path = url.split(NEW + "/", 1)[1]
                if path not in sources:
                    raise OSError("missing source: " + path)
                return sources[path]
            def patch_sources(root, candidate):
                self.assertEqual(candidate, name)
                self.assertTrue(all((root / path).is_file() for path in required))
            with self.subTest(core=name), mock.patch.object(updater, "get_bytes", side_effect=fetch) as get, \
                    mock.patch("core_hotpath_patches.prepare_hotpaths", side_effect=patch_sources) as hotpaths, \
                    mock.patch("core_build_policy.prepare_ndk") as prepare:
                self.assertTrue(updater.core_candidate_compatible(core, NEW))
                self.assertEqual({call.args[0].split(NEW + "/", 1)[1] for call in get.call_args_list}, set(sources))
                profiles = ["optimized", "baseline", "optimized-a57"] if "arm64-v8a" in core.get("abis", ["arm64-v8a"]) else ["optimized", "baseline"]
                self.assertEqual(hotpaths.call_count, len(profiles) - 1)
                self.assertEqual([call.args[2] for call in prepare.call_args_list], profiles)
                del sources[graphics]
                self.assertFalse(updater.core_candidate_compatible(core, NEW))
                self.assertEqual(hotpaths.call_count, len(profiles) - 1)
                self.assertEqual(prepare.call_count, len(profiles))

    def test_public_default_frame_preflight_uses_pristine_sources(self):
        catalog = {c["core"]: c for c in json.loads(self.cores.read_text())["cores"]}
        for name, helper, relative in (
                ("mgba", "prepare_cmake", "src/platform/libretro/libretro.c"),
                ("pokemini", "prepare_ndk", "libretro/libretro.c")):
            core = catalog[name]
            for baseline_drift in (False, True):
                with self.subTest(core=name, baseline_drift=baseline_drift):
                    profiles = []

                    def optional_hotpaths(root, candidate):
                        self.assertEqual(candidate, name)
                        path = root / relative
                        self.assertEqual(path.read_bytes(), b"original")
                        path.write_bytes(b"optimized")

                    def compatibility(root, candidate, replace, *, compatibility_only):
                        self.assertEqual(candidate, name)
                        self.assertTrue(compatibility_only)
                        path = root / relative
                        self.assertEqual(path.read_bytes(), b"original")
                        path.write_bytes(b"compatible")

                    def build(root, candidate, profile):
                        self.assertEqual(candidate, name)
                        profiles.append(profile)
                        path = root / relative
                        expected = (b"optimized" if profile != "baseline" else
                                    b"compatible" if name == "pokemini" else b"original")
                        self.assertEqual(path.read_bytes(), expected)
                        if profile == "baseline" and baseline_drift:
                            raise ValueError("Default-only frame contract drift")

                    with mock.patch.object(updater, "get_bytes", return_value=b"original") as fetch, \
                            mock.patch("core_hotpath_patches.prepare_hotpaths", side_effect=optional_hotpaths), \
                            mock.patch("core_build_policy.prepare_remaining", side_effect=compatibility) as compat, \
                            mock.patch("core_build_policy." + helper, side_effect=build):
                        self.assertEqual(updater.core_candidate_compatible(core, NEW), not baseline_drift)
                        self.assertEqual(profiles, ["optimized", "baseline"] +
                                         ([] if baseline_drift else ["optimized-a57"]))
                        self.assertEqual(compat.call_count, int(name == "pokemini"))
                        urls = [call.args[0] for call in fetch.call_args_list]
                        self.assertEqual(len(urls), len(set(urls)))

    def test_candidate_anchor_preflight(self):
        from core_hotpath_remaining import PATCHES
        # Exercise every current PCSX source anchor, not a historic
        # single-patch recipe.
        sources = {}
        for path, old, _ in PATCHES["pcsx_rearmed"]:
            sources[path] = sources.get(path, b"") + old.encode() + b"\n"
        self.assertTrue(sources)
        core = {"core": "pcsx_rearmed", "repo": "https://github.com/a/b", "commit": "a"*40}
        def fetch_source(url):
            return sources[url.split(NEW + "/", 1)[1]]
        with mock.patch.object(updater, "get_bytes", side_effect=fetch_source) as fetch:
            self.assertTrue(updater.core_candidate_compatible(core, NEW))
            self.assertCountEqual([call.args[0] for call in fetch.call_args_list],
                                  [f"https://raw.githubusercontent.com/a/b/{NEW}/{path}"
                                   for path in sources])
            for path, old, new in PATCHES["pcsx_rearmed"]:
                if old == new:
                    continue
                original = sources[path]
                sources[path] = original.replace(old.encode(), b"incompatible")
                self.assertFalse(updater.core_candidate_compatible(core, NEW))
                sources[path] = original

    def test_unresolvable_core_retains_pin_and_updates_independent_sources(self):
        before = json.loads(self.cores.read_text())

        def head(repo, ref="HEAD"):
            if repo.endswith("/snes9x"):
                raise RuntimeError("Could not resolve HEAD")
            return NEW

        self.assertEqual(self.run_updater("--apply", head), 1)
        after = json.loads(self.cores.read_text())
        for old, new in zip(before["cores"], after["cores"]):
            self.assertEqual(new["commit"], old["commit"] if old["repo"].endswith("/snes9x") else NEW)

    def test_paired_preflight_executes_both_native_and_gles_recipes(self):
        from core_melonds_gles import ENGINE_SOURCES, WRAPPER_SOURCES
        from core_melonds_vulkan import RASTER_SOURCES
        from core_melonds_vulkan_wrapper import NATIVE_ENGINE_SOURCES, NATIVE_WRAPPER_SOURCES
        core = next(c for c in json.loads(self.cores.read_text())["cores"] if c["core"] == "melondsds")
        wrapper = "c"*40
        engine = "d"*40
        seen = []
        def check(label, sources):
            def validate(root):
                self.assertTrue(all((root / path).read_bytes() == b"source" for path in sources))
                seen.append(label)
            return validate
        with mock.patch.object(updater, "get_bytes", return_value=b"source") as get, \
                mock.patch("core_melonds_gles.prepare_core_wrapper_sources",
                           side_effect=check("gles-wrapper", WRAPPER_SOURCES)), \
                mock.patch("core_melonds_vulkan_wrapper.prepare_native_wrapper",
                           side_effect=check("native-wrapper", NATIVE_WRAPPER_SOURCES)), \
                mock.patch("core_melonds_vulkan.preflight_raster_sources",
                           side_effect=check("engine-shaders", RASTER_SOURCES)), \
                mock.patch("core_melonds_gles.prepare_engine_sources",
                           side_effect=check("gles-engine", ENGINE_SOURCES)), \
                mock.patch("core_melonds_vulkan_wrapper.prepare_native_engine",
                           side_effect=check("native-engine", NATIVE_ENGINE_SOURCES)) as native:
            updater.preflight_melonds_pair(core, wrapper, engine)
            self.assertEqual(seen, ["gles-wrapper", "native-wrapper", "engine-shaders",
                                    "gles-engine", "native-engine"])
            for rev, paths in ((wrapper, set(WRAPPER_SOURCES) | set(NATIVE_WRAPPER_SOURCES)),
                               (engine, set(ENGINE_SOURCES) | set(NATIVE_ENGINE_SOURCES) | set(RASTER_SOURCES))):
                self.assertEqual({call.args[0].split(rev + "/", 1)[1] for call in get.call_args_list
                                  if rev + "/" in call.args[0]}, paths)
            native.side_effect = ValueError("native engine anchor drift")
            with self.assertRaisesRegex(ValueError, "native engine anchor drift"):
                updater.preflight_melonds_pair(core, wrapper, engine)

    def test_melonds_preflight_covers_engine_source_reads(self):
        import ast
        import inspect
        from core_melonds_gles import ENGINE_SOURCES, prepare_engine_sources
        tree = ast.parse(inspect.getsource(prepare_engine_sources))
        paths = {}
        for node in ast.walk(tree):
            if (isinstance(node, ast.Assign) and isinstance(node.value, ast.BinOp)
                    and isinstance(node.value.left, ast.Name) and node.value.left.id == "root"
                    and isinstance(node.value.op, ast.Div) and isinstance(node.value.right, ast.Constant)):
                for target in node.targets:
                    if isinstance(target, ast.Name):
                        paths[target.id] = node.value.right.value
        reads = {paths[node.func.value.id] for node in ast.walk(tree)
                 if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute)
                 and node.func.attr == "read_text" and isinstance(node.func.value, ast.Name)
                 and node.func.value.id in paths}
        self.assertTrue(reads)
        self.assertEqual(reads, set(ENGINE_SOURCES))

    def test_melonds_pair_fetches_all_raster_sources(self):
        from core_melonds_gles import ENGINE_SOURCES, WRAPPER_SOURCES
        from core_melonds_vulkan import RASTER_SOURCES
        from core_melonds_vulkan_wrapper import NATIVE_ENGINE_SOURCES, NATIVE_WRAPPER_SOURCES
        core = {"repo": "https://github.com/example/wrapper", "commit": "a" * 40,
                "melonds_engine": {"repo": "https://github.com/example/engine", "commit": "b" * 40}}
        wrapper_rev, engine_rev = "c" * 40, "d" * 40
        wrapper = set(WRAPPER_SOURCES) | set(NATIVE_WRAPPER_SOURCES)
        engine = set(ENGINE_SOURCES) | set(NATIVE_ENGINE_SOURCES) | set(RASTER_SOURCES)
        urls = {f"https://raw.githubusercontent.com/example/wrapper/{wrapper_rev}/{p}" for p in wrapper}
        urls |= {f"https://raw.githubusercontent.com/example/engine/{engine_rev}/{p}" for p in engine}
        events = []

        def observe(label, expected):
            def check(root):
                actual = {str(p.relative_to(root)) for p in root.rglob("*") if p.is_file()}
                self.assertEqual(actual, expected)
                events.append(label)
            return check

        with contextlib.ExitStack() as stack:
            fetch = stack.enter_context(mock.patch.object(updater, "get_bytes", return_value=b"source"))
            for name, label, expected in (
                    ("core_melonds_gles.prepare_core_wrapper_sources", "wrapper-gles", wrapper),
                    ("core_melonds_vulkan_wrapper.prepare_native_wrapper", "wrapper-vulkan", wrapper),
                    ("core_melonds_vulkan.preflight_raster_sources", "engine-shaders", engine),
                    ("core_melonds_gles.prepare_engine_sources", "engine-gles", engine),
                    ("core_melonds_vulkan_wrapper.prepare_native_engine", "engine-vulkan", engine)):
                stack.enter_context(mock.patch(name, side_effect=observe(label, expected)))
            updater.preflight_melonds_pair(core, wrapper_rev, engine_rev)
            self.assertEqual(events, ["wrapper-gles", "wrapper-vulkan", "engine-shaders",
                                      "engine-gles", "engine-vulkan"])
            self.assertEqual({call.args[0] for call in fetch.call_args_list}, urls)
            self.assertEqual(fetch.call_count, len(urls))

    def test_melonds_preflight_translates_every_raster_variant(self):
        from core_melonds_vulkan import PROGRAMS, RASTER_SOURCES, preflight_raster_sources
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            for relative in RASTER_SOURCES:
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(path.stem)
            expected = [(shader, shader, wbuffer)
                        for _, vs, fs, wbuffer in PROGRAMS for shader in (vs, fs)]
            abi = {"bindings": {0: "uniform-buffer"}, "descriptor_counts": {0: 1}}
            # Stage interface contracts are covered by test_melonds_raster_interface_contract;
            # this test covers translation coverage and descriptor ABI merging.
            interfaces = mock.patch("core_melonds_vulkan.validate_raster_interfaces")
            validate = interfaces.start()
            self.addCleanup(interfaces.stop)
            with mock.patch("core_melonds_vulkan.translate", return_value=("", abi)) as translate:
                preflight_raster_sources(root)
                self.assertEqual([call.args for call in translate.call_args_list], expected)
            self.assertEqual([call.args[:2] for call in validate.call_args_list],
                             [(program, vs) for program, vs, _, _ in PROGRAMS])
            with mock.patch("core_melonds_vulkan.translate", side_effect=[("", abi),
                    ("", {"bindings": {0: "sampler"}, "descriptor_counts": {0: 1}})]):
                with self.assertRaisesRegex(ValueError, "conflicting stage descriptor ABI"):
                    preflight_raster_sources(root)
            with mock.patch("core_melonds_vulkan.translate", side_effect=[("", abi),
                    ("", {"bindings": {0: "uniform-buffer"}, "descriptor_counts": {0: 2}})]):
                with self.assertRaisesRegex(ValueError, "conflicting stage descriptor ABI"):
                    preflight_raster_sources(root)
            (root / RASTER_SOURCES[0]).unlink()
            with mock.patch("core_melonds_vulkan.translate", return_value=("", abi)):
                with self.assertRaises(FileNotFoundError):
                    preflight_raster_sources(root)

    def test_melonds_raster_interface_contract(self):
        from core_melonds_vulkan import validate_raster_interfaces

        def stage(inputs, outputs):
            return {"interfaces": {"in": {i: {} for i in inputs}, "out": {o: {} for o in outputs}}}

        vertex, fragment = stage([0], [0, 1]), stage([0, 1], [0])
        self.assertEqual(validate_raster_interfaces("p", "unknown", vertex, fragment), [0])
        with self.assertRaisesRegex(ValueError, "packed vertex ABI mismatch"):
            validate_raster_interfaces("p", "unknown", stage([0, 1], [0, 1]), fragment)
        with self.assertRaisesRegex(ValueError, "vertex/fragment interface mismatch"):
            validate_raster_interfaces("p", "unknown", vertex, stage([0], [0]))
        with self.assertRaisesRegex(ValueError, "sparse output attachments"):
            validate_raster_interfaces("p", "unknown", vertex, stage([0, 1], [0, 2]))

    def test_github_repo_parsing(self):
        self.assertEqual(updater.github_repo("https://github.com/rommapp/argosy-launcher"), "rommapp/argosy-launcher")
        self.assertEqual(updater.github_repo("https://github.com/a/b.git"), "a/b")
        with self.assertRaises(RuntimeError):
            updater.github_repo("https://gitlab.com/a/b")


if __name__ == "__main__":
    unittest.main()
