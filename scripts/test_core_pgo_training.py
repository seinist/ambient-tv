"""PGO transfer and merge admission, with real host filesystem and optional LLVM."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import core_pgo_training as training
from core_pgo import merge, verify


def digest(data):
    return hashlib.sha256(data).hexdigest()


def shell(*args, capture):
    return subprocess.check_output(args, text=True)


class PgoTrainingTest(unittest.TestCase):
    def test_remote_inventory_and_transfer(self):
        for mode in ("ok", "empty", "symlink", "directory", "oversize", "bad-pull", "changed", "added"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                remote, out = root / "remote", root / "out"
                remote.mkdir()
                out.mkdir()
                name = "training-123-456_0.profraw"
                path = remote / name
                if mode == "symlink":
                    (root / "other").write_bytes(b"abc")
                    path.symlink_to(root / "other")
                elif mode == "directory":
                    path.mkdir()
                elif mode == "empty":
                    path.touch()
                elif mode == "oversize":
                    with path.open("wb") as stream:
                        stream.truncate(training.MAX_PROFILE_BYTES + 1)
                else:
                    path.write_bytes(b"abc")
                calls = []
                def cmd(action, src, dst):
                    self.assertEqual(action, "pull")
                    calls.append(src)
                    shutil.copyfile(src, dst)
                    if mode == "bad-pull":
                        dst.write_bytes(b"bad")
                    if mode == "changed":
                        path.write_bytes(b"new")
                    if mode == "added":
                        (remote / "training-2.profraw").write_bytes(b"extra")
                if mode == "ok":
                    self.assertEqual(training.pull_training_profiles(shell, cmd, str(remote), out),
                                     {name: {"bytes": 3, "sha256": digest(b"abc")}})
                else:
                    with self.assertRaises((ValueError, OSError, subprocess.CalledProcessError)):
                        training.pull_training_profiles(shell, cmd, str(remote), out)
                    if mode in ("empty", "symlink", "directory", "oversize"):
                        self.assertEqual(calls, [])

    def test_inventory_path_and_aggregate_limits(self):
        for response in ("", "training-1.profraw\0/root/training-1.profraw\0",
                         "/root/training-1.profraw\0/root/training-1.profraw\0",
                         "/root/training-../nested.profraw\0"):
            with self.assertRaises(ValueError):
                training.remote_names(lambda *a, **k: response, "/root")
        with patch.object(training, "MAX_TOTAL_BYTES", 5), \
                patch.object(training, "remote_capture_snapshot",
                             return_value={"training-1.profraw": (3, "a"*64),
                                           "training-2.profraw": (3, "b"*64)}):
            with self.assertRaises(ValueError):
                training.remote_inventory(None, "/root", ["training-1.profraw", "training-2.profraw"])

    def report(self, root, inputs):
        report = root / "build.json"
        value = dict(profile="pgo-generate", core="mgba", abi="arm64-v8a",
                     commit="a"*40, ndk="30", binary_sha256="b"*64, source_recipe="c"*64)
        report.write_text(json.dumps(value))
        receipt = root / "receipt.json"
        receipt.write_text(json.dumps(dict(build=value, build_report_sha256=digest(report.read_bytes()),
            verify_output=False, training_profiles={p.name: {"bytes": p.stat().st_size,
            "sha256": digest(p.read_bytes())} for p in inputs})))
        return report, receipt

    def test_merge_rejects_unverified_inputs_before_llvm(self):
        for mode in ("tamper", "extra", "missing", "report", "receipt", "duplicate", "stale"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                inputs = [root / "training-1.profraw", root / "training-2.profraw"]
                for index, path in enumerate(inputs):
                    path.write_bytes(bytes([index + 1]))
                report, receipt = self.report(root, inputs)
                out = root / "trained"
                if mode == "tamper":
                    inputs[0].write_bytes(b"x")
                elif mode == "extra":
                    extra = root / "training-3.profraw"
                    extra.write_bytes(b"x")
                    inputs.append(extra)
                elif mode == "missing":
                    inputs.pop()
                elif mode == "report":
                    report.write_bytes(report.read_bytes() + b" ")
                elif mode == "receipt":
                    receipt.write_text('{"build":{},"build":{}}')
                elif mode == "duplicate":
                    inputs[1].unlink()
                    os.link(inputs[0], inputs[1])
                    report, receipt = self.report(root, inputs)
                elif mode == "stale":
                    out.mkdir()
                    (out / "metadata.json").write_text("previous")
                with patch("core_pgo.subprocess.run") as llvm:
                    with self.assertRaises(ValueError):
                        merge("llvm-profdata", out, report, inputs, receipt)
                    llvm.assert_not_called()
                if mode == "stale":
                    self.assertEqual((out / "metadata.json").read_text(), "previous")
                else:
                    self.assertFalse(out.exists())

    def test_real_llvm_merge_and_failure_publication(self):
        clang, llvm = shutil.which("clang"), shutil.which("llvm-profdata")
        if not clang or not llvm:
            self.skipTest("Matching host LLVM tools unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "fixture.c"
            source.write_text("int main(int argc, char **argv) { return argc > 0 ? 0 : 1; }")
            executable = root / "fixture"
            subprocess.run([clang, "-fprofile-instr-generate", str(source), "-o", str(executable)], check=True)
            inputs = [root / "training-1.profraw", root / "training-2.profraw"]
            for path in inputs:
                subprocess.run([str(executable)], check=True, env=dict(os.environ, LLVM_PROFILE_FILE=str(path)))
            report, receipt = self.report(root, inputs)
            out = root / "trained"
            out.mkdir()  # Existing empty output directory is supported.
            result = merge(llvm, out, report, inputs, receipt)
            self.assertEqual(result["training_inputs"], [digest(p.read_bytes()) for p in inputs])
            self.assertEqual(result["sha256"], digest((out / "ambient.profdata").read_bytes()))
            self.assertEqual(result["training_receipt_sha256"], digest(receipt.read_bytes()))
            self.assertEqual(json.loads((out / "metadata.json").read_text()), result)
            inputs[0].write_bytes(b"not an LLVM profile")
            report, receipt = self.report(root, inputs)
            failed = root / "failed"
            with self.assertRaises(subprocess.CalledProcessError):
                merge(llvm, failed, report, inputs, receipt)
            self.assertFalse(failed.exists())


    def test_profile_use_admission_and_private_stage(self):
        for mode in ("ok", "legacy", "bad-receipt", "bad-hashes", "bad-digest",
                     "symlink", "empty", "oversize", "duplicate-json", "existing-stage"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                source = root / "source"
                private = root / "private"
                source.mkdir()
                private.mkdir()
                data = source / "ambient.profdata"
                data.write_bytes(b"merged")
                identity = dict(core="mgba", abi="arm64-v8a", commit="a"*40, ndk="30", source_recipe="b"*64)
                metadata = dict(identity, sha256=digest(b"merged"), training_receipt_sha256="c"*64,
                                binary_sha256="d"*64, training_inputs=["e"*64])
                if mode == "legacy":
                    del metadata["training_receipt_sha256"]
                elif mode == "bad-receipt":
                    metadata["training_receipt_sha256"] = True
                elif mode == "bad-hashes":
                    metadata["training_inputs"] = ["bad"]
                elif mode == "bad-digest":
                    data.write_bytes(b"tamper")
                elif mode == "symlink":
                    data.rename(root / "other")
                    data.symlink_to(root / "other")
                elif mode == "empty":
                    data.write_bytes(b"")
                elif mode == "oversize":
                    with data.open("wb") as stream:
                        stream.truncate(1025)
                receipt = source / "metadata.json"
                receipt.write_text(json.dumps(metadata))
                if mode == "duplicate-json":
                    receipt.write_text('{"core":"mgba","core":"other"}')
                stage = private / "ambient.profdata"
                if mode == "existing-stage":
                    stage.write_bytes(b"previous")
                with patch("core_pgo.MAX_TOTAL_BYTES", 1024):
                    if mode == "ok":
                        result = verify(source, **identity, sha256=digest(b"merged"),
                                        require_training_receipt=True, stage=stage)
                        self.assertEqual(result, metadata)
                        data.write_bytes(b"changed")
                        self.assertEqual(stage.read_bytes(), b"merged")
                    elif mode == "legacy":
                        self.assertEqual(verify(source, **identity, sha256=digest(b"merged")), metadata)
                        with self.assertRaises(ValueError):
                            verify(source, **identity, sha256=digest(b"merged"),
                                   require_training_receipt=True, stage=stage)
                    else:
                        with self.assertRaises((ValueError, OSError)):
                            verify(source, **identity, sha256=digest(b"merged"),
                                   require_training_receipt=True, stage=stage)
                if mode == "existing-stage":
                    self.assertEqual(stage.read_bytes(), b"previous")
                elif mode != "ok":
                    self.assertFalse(stage.exists())
                self.assertEqual(list(private.glob(".profdata-*")), [])


    def test_merge_rejects_unusable_output_before_show_or_publication(self):
        for mode in ("oversize", "empty", "symlink", "changed-by-show"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                profile = root / "training-1.profraw"
                profile.write_bytes(b"raw")
                report, receipt = self.report(root, [profile])
                out = root / "trained"
                calls = []
                def llvm(args, check):
                    calls.append(args[1])
                    if args[1] == "merge":
                        data = Path(args[args.index("-o") + 1])
                        if mode == "oversize":
                            with data.open("wb") as stream:
                                stream.truncate(1025)
                        elif mode == "empty":
                            data.touch()
                        elif mode == "symlink":
                            data.symlink_to(profile)
                        else:
                            data.write_bytes(b"merged")
                    else:
                        Path(args[-1]).write_bytes(b"changed")
                with patch("core_pgo.MAX_TOTAL_BYTES", 1024), patch("core_pgo.subprocess.run", side_effect=llvm):
                    with self.assertRaises((ValueError, OSError)):
                        merge("llvm-profdata", out, report, [profile], receipt)
                self.assertEqual(calls, ["merge", "show"] if mode == "changed-by-show" else ["merge"])
                self.assertFalse(out.exists())
                self.assertEqual(list(root.glob(".pgo-*")), [])


if __name__ == "__main__":
    unittest.main()
