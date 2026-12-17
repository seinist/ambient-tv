import hashlib
import os
import shlex
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "build_svp_android.sh"
ABIS = ("arm64-v8a", "armeabi-v7a")
ELF_ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}


def elf_fixture(abi, alignment):
    """Minimal ET_DYN with one LOAD and a DYNAMIC naming its SONAME, parsed by real
    readelf; not an Android binary. build_svp_android.sh requires the exact SONAME."""
    elf_class, machine = ELF_ABIS[abi]
    ident = b"\x7fELF" + bytes((elf_class, 1, 1)) + bytes(9)
    strings = b"\0libambientsvp.so\0"
    if elf_class == 2:
        dynamic_offset = 64 + 2 * 56
        strtab = dynamic_offset + 4 * 16
        size = strtab + len(strings)
        header = struct.pack("<16sHHIQQQIHHHHHH", ident, 3, machine, 1, 0, 64, 0,
                             0, 64, 56, 2, 0, 0, 0)
        load = struct.pack("<IIQQQQQQ", 1, 5, 0, 0, 0, size, size, alignment)
        dynamic = struct.pack("<IIQQQQQQ", 2, 6, dynamic_offset, dynamic_offset, dynamic_offset, 64, 64, 8)
        entries = struct.pack("<qQqQqQqQ", 14, 1, 5, strtab, 10, len(strings), 0, 0)
    else:
        dynamic_offset = 52 + 2 * 32
        strtab = dynamic_offset + 4 * 8
        size = strtab + len(strings)
        header = struct.pack("<16sHHIIIIIHHHHHH", ident, 3, machine, 1, 0, 52, 0,
                             0, 52, 32, 2, 0, 0, 0)
        load = struct.pack("<IIIIIIII", 1, 0, 0, 0, size, size, 5, alignment)
        dynamic = struct.pack("<IIIIIIII", 2, dynamic_offset, dynamic_offset, dynamic_offset, 32, 32, 6, 4)
        entries = struct.pack("<iIiIiIiI", 14, 1, 5, strtab, 10, len(strings), 0, 0)
    return header + load + dynamic + entries + strings


class SvpAndroidPublicationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for path in ("scripts", "native/ambientsvp", "app/src/main/jniLibs", "bin", "ndk", "home"):
            (self.root / path).mkdir(parents=True)
        shutil.copyfile(SCRIPT, self.root / "scripts/build_svp_android.sh")
        shutil.copyfile(SCRIPT.with_name("check_elf_page_alignment.py"),
                        self.root / "scripts/check_elf_page_alignment.py")
        readelf = shutil.which("llvm-readelf") or shutil.which("readelf")
        if readelf is None:
            self.skipTest("Host llvm-readelf or readelf required for ELF admission tests")
        reader = self.root / "ndk/toolchains/llvm/prebuilt/fixture/bin/llvm-readelf"
        reader.parent.mkdir(parents=True)
        reader.symlink_to(readelf)
        fixtures = self.root / "elf"
        fixtures.mkdir()
        for abi in ELF_ABIS:
            for alignment in (4096, 16384):
                (fixtures / f"{abi}-{alignment}.so").write_bytes(elf_fixture(abi, alignment))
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
    fixture_abi="$abi"
    alignment=16384
    if [[ "${WRONG_ABI:-}" == "$abi" ]]; then fixture_abi=x86; fi
    if [[ "${LOW_ALIGNMENT_ABI:-}" == "$abi" ]]; then alignment=4096; fi
    cp "$ELF_FIXTURES/$fixture_abi-$alignment.so" "$out/$abi/libambientsvp.so"
    printf '%s:%s' "$PAYLOAD" "$abi" >> "$out/$abi/libambientsvp.so"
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
                    "SVP_ABIS": " ".join(ABIS), "BUILD_LOG": str(self.log), "PAYLOAD": "original",
                    "ELF_FIXTURES": str(fixtures)}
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

    def assert_payload(self, abi, payload):
        self.assertEqual(elf_fixture(abi, 16384) + f"{payload}:{abi}".encode(),
                         (self.libs / abi / "libambientsvp.so").read_bytes())

    def assert_receipt(self, abi):
        binary = self.libs / abi / "libambientsvp.so"
        key = self.original[abi].splitlines()[0]
        expected = key + b"\n" + hashlib.sha256(binary.read_bytes()).hexdigest().encode() + b"\n"
        self.assertEqual(expected, (self.libs / abi / ".svp-engine").read_bytes())

    def test_substituted_same_abi_payload_and_old_receipt_rebuild_only_affected_abi(self):
        abi = ABIS[0]
        binary = self.libs / abi / "libambientsvp.so"
        marker = self.libs / abi / ".svp-engine"
        # Alter bytes without changing ELF class, size, machine or alignment.
        original = binary.read_bytes()
        binary.write_bytes(original[:-1] + bytes((original[-1] ^ 1,)))
        self.run_build(PAYLOAD="repaired")
        self.assert_payload(abi, "repaired")
        self.assert_receipt(abi)
        self.assert_payload(ABIS[1], "original")
        self.assertEqual(self.original[ABIS[1]], (self.libs / ABIS[1] / ".svp-engine").read_bytes())
        self.assertEqual(["test", abi, "notices"], self.log.read_text().splitlines())
        self.log.unlink()
        marker.write_bytes(self.original[abi].splitlines()[0] + b"\n")
        self.run_build(PAYLOAD="migrated")
        self.assert_payload(abi, "migrated")
        self.assert_receipt(abi)
        self.assertEqual(["test", abi, "notices"], self.log.read_text().splitlines())
        self.log.unlink()
        self.run_build(PAYLOAD="unused")
        self.assert_payload(abi, "migrated")
        self.assertFalse(self.log.exists())

    def test_payload_hash_failure_does_not_publish(self):
        real_hash = shutil.which("sha256sum")
        self.assertIsNotNone(real_hash)
        # Build-key hashing uses a pipe; payload hashing reads a regular file.
        self.write("bin/sha256sum", '#!/bin/bash\nif [[ -f /dev/stdin ]]; then exit 1; fi\nexec '
                   + shlex.quote(real_hash) + ' "$@"\n', True)
        self.run_build(False, REBUILD_SVP="1", PAYLOAD="new")
        self.assert_old_payloads()
        self.assert_unmarked()
        (self.root / "bin/sha256sum").unlink()
        self.run_build(PAYLOAD="retry")
        for abi in ABIS:
            self.assert_payload(abi, "retry")
            self.assert_receipt(abi)

    def assert_old_payloads(self):
        for abi in ABIS:
            self.assert_payload(abi, "original")

    def assert_unmarked(self):
        for abi in ABIS:
            self.assertFalse((self.libs / abi / ".svp-engine").exists())

    def test_second_abi_failure_preserves_payload_and_invalidates_markers(self):
        self.run_build(False, REBUILD_SVP="1", PAYLOAD="new", FAIL_ABI=ABIS[1])
        self.assert_old_payloads()
        self.assert_unmarked()
        self.run_build(PAYLOAD="retry")
        for abi in ABIS:
            self.assert_payload(abi, "retry")
            self.assert_receipt(abi)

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
        self.assert_payload(ABIS[0], "new")
        self.assert_payload(ABIS[1], "original")
        self.assertEqual(self.original[ABIS[1]], (self.libs / ABIS[1] / ".svp-engine").read_bytes())
        for abi in ABIS:
            self.assert_receipt(abi)
            self.assertEqual([], list((self.libs / abi).glob("libsvpflow*.so")))
        self.assertEqual(["test", ABIS[0], "notices"], self.log.read_text().splitlines())

    def test_invalid_fresh_elf_cannot_publish(self):
        for setting in ("WRONG_ABI", "LOW_ALIGNMENT_ABI"):
            with self.subTest(setting=setting):
                self.run_build(False, REBUILD_SVP="1", PAYLOAD="new", **{setting: ABIS[1]})
                self.assert_old_payloads()
                self.assert_unmarked()

    def test_matching_stamp_does_not_admit_wrong_or_misaligned_cached_elf(self):
        for invalid in (elf_fixture("x86", 16384), elf_fixture(ABIS[0], 4096), b"not an ELF"):
            with self.subTest(invalid=invalid[:20]):
                self.log.unlink(missing_ok=True)
                (self.libs / ABIS[0] / "libambientsvp.so").write_bytes(invalid)
                # Even a matching digest must not bypass ELF admission.
                key = self.original[ABIS[0]].splitlines()[0]
                (self.libs / ABIS[0] / ".svp-engine").write_bytes(
                    key + b"\n" + hashlib.sha256(invalid).hexdigest().encode() + b"\n")
                self.run_build(PAYLOAD="repaired")
                self.assert_payload(ABIS[0], "repaired")
                self.assert_payload(ABIS[1], "original")
                self.assertEqual(["test", ABIS[0], "notices"], self.log.read_text().splitlines())

    def test_all_supported_elf_architectures(self):
        self.run_build(REBUILD_SVP="1", PAYLOAD="all", SVP_ABIS=" ".join(ELF_ABIS))
        for abi in ELF_ABIS:
            self.assert_payload(abi, "all")
            self.assertTrue((self.libs / abi / ".svp-engine").is_file())

    def test_encoded_flags_even_empty_cannot_bypass_canonical_flags(self):
        for encoded in ("", "-C\x1ftarget-cpu=native"):
            self.run_build(False, CARGO_ENCODED_RUSTFLAGS=encoded, REBUILD_SVP="1")
            self.assertFalse(self.log.exists())
            self.assert_old_payloads()
            for abi in ABIS:
                self.assertEqual(self.original[abi], (self.libs / abi / ".svp-engine").read_bytes())

    def test_duplicate_abis_build_and_publish_once_in_first_seen_order(self):
        selected = " ".join((ABIS[1], ABIS[0], ABIS[1], ABIS[0]))
        self.run_build(REBUILD_SVP="1", PAYLOAD="new", SVP_ABIS=selected)
        for abi in ABIS:
            self.assert_payload(abi, "new")
            self.assert_receipt(abi)
        self.assertEqual(["test", ABIS[1], ABIS[0], "notices"], self.log.read_text().splitlines())
        self.log.unlink()
        self.run_build(PAYLOAD="unused", SVP_ABIS=selected)
        self.assertFalse(self.log.exists())
        for abi in ABIS:
            self.assert_payload(abi, "new")

    def test_publication_move_failure_leaves_only_complete_receipts(self):
        real_mv = shutil.which("mv")
        self.assertIsNotNone(real_mv)
        self.write("bin/mv", '#!/bin/bash\nif [[ "${@: -1}" == "$FAIL_DEST" ]]; then exit 1; fi\nexec '
                   + shlex.quote(real_mv) + ' "$@"\n', True)
        for filename in ("libambientsvp.so", ".svp-engine"):
            with self.subTest(filename=filename):
                self.log.unlink(missing_ok=True)
                self.run_build(False, REBUILD_SVP="1", PAYLOAD="new",
                               FAIL_DEST=str(self.libs / ABIS[1] / filename))
                self.assert_payload(ABIS[0], "new")
                self.assert_payload(ABIS[1], "original" if filename == "libambientsvp.so" else "new")
                self.assertFalse((self.libs / ABIS[1] / ".svp-engine").exists())
                if filename == "libambientsvp.so":
                    self.assert_unmarked()
                    retry_abis = list(ABIS)
                else:
                    self.assert_receipt(ABIS[0])
                    retry_abis = [ABIS[1]]
                self.log.unlink()
                self.run_build(PAYLOAD="retry")
                self.assertEqual(["test", *retry_abis, "notices"], self.log.read_text().splitlines())
                for abi in ABIS:
                    self.assert_payload(abi, "retry" if abi in retry_abis else "new")
                    self.assert_receipt(abi)
                self.run_build(REBUILD_SVP="1", PAYLOAD="original")

    def test_cache_hit_skips_all_builds(self):
        self.run_build(PAYLOAD="unused")
        self.assert_old_payloads()
        self.assertFalse(self.log.exists())


if __name__ == "__main__":
    unittest.main()
