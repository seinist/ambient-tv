import importlib.util
import pathlib
import struct
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("verify_apk", pathlib.Path(__file__).resolve().parents[1] / "verify_frame_transport_apk.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

def elf(build_id=b"abcd", machine=183):
    header = bytearray(64)
    header[:6] = b"\x7fELF\x02\x01"
    struct.pack_into("<H", header, 18, machine)
    struct.pack_into("<Q", header, 32, 64)
    struct.pack_into("<HH", header, 54, 56, 1)
    note = struct.pack("<III", 4, len(build_id), 3) + b"GNU\0" + build_id
    note += bytes((-len(note)) % 4)
    phdr = struct.pack("<IIQQQQQQ", 4, 0, 120, 0, 0, len(note), len(note), 4)
    return bytes(header) + phdr + note

class FrameTransportApkTests(unittest.TestCase):
    def test_identity(self):
        self.assertEqual(module.elf_identity(elf()), (2, 183, b"abcd"))
        self.assertEqual(module.elf_identity(elf() + b"stripped section data"), (2, 183, b"abcd"))

    def test_actual_zip_contract(self):
        with tempfile.TemporaryDirectory() as work:
            root = pathlib.Path(work)
            abi = "arm64-v8a"
            (root / abi).mkdir()
            for lib in module.LIBS:
                (root / abi / lib).write_bytes(elf())
            apk = root / "app.apk"
            def write(stale=False, missing=False):
                with zipfile.ZipFile(apk, "w") as z:
                    for i, lib in enumerate(module.LIBS):
                        if missing and i == 0:
                            continue
                        z.writestr(f"lib/{abi}/{lib}", elf(b"stale" if stale and i == 0 else b"abcd"))
            write()
            module.verify(apk, root, {abi})
            with self.assertRaises(ValueError):
                module.verify(apk, root, {"x86"})
            write(stale=True)
            with self.assertRaisesRegex(ValueError, "stale build ID"):
                module.verify(apk, root, {abi})
            write(missing=True)
            with self.assertRaisesRegex(ValueError, "missing/duplicate"):
                module.verify(apk, root, {abi})

if __name__ == "__main__":
    unittest.main()
