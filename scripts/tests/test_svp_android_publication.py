import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "build_svp_android.sh"
ABIS = ("arm64-v8a", "armeabi-v7a")


class SvpAndroidPublicationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for path in ("scripts", "native/ambientsvp", "app/src/main/jniLibs", "bin", "ndk", "home"):
            (self.root / path).mkdir(parents=True)
        shutil.copyfile(SCRIPT, self.root / "scripts/build_svp_android.sh")
        self.write("scripts/svp_dependency.py", 'print("source-fixture")\n')
        self.write("scripts/svp_pgo_metadata.sh", "")
        self.write("ndk/source.properties", "Pkg.Revision = fixture\n")
        self.write("bin/rustup", '#!/bin/bash\ncommand -v rustc\n', True)
        self.write("bin/rustc", '#!/bin/bash\necho rustc-fixture\n', True)
        self.write("bin/cargo", '''#!/bin/bash
set -eu
if [[ "$1" == test ]]; then
    echo test >> "$BUILD_LOG"
    exit 0
fi
[[ "$1" == ndk ]]
while (( $# )); do
    case "$1" in
        -t) abi="$2"; shift;;
        -o) out="$2"; shift;;
    esac
    shift
done
echo "$abi" >> "$BUILD_LOG"
mkdir -p "$out/$abi"
if [[ "${EMPTY_ABI:-}" != "$abi" ]]; then
    printf '%s:%s' "$PAYLOAD" "$abi" > "$out/$abi/libambientsvp.so"
fi
touch "$out/$abi/libsvpflow-fixture.so"
[[ "${FAIL_ABI:-}" != "$abi" ]]
''', True)
        self.write("scripts/vendor_svp_licenses.sh", '''#!/bin/bash
set -eu
echo notices >> "$BUILD_LOG"
[[ "${FAIL_NOTICES:-0}" != 1 ]]
out="$(dirname "$0")/../app/src/main/assets/licenses/open-svpflow"
mkdir -p "$out"
echo fixture > "$out/dependencies.tsv"
''')
        self.libs = self.root / "app/src/main/jniLibs"
        self.log = self.root / "build.log"
        self.env = {"PATH": f"{self.root / 'bin'}:{os.environ['PATH']}",
                    "HOME": str(self.root / "home"), "ANDROID_NDK_HOME": str(self.root / "ndk"),
                    "SVP_ABIS": " ".join(ABIS), "BUILD_LOG": str(self.log), "PAYLOAD": "original"}
        self.run_build()
        self.original = {abi: (self.libs / abi / ".svp-engine").read_bytes() for abi in ABIS}
        self.log.unlink()

    def write(self, name, content, executable=False):
        path = self.root / name
        path.write_text(content)
        if executable:
            path.chmod(0o755)

    def run_build(self, success=True, **overrides):
        result = subprocess.run(["bash", str(self.root / "scripts/build_svp_android.sh")],
                                env={**self.env, **overrides}, capture_output=True, text=True)
        self.assertEqual(result.returncode == 0, success, result.stdout + result.stderr)
        self.assertEqual([], list((self.root / "app/src/main").glob(".svp-build-*")))

    def assert_old_payloads(self):
        for abi in ABIS:
            self.assertEqual(f"original:{abi}", (self.libs / abi / "libambientsvp.so").read_text())

    def assert_unmarked(self):
        for abi in ABIS:
            self.assertFalse((self.libs / abi / ".svp-engine").exists())

    def test_second_abi_failure_preserves_payload_and_invalidates_markers(self):
        self.run_build(False, REBUILD_SVP="1", PAYLOAD="new", FAIL_ABI=ABIS[1])
        self.assert_old_payloads()
        self.assert_unmarked()
        self.run_build(PAYLOAD="retry")
        for abi in ABIS:
            self.assertEqual(f"retry:{abi}", (self.libs / abi / "libambientsvp.so").read_text())
            self.assertEqual(self.original[abi], (self.libs / abi / ".svp-engine").read_bytes())

    def test_notice_failure_preserves_payload_and_invalidates_markers(self):
        self.run_build(False, REBUILD_SVP="1", PAYLOAD="new", FAIL_NOTICES="1")
        self.assert_old_payloads()
        self.assert_unmarked()

    def test_missing_fresh_payload_cannot_reuse_old_file(self):
        self.run_build(False, REBUILD_SVP="1", PAYLOAD="new", EMPTY_ABI=ABIS[1])
        self.assert_old_payloads()
        self.assert_unmarked()

    def test_successful_subset_preserves_other_abi_and_prunes_dependencies(self):
        self.run_build(REBUILD_SVP="1", PAYLOAD="new", SVP_ABIS=ABIS[0])
        self.assertEqual(f"new:{ABIS[0]}", (self.libs / ABIS[0] / "libambientsvp.so").read_text())
        self.assertEqual(f"original:{ABIS[1]}", (self.libs / ABIS[1] / "libambientsvp.so").read_text())
        for abi in ABIS:
            self.assertEqual(self.original[abi], (self.libs / abi / ".svp-engine").read_bytes())
            self.assertEqual([], list((self.libs / abi).glob("libsvpflow*.so")))
        self.assertEqual(["test", ABIS[0], "notices"], self.log.read_text().splitlines())

    def test_cache_hit_skips_all_builds(self):
        self.run_build(PAYLOAD="unused")
        self.assert_old_payloads()
        self.assertFalse(self.log.exists())


if __name__ == "__main__":
    unittest.main()
