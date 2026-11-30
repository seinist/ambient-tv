"""Candidate artifact verification tests without an Android toolchain."""
import copy
import json
from pathlib import Path
import tempfile
import struct
import unittest

from build_melonds_gles_candidate import candidate_recipe, digest, verify_candidate


class CandidateTests(unittest.TestCase):
    def test_artifact_provenance(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            scripts = root / "scripts"
            native = scripts / "native_melonds"
            native.mkdir(parents=True)
            for name in ("build_melonds_gles_candidate.py", "core_build_policy.py",
                         "core_melonds_gles.py", "core_melonds_vulkan.py",
                         "core_melonds_vulkan_wrapper.py"):
                (scripts / name).write_text(name)
            (native / "translate_gles_shader.cpp").write_text("translator")
            (native / "ambient_test.h").write_text("header")
            core = {"repo": "wrapper", "commit": "a" * 40, "args": "-DTEST=1",
                    "abi_args": {"armeabi-v7a": "-DENABLE_JIT=OFF"},
                    "melonds_engine": {"repo": "engine", "commit": "b" * 40}}
            output = root / "candidate"
            output.mkdir()
            library = output / "melondsds_libretro_android.so"
            descriptor = output / "candidate.json"
            for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
                machine, elfclass = {"arm64-v8a": (183, 2), "armeabi-v7a": (40, 1),
                                     "x86_64": (62, 2)}[abi]
                header = bytearray(64 if elfclass == 2 else 52)
                header[:7] = b"\x7fELF" + bytes((elfclass, 1, 1))
                struct.pack_into("<HHI", header, 16, 3, machine, 1)
                library.write_bytes(header)
                for vulkan in (False, True):
                    manifest = {"candidate": "melonds-vulkan-raster" if vulkan else "melonds-gles32-raster",
                                "publishable": False, "abi": abi, "native_vulkan_candidate": vulkan,
                                "wrapper": {"repo": core["repo"], "commit": core["commit"]},
                                "engine": core["melonds_engine"], "library": library.name,
                                "sha256": digest(library), "elf": {"elf_class": elfclass * 32,
                                    "elf_machine": machine}, **candidate_recipe(root, core, abi)}
                    descriptor.write_text(json.dumps(manifest))
                    self.assertEqual(verify_candidate(output, abi, vulkan, core, root), manifest)
                    for key, value in (("publishable", True), ("publishable", 0), ("abi", "wrong"),
                                       ("candidate", "wrong"), ("native_vulkan_candidate", not vulkan),
                                       ("wrapper", {}), ("engine", {}), ("library", "../wrong.so"),
                                       ("sha256", "wrong"), ("elf", {}), ("recipe_sha256", {}),
                                       ("core_sha256", "wrong"), ("args", []), ("abi_args", ["wrong"])):
                        with self.subTest(abi=abi, vulkan=vulkan, key=key, value=value):
                            invalid = dict(manifest, **{key: value})
                            descriptor.write_text(json.dumps(invalid))
                            with self.assertRaises(ValueError):
                                verify_candidate(output, abi, vulkan, core, root)
                    descriptor.write_text(json.dumps(manifest))
                    changed_core = copy.deepcopy(core)
                    changed_core["args"] = "-DTEST=2"
                    with self.assertRaises(ValueError):
                        verify_candidate(output, abi, vulkan, changed_core, root)
                    for file in (native / "translate_gles_shader.cpp", native / "ambient_test.h", library):
                        original = file.read_bytes()
                        file.write_bytes(original + b"changed")
                        with self.assertRaises(ValueError):
                            verify_candidate(output, abi, vulkan, core, root)
                        file.write_bytes(original)
                    # Even a recomputed library digest cannot disguise the wrong ELF ABI.
                    invalid_header = bytearray(header)
                    struct.pack_into("<H", invalid_header, 18, 3)
                    library.write_bytes(invalid_header)
                    descriptor.write_text(json.dumps(dict(manifest, sha256=digest(library))))
                    with self.assertRaises(ValueError):
                        verify_candidate(output, abi, vulkan, core, root)
                    library.write_bytes(header)


if __name__ == "__main__":
    unittest.main()
