import json
import sys
import tempfile
import unittest
from contextlib import contextmanager
from pathlib import Path
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import benchmark_cold_start
from benchmark_cold_start import distribution, ttid


ACTIVITY = "com.ambient.tv.profilecapture/com.ambient.tv.ui.MainActivity"
LAUNCH = f"Status: ok\nLaunchState: COLD\nActivity: {ACTIVITY}\nTotalTime: 412\nWaitTime: 438\n"


class ColdStartEvidenceTest(unittest.TestCase):
    def test_reads_only_the_reported_cold_activity(self):
        self.assertEqual(ttid(LAUNCH, ACTIVITY), 412)

    def test_warm_missing_or_redirected_launches_are_incomplete(self):
        for launch in (LAUNCH.replace("COLD", "WARM"), LAUNCH.replace("TotalTime:", "WaitTime:"),
                       LAUNCH.replace("MainActivity", "HandheldActivity"), LAUNCH.replace("412", "0")):
            with self.subTest(launch=launch), self.assertRaises(ValueError):
                ttid(launch, ACTIVITY)

    def test_expected_handheld_destination_accepts_the_launcher_redirect(self):
        target = ACTIVITY.replace("ui.MainActivity", "ui.mobile.HandheldActivity")
        redirected = LAUNCH.replace(ACTIVITY, target)
        self.assertEqual(ttid(redirected, target), 412)
        with self.assertRaises(ValueError):
            ttid(redirected, ACTIVITY)

    def test_nearest_rank_p95_and_sample_median(self):
        self.assertEqual(distribution(list(range(1, 21))), {"median_ms": 10.5, "p95_ms": 19})

    def test_trace_stays_open_after_the_timed_first_frame(self):
        events = []

        def run(*command, timeout=60):
            if command[:3] == ("aapt", "dump", "badging"):
                return "package: name='com.ambient.tv.profilecapture' versionCode='1' versionName='1'"
            if command[3:6] == ("shell", "am", "start"):
                events.append("launch")
                return LAUNCH
            return "Success"

        @contextmanager
        def trace(_adb, _package, _output, duration):
            self.assertGreaterEqual(duration, 67)
            events.append("trace started")
            yield
            events.append("trace finished")

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            baseline, candidate, output = root / "baseline.apk", root / "candidate.apk", root / "capture"
            baseline.write_bytes(b"baseline")
            candidate.write_bytes(b"candidate")
            args = ["benchmark_cold_start.py", "--serial", "test", "--activity", ACTIVITY, "--fixture", "test",
                    "--baseline-apk", str(baseline), "--candidate-apk", str(candidate), "--output", str(output),
                    "--rounds", "2", "--settle-seconds", "0", "--perfetto", "--trace-tail-seconds", "7"]
            with (patch.object(sys, "argv", args), patch.object(benchmark_cold_start, "run", run),
                  patch.object(benchmark_cold_start, "perfetto_trace", trace),
                  patch.object(benchmark_cold_start.time, "sleep", events.append)):
                self.assertEqual(benchmark_cold_start.main(), 0)
            self.assertEqual(events, [0, "trace started", "launch", 7, "trace finished"] * 4)
            self.assertEqual(json.loads((output / "metadata.json").read_text())["trace_tail_seconds"], 7)
            result = json.loads((output / "result.json").read_text())
            self.assertEqual(result["ttid"]["candidate"], {"median_ms": 412, "p95_ms": 412})

    def test_android_11_trace_falls_back_to_background_and_waits_for_arming(self):
        commands, sleeps = [], []

        def adb(*command, timeout=60):
            commands.append(command)
            if "--background-wait" in command:
                raise benchmark_cold_start.subprocess.CalledProcessError(1, command)
            if "--background" in command:
                return "7876"
            return ""

        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "trace.pftrace"
            output.write_bytes(b"trace")
            with patch.object(benchmark_cold_start.time, "sleep", sleeps.append):
                with benchmark_cold_start.perfetto_trace(adb, "com.ambient.tv.profilecapture", output, 82):
                    self.assertEqual(sleeps, [benchmark_cold_start.LEGACY_TRACE_ARM_SECONDS])
        self.assertIn(("shell", "kill", "-TERM", "7876"), commands)

class SilentInstallTest(unittest.TestCase):
    def test_empty_install_output_is_a_recorded_failure(self):
        def run(*command, timeout=60):
            if command[:3] == ("aapt", "dump", "badging"):
                return "package: name='com.ambient.tv.profilecapture' versionCode='1' versionName='1'"
            if command[3:5] == ("install", "-r"):
                return ""
            return "Success"

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            baseline, candidate, output = root / "baseline.apk", root / "candidate.apk", root / "capture"
            baseline.write_bytes(b"baseline")
            candidate.write_bytes(b"candidate")
            args = ["benchmark_cold_start.py", "--serial", "test", "--activity", ACTIVITY, "--fixture", "test",
                    "--baseline-apk", str(baseline), "--candidate-apk", str(candidate), "--output", str(output),
                    "--rounds", "2", "--settle-seconds", "0"]
            with patch.object(sys, "argv", args), patch.object(benchmark_cold_start, "run", run):
                self.assertEqual(benchmark_cold_start.main(), 2)
            samples = [json.loads(line) for line in (output / "samples.jsonl").read_text().splitlines()]
            self.assertEqual(len(samples), 4)
            self.assertTrue(all(sample["error"] == "APK install failed" for sample in samples))
            self.assertEqual(json.loads((output / "result.json").read_text())["status"], "incomplete")
