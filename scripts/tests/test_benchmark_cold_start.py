import sys
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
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
