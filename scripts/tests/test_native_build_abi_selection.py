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
        release = source[source.index("build_release() {"):source.index("# Full and Modular APKs of one source state")]
        stub = r'''
set -euo pipefail
SUPPORTED_ABIS=(arm64-v8a armeabi-v7a x86 x86_64)
ROOT_DIR="$1"
DIST_DIR="$ROOT_DIR/dist"
MONOGRAM_NATIVE=0
MODULE_PACKAGING=full
log() { :; }
check_native() { printf '%s|%s|%s\n' "$1" "$2" "$3"; }
ensure_monogram_native() { check_native monogram "$*" "$(echo "$SUPPORTED_ABIS")"; }
prepare_nnedi3_quality_ladder() { :; }
ensure_spotify() { check_native spotify "$*" "$SPOTIFY_ABIS"; }
ensure_libretrodroid() { :; }
ensure_moonlight_sources() { :; }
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
prune_r8_mappings() { :; }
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
        self.assertNotIn("x86", arm.lower())
        self.assertIn("mpv|all-original|all-original", full)
        self.assertIn("manifest:arm64-v8a armeabi-v7a x86 x86_64:ARM64 ARMV7 X86 X86_64", full)

    def test_modular_local_builds_full_then_bundles_then_modular(self):
        source = (ROOT / "build.sh").read_text()
        local = source[source.index("# Full and Modular APKs of one source state"):source.index("# Copies module bundles")]
        stub = r'''
