"""JIT app-process evidence must come from the final successful result."""
import unittest

from validate_core_device_matrix import parse_app_process_evidence


class AppProcessEvidenceTest(unittest.TestCase):
    sha = "a" * 64
    comparison = {"page_size": 16384, "warmup_frames": 300, "measured_frames": 1800}
    evidence = ("CORE APP EVIDENCE sha=" + sha
                + " page_size=16384 renderer=auto frames=2110 rewind=true state=true"
                " input_frames=2100 audio_frames=96000 nonzero_audio_frames=95000")
    success = "INSTRUMENTATION_RESULT: stream=CORE APP PROCESS AUDIT PASSED"
    code = "INSTRUMENTATION_CODE: -1"

    def parse(self, *lines):
        return parse_app_process_evidence("\n".join(lines), self.sha, "auto", self.comparison)

    def test_final_result_with_repeated_live_status(self):
        actual = self.parse("INSTRUMENTATION_STATUS: stream=" + self.evidence,
                            "INSTRUMENTATION_STATUS_CODE: 0", self.success,
                            self.evidence, "", self.code, "")
        self.assertEqual(actual, {"page_size": 16384, "frames": 2110, "input_frames": 2100,
                                  "audio_frames": 96000, "nonzero_audio_frames": 95000})

    def test_status_alone_failed_or_ambiguous_finish(self):
        for lines in (
            (self.evidence, self.success, self.code),
            (self.success, self.evidence, "INSTRUMENTATION_CODE: 0"),
            (self.success, self.evidence, self.evidence, self.code),
            (self.success, self.evidence, self.success, self.code),
            (self.success, self.evidence, self.code, "INSTRUMENTATION_CODE: 0"),
            (self.success, self.evidence, self.code, "FAIL: teardown"),
            ("INSTRUMENTATION_STATUS: stream=" + self.evidence.replace("frames=2110", "frames=2111"),
             self.success, self.evidence, self.code),
        ):
            with self.subTest(lines=lines), self.assertRaises(ValueError):
                self.parse(*lines)

    def test_full_line_and_workload_binding(self):
        for bad in (
            "prefix " + self.evidence, self.evidence + " suffix",
            self.evidence.replace(self.sha, "b" * 64),
            self.evidence.replace("16384", "4096"),
            self.evidence.replace("renderer=auto", "renderer=vulkan"),
            self.evidence.replace("frames=2110", "frames=9"),
            self.evidence.replace("input_frames=2100", "input_frames=2099"),
            self.evidence.replace("nonzero_audio_frames=95000", "nonzero_audio_frames=0"),
            self.evidence.replace("audio_frames=96000", "audio_frames=1"),
        ):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.parse(self.success, bad, self.code)


if __name__ == "__main__":
    unittest.main()
