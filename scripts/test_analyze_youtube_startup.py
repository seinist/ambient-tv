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
            "backend=mpv output=mediacodec_embed composed_motion_verified=true",
        ])
        self.assertEqual(report["outcomes"], {"with_picture_evidence": 1})
        self.assertEqual(report["evidence_by_kind"]["media3_frame_callback"]["p95_ms"], 400)
        self.assertEqual(report["evidence_by_kind"]["vlc_picture_observed"]["p95_ms"], 700)
        self.assertEqual(report["evidence_by_kind"]["mpv_sampled_motion_upper_bound/mediacodec_embed"]["p95_ms"], 800)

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
            "backend=mpv output=mediacodec_embed composed_motion_verified=true",
        ])
        self.assertEqual(report["outcomes"], {"without_picture_evidence": 2})
        self.assertFalse(report["evidence_by_kind"])

    def test_visual_output_groups_and_duplicate_observations(self):
        def visual(launch, elapsed, backend, output):
            return (f"YOUTUBE_STARTUP_SURFACE_MOTION trace_ns={launch} elapsed_upper_bound_ms={elapsed} "
                    f"backend={backend} output={output} composed_motion_verified=true")
        report = summarize([
            event("youtube", "source_published", 1, 100),
            event("youtube", "source_published", 2, 100),
            event("youtube", "source_published", 3, 100),
            event("youtube", "source_published", 4, 100),
            visual(1, 800, "mpv", "gpu"),
            visual(1, 800, "mpv", "gpu"),
            visual(2, 900, "mpv", "gpu-next_/_Vulkan"),
            visual(3, 1000, "mpv", "gpu"), visual(3, 1200, "mpv", "mediacodec_embed"),
            visual(4, 1100, "vlc", "gpu"),
        ])
        self.assertEqual(report["outcomes"], {"with_picture_evidence": 2, "without_picture_evidence": 2})
        self.assertEqual(report["ambiguous_visual_launches"], 1)
        self.assertEqual(report["evidence_by_kind"], {
            "mpv_sampled_motion_upper_bound/gpu": stats([800]),
            "mpv_sampled_motion_upper_bound/gpu-next_/_Vulkan": stats([900]),
        })

    def test_source_resolution_counts_attempts_and_keeps_failures_separate(self):
        rows = [event("youtube", "source_requested", trace, 0) for trace in range(1, 10)]
        for trace, outcome in enumerate(("published", "reused", "failed", "cancelled",
                                         "offline", "live_waiting", "superseded"), 1):
            rows.append(event("youtube", "source_resolution_outcome", trace, 100,
                              "outcome=" + outcome))
        rows += [
            event("youtube", "source_published", 1, 99),
            event("youtube", "source_published", 2, 99, "reused=true"),
            event("youtube", "source_resolution_outcome", 8, 100, "outcome=failed"),
            event("youtube", "source_resolution_outcome", 8, 100, "outcome=published"),
            event("youtube-media3", "first_frame_callback", 1, 300),
            event("youtube", "source_resolution_outcome", 10, 100, "outcome=failed"),
        ]
        report = summarize(rows + rows)
        self.assertEqual(report["source_requested_launches"], 9)
        self.assertEqual(report["source_resolution_outcomes"], {
            "published": 1, "reused": 1, "failed": 1, "cancelled": 1,
            "offline": 1, "live_waiting": 1, "superseded": 1,
            "ambiguous": 1, "unobserved": 1,
        })
        self.assertEqual(report["outcomes"], {"with_picture_evidence": 1})

    def test_legacy_capture_does_not_invent_attempt_count(self):
        report = summarize([event("youtube", "source_published", 1, 100)])
        self.assertEqual(report["source_requested_launches"], 0)
        self.assertEqual(report["source_resolution_outcomes"], {})
        self.assertEqual(report["published_nonreused_launches"], 1)

    def test_nearest_rank_and_empty_input(self):
        self.assertEqual(stats([]), {"samples": 0})
        self.assertEqual(stats(range(1, 21)), {"samples": 20, "p50_ms": 10, "p95_ms": 19})
        self.assertEqual(summarize(["unrelated log"])["published_nonreused_launches"], 0)


if __name__ == "__main__":
    unittest.main()