set -euo pipefail
ROOT_DIR="$1"
DIST_DIR="$ROOT_DIR/dist"
log() { :; }
fail() { echo "FAIL: $*"; exit 1; }
signing_available() { return 0; }
warn() { :; }
j2v8_source_active() { return 1; }
openssl() { :; }
keytool() { :; }
readelf() { :; }
prop_value() { case "$1" in storeFile) echo release.jks;; keyAlias) echo key;; storePassword) echo sp;; keyPassword) echo kp;; esac; }
build_release() {
    mkdir -p "$DIST_DIR"
    echo "release:$1:$MODULE_PACKAGING:${MONOGRAM_NATIVE-unset}:${DIST_DIR#$ROOT_DIR/}:$AMBIENT_TV_MODULE_BUILD_VERSION"
    [[ "$MODULE_PACKAGING" == full ]] && export MONOGRAM_NATIVE=1
    UPDATE_APKS=("$DIST_DIR/${APK_NAME_PREFIX:-ambient-tv}-arm64-1.2.3+local.apk" "$DIST_DIR/${APK_NAME_PREFIX:-ambient-tv}-armv7-1.2.3+local.apk")
    echo "name:${APK_NAME_PREFIX:-unset}"
    UPDATE_ABIS=(arm64-v8a armeabi-v7a)
}
run_release_gradle() { echo "gradle:$*"; mkdir -p "$ROOT_DIR/app/build/outputs/system-modules/monogram-dex"; touch "$ROOT_DIR/app/build/outputs/system-modules/monogram-dex/classes.dex"; }
python3() { echo "bundle:$* pw=$AMBIENT_TV_KEYSTORE_PASSWORD/$AMBIENT_TV_KEY_PASSWORD"; }
'''
        with tempfile.TemporaryDirectory() as directory:
            result = subprocess.run(
                ["bash", "-c", stub + "\n" + local + "\nbuild_modular_local arm\necho done:$MODULE_PACKAGING\n", "test", directory],
                check=True, capture_output=True, text=True, env=dict(os.environ, MODULE_PACKAGING="outer", AMBIENT_TV_MODULE_BUILD_VERSION="8001800000000000"),
            ).stdout.splitlines()
        self.assertEqual(result[0], "release:arm-only:full:unset:dist/modular-local/full:8001800000000000")
        self.assertEqual(result.pop(1), "name:ambient-tv-full")
        self.assertEqual(result[1], "gradle::app:exportMonogramAdapterDex -PAPK_ABI=arm-only -PMONOGRAM_NATIVE=1")
        bundle = result[2]
        self.assertIn("--apk " + directory + "/dist/modular-local/full/ambient-tv-full-arm64-1.2.3+local.apk", bundle)
        self.assertIn("--abis arm64-v8a armeabi-v7a", bundle)
        self.assertIn("--monogram-dex-dir " + directory + "/app/build/outputs/system-modules/monogram-dex", bundle)
        self.assertIn("--label 1.2.3_local", bundle)
        self.assertIn("--version 8001800000000000", bundle)
        self.assertIn("--keystore " + directory + "/release.jks --alias key", bundle)
        self.assertIn("--output " + directory + "/dist/modular-local/modules", bundle)
        self.assertTrue(bundle.endswith("pw=sp/kp"))
        self.assertEqual(result[3], "release:arm-only:modular-preview:0:dist/modular-local/modular:8001800000000000")
        self.assertEqual(result[4], "name:ambient-tv-modular")
        # Stages run in subshells: the caller's packaging and DIST_DIR stay untouched.
        self.assertEqual(result[-1], "done:outer")

    def test_partial_mpv_marker_cannot_certify_stale_x86_audio(self):
        # Main's per-ABI publication receipts (mpv_runtime_stamp.sh) replace the
        # global "abis=" marker list: an ARM-only build never certifies old x86 files.
        commit = "a" * 40
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "scripts").mkdir()
            script = root / "scripts/prepare_local_audio.sh"
            shutil.copyfile(ROOT / "scripts/prepare_local_audio.sh", script)
            shutil.copyfile(ROOT / "scripts/mpv_runtime_stamp.sh", root / "scripts/mpv_runtime_stamp.sh")
            (root / "scripts/prepare_svp_sources.sh").write_text('printf "%064d\\n" 1\n')
            (root / "scripts/mpv_patch_hash.sh").write_text('printf "%064d\\n" 2\n')
            shim = root / "native/ambientmpv/ambientmpv.c"
            shim.parent.mkdir(parents=True)
            shim.write_text("shim")
            (root / "gradle").mkdir()
            (root / "gradle/external-versions.properties").write_text(
                f"MPV_ANDROID_REF=mpvref\nFFMPEG_REF=pin\nFFMPEG_COMMIT={commit}\n")
            jni = root / "app/src/main/jniLibs"
            jni.mkdir(parents=True)
            (jni / ".mpv-version").write_text(f"mpv_android_ref=mpvref\nffmpeg_ref=pin\nffmpeg_commit={commit}\n")
            for abi, arch in (("arm64-v8a", "arm64"), ("armeabi-v7a", "armv7l"), ("x86", "x86")):
                include = root / ".native/mpv-android/buildscripts/prefix" / arch / "include"
                for header in ("libavcodec/avcodec.h", "libavutil/avutil.h", "libavutil/audio_fifo.h", "libavutil/opt.h", "libswresample/swresample.h"):
                    path = include / header
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text("header")
                (jni / abi).mkdir()
                for lib in ("mpv", "ambientmpv", "avcodec", "avutil", "swresample"):
                    (jni / abi / f"lib{lib}.so").write_text("binary")
            # This build published only the ARM ABIs; x86 keeps stale libraries without a receipt.
            for abi in ("arm64-v8a", "armeabi-v7a"):
                subprocess.run(["bash", "-c", '. "$1/scripts/mpv_runtime_stamp.sh"; mpv_runtime_publish "$1" "$2" 1 mpvref pin "$3"',
                                "publish", str(root), str(jni / abi), commit], check=True)
            env = dict(os.environ, MPV_BUILD_ROOT=str(root / ".native/mpv-android"), FFMPEG_REF="pin")
            env.pop("MPV_ANDROID_REF", None)
            env.pop("MPV_ENABLE_VULKAN", None)
            def check(*abis):
                return subprocess.run(["bash", str(script), "--check", *abis], env=env, capture_output=True).returncode
            self.assertEqual(0, check("arm64-v8a", "armeabi-v7a"))
            self.assertNotEqual(0, check("arm64-v8a", "x86"))

if __name__ == "__main__":
    unittest.main()
