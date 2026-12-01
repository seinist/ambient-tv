"""Exercise the actual cache verifier for all ABIs and negative provenance cases."""
import hashlib
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

VERIFIER = Path(__file__).resolve().parents[1] / "verify_vlc_cached_aar.py"
ABIS = {"armeabi-v7a": (1, 40), "arm64-v8a": (2, 183), "x86": (1, 3), "x86_64": (2, 62)}


def elf_header(abi, alignment=16384):
    elf_class, machine = ABIS[abi]
    ident = b"\x7fELF" + bytes([elf_class, 1, 1]) + bytes(9)
    ehsize, phsize = (52, 32) if elf_class == 1 else (64, 56)
    # Minimal structurally valid ELF with one PT_LOAD, or deliberately none.
    count = int(alignment is not None)
    size = ehsize + count * phsize
    if elf_class == 1:
        header = struct.pack("<16sHHIIIIIHHHHHH", ident, 3, machine, 1, 0,
                             ehsize if count else 0, 0, 0, ehsize, phsize, count, 0, 0, 0)
        segment = struct.pack("<IIIIIIII", 1, 0, 0, 0, size, size, 5, alignment or 0)
    else:
        header = struct.pack("<16sHHIQQQIHHHHHH", ident, 3, machine, 1, 0,
                             ehsize if count else 0, 0, 0, ehsize, phsize, count, 0, 0, 0)
        segment = struct.pack("<IIQQQQQQ", 1, 5, 0, 0, 0, size, size, alignment or 0)
    return header + (segment if count else b"")


class VlcCachedAarTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        subprocess.run(["git", "init", "-q", str(self.root)], check=True)
        subprocess.run(["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                        "commit", "--allow-empty", "-qm", "fixture"], cwd=self.root, check=True)
        self.head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=self.root, text=True).strip()
        self.directory = self.root / "native/vlc-aar/build/experimental"
        self.directory.mkdir(parents=True)
        self.aar = self.directory / "libvlc-vulkan-ahb-experimental.aar"
        self.receipt = self.directory / "native-link-receipt.txt"

    def fixture(self, abi, actual_abi=None, bad_digest=False, bridge=True, alignment=16384,
                jni_alignment=16384, libraries=None):
        data, jni = libraries if libraries is not None else (
            elf_header(actual_abi or abi, alignment), elf_header(actual_abi or abi, jni_alignment))
        with zipfile.ZipFile(self.aar, "w") as archive:
            archive.writestr("assets/ambient-vlc-extended-v1", b"AHB DOVI FEL HDR10PLUS\n")
            if bridge:
                archive.writestr("assets/ambient-vlc-svp-hdr-v1", b"SVP HDR10PLUS FEL SCENE 1\n")
            archive.writestr(f"jni/{abi}/libvlc.so", data)
            archive.writestr(f"jni/{abi}/libvlcjni.so", jni)
        digest = hashlib.sha256(data).hexdigest()
        jni_digest = hashlib.sha256(jni).hexdigest()
        self.receipt.write_text("source_hash=source\ntoolchain_hash=toolchain\nambient_head=original\n"
                                f"abi={abi}\n{digest}  libvlc.so\n"
                                f"{'0'*64 if bad_digest else jni_digest}  libvlcjni.so\n"
                                f"aar_sha256={hashlib.sha256(self.aar.read_bytes()).hexdigest()}\n")

    def verify(self, abi, source="source", toolchain="toolchain"):
        return subprocess.run([sys.executable, str(VERIFIER), abi, source, toolchain],
                              cwd=self.root, capture_output=True, text=True)

    def test_accepts_all_four_abis_and_updates_provenance(self):
        for abi in ABIS:
            with self.subTest(abi=abi):
                self.fixture(abi)
                result = self.verify(abi)
                self.assertEqual(0, result.returncode, result.stderr)
                lines = self.receipt.read_text().splitlines()
                self.assertIn("ambient_head=" + self.head, lines)
                self.assertIn("cached_from_head=original", lines)

    def test_recertification_preserves_origin_and_emits_digest_bound_elf_report(self):
        for abi in ABIS:
            with self.subTest(abi=abi):
                self.fixture(abi)
                report = self.directory / "native-link-elf.txt"
                self.assertEqual(0, self.verify(abi).returncode)
                for attempt in range(2):
                    subprocess.run(["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                                    "commit", "--allow-empty", "-qm", f"recertify {abi} {attempt}"],
                                   cwd=self.root, check=True)
                    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=self.root, text=True).strip()
                    result = self.verify(abi)
                    self.assertEqual(0, result.returncode, result.stderr)
                    lines = self.receipt.read_text().splitlines()
                    self.assertEqual(["cached_from_head=original"],
                                     [x for x in lines if x.startswith("cached_from_head=")])
                    self.assertIn("ambient_head=" + head, lines)
                    evidence = report.read_text()
                    self.assertIn("cached_from_head=original", evidence)
                    self.assertIn("ambient_head=" + head, evidence)
                    self.assertIn("aar_sha256=" + hashlib.sha256(self.aar.read_bytes()).hexdigest(), evidence)
                    for name in ("libvlc.so", "libvlcjni.so"):
                        digest = hashlib.sha256(elf_header(abi)).hexdigest()
                        self.assertIn(f"===== jni/{abi}/{name} sha256={digest} =====", evidence)
                    self.assertEqual(2, evidence.count("ELF Header:"))
                    self.assertEqual(2, evidence.count("Program Headers:"))

    def test_rejects_ambiguous_provenance_before_publication(self):
        for field in ("ambient_head", "cached_from_head", "source_hash", "toolchain_hash", "aar_sha256"):
            with self.subTest(field=field):
                self.fixture("x86")
                self.assertEqual(0, self.verify("x86").returncode)
                report = self.directory / "native-link-elf.txt"
                before_report = report.read_bytes()
                with self.receipt.open("a") as stream:
                    stream.write(field + "=ambiguous\n")
                before = self.receipt.read_bytes()
                result = self.verify("x86")
                self.assertNotEqual(0, result.returncode)
                self.assertIn("invalid receipt field: " + field, result.stderr)
                self.assertEqual(before, self.receipt.read_bytes())
                self.assertEqual(before_report, report.read_bytes())

    def test_rejects_extended_aar_without_svp_bridge(self):
        self.fixture("arm64-v8a", bridge=False)
        result = self.verify("arm64-v8a")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("SVP HDR bridge capability mismatch", result.stderr)

    def test_rejects_mislabeled_elf_even_with_matching_digests(self):
        for abi, actual in (("x86", "armeabi-v7a"), ("arm64-v8a", "x86_64"),
                            ("x86_64", "x86"), ("armeabi-v7a", "arm64-v8a")):
            with self.subTest(abi=abi, actual=actual):
                self.fixture(abi, actual)
                before = self.receipt.read_bytes()
                result = self.verify(abi)
                self.assertNotEqual(0, result.returncode)
                self.assertIn("ELF ABI mismatch", result.stderr)
                self.assertEqual(before, self.receipt.read_bytes())

    def test_rejects_wrong_source_toolchain_and_digest(self):
        self.fixture("x86")
        for args, message in ((("x86", "different"), "source identity mismatch"),
                              (("x86", "source", "different"), "toolchain identity mismatch")):
            result = self.verify(*args)
            self.assertNotEqual(0, result.returncode)
            self.assertIn(message, result.stderr)
        self.fixture("x86", bad_digest=True)
        result = self.verify("x86")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("digest mismatch", result.stderr)

    def test_rejects_missing_or_small_load_alignment_before_receipt_update(self):
        for abi in ABIS:
            for alignment in (None, 4096):
                for name in ("libvlc.so", "libvlcjni.so"):
                    with self.subTest(abi=abi, alignment=alignment, name=name):
                        self.fixture(abi, **{"alignment" if name == "libvlc.so" else "jni_alignment": alignment})
                        before = self.receipt.read_bytes()
                        result = self.verify(abi)
                        self.assertNotEqual(0, result.returncode)
                        self.assertIn(name + " ELF LOAD alignment mismatch", result.stderr)
                        self.assertEqual(before, self.receipt.read_bytes())


    def test_exact_native_abi_set_before_receipt_update(self):
        for abi in ABIS:
            for extra in (*[a for a in ABIS if a != abi], "unknown", abi + "/nested"):
                for name in ("libvlc.so", "libvlcjni.so"):
                    with self.subTest(abi=abi, extra=extra, name=name):
                        self.fixture(abi)
                        self.append_member(f"jni/{extra}/{name}", b"not a validated ELF")
                        before = self.receipt.read_bytes()
                        result = self.verify(abi)
                        self.assertNotEqual(0, result.returncode)
                        self.assertIn("AAR native ABI set mismatch", result.stderr)
                        self.assertEqual(before, self.receipt.read_bytes())

    def append_member(self, path, data):
        with zipfile.ZipFile(self.aar, "a") as archive:
            archive.writestr(path, data)
        lines = self.receipt.read_text().splitlines()
        lines = [line for line in lines if not line.startswith("aar_sha256=")]
        lines.append("aar_sha256=" + hashlib.sha256(self.aar.read_bytes()).hexdigest())
        self.receipt.write_text("\n".join(lines) + "\n")

    def test_unrelated_archive_members_are_preserved(self):
        for abi in ABIS:
            with self.subTest(abi=abi):
                self.fixture(abi)
                self.append_member("assets/libvlc.so", b"not a JNI payload")
                self.append_member(f"jni/{abi}/other.so", b"unrelated payload")
                result = self.verify(abi)
                self.assertEqual(0, result.returncode, result.stderr)


if __name__ == "__main__":
    unittest.main()
