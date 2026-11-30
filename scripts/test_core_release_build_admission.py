"""Release admission regressions independent of the full catalog planner."""
import hashlib
import json
import os
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch

from core_build_policy import ELF_ABIS, REQUIRED_EXPORTS
from core_release_incremental import verify_build_artifacts


class BuildAdmissionTest(unittest.TestCase):
    def fixture(self, root, core="mgba", abi="arm64-v8a", profile="baseline"):
        artifact = ("core" if profile == "baseline" else "candidate-" + profile) + f"-{core}-{abi}"
        job = dict(core=core, abi=abi, profile=profile, artifact=artifact,
                   commit="1"*40, fingerprint="2"*64)
        folder = root / artifact
        folder.mkdir()
        machine, elfclass = ELF_ABIS[abi]
        if elfclass == 2:
            elf = bytearray(120)
            struct.pack_into("<Q", elf, 32, 64)
            struct.pack_into("<HH", elf, 54, 56, 1)
            struct.pack_into("<IIQQQQQQ", elf, 64, 1, 5, 0, 0, 0, len(elf), len(elf), 16384)
        else:
            elf = bytearray(84)
            struct.pack_into("<I", elf, 28, 52)
            struct.pack_into("<HH", elf, 42, 32, 1)
            struct.pack_into("<IIIIIIII", elf, 52, 1, 0, 0, 0, len(elf), len(elf), 5, 16384)
        elf[:7] = b"\\x7fELF" + bytes((elfclass, 1, 1))
        struct.pack_into("<HHI", elf, 16, 3, machine, 1)
        binary = folder / f"{core}_libretro_android.so"
        binary.write_bytes(elf)
        source = folder / "source.tar.gz"
        source.write_bytes(b"fixture source")
        report = {k: job[k] for k in ("core", "abi", "profile", "commit", "fingerprint")}
        report.update(ndk="30", elf_class=elfclass*32, elf_machine=machine,
                      binary_sha256=hashlib.sha256(elf).hexdigest(), binary_bytes=len(elf),
                      export_count=len(REQUIRED_EXPORTS), linked_compile_commands=1,
                      unresolved_local_inputs=[], needed_libraries=["libc.so"],
                      source_size=source.stat().st_size,
                      source_sha256=hashlib.sha256(source.read_bytes()).hexdigest(),
                      source_license_files=["src/LICENSE"])
        path = folder / "build.json"
        path.write_text(json.dumps(report), encoding="utf-8")
        return job, folder, report

    def verify(self, root, jobs, **kwargs):
        return verify_build_artifacts({"include": jobs}, root, "30", require_source=True, **kwargs)

    def test_all_public_abi_profile_combinations_and_exact_report_bytes(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for abi in ELF_ABIS:
                for profile in ("baseline", "optimized", "optimized-a57"):
                    if profile == "optimized-a57" and abi != "arm64-v8a":
                        continue
                    job, folder, report = self.fixture(root, abi=abi, profile=profile)
                    evidence = self.verify(root, [job])[job["artifact"]]
                    self.assertEqual(evidence["report_json"].encode(), (folder/"build.json").read_bytes())
                    self.assertEqual(evidence["binary_sha256"], report["binary_sha256"])
                    self.assertEqual(evidence["source_sha256"], report["source_sha256"])

    def test_report_and_payload_admission(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            job, folder, report = self.fixture(root)
            path = folder/"build.json"
            original = path.read_bytes()
            invalid = [b'{"duplicate":1,"duplicate":2}', b'{"value":NaN}', original.decode().encode("utf-16")]
            for key, value in (("binary_bytes", float(report["binary_bytes"])),
                               ("linked_compile_commands", True), ("export_count", 100.0),
                               ("needed_libraries", ["libc.so", "libc.so"]),
                               ("needed_libraries", [[]]), ("source_size", float(report["source_size"])),
                               ("source_license_files", "LICENSE"), ("elf_machine", float(report["elf_machine"]))):
                invalid.append(json.dumps(dict(report, **{key: value})).encode())
            for raw in invalid:
                with self.subTest(raw=raw[:90]):
                    path.write_bytes(raw)
                    with self.assertRaises(ValueError):
                        self.verify(root, [job])
            path.write_bytes(original)
            for name in ("build.json", "mgba_libretro_android.so", "source.tar.gz"):
                file = folder/name
                data = file.read_bytes()
                outside = root/"outside"
                outside.write_bytes(data)
                file.unlink()
                file.symlink_to(outside)
                with self.assertRaises(ValueError):
                    self.verify(root, [job])
                file.unlink()
                os.mkfifo(file)
                with self.assertRaises(ValueError):
                    self.verify(root, [job])
                file.unlink()
                file.write_bytes(data)
            self.assertTrue(self.verify(root, [job]))

    def test_external_tool_and_late_batch_mutations(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            first, folder, report = self.fixture(root)
            second, other, _ = self.fixture(root, core="snes9x")
            binary = folder/"mgba_libretro_android.so"
            source = folder/"source.tar.gz"
            path = folder/"build.json"
            def mutate(target, trigger):
                original = target.read_bytes() if target.exists() else None
                def symbols(nm, current):
                    if current.parent == trigger:
                        if original is None:
                            target.write_text("{}")
                        else:
                            target.write_bytes(original + b"x")
                    return REQUIRED_EXPORTS
                try:
                    with patch("core_build_policy.exports", side_effect=symbols), patch("core_build_policy.dynamic_dependencies", return_value=["libc.so"]):
                        with self.assertRaises(ValueError):
                            self.verify(root, [first, second], nm="nm", readelf="readelf")
                finally:
                    if original is None:
                        target.unlink(missing_ok=True)
                    else:
                        target.write_bytes(original)
            mutate(binary, folder)
            for target in (binary, source, path, folder/"candidate.json"):
                with self.subTest(target=target.name):
                    mutate(target, other)
            with patch("core_build_policy.exports", return_value=REQUIRED_EXPORTS), patch("core_build_policy.dynamic_dependencies", return_value=["libc.so"]):
                self.assertEqual(len(self.verify(root, [first, second], nm="nm", readelf="readelf")), 2)

    def test_invalid_plan_and_directory_alias(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            job, folder, _ = self.fixture(root)
            for field, value in (("core", "../mgba"), ("artifact", "../escape"), ("fingerprint", None), ("profile", "../bad")):
                with self.subTest(field=field):
                    with self.assertRaises(ValueError):
                        self.verify(root, [dict(job, **{field:value})])
            renamed = root/"renamed"
            folder.rename(renamed)
            folder.symlink_to(renamed, target_is_directory=True)
            with self.assertRaises(ValueError):
                self.verify(root, [job])


if __name__ == "__main__":
    unittest.main()
