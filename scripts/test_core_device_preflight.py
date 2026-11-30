import hashlib
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch

import core_device_preflight as preflight

from core_device_preflight import MACHINES, elf, runner_receipt, verify_downloads, verify_runner_receipt
from core_device_qualification import ABIS, profiles_for

SHA = "a"*40
PIN = "c"*40
NDK = "30.0.16248370"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def elf_bytes(abi, kind=3, align=16384):
    cls, machine = MACHINES[abi]
    size, stride = (64, 56) if cls == 2 else (52, 32)
    data = bytearray(size + stride)
    data[:7] = b"\x7fELF" + bytes((cls, 1, 1))
    struct.pack_into("<HHI", data, 16, kind, machine, 1)
    if cls == 2:
        struct.pack_into("<Q", data, 32, size)
        struct.pack_into("<HHH", data, 52, size, stride, 1)
        struct.pack_into("<IIQQQQQQ", data, size, 1, 5, 0, 0, 0, len(data), len(data), align)
    else:
        struct.pack_into("<I", data, 28, size)
        struct.pack_into("<HHH", data, 40, size, stride, 1)
        struct.pack_into("<IIIIIIII", data, size, 1, 0, 0, 0, len(data), len(data), 5, align)
    return bytes(data)


class PreflightTest(unittest.TestCase):
    def fixture(self, root, abi, jit=False):
        catalog = {"abis": list(ABIS), "cores": [{"core":"citra2018","commit":PIN}]}
        catalog_bytes = json.dumps(catalog).encode()
        directory = root / "builds"
        directory.mkdir()
        builds = {}
        for target in ABIS:
            profiles = list(profiles_for(target))
            if jit and target == "arm64-v8a":
                profiles.append("citra-arm64-jit")
            for profile in profiles:
                name = ("core" if profile == "baseline" else "candidate-" + profile) + "-citra2018-" + target
                data = elf_bytes(target)
                info = dict(core="citra2018", abi=target, profile=profile, commit=PIN, ndk=NDK,
                            binary_sha256=digest(data), binary_bytes=len(data))
                raw = json.dumps(info).encode()
                if profile != "citra-arm64-jit":
                    builds[name] = dict(info, report_sha256=digest(raw), pt_load_alignments=[16384], run_attempt=1)
                if target == abi:
                    folder = directory / name
                    folder.mkdir()
                    (folder/"citra2018_libretro_android.so").write_bytes(data)
                    (folder/"build.json").write_bytes(raw)
        evidence = dict(schema=1, head_sha=SHA, run_id="10", run_attempt=2,
                        catalog_sha256=digest(catalog_bytes), ndk=NDK, core_count=1,
                        build_count=len(builds), builds=builds)
        runner = root/"runner"
        runner.write_bytes(elf_bytes(abi, kind=2))
        return catalog_bytes, evidence, directory, runner

    def check(self, fixture, abi, jit=False):
        catalog, evidence, directory, runner = fixture
        return verify_downloads(catalog, json.dumps(evidence).encode(), SHA, "10", 2, NDK,
                                abi, "", jit, directory, runner)

    def test_all_abis_and_optional_jit(self):
        for abi in ABIS:
            for jit in ([False, True] if abi == "arm64-v8a" else [False]):
                with self.subTest(abi=abi,jit=jit), tempfile.TemporaryDirectory() as folder:
                    fixture = self.fixture(Path(folder), abi, jit)
                    self.assertEqual(self.check(fixture, abi, jit), len(profiles_for(abi)) + int(jit))

    def test_rejects_tampering_before_execution(self):
        abi = "arm64-v8a"
        for case in ("binary", "report", "proof", "attempt", "missing", "extra", "runner", "symlink", "jit"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as folder:
                fixture = self.fixture(Path(folder), abi, jit=True)
                _, evidence, directory, runner = fixture
                name = "candidate-optimized-citra2018-" + abi
                binary = directory/name/"citra2018_libretro_android.so"
                report = directory/name/"build.json"
                if case == "binary":
                    binary.write_bytes(binary.read_bytes() + b"x")
                elif case == "report":
                    report.write_bytes(report.read_bytes() + b" ")
                elif case == "proof":
                    evidence["builds"][name]["binary_sha256"] = "0"*64
                elif case == "attempt":
                    evidence["run_attempt"] = 1
                elif case == "missing":
                    binary.unlink()
                elif case == "extra":
                    (directory/"unexpected").mkdir()
                elif case == "runner":
                    runner.write_bytes(elf_bytes("x86_64", kind=2))
                elif case == "symlink":
                    original = binary.with_name("original")
                    binary.rename(original)
                    binary.symlink_to(original)
                else:
                    jit_report = directory/("candidate-citra-arm64-jit-citra2018-" + abi)/"build.json"
                    info = json.loads(jit_report.read_bytes())
                    info["commit"] = "d"*40
                    jit_report.write_text(json.dumps(info))
                with self.assertRaises((ValueError, OSError)):
                    self.check(fixture, abi, jit=True)

    def test_runner_receipt_and_selective_reruns(self):
        for abi in ABIS:
            with self.subTest(abi=abi), tempfile.TemporaryDirectory() as folder:
                root = Path(folder)
                runner, receipt = root/"runner", root/"runner-receipt.json"
                runner.write_bytes(elf_bytes(abi, kind=2))
                expected = runner_receipt(runner, abi, SHA, "20", 1)
                receipt.write_text(json.dumps(expected))
                for attempt in (1, 2, 9):
                    self.assertEqual(verify_runner_receipt(runner, receipt, abi, SHA, "20", attempt), expected)
                for key, value in (("schema", True), ("bytes", float(expected["bytes"])),
                                   ("run_attempt", True), ("run_attempt", 3),
                                   ("run_id", "21"), ("source_sha", "d"*40),
                                   ("abi", "invalid"), ("sha256", "0"*64),
                                   ("pt_load_alignments", [16384.0])):
                    changed = dict(expected, **{key: value})
                    receipt.write_text(json.dumps(changed))
                    with self.assertRaises(ValueError):
                        verify_runner_receipt(runner, receipt, abi, SHA, "20", 2)
                receipt.write_text(json.dumps(expected))
                runner.write_bytes(runner.read_bytes() + b"x")
                with self.assertRaises(ValueError):
                    verify_runner_receipt(runner, receipt, abi, SHA, "20", 2)
                runner.write_bytes(elf_bytes(abi, kind=2))
                receipt.unlink()
                with self.assertRaises(ValueError):
                    verify_runner_receipt(runner, receipt, abi, SHA, "20", 2)

    def test_receipt_cli_and_strict_metadata(self):
        import subprocess
        import sys
        script = Path(__file__).with_name("core_device_preflight.py")
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            catalog, evidence, directory, runner = self.fixture(root, "arm64-v8a")
            cat, proof, receipt = root/"catalog.json", root/"evidence.json", root/"runner-receipt.json"
            cat.write_bytes(catalog)
            proof.write_text(json.dumps(evidence))
            cmd = [sys.executable, str(script), "--abi", "arm64-v8a", "--source", SHA,
                   "--runner", str(runner)]
            create = cmd + ["--run-id", "20", "--attempt", "1",
                            "--write-runner-receipt", str(receipt)]
            subprocess.run(create, check=True, capture_output=True, timeout=10)
            verify = cmd + ["--run-id", "10", "--attempt", "2", "--catalog", str(cat),
                            "--evidence", str(proof), "--directory", str(directory),
                            "--runner-receipt", str(receipt), "--runner-run-id", "20",
                            "--runner-run-attempt", "2"]
            valid = subprocess.run(verify, check=True, capture_output=True, timeout=10)
            self.assertIn(b"Verified 3 downloaded core artifacts", valid.stdout)
            self.assertNotEqual(subprocess.run(create, capture_output=True, timeout=10).returncode, 0)
            for raw in ("[]", "null", '{"schema":1,"schema":1}'):
                receipt.write_text(raw)
                with self.assertRaises(ValueError):
                    verify_runner_receipt(runner, receipt, "arm64-v8a", SHA, "20", 2)
                result = subprocess.run(verify, capture_output=True, timeout=10)
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn(b"Verified", result.stdout)
            for cat_bytes, proof_bytes, source, run in ((b"[]", proof.read_bytes(), SHA, "10"),
                    (catalog, b"null", SHA, "10"), (catalog, proof.read_bytes(), "invalid", "10"),
                    (catalog, proof.read_bytes(), SHA, "0")):
                with self.assertRaises(ValueError):
                    verify_downloads(cat_bytes, proof_bytes, source, run, 2, NDK,
                                     "arm64-v8a", "", False, directory, runner)

    def test_snapshot_rejects_replaced_or_mutated_binary(self):
        for abi in ABIS:
            for case in ("replace", "mutate", "symlink", "fifo"):
                with self.subTest(abi=abi, case=case), tempfile.TemporaryDirectory() as folder:
                    path = Path(folder)/"runner"
                    data = elf_bytes(abi, kind=2)
                    path.write_bytes(data)
                    original = preflight.elf_stream

                    def change(stream, observed, target, executable):
                        result = original(stream, observed, target, executable)
                        if case == "mutate":
                            with path.open("ab") as output:
                                output.write(b"x")
                        else:
                            old = path.with_name("old")
                            path.rename(old)
                            if case == "replace":
                                path.write_bytes(data)
                            elif case == "symlink":
                                path.symlink_to(old)
                            else:
                                import os
                                os.mkfifo(path)
                        return result

                    with patch.object(preflight, "elf_stream", side_effect=change):
                        with self.assertRaises((ValueError, OSError)):
                            runner_receipt(path, abi, SHA, "20", 1)

    def test_download_directory_replacement_and_symlink(self):
        for case in ("root", "folder", "folder_change", "root_symlink"):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as folder:
                fixture = self.fixture(Path(folder), "arm64-v8a")
                _, _, directory, _ = fixture
                if case == "root_symlink":
                    old = directory.with_name("old")
                    directory.rename(old)
                    directory.symlink_to(old, target_is_directory=True)
                    with self.assertRaises(ValueError):
                        self.check(fixture, "arm64-v8a")
                    continue
                original = preflight.binary_snapshot

                def change(path, abi):
                    result = original(path, abi)
                    if case == "folder_change":
                        (path.parent/"extra").touch()
                    else:
                        target = directory if case == "root" else path.parent
                        old = target.with_name(target.name + "-old")
                        target.rename(old)
                        target.mkdir()
                    return result

                with patch.object(preflight, "binary_snapshot", side_effect=change):
                    with self.assertRaises((ValueError, OSError)):
                        self.check(fixture, "arm64-v8a")

    def test_final_recheck_rejects_late_in_place_changes(self):
        for changed in ("build.json", "citra2018_libretro_android.so"):
            with self.subTest(changed=changed), tempfile.TemporaryDirectory() as folder:
                fixture = self.fixture(Path(folder), "arm64-v8a")
                _, _, directory, _ = fixture
                victim = directory/"core-citra2018-arm64-v8a"/changed
                original = preflight.elf

                def change(path, abi, executable=False):
                    result = original(path, abi, executable)
                    with victim.open("ab") as output:
                        output.write(b"x")
                    return result

                with patch.object(preflight, "elf", side_effect=change):
                    with self.assertRaises(ValueError):
                        self.check(fixture, "arm64-v8a")

    def test_receipt_rechecked_after_runner_hash(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            runner, receipt = root/"runner", root/"receipt.json"
            runner.write_bytes(elf_bytes("arm64-v8a", kind=2))
            receipt.write_text(json.dumps(runner_receipt(runner, "arm64-v8a", SHA, "20", 1)))
            original = preflight.runner_receipt

            def change(*args):
                result = original(*args)
                with receipt.open("ab") as output:
                    output.write(b" ")
                return result

            with patch.object(preflight, "runner_receipt", side_effect=change):
                with self.assertRaises(ValueError):
                    verify_runner_receipt(runner, receipt, "arm64-v8a", SHA, "20", 1)

    def test_snapshot_rejects_nonregular_metadata(self):
        import os
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            real = root/"real"
            real.write_bytes(b"{}")
            self.assertEqual(preflight.read_snapshot(real), b"{}")
            link = root/"link"
            link.symlink_to(real)
            fifo = root/"fifo"
            os.mkfifo(fifo)
            for path in (root, link, fifo):
                with self.subTest(path=path), self.assertRaises(ValueError):
                    preflight.read_snapshot(path)

    def test_elf_contract(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)/"elf"
            for abi in ABIS:
                path.write_bytes(elf_bytes(abi))
                self.assertEqual(elf(path, abi), [16384])
                path.write_bytes(elf_bytes(abi, kind=2))
                self.assertEqual(elf(path, abi, executable=True), [16384])
                with self.assertRaises(ValueError):
                    elf(path, abi)
                path.write_bytes(elf_bytes(abi, align=4096))
                with self.assertRaises(ValueError):
                    elf(path, abi)
                path.write_bytes(b"not an elf")
                with self.assertRaises(ValueError):
                    elf(path, abi)


if __name__ == "__main__":
    unittest.main()
