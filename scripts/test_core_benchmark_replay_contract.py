"""Regression coverage for verified, sequential native benchmark replays."""
import hashlib
from pathlib import Path
import tempfile
import unittest

from benchmark_core_matrix import (correctness_requested, read_verified_window,
                                   require_replay_schedule, require_sequential_window,
                                   verify_capture_evidence)
from core_benchmark_capture import DIRECT


class ReplayContractTests(unittest.TestCase):
    def make_capture(self, root, start=1000000000, rate=60, status=0):
        rows = "name,ts,dur,fps,sample_rate\n" + "".join(
            f"{DIRECT},{start+i*10000000},1000000,{rate},48000\n" for i in range(60))
        thermal = f"ts,status\n{start-1},0\n{start+600000000},{status}\n"
        receipt = {}
        for name, value in (("capture.csv", rows), ("capture-thermal.csv", thermal)):
            data = value.encode("utf-8")
            (root/name).write_bytes(data)
            receipt[name] = hashlib.sha256(data).hexdigest()
        return {"capture_sha256": receipt}

    def test_schedule_independent_of_timestamp_but_not_av_rate(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            a = read_verified_window(root, self.make_capture(root), {"fps": 60}, 0, 60)
            b = read_verified_window(root, self.make_capture(root, 2000000000), {"fps": 60}, 0, 60)
            c = read_verified_window(root, self.make_capture(root, 3000000000, 50), {"fps": 60}, 0, 60)
            self.assertNotEqual(a["trace_sha256"], b["trace_sha256"])
            self.assertEqual(a["timing_sha256"], b["timing_sha256"])
            require_replay_schedule([a["timing_sha256"], b["timing_sha256"]])
            with self.assertRaisesRegex(ValueError, "timing schedule"):
                require_replay_schedule([a["timing_sha256"], c["timing_sha256"]])
            with self.assertRaisesRegex(ValueError, "timing schedule"):
                require_replay_schedule([c["timing_sha256"]], a["timing_sha256"])
            with self.assertRaisesRegex(ValueError, "Missing"):
                require_replay_schedule([])

    def test_transfer_tampering_and_throttled_thermal_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            for name in ("capture.csv", "capture-thermal.csv"):
                receipt = self.make_capture(root)
                with (root/name).open("ab") as stream:
                    stream.write(b"\n")
                with self.assertRaisesRegex(ValueError, "verified transfer"):
                    read_verified_window(root, receipt, {"fps": 60}, 0, 60)
            receipt = self.make_capture(root, status=3)
            with self.assertRaisesRegex(ValueError, "thermal evidence"):
                read_verified_window(root, receipt, {"fps": 60}, 0, 60)

    def test_monotonic_capture_sequence(self):
        first = {"first_ns": 10, "last_ns": 20}
        self.assertEqual(require_sequential_window(None, first), 20)
        self.assertEqual(require_sequential_window(20, {"first_ns": 20, "last_ns": 30}), 30)
        for start in (0, 10, 19):
            with self.assertRaisesRegex(ValueError, "capture windows"):
                require_sequential_window(20, {"first_ns": start, "last_ns": 30})

    def test_all_observed_receipts_revalidated_before_acceptance(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            receipts = {}
            for i in range(19):
                name = f"capture-{i}"
                (root/name).mkdir()
                receipts[name] = {}
                for file in ("metadata.json", "build.json", "capture-summary.json",
                             "capture.csv", "capture-thermal.csv", "capture-output.json",
                             "capture-state.bin", "jit-counters.txt"):
                    data = f"{name}:{file}".encode()
                    (root/name/file).write_bytes(data)
                    receipts[name][file] = hashlib.sha256(data).hexdigest()
            verify_capture_evidence(root, receipts)
            for name, files in receipts.items():
                for file in files:
                    with self.subTest(capture=name, file=file):
                        target = root/name/file
                        original = target.read_bytes()
                        target.write_bytes(original+b"!")
                        try:
                            with self.assertRaisesRegex(ValueError, "changed before acceptance"):
                                verify_capture_evidence(root, receipts)
                        finally:
                            target.write_bytes(original)
            verify_capture_evidence(root, receipts)

    def test_explicit_video_requirement_enables_replay(self):
        self.assertTrue(correctness_requested({"verify_output": False, "require_video_hash": True}))
        self.assertFalse(correctness_requested({"verify_output": False, "require_video_hash": False}))
        with self.assertRaises(ValueError):
            correctness_requested({"require_video_hash": 1})


if __name__ == "__main__":
    unittest.main()
