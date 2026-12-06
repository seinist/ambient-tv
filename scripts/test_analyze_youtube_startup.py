import unittest
from analyze_youtube_startup import summarize, stats


def event(renderer, stage, trace, elapsed, facts="", pid=123):
    return (f"12-06 05:12:34.123 {pid} 456 D playback-startup: "
            f"renderer={renderer} stage={stage} open={trace} elapsed_ms={elapsed} {facts}")


class StartupSummaryTest(unittest.TestCase):
    def test_only_published_nonreused_launches_count(self):
        report = summarize([
            event("youtube", "source_published", 1, 200),
            event("youtube", "source_published", 2, 100, "reused=true"),
            event("youtube-media3", "first_frame_callback", 2, 300),
            event("youtube-media3", "first_frame_callback", 3, 400),
            event("youtube-mpv", "native_playback_restart", 1, 500),
        ])
        self.assertEqual(report["published_nonreused_launches"], 1)
        self.assertEqual(report["excluded_reused_launches"], 1)
        self.assertEqual(report["outcomes"], {"without_picture_evidence": 1})
        self.assertEqual(report["evidence_by_kind"]["mpv_readiness_only"]["p50_ms"], 500)

    def test_separate_evidence_kinds_and_earliest_events(self):
        report = summarize([
            event("youtube", "source_published", 1, 100),
            event("youtube-media3", "first_frame_callback", 1, 400),
            event("youtube-media3", "first_frame_callback", 1, 600),
            event("youtube-vlc", "first_picture_observed", 1, 700),
            "YOUTUBE_STARTUP_SURFACE_MOTION trace_ns=1 elapsed_upper_bound_ms=800 "
            "backend=mpv output=direct composed_motion_verified=true",
        ])
        self.assertEqual(report["outcomes"], {"with_picture_evidence": 1})
        self.assertEqual(report["evidence_by_kind"]["media3_frame_callback"]["p95_ms"], 400)
        self.assertEqual(report["evidence_by_kind"]["vlc_picture_observed"]["p95_ms"], 700)
        self.assertEqual(report["evidence_by_kind"]["mpv_sampled_motion_upper_bound"]["p95_ms"], 800)

    def test_relay_phases_are_numeric_deduplicated_and_private(self):
        row = event("youtube-relay", "cdn_connection", 1, 300,
                    "stage_ms=20 reused_inferred=true secret=https://private.example")
        report = summarize([event("youtube", "source_published", 1, 100), row, row,
                            event("youtube-relay", "cdn_dns", 2, 10, "stage_ms=10")])
        self.assertEqual(report["phase_events"]["youtube-relay/cdn_connection"], stats([20]))
        self.assertEqual(report["relay_reuse_inferred_acquisitions"], {"true": 1})
        self.assertNotIn("private.example", str(report))

    def test_process_collision_does_not_assign_motion(self):
        report = summarize([
            event("youtube", "source_published", 1, 100, pid=123),
            event("youtube", "source_published", 1, 100, pid=456),
            "YOUTUBE_STARTUP_SURFACE_MOTION trace_ns=1 elapsed_upper_bound_ms=800 "
            "backend=mpv output=direct composed_motion_verified=true",
        ])
        self.assertEqual(report["outcomes"], {"without_picture_evidence": 2})
        self.assertFalse(report["evidence_by_kind"])

    def test_nearest_rank_and_empty_input(self):
        self.assertEqual(stats([]), {"samples": 0})
        self.assertEqual(stats(range(1, 21)), {"samples": 20, "p50_ms": 10, "p95_ms": 19})
        self.assertEqual(summarize(["unrelated log"])["published_nonreused_launches"], 0)


if __name__ == "__main__":
    unittest.main()
