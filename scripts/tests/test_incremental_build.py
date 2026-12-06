"""Regression tests for local incremental build orchestration without an Android SDK."""
import os
import hashlib
import shutil
import zipfile
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class IncrementalBuildTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / ".gradle").mkdir()
        (self.root / ".gradle/history").write_text("warm")
        (self.root / "app/build").mkdir(parents=True)
        (self.root / "app/build/marker").write_text("warm")
        (self.root / "app/build.gradle.kts").touch()
        (self.root / "gradlew").write_text("#!/bin/bash\nprintf '%s\\n' \"$@\"\n")
        (self.root / "gradlew").chmod(0o755)
        (self.root / "engine").write_text("#!/bin/bash\nexit 0\n")
        (self.root / "engine").chmod(0o755)

    def shell(self, body, **overrides):
        env = dict(os.environ)
        for key in ("CI", "RESET_GRADLE_CACHE", "GRADLE_CONFIGURATION_CACHE",
                    "AMBIENT_TV_LOCAL_BUILD_CODE", "AMBIENT_TV_LOCAL_BUILD_NAME"):
            env.pop(key, None)
        env.update(overrides)
        setup = """
source "$1"
ROOT_DIR="$2"
APP_GRADLE="$ROOT_DIR/app/build.gradle.kts"
YOUTUBE_ENGINE_SCRIPT="$ROOT_DIR/engine"
ensure_settings_kts() { :; }
disable_legacy_gradle_shadow_files() { :; }
verify_kotlin_dsl_entrypoints() { :; }
ensure_root_build_kts() { :; }
verify_build_toolchain_matrix() { :; }
ensure_android_sdk() { :; }
java() { :; }
"""
        (self.root / "gradle").mkdir(exist_ok=True)
        (self.root / "gradle/libs.versions.toml").write_text('agp = "1"\n')
        p = subprocess.run(["bash", "-c", setup + body, "test",
                            str(ROOT / "build.sh"), str(self.root)],
                           env=env, text=True, capture_output=True, timeout=10)
        self.assertEqual(p.returncode, 0, p.stderr)
        return p.stdout

    def test_project_history_survives_two_preflights(self):
        self.shell("require_project; require_project")
        self.assertEqual((self.root / ".gradle/history").read_text(), "warm")
        self.assertTrue((self.root / "app/build/marker").exists())

    def test_reset_requires_explicit_opt_in(self):
        self.shell("require_project", RESET_GRADLE_CACHE="1")
        self.assertFalse((self.root / ".gradle").exists())
        self.assertTrue((self.root / "app/build/marker").exists())

    def test_engine_refresh_keeps_unrelated_outputs(self):
        self.shell('count=0; youtube_engine_ready() { (( ++count > 1 )); }; ensure_youtube_engine')
        self.assertTrue((self.root / ".gradle/history").exists())
        self.assertTrue((self.root / "app/build/marker").exists())

    def test_local_daemon_and_ci_isolation(self):
        self.assertNotIn("--no-daemon", self.shell("run_gradle assembleDebug"))
        self.assertIn("--no-daemon", self.shell("run_gradle assembleDebug", CI="true"))
        self.assertIn("--configuration-cache", self.shell(
            "run_gradle assembleDebug", GRADLE_CONFIGURATION_CACHE="1"))

    def test_arm_only_libretro_filter(self):
        wrapper = (ROOT / "libretrodroid_wrapper/build.gradle.kts").read_text()
        self.assertIn('"arm-only" -> listOf("arm64-v8a", "armeabi-v7a")', wrapper)

    def test_release_strips_only_gradle_outputs(self):
        (self.root / "app/src/main/jniLibs/arm64-v8a").mkdir(parents=True)
        lib = self.root / "app/src/main/jniLibs/arm64-v8a/libtest.so"
        lib.write_bytes(b"debug symbols")
        self.shell("find_native_strip_tool() { echo /bin/false; }; run_release_gradle :app:packageRelease")
        self.assertEqual(lib.read_bytes(), b"debug symbols")


    def test_native_cache_commands_do_not_need_sdk(self):
        (self.root / "scripts").mkdir()
        shutil.copyfile(ROOT / "build.sh", self.root / "build.sh")
        shutil.copyfile(ROOT / "scripts/native_cache.py", self.root / "scripts/native_cache.py")
        native = self.root / ".native"
        vlc = native / ("libvlcjni-ahb-experimental-" + "a"*16 + "-" + "b"*16)
        mono = native / "monogram-aar-cache" / ("c"*64)
        mpv = native / "mpv-android"
        for path in (vlc, mono, mpv):
            path.mkdir(parents=True)
            (path / "payload").touch()
        env = {k: v for k, v in os.environ.items()
               if not k.startswith(("ANDROID_", "AMBIENT_NATIVE_", "AMBIENT_MONOGRAM_"))}
        def command(*args):
            result = subprocess.run(["bash", str(self.root / "build.sh"), *args],
                                    env=env, capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stderr)
            return result.stdout
        status = command("cache-status")
        self.assertIn("Managed VLC trees: 1", status)
        self.assertIn("Managed Monogram AAR caches: 1", status)
        self.assertIn("Aggregate managed cache:", status)
        command("clean-native", "--all", "--dry-run")
        self.assertTrue(vlc.exists() and mono.exists())
        command("clean-native", "--all")
        self.assertFalse(vlc.exists() or mono.exists())
        self.assertTrue((mpv / "payload").exists())

    def test_monogram_reuses_native_abis_when_release_mode_changes(self):
        for directory in ("scripts", "gradle", "fakebin", "sdk"):
            (self.root / directory).mkdir(exist_ok=True)
        for name in ("build_monogram_native.sh", "merge_monogram_aars.py", "patch_monogram_leave.py", "native_cache.py"):
            shutil.copyfile(ROOT / "scripts" / name, self.root / "scripts" / name)
        (self.root / "gradle/external-versions.properties").write_text(
            "MONOGRAM_VERSION=v1.2.3\nMONOGRAM_REF=" + "a" * 40 +
            "\nMONOGRAM_MONO_RS_REF=" + "b" * 40 + "\n")
        # No real git/network or Rust/Android compilation may run in this fixture.
        for command in ("rustc", "cargo", "cargo-ndk", "rustup", "java", "git"):
            stub = self.root / "fakebin" / command
            stub.write_text("#!/bin/bash\n" + ("exit 99\n" if command == "git" else "echo fake-toolchain\n"))
            stub.chmod(0o755)
        env = {k: v for k, v in os.environ.items()
               if not k.startswith(("MONOGRAM_", "REBUILD_MONOGRAM", "CARGO_", "RUST", "ANDROID_", "AMBIENT_NATIVE_", "AMBIENT_MONOGRAM_")) and k != "CI"}
        env.update(PATH=str(self.root / "fakebin") + ":" + os.environ["PATH"],
                   ANDROID_SDK_ROOT=str(self.root / "sdk"))
        def run(abis, **extra):
            return subprocess.run(
                ["bash", str(self.root / "scripts/build_monogram_native.sh")],
                env=dict(env, MONOGRAM_ABIS=abis, **extra), capture_output=True,
                text=True, timeout=20)
        arm = "arm64-v8a armeabi-v7a"
        all_abis = arm + " x86 x86_64"
        self.assertNotEqual(run(arm).returncode, 0)  # cache miss reaches blocked git
        cache, = (self.root / ".native/monogram-aar-cache").iterdir()
        for abi in all_abis.split():
            aar = cache / (abi + ".aar")
            with zipfile.ZipFile(aar, "w") as archive:
                archive.writestr("classes.jar", b"identical common payload")
                archive.writestr(f"jni/{abi}/libmonogram_mtproto.so", abi.encode())
            (cache / (abi + ".aar.sha256")).write_text(
                hashlib.sha256(aar.read_bytes()).hexdigest() + "  " + aar.name + "\n")
        for requested in (arm, all_abis, arm, arm):
            result = run(requested)
            self.assertEqual(result.returncode, 0, result.stderr)
            with zipfile.ZipFile(self.root / "app/libs/monogram-mtproto.aar") as archive:
                self.assertEqual({name.split("/")[1] for name in archive.namelist()
                                  if name.startswith("jni/")}, set(requested.split()))
        # Installed AAR reuse must not recreate a removed cache or scan/prune
        # unrelated entries. A later real cache operation still enforces retention.
        saved = self.root / "saved-cache"
        cache.rename(saved)
        result = run(arm)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(cache.exists())
        saved.rename(cache)
        stale = [cache.parent / (c * 64) for c in ("a", "b")]
        for entry in stale:
            entry.mkdir()
        result = run(arm)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(all(entry.exists() for entry in stale))
        result = run(all_abis)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertLessEqual(len(list(cache.parent.iterdir())), 2)
        # Reinstall arm so the corrupted x86 cache is not masked by the active AAR.
        self.assertEqual(run(arm).returncode, 0)
        # Corrupt cached x86 AAR: refuse it rather than silently ship bad bytes.
        (cache / "x86.aar").write_bytes(b"corrupted")
        self.assertNotEqual(run(all_abis).returncode, 0)
        self.assertNotEqual(run(arm, REBUILD_MONOGRAM="1").returncode, 0)


if __name__ == "__main__":
    unittest.main()
