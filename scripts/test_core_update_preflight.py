"""Exercise the actual public-preflight orchestration with isolated patch hooks."""
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import core_update_preflight as preflight
import update_cores as updater


class CoreUpdatePreflightTest(unittest.TestCase):
    def core(self, name="sameboy", abis=None):
        core = {"core": name, "build": "ndk", "jni": "port",
                "repo": "https://github.com/example/core", "commit": "a"*40}
        if abis is not None:
            core["abis"] = abis
        return core

    def test_public_profiles_follow_every_abi_subset(self):
        for mask in range(1, 16):
            abis = [abi for i, abi in enumerate(preflight.DEFAULT_ABIS) if mask & (1 << i)]
            profiles = preflight.public_profiles(self.core(abis=abis))
            self.assertEqual(profiles, ("optimized", "baseline", "optimized-a57") if mask & 1
                             else ("optimized", "baseline"))

    def test_pristine_profile_snapshots_and_failure(self):
        for mask in range(1, 16):
            core = self.core(abis=[abi for i, abi in enumerate(preflight.DEFAULT_ABIS) if mask & (1 << i)])
            expected = preflight.public_profiles(core)
            for fail in (None, *expected):
                with self.subTest(mask=mask, fail=fail), tempfile.TemporaryDirectory() as directory:
                    root = Path(directory)
                    pristine = root / "pristine"
                    pristine.mkdir()
                    (pristine / "source").write_bytes(b"upstream")
                    calls = []
                    def prepare(target, entry, profile):
                        self.assertEqual(entry, core)
                        self.assertEqual((target / "source").read_bytes(), b"upstream")
                        (target / "source").write_bytes(profile.encode())
                        calls.append(profile)
                        if fail == profile:
                            raise ValueError("drift")
                    with mock.patch.object(preflight, "prepare_public_source", side_effect=prepare):
                        if fail:
                            with self.assertRaisesRegex(ValueError, fail + ": drift"):
                                preflight.preflight_public_profiles(pristine, root / "scratch", core)
                        else:
                            preflight.preflight_public_profiles(pristine, root / "scratch", core)
                    self.assertEqual(calls, list(expected if not fail else expected[:expected.index(fail)+1]))
                    self.assertEqual((pristine / "source").read_bytes(), b"upstream")
                    self.assertEqual(list((root / "scratch").iterdir()), [])

    def test_sameboy_recipe_matches_worker_and_keeps_flags(self):
        core = self.core()
        old = preflight.SAMEBOY_OLD.encode()
        new = preflight.SAMEBOY_NEW.encode()
        for source in (b"prefix\n"+old+b"\n", old, b"# "+old+b"\n", old+b"\r\n",
                       old+b"\n"+old+b"\n", old+b"\n"+new+b"\n"):
            for profile in preflight.PUBLIC_PROFILES:
                with self.subTest(source=source, profile=profile), tempfile.TemporaryDirectory() as directory:
                    root = Path(directory)
                    jni = root / "port/jni"
                    jni.mkdir(parents=True)
                    makefile = jni / "Android.mk"
                    makefile.write_bytes(source)
                    app = jni / "Application.mk"
                    app.write_bytes(b"APP_CPPFLAGS += -DUPSTREAM\n")
                    with mock.patch("core_hotpath_patches.prepare_hotpaths") as hotpaths, \
                            mock.patch("core_build_policy.prepare_remaining") as compatibility, \
                            mock.patch("core_build_policy.prepare_ndk") as prepare:
                        if source in (b"prefix\n"+old+b"\n", old):
                            preflight.prepare_public_source(root, core, profile)
                            self.assertEqual(makefile.read_bytes(), source.replace(old, new))
                            prepare.assert_called_once_with(root / "port", "sameboy", profile)
                            self.assertEqual(compatibility.call_count, int(profile == "baseline"))
                            self.assertEqual(hotpaths.call_count, int(profile != "baseline"))
                            flags = app.read_text()
                            self.assertIn("-DUPSTREAM", flags)
                            self.assertIn("-Wl,-z,max-page-size=16384", flags)
                            self.assertEqual("-mtune=cortex-a57" in flags, profile == "optimized-a57")
                            self.assertEqual("-flto=thin" in flags, profile != "baseline")
                        else:
                            with self.assertRaisesRegex(ValueError, "SameBoy"):
                                preflight.prepare_public_source(root, core, profile)
                            prepare.assert_not_called()
                            self.assertEqual(makefile.read_bytes(), source)

    def test_armsx2_dependency_entrypoint_is_required_without_execution(self):
        core = dict(self.core("armsx2"), build="cmake")
        core.pop("jni")
        paths = preflight.required_entrypoints(core)
        self.assertEqual(paths, {"CMakeLists.txt", preflight.ARMSX2_DEPENDENCIES})
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "CMakeLists.txt").write_text("cmake")
            script = root / preflight.ARMSX2_DEPENDENCIES
            script.parent.mkdir(parents=True)
            # armsx2 has optimized hotpath recipes; this test covers only the entrypoint
            # contract, so neither hotpath patching nor CMake preparation may execute.
            with mock.patch("core_build_policy.prepare_cmake") as prepare, \
                    mock.patch("core_hotpath_patches.prepare_hotpaths") as hotpaths:
                for payload in (None, b"", b"   "):
                    if payload is not None:
                        script.write_bytes(payload)
                    with self.assertRaisesRegex(ValueError, "required upstream file"):
                        preflight.prepare_public_source(root, core, "optimized")
                prepare.assert_not_called()
                hotpaths.assert_not_called()
                script.write_text("#!/bin/sh\nexit 99\n")
                preflight.prepare_public_source(root, core, "optimized")
                hotpaths.assert_called_once_with(root, "armsx2")
                prepare.assert_called_once_with(root, "armsx2", "optimized")

    def test_outside_symlink_entrypoint_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            root = base / "root"
            root.mkdir()
            outside = base / "outside"
            outside.mkdir()
            (outside / "Android.mk").write_text("source")
            (root / "jni").symlink_to(outside, target_is_directory=True)
            with self.assertRaisesRegex(ValueError, "required upstream file"):
                preflight.require_sources(root, {"jni/Android.mk"})

    def test_real_updater_preflight_retains_pin_on_a57_only_drift(self):
        core = self.core("future_core")
        other = dict(core, core="other_core", repo="https://github.com/example/other")
        seen = []
        def prepare(root, candidate, profile):
            seen.append((candidate["core"], profile))
            self.assertEqual((root / "port/jni/Android.mk").read_bytes(), b"fixture")
            if candidate["core"] == "future_core" and profile == "optimized-a57":
                raise ValueError("A57 drift")
        with mock.patch.object(updater, "remote_head", return_value="b"*40), \
                mock.patch.object(updater, "get_bytes", return_value=b"fixture"), \
                mock.patch.object(preflight, "prepare_public_source", side_effect=prepare):
            withheld = {}
            result = updater.cores_latest([core, other], withheld)
        self.assertEqual(result, {"future_core": "a"*40, "other_core": "b"*40})
        self.assertEqual(withheld, {"future_core": "b"*40})
        self.assertCountEqual(seen, [(entry["core"], profile)
                                     for entry in (core, other) for profile in preflight.PUBLIC_PROFILES])


    def test_jit_public_and_candidate_recipes_use_clean_git_checkout(self):
        import subprocess
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "upstream"
            source.mkdir()
            def git(*args):
                return subprocess.check_output(["git", "-C", str(source), *args],
                                               text=True).strip()
            git("init", "-q")
            git("config", "user.email", "test@example.invalid")
            git("config", "user.name", "Test")
            (source / "tracked").write_bytes(b"upstream")
            git("add", "tracked")
            git("commit", "-qm", "fixture")
            revision = git("rev-parse", "HEAD")
            for name in ("citra2018", "yabause"):
                core = dict(self.core(name), repo=str(source), build="cmake" if name == "citra2018" else "ndk")
                for fail in (None, *preflight.PUBLIC_PROFILES, "jit"):
                    with self.subTest(core=name, fail=fail):
                        calls = []
                        def public(root, candidate, profile):
                            self.assertEqual(candidate, core)
                            self.assertEqual((root / "tracked").read_bytes(), b"upstream")
                            self.assertFalse((root / "untracked").exists())
                            (root / "tracked").write_bytes(profile.encode())
                            (root / "untracked").write_bytes(b"temporary")
                            calls.append(profile)
                            if fail == profile:
                                raise ValueError("drift")
                        def jit(root):
                            self.assertEqual((root / "tracked").read_bytes(), b"upstream")
                            self.assertFalse((root / "untracked").exists())
                            calls.append("jit")
                            if fail == "jit":
                                raise ValueError("drift")
                        with mock.patch.object(updater, "github_repo"), \
                                mock.patch.object(updater, "prepare_public_source", side_effect=public), \
                                mock.patch("core_hotpath_patches.prepare_hotpaths"), \
                                mock.patch("core_citra_arm64.prepare", side_effect=jit), \
                                mock.patch("core_yabause_arm64.prepare", side_effect=jit), \
                                mock.patch("core_build_policy.prepare_cmake"), \
                                mock.patch("core_build_policy.prepare_ndk"), \
                                mock.patch("core_build_policy.ndk_flags"):
                            self.assertEqual(updater.core_candidate_compatible(core, revision), fail is None)
                        expected = [*preflight.PUBLIC_PROFILES, "jit"]
                        self.assertEqual(calls, expected if fail is None else expected[:expected.index(fail)+1])
                        self.assertEqual((source / "tracked").read_bytes(), b"upstream")
                        self.assertEqual(git("status", "--porcelain"), "")


    def test_pinned_catalog_audit_checks_all_and_never_mutates_pins(self):
        import contextlib
        import io
        import json
        import sys
        entries = [dict(self.core(f"core_{i}"), repo=f"https://github.com/example/core_{i}")
                   for i in range(59)]
        entries[1]["repo"] = entries[0]["repo"]
        ds = dict(self.core("melondsds"), build="cmake", repo="https://github.com/example/ds",
                  melonds_engine={"repo": "https://github.com/example/engine",
                                  "update_ref": "refs/heads/main", "commit": "c"*40})
        entries.append(ds)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "cores.json"
            original = json.dumps({"abis": list(preflight.DEFAULT_ABIS), "cores": entries}).encode()
            path.write_bytes(original)
            for fail in (None, "source", "network", "engine"):
                seen = []
                def source(core, revision):
                    self.assertEqual(revision, core["commit"])
                    seen.append(core["core"])
                    if core["core"] == "core_4" and fail == "network":
                        raise OSError("network")
                    return not (core["core"] == "core_3" and fail == "source")
                pair_error = ValueError("engine drift") if fail == "engine" else None
                with self.subTest(fail=fail), mock.patch.object(updater, "cores_path", return_value=path), \
                        mock.patch.object(updater, "remote_head") as remote, \
                        mock.patch.object(updater, "apply_files") as apply, \
                        mock.patch.object(updater, "core_candidate_compatible", side_effect=source), \
                        mock.patch.object(updater, "preflight_melonds_pair", side_effect=pair_error) as pair, \
                        mock.patch.object(sys, "argv", ["update_cores.py", "--audit-pins"]), \
                        contextlib.redirect_stdout(io.StringIO()) as output:
                    self.assertEqual(updater.main(), int(fail is not None))
                    remote.assert_not_called()
                    apply.assert_not_called()
                    pair.assert_called_once_with(ds, ds["commit"], ds["melonds_engine"]["commit"])
                    self.assertCountEqual(seen, [core["core"] for core in entries])
                    self.assertIn("59/60" if fail else "60/60", output.getvalue())
                    self.assertEqual(path.read_bytes(), original)
            with mock.patch.object(updater, "cores_path", return_value=path), \
                    mock.patch.object(updater, "core_candidate_compatible", return_value=True) as source, \
                    mock.patch.object(updater, "remote_head") as remote, \
                    mock.patch.object(updater, "apply_files") as apply, \
                    mock.patch.object(sys, "argv", ["update_cores.py", "--audit-pins", "core_0"]):
                self.assertEqual(updater.main(), 0)
                self.assertCountEqual([call.args[0]["core"] for call in source.call_args_list], ["core_0", "core_1"])
                remote.assert_not_called()
                apply.assert_not_called()
                self.assertEqual(path.read_bytes(), original)


if __name__ == "__main__":
    unittest.main()
