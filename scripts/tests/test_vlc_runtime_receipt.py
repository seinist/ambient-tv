"""Exercise the local VLC AAR publication gate using real cross-linked ELF files."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import vlc_runtime_receipt as receipt


@unittest.skipUnless(shutil.which("clang") and shutil.which("ld.lld") and
                     (shutil.which("readelf") or shutil.which("llvm-readelf")), "ELF tools unavailable")
class VlcRuntimeReceiptTest(unittest.TestCase):
    def setUp(self):
        env = mock.patch.dict(os.environ)
        env.start()
        self.addCleanup(env.stop)
        os.environ.pop("ANDROID_NDK", None)
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.linked = self.root / "linked"
        self.dest = self.root / "installed"
        self.aar = self.root / "candidate.aar"
        self.info = receipt.identity("source", "toolchain", "svp", "1", list(receipt.ABI))
        source = self.root / "fixture.c"
        source.write_text("int fixture(void) { return 7; }\n")
        triples = {"arm64-v8a": "aarch64-linux-android29", "armeabi-v7a": "armv7a-linux-androideabi29",
                   "x86": "i686-linux-android29", "x86_64": "x86_64-linux-android29"}
        for abi, triple in triples.items():
            path = self.linked / abi
            path.mkdir(parents=True)
            for align in (4096, 16384):
                subprocess.run(["clang", "--target=" + triple, "-fuse-ld=lld", "-nostdlib", "-shared",
                                "-Wl,-z,max-page-size=" + str(align), str(source), "-o", str(path / str(align))],
                               check=True, capture_output=True)
            for name in receipt.LIBS:
                shutil.copyfile(path / "16384", path / name)

    def package(self, replacements=None, mode="1", abis=None):
        replacements = replacements or {}
        with zipfile.ZipFile(self.aar, "w") as z:
            if mode == "1":
                for name, value in receipt.MARKERS.items():
                    z.writestr(name, value)
            for abi in abis or self.info["abis"]:
                for name in receipt.LIBS:
                    path = f"jni/{abi}/{name}"
                    z.writestr(path, replacements.get(path, (self.linked / abi / name).read_bytes()))

    def test_ndk_readelf_resolution(self):
        ndk = self.root / "NDK path"
        tool = ndk / "toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-readelf"
        tool.parent.mkdir(parents=True)
        with mock.patch.dict(os.environ, {"ANDROID_NDK": str(ndk)}):
            with self.assertRaises(ValueError):
                receipt.resolve_readelf()
            tool.symlink_to(shutil.which("readelf") or shutil.which("llvm-readelf"))
            self.assertEqual(receipt.resolve_readelf(), str(tool))
            self.package()
            receipt.publish(self.aar, self.dest, self.linked, self.info)
            receipt.check(self.dest, self.info)
            other = ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
            other.parent.mkdir(parents=True)
            other.symlink_to(tool)
            with self.assertRaises(ValueError):
                receipt.resolve_readelf()

    def test_valid_and_stale(self):
        self.package()
        receipt.publish(self.aar, self.dest, self.linked, self.info)
        receipt.check(self.dest, self.info)
        for field in ("source", "toolchain", "svp", "mode", "abis"):
            with self.subTest(field=field), self.assertRaises(ValueError):
                receipt.check(self.dest, dict(self.info, **{field: "different"}))
        for abi in receipt.ABI:
            marker = self.dest / (".vlc-source-" + abi)
            marker.unlink()
            with self.assertRaises(OSError):
                receipt.check(self.dest, self.info)
            marker.write_text("source\n")
        with (self.dest / receipt.AAR).open("ab") as out:
            out.write(b"corrupt")
        with self.assertRaises(ValueError):
            receipt.check(self.dest, self.info)

    def test_reject_invalid_preserve_installed(self):
        self.package()
        receipt.publish(self.aar, self.dest, self.linked, self.info)
        before = (self.dest / receipt.RECEIPT).read_bytes()
        for abi in receipt.ABI:
            for name in receipt.LIBS:
                path = self.linked / abi / name
                original = path.read_bytes()
                for data in ((self.linked / abi / "4096").read_bytes(), b"bad", (self.linked / next(a for a in receipt.ABI if a != abi) / "16384").read_bytes()):
                    path.write_bytes(data)
                    self.package()
                    with self.assertRaises(ValueError):
                        receipt.publish(self.aar, self.dest, self.linked, self.info)
                path.write_bytes(original)
                self.package({f"jni/{abi}/{name}": b"wrong packaged bytes"})
                with self.assertRaises(ValueError):
                    receipt.publish(self.aar, self.dest, self.linked, self.info)
        self.package(mode="0")
        with self.assertRaises(ValueError):
            receipt.publish(self.aar, self.dest, self.linked, self.info)
        self.package(abis=["x86"])
        with self.assertRaises(ValueError):
            receipt.publish(self.aar, self.dest, self.linked, self.info)
        self.assertEqual((self.dest / receipt.RECEIPT).read_bytes(), before)
        receipt.check(self.dest, self.info)

    def test_interrupted_publication_and_retry(self):
        self.package()
        receipt.publish(self.aar, self.dest, self.linked, self.info)
        with mock.patch.object(receipt, "atomic_text", side_effect=OSError("injected write failure")):
            with self.assertRaises(OSError):
                receipt.publish(self.aar, self.dest, self.linked, self.info)
        self.assertFalse((self.dest / receipt.RECEIPT).exists())
        with self.assertRaises(OSError):
            receipt.check(self.dest, self.info)
        receipt.publish(self.aar, self.dest, self.linked, self.info)
        receipt.check(self.dest, self.info)
        self.package(mode="0", abis=["x86"])
        info = receipt.identity("s", "t", "v", "0", ["x86"])
        receipt.publish(self.aar, self.dest, self.linked, info)
        receipt.check(self.dest, info)
        with self.assertRaises(ValueError):
            receipt.check(self.dest, self.info)


if __name__ == "__main__":
    unittest.main()
