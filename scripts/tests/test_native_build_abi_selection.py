"""Exercise release ABI propagation without building Android or native engines."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class NativeBuildAbiTest(unittest.TestCase):
    def test_release_arm_scopes_all_native_preparation_and_preserves_full_build(self):
        source = (ROOT / "build.sh").read_text()
        release = source[source.index("build_release() {"):source.index("gen_keystore() {")]
        stub = r'''
set -euo pipefail
SUPPORTED_ABIS=(arm64-v8a armeabi-v7a x86 x86_64)
ROOT_DIR="$1"
DIST_DIR="$ROOT_DIR/dist"
MONOGRAM_NATIVE=0
unset MOONLIGHT_NATIVE
MODULE_PACKAGING=full
log() { :; }
check_native() { printf '%s|%s|%s\n' "$1" "$2" "$3"; }
ensure_monogram_native() { check_native monogram "$*" "$(echo "$SUPPORTED_ABIS")"; }
prepare_nnedi3_quality_ladder() { :; }
ensure_spotify() { check_native spotify "$*" "$SPOTIFY_ABIS"; }
ensure_libretrodroid() { :; }
ensure_moonlight_sources() { check_native moonlight "$MOONLIGHT_NATIVE" "$(echo "$SUPPORTED_ABIS")"; }
ensure_librashader_native() { check_native shader "$*" "$(echo "$SUPPORTED_ABIS")"; }
ensure_youtube_engine() { :; }
ensure_mpv() {
    check_native mpv "$MPV_ANDROID_ABIS" "$MPV_VULKAN_ABIS"
    check_native svp "$*" "$SVP_ABIS"
}
ensure_vlc_vulkan() { check_native vlc "$*" "$VLC_VULKAN_ABIS"; }
ensure_projectm() { check_native projectm "${PROJECTM_CACHE_PARTIAL:-0}" "$PROJECTM_ABIS"; }
verify_gradle_build_graph() { printf 'graph:%s\n' "$*"; }
run_release_gradle() { printf 'gradle:%s\n' "$*"; }
package_release_variant_output() { LAST_BUILT_APK="$1"; }
generate_release_update_manifest() { printf 'manifest:%s:%s\n' "\${UPDATE_ABIS[*]}" "\${UPDATE_APKS[*]}"; }
MPV_ANDROID_ABIS="all-original"
MPV_VULKAN_ABIS="all-original"
PROJECTM_ABIS="all-original"
SPOTIFY_ABIS="all-original"
SVP_ABIS="all-original"
VLC_VULKAN_ABIS="all-original"
'''
        # Avoid interpolation in the shell function embedded in this Python test.
        stub = stub.replace(r"\$", "$")
        with tempfile.TemporaryDirectory() as directory:
            result = subprocess.run(
                ["bash", "-c", stub + "\n" + release + "\nbuild_release arm-only\nbuild_release all\n", "test", directory],
                check=True, capture_output=True, text=True,
            ).stdout
        arm, full = result.split("manifest:arm64-v8a armeabi-v7a:ARM64 ARMV7\n")
        self.assertIn("mpv|arm64 armv7l|arm64 armv7l", arm)
        self.assertIn("spotify||arm64-v8a armeabi-v7a", arm)
        self.assertIn("svp||arm64-v8a armeabi-v7a", arm)
        self.assertIn("vlc||arm64-v8a armeabi-v7a", arm)
        self.assertIn("projectm|1|arm64-v8a,armeabi-v7a", arm)
        self.assertIn("projectm|0|all-original", full)
        self.assertIn("monogram|arm64-v8a armeabi-v7a|arm64-v8a", arm)
        self.assertIn("shader|arm64-v8a armeabi-v7a|arm64-v8a", arm)
        self.assertIn("graph:-PAPK_ABI=arm-only", arm)
        self.assertIn("moonlight|1|arm64-v8a", arm)
        self.assertNotIn("x86", arm.lower())
        self.assertIn("mpv|all-original|all-original", full)
        self.assertIn("manifest:arm64-v8a armeabi-v7a x86 x86_64:ARM64 ARMV7 X86 X86_64", full)

    def test_partial_mpv_receipts_cannot_certify_stale_x86_audio(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            scripts = root / "scripts"
            scripts.mkdir()
            for name in ("prepare_local_audio.sh", "mpv_runtime_stamp.sh"):
                shutil.copyfile(ROOT / "scripts" / name, scripts / name)
            (scripts / "prepare_svp_sources.sh").write_text("echo " + "b" * 64 + "\n")
            (scripts / "mpv_patch_hash.sh").write_text("echo " + "c" * 64 + "\n")
            shim = root / "native/ambientmpv/ambientmpv.c"
            shim.parent.mkdir(parents=True)
            shim.write_text("fixture")
            (root / "gradle").mkdir()
            (root / "gradle/external-versions.properties").write_text(
                "MPV_ANDROID_REF=mpv-pin\nFFMPEG_REF=pin\nFFMPEG_COMMIT=" + "a" * 40 + "\n")
            jni = root / "app/src/main/jniLibs"
            env = {k: v for k, v in os.environ.items() if k not in (
                "FFMPEG_REF", "MPV_BUILD_ROOT", "MPV_ANDROID_REF", "MPV_ENABLE_VULKAN")}
            for abi, arch in (("arm64-v8a", "arm64"), ("armeabi-v7a", "armv7l"), ("x86", "x86")):
                include = root / ".native/mpv-android/buildscripts/prefix" / arch / "include"
                for header in ("libavcodec/avcodec.h", "libavutil/avutil.h", "libavutil/audio_fifo.h", "libavutil/opt.h", "libswresample/swresample.h"):
                    path = include / header
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text("header")
                (jni / abi).mkdir(parents=True)
                for lib in ("mpv", "ambientmpv", "avcodec", "avutil", "swresample"):
                    (jni / abi / f"lib{lib}.so").write_text("binary")
                if abi != "x86":
                    subprocess.run(
                        ["bash", "-ec", 'source "$1/scripts/mpv_runtime_stamp.sh"; '
                         'mpv_runtime_publish "$1" "$2" 1 mpv-pin pin "$3"',
                         "fixture", str(root), str(jni / abi), "a" * 40], check=True, env=env)
            def check(*abis):
                return subprocess.run(["bash", str(scripts / "prepare_local_audio.sh"), "--check", *abis],
                                      env=env, capture_output=True).returncode
            self.assertFalse((jni / ".mpv-version").exists())
            self.assertEqual(0, check("arm64-v8a", "armeabi-v7a"))
            self.assertNotEqual(0, check("arm64-v8a", "x86"))
            self.assertNotEqual(0, check("x86"))


if __name__ == "__main__":
    unittest.main()
