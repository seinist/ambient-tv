# YouTube / SmartTube first-video startup — deep audit and implementation plan

**Baseline:** main at [48cfa70](https://github.com/seinist/ambient-tv/commit/48cfa70097daaf3b6ba55d5d1b6918d82376f880), 2026-12-05.  
**Status:** source audit and actionable plan, not an implementation or measured performance result.  
**Scope:** Android TV and phone; Home, SmartTube browse/search/detail, direct playback, trailers, linked-device commands and Next Up; Media3, MPV, VLC; VOD and live where applicable.

## Goal

Reduce click-to-first-visible-frame time for the first YouTube video after process death, without sacrificing selected video quality, audio language, HDR, playback stability, resume correctness, account isolation, renderer ownership or browse responsiveness. Reduce warm starts as well where safe. Do not solve latency by merely hiding a spinner, starting an unrequested stream, lowering quality silently, or retaining a live decoder indefinitely.

Prior work: [#417](https://github.com/seinist/ambient-tv/pull/417) (client warmup, diagnostics, 403 recovery), [#503](https://github.com/seinist/ambient-tv/pull/503) (local warmup, deferred native DASH, reuse of format plan). Preserve their protections.

## Current critical path

Selection/navigation -> player ViewModel load -> local progress readiness -> SmartTube manager/account restoration -> serialized format resolution and candidate scoring -> DASH creation or direct adaptive pair -> publish source -> choose renderer -> release gate (if needed) -> audio/video initialization -> CDN open and startup buffering -> first visible frame. Metadata, SponsorBlock and captions already have asynchronous paths; do not reintroduce a wait on these.

Evidence references below use the audited baseline; paths are relative to app/src/main/java/com/ambient/tv/ unless otherwise noted. Static evidence establishes dependencies, not their measured contribution on any particular device.

## Findings and implementation backlog

### F01 / P0 — SQL readiness unexpectedly serializes stream resolution (confirmed)

- [SmartTubeEngine.kt:716–749](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/youtube/SmartTubeEngine.kt#L716-L749): comment promises network/progress overlap, but resolvePlaybackStream uses io.
- [SmartTubeEngine.kt:1758–1761](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/youtube/SmartTubeEngine.kt#L1758-L1761): io awaits YouTubeLocalProgress before any work. The later progress_ready timer does not include that first wait.
- YouTubeLocalProgress.kt:49–94 loads up to 400 entries and can migrate legacy state; metadata() also waits before issuing its request.

Tasks:
- [ ] Split network-only IO from progress-dependent operations; start format resolution without waiting for SQL, preserve IO dispatcher and structured cancellation.
- [ ] Keep local state mutation, live-progress discard and saved-resume reconciliation behind the appropriate readiness barrier. Separate format-only preparation from committed playback side effects.
- [ ] Check metadata mapping and browse operations individually; move only truly independent work before the barrier. Preserve failed migration handling and remote/local progress ordering.
- [ ] Test with a suspended fake progress store: network starts immediately; publish reconciled VOD resume only after readiness; live discard remains correct; cancellation and errors cannot publish stale playback.

### F02 / P0 — Incomplete correlated startup diagnostics (confirmed)

- PlaybackStartupDiagnostics.kt records elapsed time and open id; SmartTubeEngine already logs service_ready, format_slot, format_response, dash_manifest, stream_ready, progress_ready, prepared; YouTubePlayerViewModel.kt logs source_published.
- PlaybackEngineFactory.kt:290–297 has Media3 first-frame callback. YouTubePlayerScreen.kt:1419–1428 polls VLC displayed pictures. MPV at :1822–1826 only observes isPlaying, which does not prove a rendered frame.
- Engine init, local warmup, relay and display diagnostics use independent start IDs; initial progress wait and individual DNS/connect/TLS/first-byte/decoder stages are not fully attributed to the same click.

Tasks:
- [ ] Create a per-selection trace spanning user action/navigation, VM load, DB wait, manager init/auth wait, mutex queue, client attempts, manifest, renderer choice/build, release wait, CDN DNS/connect/TLS/TTFB, decoder initialization, first visible video frame, display hold and retry/fallback.
- [ ] Use a monotonic clock and stable launch ID, distinguish actual stage duration from cumulative elapsed; mark cold/warm/cache reuse and requested/effective renderer. Correlate separate audio/video relay requests without exposing URLs.
- [ ] Instrument MPV's real presentation event/counter (verify semantics); distinguish callback, observed picture, playing and audio-only; avoid a fake first-frame marker. Carry trace through renderer fallback and cancel.
- [ ] Keep release diagnostics opt-in, no account data, signed URLs, headers, titles or persistent per-video identifiers; avoid unbounded logs and polling.
- [ ] Test trace completeness, no sensitive strings, one terminal outcome per selection, first frame not emitted on failed/aborted/audio-only launches. Document adb logcat -v threadtime -s playback-startup and aggregate p50/p95.

### F03 / P0 — Sequential format client resolution and quality upgrade can delay playback (confirmed path, frequency unmeasured)

- SmartTubeEngine.kt:850–905 restores saved client once and serializes format operations with formatClientMutex; :968–989 may invoke Innertube fallback during first load.
- [YouTubeFormatResolution.kt](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/youtube/YouTubeFormatResolution.kt): up to six outer attempts, one extra quality attempt when a playable fallback exists. Underlying library may perform further requests.
- scripts/patch_smarttube_compat.py:1402+ restores persisted client only if library state is unset; validate whether an already initialized selector can prevent restoration. Do not assume it always fails.

Tasks:
- [ ] Inspect pinned SmartTube upstream client selection, auth, cache, decipher and retry path; time each actual request and signature/JS preparation where present.
- [ ] Prefer recently successful compatible client with account/session and relevant capability scope; validate restore before the first format request, invalidate on account/session change or policy incompatibility.
- [ ] Bound quality-upgrade and recovery work by measured latency and explicit quality requirements. Avoid redundant calls; retain best playable fallback. Never silently violate explicit quality/language constraints.
- [ ] Do not parallelize mutation of the global client selector. Give foreground requests precedence over speculative work; cancel or discard superseded work without allowing stale global/cache mutation.
- [ ] Preserve SABR-only/OTF handling, native adaptive pairs, live/offline premieres, trailers, 403/410 refresh and signed URL renewal. Unit test all score branches, switch failure, cancellation, fallback, restoration, and stale cache generation.

### F04 / P0 — No selected-video pre-resolution in audited launch path (confirmed current design; optimization subject to feasibility)

- SmartTubeEngine.kt:141–181 explicitly avoids speculative video requests; existing HomeViewModel, YouTubeViewModel and YouTubeDetailViewModel request only general warmup.
- YouTubePlayerViewModel.kt:159–238 starts actual engine.playback after navigation, with a special reuse path only for an existing background session.

Tasks:
- [ ] Add a shared, bounded preparation coordinator for stable TV focus, selected detail item, intentional phone interaction, and known next item. Start with a configurable internal dwell (e.g. 350–500 ms) and one in-flight candidate, not every card during scrolling.
- [ ] Separate side-effect-free resolution from playback commit. Verify upstream requests do not record history, register a view, update progress, consume click attribution or trigger account actions merely from focus. If that cannot be guaranteed, limit speculative work to non-video-specific preparation and move actual resolution to explicit selection.
- [ ] Use short-lived in-memory cache/single-flight keyed by video, auth/session generation, relevant locale/quality/audio/renderer policy, tracking context and network generation as needed. Honor signed URL expiry and safety margin; no persistence of tokens/URLs. Revalidate at consumption; force refresh bypasses cache.
- [ ] Adopt same-key in-flight preparation on click; cancel stale focus work, avoid foreground lock starvation even with blocking upstream calls, drop late results. Prefetch failure must not block or poison actual playback.
- [ ] Disable or constrain speculative work on metered/data-saver/offline/low-memory networks, during fast scrolling and when backgrounded; never wake unrelated services or trigger offscreen playback.
- [ ] Test focus churn, A->B->A, immediate click, same-key handoff, account switch/sign-out, expiry, 403 recovery, network changes, trailer/live distinctions and no side effects.

### F05 / P1 — Network transport warmup stops short of media connections (confirmed)

- SmartTubeEngine.kt:141–181 prepares services, codec list and relay socket only.
- YouTubeStreamRelay.kt:16–42 uses dedicated lazy OkHttp client; ChunkedStreamRelay.kt:122–125 warmup opens loopback only. First actual CDN access occurs during requests; first range is 1 MiB, subsequent ranges 10 MiB, prefetch gated by 250 ms.
- PlaybackEngineFactory.kt:48–57, :419–450 use another lazy streaming client and optional Cronet engine. SmartTube API transport is a separate path. No assumption that connection pools or hosts are interchangeable.

Tasks:
- [ ] Prepare selected transport locally before playback (without eagerly loading unused engines); investigate safe DNS and connection reuse for exact CDN origin once valid URL is available.
- [ ] For selected/committed source, overlap connection setup with renderer preparation where supported. Consider reuse of the first actual range instead of redundant HEAD or dummy GET requests. Do not issue speculative CDN data requests if attribution/privacy or cancellation cannot be assured.
- [ ] Instrument connection reuse, DNS/TLS/TTFB, range probes, bytes and response codes per transport. Reuse pools only within compatible security/header/network policy; preserve TLS validation and renewer behavior; do not assume Cronet and OkHttp can share sockets.
- [ ] Audit relay startup probes and first range size using real traces; tune only if no excessive requests, bytes or seek regressions.
- [ ] Test HTTP range integrity, expiry/renewal, redirects, separate audio/video connections, network switching and cancellation with MockWebServer and transport-specific tests.

### F06 / P1 — Cold renderer/resource initialization not overlapped (confirmed design, cost unmeasured)

- YouTubeDeviceVideo.kt:19–24 warms codec enumeration only.
- YouTubePlayerScreen.kt:797+ builds Media3 from composition after source publication; native controllers similarly acquired after source available (:1392+, :1806+). PlaybackEngineFactory.kt:139+ builds audio session, network source, load control and player.
- Existing nativeAudioReleases gate is a correctness requirement, not a removable performance penalty.

Tasks:
- [ ] Measure native library loads, audio profile/route lookup, Media3 build, GPU/surface creation, decoder configure/start and main-thread work.
- [ ] Pre-initialize only safe reusable resources, using selected renderer and device budget; overlap safe work with format resolution; respect Android Looper/GL/Vulkan thread ownership.
- [ ] Avoid allocating permanent idle decoders/audio outputs/surfaces or preparing a player before previous native ownership is released. Preserve SVP/HDR/image-processing settings and fallback.
- [ ] Audit renderer-independent expensive preference/capability work and deduplicate only with correct invalidation; avoid per-format repeated codec/display checks.
- [ ] Test first playback after app start and after Plex/TVH/Spotify/Monogram/Games/Moonlight; cancellation/back, low RAM, renderer availability, surface recreation and native release failure.

### F07 / P1 — Potential second renderer initialization (confirmed conditional path)

- SmartTubeEngine.kt:910–966 selects candidate renderer from format information. YouTubePlayerScreen.kt:256–266 and :348–364 independently choose initial renderer and can switch on reported real geometry. Native-to-Media3 fallback may await deferred DASH (YouTubeMedia3Preparation.kt).
- Profile mismatch or unavailable native source can therefore reopen a player before useful playback.

Tasks:
- [ ] Define a single immutable initial playback plan with resolved renderer, selected format/pair, quality/audio policy and source capabilities. Reuse it across engine and UI; reconcile profile generation if preferences change.
- [ ] Apply known resolution/HDR profile before acquisition; distinguish unknown geometry from actual mismatch. Preserve manual switch, Auto fallback, decoder error recovery and release gate.
- [ ] Measure extra opens and reason, avoid avoidable reopens without preventing legitimate fallback. Verify native DASH remains deferred unless needed.
- [ ] Test explicit/Auto renderer, per-resolution profiles, unknown format, low-only responses, HDR, live, trailers and fallback with no stale handle.

### F08 / P1 — Manager/account restoration may block first launch (confirmed conditional wait)

- SmartTubeEngine.kt:1631–1685 synchronizes first manager init; persisted accounts poll up to 20 x 50 ms then checkAuth. Actual auth duration unmeasured. Concurrent callers may wait on initLock.
- Warmup begins on requested surfaces, not necessarily before fast clicks or direct deep links.

Tasks:
- [ ] Measure init-lock queue, account restore, auth and service construction separately.
- [ ] Prefer a completion signal/single-flight from the pinned library rather than sleeping/polling if feasible; preserve bounded fallback and canonical account identity.
- [ ] Trigger early only for enabled/visible YouTube context or explicit direct launch; no unconditional app-wide network/auth work. Keep offline/cached browse independent where safe.
- [ ] Test guest, valid saved account, expired token, multiple accounts, sign-out/in during warmup, missing credentials and offline behavior. Never issue playback with wrong account.

### F09 / P2 — Startup buffering may be too conservative for some devices (hypothesis; measure before tuning)

- PlaybackEngineFactory.kt:211–235 uses Media3 default playback-start threshold for VOD even with SmartTube tuning; live thresholds are separate. Native YouTube calls use networkCache=true.
- MPV live first source awaits HLS variant resolution (YouTubePlayerScreen.kt:1784–1804); measure this separately from VOD.

Tasks:
- [ ] Inspect effective Media3, MPV and VLC cache settings and initial throughput, keyframe/segment size, audio/video synchronization. Compare actual startup threshold vs configured threshold.
- [ ] Introduce source-specific adaptive startup thresholds only with evidence, with separate rebuffer thresholds and existing user buffer preferences. Keep live DVR/edge behavior intact.
- [ ] Evaluate first HLS variant discovery/manifest work and avoid redundant requests when safe.
- [ ] Test high/low throughput, jitter, 4K HDR, 60fps, resume and seeks; reject faster starts that increase early stalls, errors or quality loss.

### F10 / P2 — Next Up and browse lifecycle optimization (proposed extension)

- [ ] Reuse the same bounded coordinator for next-item readiness when autoplay/explicit adjacency permits, without changing source row ordering or autoplay semantics.
- [ ] Cancel on manual navigation, changed successor, disabled autoplay, trailer exit, background or stop; avoid contention with current stream and metadata/continuation loading.
- [ ] Validate Home, search, subscriptions, history, playlist, channel, detail, linked-device commands and phone navigation; keep cached Home fast and do not increase thumbnail/UI latency.

## Implementation order and integration

1. F02 trace baseline and F01 true overlap with deterministic tests; use measured baselines before tuning.
2. F03 client policy and F08 initialization; audit pinned SmartTube patches and wrapper tests.
3. F04 coordinator and F05 transport preparation; first prove safety of speculative preparation and preserve foreground priority.
4. F06/F07 safe renderer preparation and plan ownership across all renderers.
5. F09/F10 tune only from measurements and integrate Next Up.
6. Final cross-system deep audit, fix all relevant findings, rerun affected tests and full required CI. Keep logically scoped commits, do not merge on a documentation-only or failed validation state.

## Validation / acceptance criteria

- Baseline and candidate on identical device, account, renderer, video, quality, network and build type. Separate process-cold (force-stop), freshly opened app with cached Home, first SmartTube entry, direct link, warm second video and prepared-focus video. Include guest and signed-in.
- Device matrix: NVIDIA Shield, low-end Android TV (e.g. S905X4), Philips TV and Android phone where available; Media3/MPV/VLC, Auto and explicit renderer; available ABI/build variants.
- VOD 1080p and 4K where supported, SDR/HDR/60fps, separate A/V, progressive fallback, captions, resume, trailers, live HLS/DVR/premiere. Include controlled slow network, metered/offline, DNS/TLS cold, 403/410, fast focus changes, account/network switch, low memory and previous renderer release.
- At least 20 paired launches per primary scenario where feasible; report p50/p95 click-to-first-visible-frame, per-stage latency, first-frame success rate, early rebuffering (first 30 s), selected codec/resolution/audio language, bytes/requests, CPU/RAM, browse frame time and failure rate. Distinguish process cold from network cold; avoid flushing unrelated system caches.
- Aspirational targets on healthy network/adequate hardware: cold 1.5–3 s, prepared focus/next item 0.5–1.5 s; not promises or measurements. Initial acceptance target: >=25% reduction in median cold click-to-first-frame vs baseline, improved p95, no meaningful regression in warm startup or first-30s stalls, no quality/security/account/history regressions. Revisit targets based on actual device data, report limitations explicitly.
- Deterministic unit tests for readiness overlap, cancellation, single-flight cache and epoch invalidation, client selection, diagnostics, renderer plan, relay/range/renewal and lifecycle; integration/instrumentation tests for renderer switches and first-frame reporting. Run existing SmartTube compatibility/patch tests and relevant Android build/lint/test workflows; full required CI at final audit.
- Preserve no unrequested video downloads or view/history side effects, bounded resource usage, no leaked credentials or signed URLs, no bypass of release gate, no phantom playback, no stale resume, no ignored force-refresh. If instrumentation/device measurements cannot be performed, record this explicitly; do not claim a runtime win from static code review.

## Deliverables / completion checklist

- [ ] Implement and audit F01–F10 or document evidence-based reasons for rejecting a proposed optimization.
- [ ] Add regression tests and update user/developer documentation for any visible settings.
- [ ] Record before/after timing table and device/renderer coverage, with trace evidence.
- [ ] Verify all relevant CI/builds; final cross-system deep audit and fix findings.
- [ ] Mark ready for review only after implementation and validation status is accurately documented.

This planning commit intentionally changes no runtime code. No device timings, builds or CI results are asserted by this audit.
