# YouTube startup capture analysis (F05)

Use a separate capture for each device, build, renderer policy, account scenario and cold/warm cohort. Do not mix multiple benchmark conditions. Enable startup diagnostics when using a release build. Start capture before opening playback:

```sh
adb logcat -v threadtime -s playback-startup > youtube-startup.log
# Stop the capture after the last launch (Ctrl+C).
python3 scripts/analyze_youtube_startup.py youtube-startup.log
python3 -m unittest discover -s scripts -p test_analyze_youtube_startup.py
```

For instrumentation surface-motion evidence, capture the audit's log tag too; the script recognizes the fixed `YOUTUBE_STARTUP_SURFACE_MOTION` marker. It does not record video pixels or request data. The report emits only aggregate numeric timings and fixed metric names, never URLs, account identifiers or raw log lines.

The report counts published non-reused launches, keeps Media3 frame callbacks, VLC displayed-picture observations and sampled motion upper bounds separate, and never treats MPV playback restart/playing as presentation. Missing evidence is not necessarily a failure. New captures also count explicit `source_requested` events and one `source_resolution_outcome` per ViewModel load: published, reused, failed, offline, live waiting, cancelled or superseded. Incomplete or contradictory captures are marked unobserved or ambiguous. These counts do not prove decoder success; legacy captures without the request marker cannot establish an attempt denominator. The start origin is ViewModel load, not a physical input event.

Compare phase-event p50/p95 independently, not summed: DNS, connect (including TLS), TLS, connection acquisition (reuse inferred), complete response headers (not exact TTFB), response body and call outcome. Count connection acquisitions per cohort. Record early stalls, selected quality and network bytes independently. Run at least 20 paired launches per primary scenario, and do not claim a cold-start improvement from a static audit or an unpaired capture.

No speculative CDN request, range-size adjustment, or buffering change is authorized by this report alone.
