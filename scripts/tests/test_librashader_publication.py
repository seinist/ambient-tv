"""Exercise the actual publication helper with controlled strip/readelf tools."""
import importlib.util
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location(
    "publication", Path(__file__).resolve().parents[1] / "librashader_publication.py"
)
publication = importlib.util.module_from_spec(spec)
spec.loader.exec_module(publication)


def elf_fixture(abi, payload=b"fixture"):
    elf_class, machine, size, size_offset = publication.ABI_HEADERS[abi]
    header = bytearray(size)
    header[:7] = b"\x7fELF" + bytes((elf_class, 1, 1))
    struct.pack_into("<HHI", header, 16, 3, machine, 1)
    struct.pack_into("<H", header, size_offset, size)
    return bytes(header) + payload


class LibrashaderPublicationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source = self.root / "cargo.so"
        self.dest = self.root / "jni" / "liblibrashader_capi.so"
        self.stamp = self.dest.with_name(".librashader-vulkan-pin")
        self.expected = "pin recipe toolchain"
        self.abi = "arm64-v8a"
        self.strip = self.tool("strip", "exit 0")
        self.readelf = self.tool("readelf", "echo 'LOAD 0x0 0x0 0x0 0x40 0x40 R E 0x4000'")
        self.source.write_bytes(elf_fixture(self.abi, b"old"))
        self.publish()

    def tool(self, name, body):
        path = self.root / name
        path.write_text("#!/bin/sh\nset -eu\n" + body + "\n")
        path.chmod(0o755)
        return str(path)

    def publish(self):
        publication.publish(self.abi, self.source, self.dest, self.stamp,
                            self.expected, self.strip, self.readelf)

    def cached(self):
        return publication.cached(self.abi, self.dest, self.stamp, self.expected)

    def assert_clean(self):
        self.assertFalse(list(self.dest.parent.glob(".librashader-stage-*")))

    def test_digest_bound_cache(self):
        self.assertTrue(self.cached())
        original = self.stamp.read_text()
        self.stamp.write_text(self.expected)  # legacy receipt
        self.assertFalse(self.cached())
        self.stamp.write_text(original)
        self.assertFalse(publication.cached(self.abi, self.dest, self.stamp, "different recipe"))
        self.dest.write_bytes(elf_fixture(self.abi, b"mutated"))
        self.assertFalse(self.cached())
        self.source.write_bytes(elf_fixture(self.abi, b"new"))
        self.publish()
        self.assertTrue(self.cached())
        self.assertEqual(self.dest.read_bytes(), self.source.read_bytes())
        self.assertNotEqual(original, self.stamp.read_text())
        self.assert_clean()

    def test_all_abi_pairs(self):
        for actual in publication.ABI_HEADERS:
            self.source.write_bytes(elf_fixture(actual))
            for requested in publication.ABI_HEADERS:
                with self.subTest(actual=actual, requested=requested):
                    if actual == requested:
                        publication.verify_header(self.source, requested)
                    else:
                        with self.assertRaises(ValueError):
                            publication.verify_header(self.source, requested)

    def test_failed_validation_preserves_existing_publication(self):
        old = self.dest.read_bytes(), self.stamp.read_bytes()
        for fault in ("strip", "wrong-abi", "truncated", "alignment", "readelf"):
            with self.subTest(fault=fault):
                self.strip = self.tool("strip", 'printf corrupt > "$2"; exit 1' if fault == "strip" else "exit 0")
                self.readelf = self.tool("readelf", "exit 1" if fault == "readelf" else
                                         "echo 'LOAD 0x0 0x0 0x0 0x40 0x40 R E 0x1000'" if fault == "alignment" else
                                         "echo 'LOAD 0x0 0x0 0x0 0x40 0x40 R E 0x4000'")
                self.source.write_bytes(b"\x7fELF" if fault == "truncated" else
                                        elf_fixture("x86" if fault == "wrong-abi" else self.abi, b"new"))
                with self.assertRaises((ValueError, subprocess.CalledProcessError)):
                    self.publish()
                self.assertEqual((self.dest.read_bytes(), self.stamp.read_bytes()), old)
                self.assertTrue(self.cached())
                self.assert_clean()

    def test_interrupted_receipt_publication_is_cache_miss(self):
        old_receipt = self.stamp.read_bytes()
        self.source.write_bytes(elf_fixture(self.abi, b"new"))
        replace = publication.os.replace

        def fail_receipt(src, dst):
            if dst == self.stamp:
                raise OSError("receipt rename interrupted")
            replace(src, dst)

        with patch.object(publication.os, "replace", side_effect=fail_receipt):
            with self.assertRaises(OSError):
                self.publish()
        self.assertEqual(self.dest.read_bytes(), self.source.read_bytes())
        self.assertEqual(self.stamp.read_bytes(), old_receipt)
        self.assertFalse(self.cached())
        self.assert_clean()
        self.publish()
        self.assertTrue(self.cached())



class LibrashaderAbiRequestTest(unittest.TestCase):
    def test_preflight_validates_entire_request_without_globbing(self):
        runner = Path(__file__).resolve().parents[1] / "build_librashader_android.sh"
        # Run the actual entry preflight alone for successful requests; invalid
        # requests also exercise the complete script before toolchain lookup.
        prefix, separator, _ = runner.read_text().partition('ROOT="$(cd ')
        self.assertTrue(separator)
        defaults = ["arm64-v8a", "armeabi-v7a", "x86", "x86_64"]
        cases = [
            (None, defaults), ("", defaults),
            ("x86 x86 arm64-v8a x86_64 arm64-v8a", ["x86", "arm64-v8a", "x86_64"]),
            (" \tx86\narm64-v8a\t x86 \n", ["x86", "arm64-v8a"]),
            ("x86_64", ["x86_64"]),
            ("armeabi-v7a arm64-v8a", ["armeabi-v7a", "arm64-v8a"]),
            *[(value, None) for value in (" ", "\t\n", "x86 bogus", "bogus x86",
                                          "*", "x86*", "x86 ?86", "x86 [a-z]*",
                                          "x86;echo", "x86 $(touch pwn)")],
        ]
        with tempfile.TemporaryDirectory() as tmp:
            for abi in defaults:
                (Path(tmp) / abi).touch()
            for value, expected in cases:
                with self.subTest(value=value):
                    env = dict(os.environ)
                    env.pop("CARGO_ENCODED_RUSTFLAGS", None)
                    env.pop("LIBRASHADER_ABIS", None)
                    if value is not None:
                        env["LIBRASHADER_ABIS"] = value
                    if expected is None:
                        run = subprocess.run(["bash", str(runner)], cwd=tmp, env=env,
                                             capture_output=True, text=True, timeout=10)
                        self.assertNotEqual(run.returncode, 0)
                        self.assertRegex(run.stderr, r"Unknown ABI|No librashader ABIs requested")
                        self.assertEqual(run.stdout, "")
                    else:
                        run = subprocess.run(["bash", "-c", prefix + 'printf "%s\\n" "${abis[@]}"'],
                                             cwd=tmp, env=env, capture_output=True, text=True, timeout=10)
                        self.assertEqual(run.returncode, 0, run.stderr)
                        self.assertEqual(run.stdout.splitlines(), expected)
            self.assertFalse((Path(tmp) / "pwn").exists())

if __name__ == "__main__":
    unittest.main()
