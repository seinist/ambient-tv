import importlib.util
import pathlib
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "youtube_startup_report.py"
SPEC = importlib.util.spec_from_file_location("youtube_startup_report", SCRIPT)
report = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(report)


def trace(renderer, stage, launch, elapsed):
    return f"renderer={renderer} stage={stage} open={launch} elapsed_ms={elapsed} other=ignored"


def visual(launch, elapsed, backend="mpv", output="gpu"):
    return (f"YOUTUBE_STARTUP_SURFACE_MOTION trace_ns={launch} elapsed_upper_bound_ms={elapsed} "
            f"backend={backend} output={output} composed_motion_verified=true")


class StartupReportTest(unittest.TestCase):
    def test_native_and_visual_evidence_stay_separate(self):
        groups, rejected = report.parse_capture([
            trace("youtube", "source_published", 100, 400),
            trace("youtube-mpv", "native_playback_restart", 100, 800),
            visual(100, 1100),
            trace("youtube-vlc", "first_picture_observed", 200, 900),
            trace("youtube-media3", "first_frame_callback", 300, 700),
            trace("mpv", "playback_restart_event", 400, 500),
            trace("youtube-mpv", "playing_observed", 500, 300),
        ])
        self.assertEqual(groups, {
            "source_published_ms": [400],
            "mpv_decoder_restart_ms": [800],
            "surface_motion_upper_bound_ms/mpv/gpu": [1100],
            "vlc_displayed_counter_observed_ms": [900],
            "media3_first_frame_callback_ms": [700],
        })
        self.assertEqual(rejected, 0)

    def test_duplicate_and_reopen_stages(self):
        groups, rejected = report.parse_capture([
            trace("youtube-mpv", "native_playback_restart", 100, 900),
            trace("youtube-mpv", "native_playback_restart", 100, 700),
            trace("youtube-mpv", "native_playback_restart", 100, 700),
            visual(100, 1200, output="gpu-next_/_Vulkan"),
            visual(100, 1200, output="gpu-next_/_Vulkan"),
        ])
        self.assertEqual(groups["mpv_decoder_restart_ms"], [700])
        self.assertEqual(groups["surface_motion_upper_bound_ms/mpv/gpu-next_/_Vulkan"], [1200])
        self.assertEqual(rejected, 0)

    def test_conflicting_or_unsupported_visual_evidence(self):
        groups, rejected = report.parse_capture([
            visual(100, 1200), visual(100, 1400, output="mediacodec_embed"),
            visual(200, 1500, backend="vlc", output="gpu"),
            visual(300, 500).replace("verified=true", "verified=false"),
            visual(0, 100), trace("youtube-mpv", "native_playback_restart", 0, 100),
            "signed-url=https://example.invalid/secret",
        ])
        self.assertEqual(groups, {})
        self.assertEqual(rejected, 1)

    def test_percentiles(self):
        self.assertEqual(report.summarize([10, 4, 8, 2]), (4, 6, 10))
        self.assertEqual(report.summarize(list(range(1, 21))), (20, 10.5, 19))
        self.assertEqual(report.summarize([42]), (1, 42, 42))
        with self.assertRaises(ValueError):
            report.summarize([])

    def test_distinct_capture_files_keep_same_monotonic_id_independent(self):
        with tempfile.TemporaryDirectory() as tmp:
            one, two = pathlib.Path(tmp) / "one.log", pathlib.Path(tmp) / "two.log"
            one.write_text(visual(100, 800), encoding="utf-8")
            two.write_text(visual(100, 1000), encoding="utf-8")
            groups, rejected = report.collect([one, two])
            self.assertEqual(groups, {"surface_motion_upper_bound_ms/mpv/gpu": [800, 1000]})
            self.assertEqual(rejected, 0)


if __name__ == "__main__":
    unittest.main()
