from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import moonlight_device_validation as validation


def sample(time, count, presented=0):
    return validation.parse_snapshot(
        "Moonlight diagnostics v2\n"
        f"session_generation=2 sample_ns={time} measurement_id=01234567-89ab-cdef-0123-456789abcdef decoder_generation=1 audio_generation=1\n"
        "display_mode=1920x1080 60 Hz display_hdr10_capable=true\n"
        "decoder=hardware mime=video/hevc size=1920x1080 fps=60\n"
        "hdr_signaled=true hdr_negotiated=true hdr_configured=true hdr_pending=false decoder_hdr_evidence=confirmed color_transfer=6\n"
        f"received={count} missing=0 released={count} dropped=0 presented={presented}\n"
        "underruns=0 dropped_samples=0 queue_ms=null\n" +
        " ".join(field + "=" + ",".join([str(count)] + ["0"] * 16) for field in validation.HISTOGRAMS) + "\n"
    )


class DeviceValidationTest(unittest.TestCase):
    def test_compare_real_counter_intervals(self):
        before, after = sample(10**9, 60), sample(61 * 10**9, 3660)
        report = validation.compare(before, after, "hdr10")
        self.assertEqual(report["released_fps"], 60)
        self.assertIsNone(report["presented_fps"])
        self.assertIsNone(report["input_to_photon"])
        self.assertTrue(report["decoder_and_display_capability_evidence"])
        self.assertEqual(report["profile"]["display_mode"], "1920x1080 60 Hz")

    def test_decoder_specific_counters_and_missing_callback_evidence(self):
        before, after = sample(10**9, 60, 50), sample(61 * 10**9, 3660, 3600)
        before.update(input_rejected="2", output_discarded="3", decoder_render_callbacks="0")
        after.update(input_rejected="5", output_discarded="9", decoder_render_callbacks="3550")
        result = validation.compare(before, after)["decoder_observations"]
        self.assertIsNone(result["render_callback_fps"])
        self.assertEqual(result["counter_deltas"]["input_rejected"], 3)
        self.assertAlmostEqual(result["output_discard_fraction"], 6 / 3606)
        self.assertIsNone(result["physical_display_drops"])
        before["decoder_render_callbacks"] = "10"
        self.assertEqual(validation.compare(before, after)["presented_fps"], 3540 / 60)
        del after["output_discarded"]
        with self.assertRaisesRegex(ValueError, "Incomplete decoder-specific counters"):
            validation.compare(before, after)

    def test_compressed_input_observations_do_not_claim_zero_copy(self):
        before, after = sample(10**9, 60), sample(61 * 10**9, 3660)
        self.assertIsNone(validation.compare(before, after)["compressed_input"]["picture_copy_counts"])
        for snapshot, count in ((before, 60), (after, 3660)):
            snapshot.update(compressed_input_path="codec_input_buffer", linear_block_copy_free_compatible="true",
                            native_direct_pictures=str(count), native_array_fallback_pictures="0",
                            legacy_array_pictures="0")
        result = validation.compare(before, after)["compressed_input"]
        self.assertTrue(result["linear_block_copy_free_compatible"])
        self.assertEqual(result["picture_copy_counts"]["native_direct_pictures"], 3600)
        self.assertEqual(result["end_to_end_zero_copy"], "not established")
        after["native_direct_pictures"] = "1"
        with self.assertRaisesRegex(ValueError, "counter reset"):
            validation.compare(before, after)

    def test_expected_input_path_rejects_fallback_and_unknown(self):
        before, after = sample(10**9, 60), sample(61 * 10**9, 3660)
        with self.assertRaisesRegex(ValueError, "Expected active input path"):
            validation.compare(before, after, expected_input_path="linear_block")
        before["compressed_input_path"] = after["compressed_input_path"] = "linear_block"
        self.assertEqual(validation.compare(before, after, expected_input_path="linear_block")["compressed_input"]["path"], "linear_block")
        after["compressed_input_path"] = "codec_input_buffer"
        with self.assertRaisesRegex(ValueError, "Expected active input path"):
            validation.compare(before, after, expected_input_path="linear_block")

    def test_unknown_color_metadata_is_not_a_pass_or_a_mismatch(self):
        before, after = sample(10**9, 60), sample(61 * 10**9, 3660)
        after["decoder_hdr_evidence"] = "unknown"
        self.assertIsNone(validation.compare(before, after, "hdr10")["decoder_and_display_capability_evidence"])
        after["decoder_hdr_evidence"] = "mismatch"
        self.assertFalse(validation.compare(before, after, "hdr10")["decoder_and_display_capability_evidence"])

    def test_interval_histogram_and_process_or_renderer_change(self):
        before, after = sample(10**9, 60), sample(61 * 10**9, 3660)
        self.assertEqual(validation.compare(before, after)["interval_latency"]["release_hist"],
                         {"samples": 3600, "p95_upper_bound_ms": 1})
        for field in ("measurement_id", "decoder_generation", "audio_generation", "hdr_pending"):
            altered = dict(after, **{field: "2" if field != "hdr_pending" else "true"})
            with self.subTest(field=field), self.assertRaises(ValueError):
                validation.compare(before, altered)
        after["release_hist"] = ",".join(["0"] * 17)
        with self.assertRaises(ValueError):
            validation.compare(before, after)

    def test_reject_reset_or_different_session(self):
        before, after = sample(10**9, 60), sample(61 * 10**9, 1)
        with self.assertRaises(ValueError):
            validation.compare(before, after)
        after = sample(61 * 10**9, 3660)
        after["session_generation"] = "3"
        with self.assertRaises(ValueError):
            validation.compare(before, after)

    def test_camera_latency_is_external_and_requires_valid_events(self):
        data = "input_frame,presented_frame\n0,2\n10,14\n"
        result = validation.camera_latency(data, 200)
        self.assertEqual(result["median_ms"], 15)
        self.assertEqual(result["p95_ms"], 20)
        self.assertFalse(result["minimum_30_samples"])
        with self.assertRaises(ValueError):
            validation.camera_latency("input_frame,presented_frame\n3,2\n", 200)


if __name__ == "__main__":
    unittest.main()
