# YouTube startup visual evidence (F02)

## Runtime diagnostics

The original monotonic selection trace is carried through the MPV and VLC controller creation paths, without adding the trace to the controller identity/reuse key. MPV's native initialization, previous-owner gate, loadfile, FILE_LOADED and PLAYBACK_RESTART can be correlated with the selected source. Native open IDs distinguish reopens. VLC samples its displayed-picture counter only, not the complete runtime stats/track metadata. The bounded sampler is restricted to the original launch and active owner and stops on a result, loss of ownership, terminal error/end or disabled diagnostics. A decoded-picture count never substitutes for the displayed-picture counter.

These are deliberately different observations:

- Media3 `first_frame_callback`: renderer callback, not a physical HDMI/panel presentation fence.
- VLC `first_picture_observed`: positive native displayed-picture counter observed during the bounded sampling window. Some hardware routes do not expose this counter. Missing/zero counters are not evidence of failure or zero latency.
- MPV `native_playback_restart`: native decoder/cache restart event; neither this nor `playing_observed`, video geometry or a running clock proves a visible picture.
- `YOUTUBE_STARTUP_SURFACE_MOTION`: instrumentation-only visual evidence, with the time of the second textured, moving buffer sample as a conservative observation deadline. The separately verified composed-screen motion may occur later. This is not a first-vsync/physical panel timestamp.

Android's PixelCopy reads the latest queued Surface buffer; a successful copy alone may be a blank or static buffer. MPV's force-window may also submit a black buffer before video. Android's SurfaceView transaction/presentation interfaces do not provide a portable first-video-frame callback across the supported old and new OS/device/output matrix. The audit therefore never calls a generic buffer submission, decoder restart, black-to-nonblack transition or synthetic delay a first-visible-frame event. Exact physical first-picture timing still requires device-specific presentation instrumentation (or external display observation with a known fixture).

## Opt-in device audit

Install the repository's existing renderaudit app and instrumentation APK. Use a known, moving, textured, non-protected fixture, ideally with motion starting at the first frame; the default provider audit clip is not guaranteed to have motion at its first frame. Use the same clip, account, quality and output settings for baseline/candidate. No user media, screenshots or sampled pixel arrays are persisted by the new startup sampler. No PixelCopy requests are made by this feature during normal playback.

The existing YouTube renderer audit gains `startupVisualAudit=true`, `startupOnly=true` (optional: skip sustained/seek checks after successful startup evidence) and `mpvOutput=auto|direct|gpu|vulkan`. Explicit MPV mode must match the observed native output, not merely the requested preference. A fallback or unsupported/secure surface must not pass as the requested route.

Example for a process-cold Direct MPV run (repeat with `gpu`, `vulkan`, and `backends=media3|vlc` without `mpvOutput`):

```sh
adb shell am force-stop com.ambient.tv.renderaudit
adb shell am instrument -w \
  -e youtubeRenderer true -e backends mpv -e mpvOutput direct \
  -e startupVisualAudit true -e startupOnly true -e height 1080 \
  com.ambient.tv.renderaudit.test/com.ambient.tv.ui.player.PlaybackAuditInstrumentation
```

The test starts sampling after initiating the existing real provider/renderer flow, without first waiting for the playback clock to reach one second. It requires the current YouTube source, selection trace, active renderer, valid visible attached SurfaceView, no outgoing-frame hold, two consecutive textured motion samples and a subsequent composed-screen motion check. A source change, failed copy, loss of ownership or changed playback generation discards the previous sample. The sampler uses one 32x24 asynchronous copy at a time; it runs on the instrumentation thread with main-thread initiation and callback, aborts on a stalled callback, and never waits on the UI thread. A successful result prints a line like:

```
YOUTUBE_STARTUP_SURFACE_MOTION trace_ns=... elapsed_upper_bound_ms=... backend=mpv output=mediacodec_embed composed_motion_verified=true
```

The time origin is the ViewModel's monotonic launch trace (not the initial D-pad click or app boot). The texture/motion gate, output-property discovery, 150 ms sample cadence, GPU readback and subsequent composed-screen validation can delay this result. Static/black intros are valid video content but are intentionally unsuitable for this conservative fixture-motion test. Do not equate its absolute numbers to the PR's click-to-first-visible-frame target or use them to change runtime buffering. The instrumented run must be comparable to an equally instrumented baseline. A warm-next-item scenario needs a separate same-process launch harness; force-stopping each run does not measure that scenario.

## Aggregation

Capture the opt-in `playback-startup` logs using `adb logcat -v threadtime -s playback-startup` during the test, and retain the instrument result. Use one non-overlapping combined capture per device boot/test run, not overlapping logcat dumps of the same launches. Record failures/timeouts separately; a missing metric is not a zero and the script's sample count is not a success rate.

```sh
python3 scripts/analyze_youtube_startup.py baseline/combined.log
python3 scripts/analyze_youtube_startup.py candidate/combined.log
python3 -m unittest discover -s scripts -p test_analyze_youtube_startup.py
```

Use the shared startup analyzer (one device boot and comparable scenario per combined capture). It correlates published non-reused launches, groups surface motion by backend/output, deduplicates observations, rejects contradictory visual observations and keeps decoder/counter/callback/visual metrics separate. Its JSON reports counts, nearest-rank p50/p95, phase durations, inferred relay reuse, missing evidence and ambiguous visual launches, never raw log messages, signed URLs or video identifiers. Compare at least 20 paired runs where feasible, and also record errors, early stalls, quality, bytes/requests and resource/UI impact. No performance gain has been measured by the implementation of this tool.

## Validation status

The deterministic motion-evidence checks are run before any visual-audit network playback. Local Kotlin/JVM smoke: 12 checks passed. The initial standalone Python report passed five local tests and was consolidated into the shared analyzer to avoid duplicate tools. The consolidated analyzer and its tests were executed locally against byte-identical Git blobs (`3bc6598`, `1dd0e72`): all six tests passed. Fifteen equivalent static source-contract checks of MPV/VLC ownership, diagnostic evidence and audit integration also passed. Android instrumentation, physical first-picture timing, cross-renderer device runs and the full Android CI are not claimed complete.
