import hashlib
import struct
import unittest
import zlib

from export_monogram_adapter import LIBRETRO_REQUIRED
from verify_module_dex import definitions, verify_adapter


def fixture(names, references=()):
    descriptors = [("L" + name.removesuffix(".class") + ";") for name in names] + list(references)
    count = len(descriptors)
    strings, types, classes = 112, 112 + count * 4, 112 + count * 8
    map_offset = classes + len(names) * 32
    data = bytearray(map_offset + 16)
    data[:8] = b"dex\n039\0"
    for at, value in ((36, 112), (40, 0x12345678), (52, map_offset),
                      (56, count), (60, strings), (64, count), (68, types),
                      (96, len(names)), (100, classes)):
        struct.pack_into("<I", data, at, value)
    struct.pack_into("<IHHII", data, map_offset, 1, 0x1000, 0, 1, map_offset)
    for i, descriptor in enumerate(descriptors):
        desc = descriptor.encode()
        assert len(desc) < 128
        struct.pack_into("<I", data, strings + i * 4, len(data))
        struct.pack_into("<I", data, types + i * 4, i)
        if i < len(names):
            struct.pack_into("<I", data, classes + i * 32, i)
        data.extend(bytes([len(desc)]) + desc + b"\0")
    struct.pack_into("<I", data, 32, len(data))
    data[12:32] = hashlib.sha1(data[32:]).digest()
    struct.pack_into("<I", data, 8, zlib.adler32(data[12:]))
    return bytes(data)


class ModuleDexTest(unittest.TestCase):
    def test_module_ownership_and_required_classes(self):
        for module, required in (("libretrodroid", LIBRETRO_REQUIRED),):
            self.assertEqual(verify_adapter(module, {"classes.dex": fixture(required)}), set(required))
            for invalid in (required[:-1], (*required, "com/ambient/tv/Host.class")):
                with self.assertRaises(ValueError):
                    verify_adapter(module, {"classes.dex": fixture(invalid)})

    def test_private_references_are_resolved_across_all_dex_files(self):
        missing = "com/swordfish/libretrodroid/PrivateHelper"
        first = fixture(LIBRETRO_REQUIRED, [f"[L{missing};", "I", "[[B", "V", "Landroid/view/Surface;"])
        with self.assertRaisesRegex(ValueError, "missing private"):
            verify_adapter("libretrodroid", {"classes.dex": first})
        second = fixture([missing + ".class"])
        self.assertIn(missing + ".class", verify_adapter("libretrodroid", {"classes.dex": first, "classes2.dex": second}))

    def test_cross_module_types_rejected_but_host_resources_allowed(self):
        foreign = "Lorg/videolan/libvlc/LibVLC;"
        with self.assertRaisesRegex(ValueError, "another isolated module"):
            verify_adapter("libretrodroid", {"classes.dex": fixture(LIBRETRO_REQUIRED, [foreign])})
        resources = "Lcom/swordfish/libretrodroid/R$id;"
        self.assertEqual(set(LIBRETRO_REQUIRED), verify_adapter("libretrodroid",
            {"classes.dex": fixture(LIBRETRO_REQUIRED, [resources, "Lorg/videolan/libvlc/R;"])}))

    def test_rejects_duplicate_and_noncontiguous_dex(self):
        valid = fixture(LIBRETRO_REQUIRED)
        for invalid in ({"classes.dex": valid, "classes2.dex": valid}, {"classes2.dex": valid}):
            with self.assertRaises(ValueError):
                verify_adapter("libretrodroid", invalid)

    def test_checksum_and_duplicate_definitions(self):
        data = bytearray(fixture(LIBRETRO_REQUIRED))
        data[-1] = 1
        with self.assertRaisesRegex(ValueError, "checksum"):
            definitions(data)
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            definitions(fixture([LIBRETRO_REQUIRED[0], LIBRETRO_REQUIRED[0]]))


if __name__ == "__main__":
    unittest.main()
