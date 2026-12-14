# Ambient TV — System-wide Performance Programme 2

**Status:** implementation plan, not implementation or performance certification.  
**Audit date:** 2026-12-05.  
**Pinned audit baseline:** [48cfa70097daaf3b6ba55d5d1b6918d82376f880](https://github.com/seinist/ambient-tv/commit/48cfa70097daaf3b6ba55d5d1b6918d82376f880).  
**Scope:** Android TV, phone, Android Auto where supported; UI, media libraries, local games, Moonlight/Sunshine, Media3/MPV/VLC, SVP, HDR, network, audio, native GPU infrastructure, memory, startup, energy, lifecycle and build optimisation.

## 1. Owner scope and execution contract

Deliver production changes that materially reduce latency, contention, memory, unnecessary computation or I/O while preserving all current features, output quality, rendering modes, audio fidelity, accessibility, input/focus semantics, translations, offline/WOL, settings/backup/sync, native ABI support and security. No silent reduction of resolution, FPS, shader quality, buffering safety, surround channels or functionality. Preserve explicit user choices. Do not claim hardware zero-copy, lower input-to-photon latency or power savings without relevant evidence.

- Treat the existing optimisations as baseline, not a list to implement again. Reconcile previous programme branches and main before touching shared files; identify the current active call path, not just a helper or a patch file.
- Work directly on this programme branch with logically scoped, non-force commits. Coordinate independent agents using package IDs and exact path claims in PR comments; one owner per shared interface. No concurrent whole-file rewrites; coordinator handles overlaps, dependencies and main synchronization.
- Implement, run focused regression tests, audit production integration, fix findings, retest and continue with the next outstanding package without waiting for individual approvals. Do not stop after adding infrastructure, a plan, or a test that is not run.
- During development do not needlessly rerun previously successful CI jobs: retry failed jobs after fixes where possible. Any changed relevant input invalidates old results. Run full, unfiltered required CI on the exact final integrated SHA; never weaken gates or treat skipped jobs as passes.
- If hardware/access blocks a measurement, complete all independent production work, preserve the safe existing path, record the precise missing evidence and retry when available. No invented measurements or automatic closure of mandatory hardware gates.
- Final independent deep audit covers changed and neighbouring consumers, lifecycle, cancellation, ownership, race conditions, settings/migration and all renderer/platform paths. Correct findings and repeat affected validation until no actionable relevant finding remains. No automatic merge: creation of this planning PR is not merge authorization.
- Keep existing experimental options and their admission gates. Do not activate unqualified new fast paths by default merely to demonstrate a performance improvement. Use proven fallbacks and truthful diagnostics.
- Do not introduce multiple copies of a universal native library just for performance profiles; preserve existing core distribution profiles and coordinated module contracts. Avoid new dependencies unless necessary and justified.

## 2. Baseline reconciliation (P00, coordinator; first)

At the audit baseline GitHub reports #494 (Moonlight) and #594 (cores) merged; #613 (GPU/video), #642 (UI) and #644 (audio) closed without direct merge. Their plans and some production changes are present in main, but the complete integration lineage is not established by that fact. #532 (downloadable modules), #765 (public launch), #768 (localization) were open at inspection. #766 (current rate badges) is in the pinned baseline. These are point-in-time observations; refresh them before integration.

- [ ] Compare previous PR head SHAs, merge/replacement commits, diffs and tests to current main, including #583/#594, #613, #642, #644, #494, #565/#574, #766 and relevant successors. Use ancestry and patch equivalence for squash/cherry-pick cases, not GitHub merged flags alone. Maintain a ledger for each inherited task: present and exercised / present but inactive / missing / superseded / not applicable, with code/test evidence. Do not blindly replay a whole old branch.
- [ ] Check current open PRs, especially #532 module lifecycle and #768 localization, for conflicts. Preserve translation resources and module-loading behaviour.
- [ ] Freeze baseline APK, native/core versions, fixture corpus, device firmware, driver, renderer, settings and release build identity; inventory current benchmark/test tools and workflow filters. Use the existing UI, core, Moonlight, native renderer and audio harnesses rather than duplicate infrastructure.
- [ ] Map hot paths end-to-end from input/request to presentation/output, including background consumers, ownership, cancellation and actual fallbacks. Assign packages P01–P12 and shared contracts before edits.
- [ ] Confirm baseline CI job coverage; at the audited SHA the PR checks and Pages deployment workflows report success ([PR checks](https://github.com/seinist/ambient-tv/actions/runs/47519927376), [Pages](https://github.com/seinist/ambient-tv/actions/runs/47519926770)). This does not certify every configuration or physical performance.
- [ ] Publish a baseline/reconciliation entry and a short dependency/ownership map before opening large integration changes. Record unknowns explicitly.

Existing references: [UI programme](UI_PERFORMANCE_PROGRAMME.md), [UI A/B](UI_PERFORMANCE_AB.md), [Video GPU programme](VIDEO_RENDERER_VULKAN_GLES_PERFORMANCE_PLAN.md), [Audio audit](VIDEO_AUDIO_DEEP_AUDIT_PLAN.md), [Core validation](CORE_NATIVE_PERFORMANCE_VALIDATION.md), [Libretro Vulkan audit](LIBRETRO_VULKAN_PERFORMANCE_AUDIT.md), [Moonlight](MOONLIGHT_INTEGRATION.md). Historical plan checkboxes and stale notes are not current implementation evidence.

## 3. Direct source findings and mandatory disposition

These observations were confirmed by targeted source inspection at the pinned baseline. They are **not measured bottlenecks**. Each must be rechecked against current main, then implemented and validated, or resolved with a specific falsifying measurement/contract showing why a change is unwarranted. Never mark a finding closed based on speculation.

| ID | Priority / owner | Source-level observation | Required outcome |
|---|---|---|---|
| F01 | P0 / P03 | [GameLibraryViewModel:181–257](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/ui/games/GameLibraryViewModel.kt#L181-L257) loads the selected query; ordinary section selection uses limit=null. [GameLibraryRepository:715–740](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/games/library/GameLibraryRepository.kt#L715-L740) materializes all matching 23-column rows. | Bounded browse windows, stable order/index/focus, small-library fast path if justified, incremental visible updates. |
| F02 | P0 / P03 | [GameLibraryQuery:115–158](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/games/library/GameLibraryQuery.kt#L115-L158) uses instr() over normalized title and raw filename keys. | Measure query plans and search cost; accelerate substring search while retaining exact current matching, sort and Unicode semantics; safe fallback. |
| F03 | P0 / P03 | [GameLibraryRepository:715–740](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/games/library/GameLibraryRepository.kt#L715-L740) holds queryLock during index assurance, cursor query and hydration; metadata/mutation paths also synchronize on it. | Measure lock wait/hold and concurrent read/write load. Shorten critical sections and use snapshot/transaction semantics where safe, without stale or inconsistent index reads. |
| F04 | P0 / P01+P02 | [HomeViewModel:1326–1338](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/ui/home/HomeViewModel.kt#L1326-L1338) defers background publication in a 32 ms loop during navigation; comments specify first usable response must not be delayed. | Event-driven cancellable quiet-window admission, coalescing and bounded progress without input jank or starvation. |
| F05 | P1 / P07 | [MoonlightStreamActivity:216–226](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/ui/moonlight/MoonlightStreamActivity.kt#L216-L226) checks controller motion ownership every 250 ms while STARTED. | Evaluate event-driven refresh on device, focus, lifecycle, gameplay and stream-owner change; retain bounded fallback only if a real event gap exists. |
| F06 | P1 / P06 | [VlcPlaybackView:3240–3270](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/ui/player/backend/VlcPlaybackView.kt#L3240-L3270) polls aspect ratio (250 ms visible base) and debounces changing geometry. | Use reliable generation-scoped format/geometry events when available, preserve stable aspect debounce and bounded lifecycle-aware polling for missing vendor callbacks. |
| F07 | P2 / P07+P08 | [SearchViewModel:268–286](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/ui/search/SearchViewModel.kt#L268-L286) filters/maps all cached Moonlight matches, sorts, then takes 60. | Stable bounded top-K selection if measured material; preserve case-insensitive ordering, ties, favourite/recent flags, artwork and account identity. |
| F08 | P1 / P11 | [AmbientTvApplication:234–286](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/AmbientTvApplication.kt#L234-L286) starts multiple process services and IO tasks including guide admission, native capability refresh, unfinished ROM resume and delayed update check; some already gated. | Measure actual cold-start overlap; consolidate optional admission and defer unnecessary initialisation, retain first-use responsiveness and mandatory lifecycle callbacks. |
| F09 | P1 / P02+P06+P07 | [MediaPerformanceTelemetry:30–84](https://github.com/seinist/ambient-tv/blob/48cfa70097daaf3b6ba55d5d1b6918d82376f880/app/src/main/java/com/ambient/tv/ui/performance/MediaPerformanceTelemetry.kt#L30-L84) periodically samples player-looper properties; #766 introduced additional current-rate consumers, with existing sharing in some paths. | Inventory every consumer; one generation-bound sampling source per equivalent metric/engine, demand-specific cadence, no extra native polling merely for codec badges; retain safety watchdog and actual-vs-nominal distinction. |

## 4. Production packages

### P01 — system-wide resource admission and fairness (P0)

Primary: data/browse/BrowseWorkBudget.kt, provider/work scheduler integration, Home publication, library scans, EPG, artwork, package checks, native/GPU cache owners. Coordinate P02, P03, P08, P10, P11.

- [ ] Extend the existing budget rather than create a competing scheduler. Define typed session/activity demand (navigation, local game, Moonlight, active/paused/background video/audio, idle, thermal/memory pressure) and generation-scoped leases. Distinguish mandatory correctness work, visible demand, prefetch and optional maintenance.
- [ ] Use lifecycle, input, session and pressure events plus existing metrics, not continuous high-frequency polling. Implement cancellable admission, bounded queues, coalesced latest-value publication, per-resource concurrency limits, fairness/age deadlines and hysteresis. Apply F04 without withholding first usable Home data or blocking explicit refresh. Avoid starvation under sustained D-pad input, repeated reconnect or rapidly changing owner.
- [ ] Protect renderer/audio/input threads from background CPU/IO, scans, image decoding, network requests and cache maintenance. Never block or cancel a decoder, audio callback, input release or required recovery via the governor. Do not change Linux thread priority without measured benefit and safe Android permission/priority semantics.
- [ ] Integrate every relevant provider, including SmartTube, Monogram, EPG, games and Moonlight; prove cancellation reaches underlying blocking I/O where supported; bound non-cancellable work. Preserve explicit WOL, downloads and user-requested scans. No new foreground service or wake lock without necessity.
- [ ] Tests: fake monotonic clock, short session epoch changes, cancellation at every admission phase, owner replacement, input storms, fairness, offline/reconnect, thermal hysteresis, process stop, no work leaks. Measure concurrent navigation/playback/game p99, optional completion latency and background CPU/IO.

### P02 — UI, Compose, focus, OSD and HWUI (P0)

Primary: ui/MainActivity.kt, ui/home, ui/common, ui/navigation, ui/settings, ui/performance, shared OSD and renderer-specific screens; P01 owns admission, P10 owns memory policy.

- [ ] Trace state reads and invalidation from each provider through cards/rows, sidebar, detail, settings, overlays and dialogs. Preserve existing stable keys/content types/focus indices. Move state reads into narrow consumers or draw/layout phase where equivalent, avoid global preference fan-out, redundant list copies, sorting and formatting on Main. Do not use blanket @Stable annotations to conceal mutable state.
- [ ] Optimize held/reversed D-pad, key repeat, wrap, focus restoration, A–Z navigation, remote/controller/touch/mouse, phone portrait/landscape and Android Auto. Avoid unnecessary relocation, layout and focus requests; preserve input semantics and accessibility.
- [ ] Audit artwork admission, active observers, decoded dimensions, animation allocations, crossfades, placeholder, title logo, blur, overdraw and compositing. Reuse resources and reduce unnecessary full-surface layers; maintain selected quality, HDR/SDR and focus appearance. Explicit embedded SDR UI resolution limitation from existing H1 disposition remains; do not silently override selected resolution or retag SDR.
- [ ] F09: trace rate badge, frame-drop watchdog, Nerd Stats, performance cards, playback OSD and native counters. Share equivalent readings within engine/generation; collect requested fields only, stop invisible consumers, respect configured interval; maintain bounded graph history, gaps and nominal vs actual display. Do not weaken watchdogs.
- [ ] Tests: existing Compose focus/state/FrameMetrics harness, screenshot/reference parity, repeated sidebar navigation, held keys, visible artwork at scroll, overlays on/off, process recreation and renderer transitions. Measure input-to-present, recomposition, layout/draw, FrameTimeline jank, allocations, GPU time and artwork delivery.

### P03 — large ROM/media catalog, SQL, metadata and artwork (P0)

Primary: games/library/GameLibraryRepository.kt, GameLibraryQuery.kt, GameLibraryQueryIndex.kt, ui/games/GameLibraryViewModel.kt, GameLibraryScreen.kt, games/metadata, related RoMM/section/EPG providers. F01–F03 mandatory.

- [ ] Add bounded keyset/window queries for every current sort (title/internal/filename, system, recent, favourites, ascending/descending), using complete stable tie-break keys and selected index revision; no OFFSET-only deep navigation unless benchmark justifies. Expose count, stable IDs, alphabet anchors and positional seek without hydrating full objects. Handle duplicate names, folder membership/depth, null metadata, Unicode and sort ties exactly.
- [ ] ViewModel maintains bounded page cache, cancellation on obsolete selection, generation-safe results and prefetch around actual focus/viewport; metadata updates patch visible rows where safe, invalidate/rebase when sort keys change. Preserve established retainGameBrowseOrder during scanning, focus/back restoration, A–Z jump, favourites/recent, list/grid/cover modes and offline operation. Avoid large placeholder lists of hydrated objects.
- [ ] Evaluate F02 with EXPLAIN QUERY PLAN and cold/warm query timings for exact substring behaviour. Consider indexed n-gram candidate generation with exact verification and short-query fallback; use FTS/trigram only where SQLite capability and normalization are verified. No prefix-only replacement. Bound index size, migration and maintenance costs, transactional repair and backward compatibility.
- [ ] For F03 measure queryLock hold/wait, write batches, cursor hydration and index rebuild. Introduce coherent snapshots or separate reader/writer ownership if warranted; use WAL only if actual database/filesystem and migration contract support it. Do not expose partial index revisions; stale reads must never overwrite new state. Preserve cancellation and thread-interruption semantics.
- [ ] Audit NAS/SMB file listings, ROM header reads, metadata lookups, thumbnail generation, negative caches, concurrent requests, artwork decode dimensions, visibility priority and account/file identity. Do not read ROMs or wake NAS merely to show cached titles/covers. Extend bounded/indexed approach to other large catalogs/EPG only when their semantics fit.
- [ ] Differential tests against existing full query for every sort/filter, randomized mutation, duplicates/Unicode, index migration, interrupted query, recovery, simultaneous scan/metadata, offline/WOL. Fixture sizes 100/4,000/20,000/100,000 synthetic games with realistic paths; 100k is a stress case, not a claim about user library. Measure time to first viewport, A–Z jumps, SQL plan, hydration count, index/disk growth, peak heap and lock wait.

### P04 — native local gaming and frame pacing (P0)

Primary: libretrodroid_wrapper, scripts/patches/libretrodroid, cores, games runtime, GamePlayerScreen, controller bridge. Coordinate P05 and P09.

- [ ] Inventory actual native paths across installed core profiles (default/optimized/A57 where supported), CPU/GPU renderers, software upload, threaded cores, N64/PSP/DS/Saturn/Dreamcast and other systems. Pin upstream recipe, verify actual selected path, avoid duplicating already merged dynarec/NEON/PGO patches.
- [ ] Profile core execution, JIT cache/invalidations, JNI boundary, input poll/dispatch, frame production, GPU submit/present, audio clock and display deadlines. Optimize only demonstrated hotspots with correctness parity. Test arm64 and armeabi-v7a where supported; guard ISA instructions and retain baseline fallback.
- [ ] Audit frame pacing and A/V drift under 50/60 Hz and other supported rates, refresh changes, fast-forward, pause, rewind, savestate, reset, dual-screen, resolution change and core switches. Avoid unnecessary queues, per-frame allocations and copies, preserve speed/pitch and controller release semantics.
- [ ] Evaluate async save compression from immutable snapshots and bounded rewind/delta storage; preserve existing RetroArch compatibility and crash-safe atomic save writes. Never block realtime path on storage; validate exact restoration and ordering.
- [ ] Evaluate bounded read-ahead/random access on local/NAS/SMB where core can use it without breaking archive/seek semantics. Preserve WOL, cancellation, offline and permission handling.
- [ ] Run deterministic core/game fixtures, controller state, savestate/rewind, input-to-present, native sanitizer/ABI checks and real hardware frame-time, audio/xrun and thermal comparisons; separate emulator execution bottlenecks from GPU renderer overhead.

### P05 — shared GPU, Vulkan/GLES and memory ownership (P0)

Primary: native/ambientsvp, native renderer shared code, libretrodroid patches, Media3 GPU bridge, native VLC/MPV patch stacks. Own common allocation, sync, import and lease contracts; P06 owns video algorithms, P04 game consumers.

- [ ] Inventory current AHB NV12/P010/RGB import, direct Surface, Vulkan Video where supported, GLES OES/EGLImage, copy-back, staging and interop paths. Log actual transport and copies/byte counts, not inferred zero-copy. Preserve producer/consumer fences, crop/stride, chroma and HDR precision.
- [ ] Profile descriptor/pipeline/object churn, memory-type selection, transient allocations, idle pools, cache hit rates, command buffers, redundant full-resolution blits and synchronization. Reuse bounded resources with exact compatibility keys (device/driver, format, dimensions, usage, layout, color metadata and shader identity); reject incompatible memory and handle device/context loss.
- [ ] Remove unnecessary cross-API bridges or CPU readback only when actual consumer demand allows it. Prefer asynchronous GPU fence retirement over broad waits; never recycle an in-flight image or leak ownership on cancelled/failed submissions. Preserve native YUV planes and FP16/10-bit path where applicable.
- [ ] Shared memory policy from P10: expose actual bytes and evictable resources, protect active leases and temporal history. Avoid unbounded caches and redundant universal native library variants.
- [ ] Tests: import/export support matrix, fence/FD lifecycle, delayed completion, device loss, surface recreation/rotation, resize, format change, allocation failure, fallback, memory budget and pixel parity. Use real Vulkan/GLES execution where available, Android drivers and GPU timing/bandwidth; host shader compilation alone is not device validation.

### P06 — Media3, MPV, VLC, SVP, HDR and video shaders (P0)

Primary: ui/player/backend/MpvPlaybackEngine.kt, VlcPlaybackView.kt, Media3 player/effects, native/ambientsvp and renderer patch stack (coordinate P05). F06/F09.

- [ ] Trace source-to-display for SDR/HDR10/HDR10+/HLG/Dolby Vision, direct hardware decode, native YUV sampling, tone mapping, deinterlace, subtitles, zoom/crop, interpolation, upscaling and shader combinations. Distinguish advertised support, admitted pipeline, fallback and confirmed presentation. Preserve HDR10+ multi-window and supported DV/RPU/FEL behaviour and existing experimental boundaries.
- [ ] Measure color conversion, full-surface passes, intermediate formats, GPU histograms, readback, JNI calls and temporal history. Fuse mathematically compatible passes only with pixel/quality parity, reuse scratch/motion fields at correct timestamps and avoid full RGBA expansion when not required. Validate no stale field/frame/metadata across seek, discontinuity, format switch or device loss.
- [ ] F06: map VLC v3/v4 event availability and ownership; event-triggered aspect update, retain current stability guard and bounded fallback for unreliable reports; avoid stale callback after surface/renderer switch. F09: batch native property queries or reuse authoritative events; preserve warmup/overload detector, user settings and current FPS/audio-rate badges.
- [ ] Evaluate persistent pipeline/shader caches and cancellable warmup based on actual use/driver keys. Low-end performance improvements must retain quality and user-selected scaler/SVP unless existing transparent fallback contract applies.
- [ ] Test all renderer/source combinations and fallback branches: 1080p/4K, 24/25/30/50/60 and supported higher rates, SDR/HDR, interlaced, SVP, seek/next-up, playback rate, subtitles, rotation, surface and HDMI mode switch, pause/resume, audio-only, live timeshift, failure recovery. Reference pixel/color/temporal tests and measured decoder/GPU/presentation timings.

### P07 — Moonlight/Sunshine latency (P0)

Primary: moonlight_wrapper, moonlight/*, ui/moonlight/*, native patches and shared controller/input layer. F05/F07, coordinate P05/P09/P02.

- [ ] Establish latency decomposition: input event to native dispatch, network RTT/loss/reorder, host encode where reported, decoder queue/input/output, presentation and physical input-to-photon. Do not equate callback FPS or RTT with end-to-end latency.
- [ ] Compare existing standard input and experimental LinearBlock/MediaCodec path under actual codec support; measure compressed-data copies and buffer ownership; preserve bounded fallback, watchdog and generation isolation. No default activation without accepted qualification.
- [ ] Profile packet assembly/FEC/Opus/JNI scratch, queues and frame pacing. Adapt jitter/queue budgets with measured hysteresis, bounded recovery and protocol-supported bitrate negotiation only; no unsupported midstream quality switch. Preserve image quality, negotiated surround, packet loss concealment and host compatibility.
- [ ] F05: use device/focus/lifecycle/owner events for physical sensor registration and stop, handle hotplug, reconnect, focus loss and companion reserved ports. Avoid sensor/input polling when unused; no dropped button releases or stuck rumble/motion. F07: bounded stable top-60 only if realistic catalog benchmark supports it; tie-stable differential test and identical artwork/auth behaviour.
- [ ] Audit client disconnect/reconnect, queue overflow, partial audio writes, A/V sync, packet loss, host discovery, cached catalog and clipboard lifecycle. Preserve pairing isolation and distribution/license gates; performance changes do not clear licensing.
- [ ] Test Windows/Linux Sunshine, wired/Wi-Fi, injected delay/loss/jitter/reorder, H.264/HEVC/AV1 where supported, HDR/SDR, 1080p/4K, 60 and supported high-refresh rates, controller, touch, sensors, reconnect and stream replacement. Record decoder timing, packet/queue counts, CPU, xrun and external input-to-photon measurement.

### P08 — providers, streaming, network, storage and offline (P1)

Primary: data/*, network/*, connectivity/*, tvheadend, livetv, youtube, telegram, spotify, romm, server, WOL and SMB/local providers.

- [ ] Inventory actual HTTP/Cronet/OkHttp/native client ownership, connection pools, request cancellation, retry policy and cache identity. Dedupe idempotent equivalent requests by account/host/auth/options; no cross-user leakage or unsafe coalescing of writes. Bound fan-out and retry with deadlines, jitter, offline awareness and user-visible recovery.
- [ ] Home/section/EPG incremental updates and stable keys; stream parse large responses where material; selective refresh without leaving stale feeds. Preserve explicit full refresh, recommendation order, selected language, programme timezones, cached/offline rows and WOL cancellation. Prioritize visible requests over prefetch.
- [ ] Tune source-specific buffering, segment/cache and read-ahead for Plex/Jellyfin/Emby, DLNA, TVHeadend/IPTV/live/timeshift, SmartTube, Monogram, Spotify, Radio Browser, trailers, local/SMB/NAS and RoMM. No common arbitrary buffer size for VOD, live TV and interactive Moonlight. Preserve seek, transcoding choices, direct play, audio-only and DRM/security contracts.
- [ ] Coordinate prefetch of next item, auth/URL/revision identity, metadata caching and disk eviction with P01/P03/P10. No wake/download purely for speculation on disconnected servers. Ensure closing a screen cancels unneeded requests and process restart safely recovers legitimate downloads.
- [ ] Tests: local mock servers/fixtures, request counts, connection reuse, slow/malformed response, 401/403/429/5xx, retries, cancellation, host/account switch, offline/WOL, partial refresh, live gaps, interrupted streams and NAS I/O. Measure time-to-first-byte/frame, seek latency, stalls, bytes transferred, CPU/heap and API amplification.

### P09 — audio, DSP, clocks and callback budget (P1)

Primary: audio/session/output-planning code, Media3 PCM, MPV/VLC native audio, native/ambientaudio, Libretro Oboe and Moonlight audio owners.

- [ ] Reconcile #644 and later fixes before changing any path. Profile callback allocations, locks, JNI, conversions, resampling, DSP coefficients, filter changes, queue depths and device queries. Preserve unprocessed direct PCM fast path and accurate channel/sample-rate negotiation; no allocation/blocking logging or cross-thread waits in real-time callbacks.
- [ ] SIMD only with scalar parity, ABI guards and alignment/edge handling. Reduce unnecessary reconfiguration; preserve DSP history, smooth transitions, no clipping/NaN/channel loss. Maintain passthrough/encoded audio restrictions and actual vs requested output reporting.
- [ ] Evaluate adaptive minimum stable buffering per native transport, clock drift and audio focus/route transitions. No generic video buffer/passthrough policy in local gaming or Moonlight. Preserve user pause/stop, focus, delay, rate, timeshift and current recovery ownership.
- [ ] Tests: channel impulses, coherent full-scale, silence, exact samples/PTS, seek/flush, partial writes, underrun, route/focus/owner change, repeated open/close, native sanitizers. Actual HDMI/ARC/eARC/SPDIF/USB/Bluetooth/speaker and gaming/Moonlight latency, p95/p99 callback, xruns, A/V drift and thermal measurements where supported.

### P10 — global memory, cache, lifecycle and long-run stability (P0)

Primary: cache owners, image loader, native pools, foreground trim memory, games rewind, streaming buffers, module manager (coordinate #532), P01 budget.

- [ ] Account for JVM heap/PSS, native heap, graphics/AHB/Vulkan allocations, decoder buffers, disk/bitmap caches, shader caches, ROM/rewind and streaming queues. Avoid double-counting shared allocations. Distinguish live mandatory, active visible, recent/reusable and speculative resources.
- [ ] Implement coordinated bounded trim/admission with Android memory callbacks and actual pressure signals. First evict ineligible/inactive/speculative resources, preserve active leased buffers and required temporal history; avoid purge/reload oscillation. Account for memory class, device profiles and measured behaviour; no forced GC loop or unsafe global cache reset.
- [ ] Audit generation-bound resource cleanup, native handles/FDs, coroutines, listeners, connections, decoder/surface handoff, module install/rollback, update and repeated renderer/system switches. Preserve backup/sync and safe atomic storage. No use-after-free or leak hidden by dropping features.
- [ ] Tests: trim while playing/gaming, low-memory, rapid switch, cancelled import/load, rotation, activity/process recreation, native failure, repeated module use and 2h/8h soak. Measure peak and steady PSS/RSS/native/graphics/FD/thread counts and release after exit.

### P11 — startup, energy, thermal, device profiles and build (P1/P2)

Primary: AmbientTvApplication.kt, StartupGuideAdmission.kt, ui/performance profile resolver, startup/launcher, service initializers, app/src/main/baseline-prof.txt, Gradle/R8/native build configuration. F08.

- [ ] Trace release-like cold/warm/hot startup with actual class loading/native init, first usable frame and input response. Separate necessary services (security, session/lifecycle, explicit active feature) from optional guide/cache/probe/update/resume jobs. Coordinate P01 and preserve unfinished durable work, on-demand initialisation, Spotify/DLNA opt-in and disabled-provider invariants.
- [ ] Extend existing Baseline Profile and startup layout with representative real entry points (Home, settings, games, player, Moonlight, search); verify installed profile compilation and app size. Do not introduce blanket keep rules or broad dependency upgrades. Audit R8, resource shrinking, ABI/module split, ThinLTO/PGO against actual distribution and debug symbols/diagnostics.
- [ ] Profile idle wakeups, alarms, polling, background services, thread count, screen refresh and thermal status; use public APIs and event-driven signals. Prefer removing optional work and redundant copies over lowering output quality. Do not assume every device exposes CPU/GPU/power counters.
- [ ] Refine existing device profiles based on capabilities and measured per-device/renderer/core results, not brand-only assumptions. Shield, Philips, S905X4/Mecool, high/low-end phone, Auto host; cache qualification by software/driver/core version and invalidate on changes.
- [ ] Tests: cold boot, warm resume, disabled providers, account restore, WOL, durable scan resume, app background, audio-only, screen off, Android Auto, sustained thermal load, package/module first use. Measure first usable frame/input, startup CPU/IO, idle and workload energy, temperature/thermal status and long-run stable FPS.

### P12 — integration, independent verification and final audit (P0, continuous)

- [ ] Maintain the evidence ledger and measurement contract in [SYSTEMWIDE_PERFORMANCE_VALIDATION.md](SYSTEMWIDE_PERFORMANCE_VALIDATION.md). Start baseline/benchmark setup in parallel with P00, not after implementation.
- [ ] Validate each production batch with focused tests (fail before/pass after where applicable), audit neighbouring code and reconcile integration conflicts. Track implementation vs host tests vs CI vs hardware qualification distinctly. Review all affected settings/backup/sync, translations, provider paths, renderer selection, native ABI and build flavours.
- [ ] Ensure benchmark instrumentation is not shipping overhead when disabled; pin exact builds, separate diagnostic and release-like runs. Run mandatory matrices and full final non-skipped CI. Investigate regressions and repeat affected measurements after repairs.
- [ ] Close each finding with commit, actual exercised path, test outputs, measured result or explicit evidence-based no-change decision, and any remaining hardware gate. No unverified completion claims. Stop once all assigned scope and findings are dispositioned and acceptance gates satisfied; no endless polishing or scope creep.
- [ ] Final report: baseline/final SHA, complete diff/ownership audit, before/after raw evidence, CI job URLs and conclusions, physical test results, compatibility/fallback/quality parity, remaining blockers. Keep PR draft if mandatory evidence is missing; merge only after separate authorization.

## 5. Integration sequence and ownership

Wave 0: P00 and P12 establish inventory, baseline, test/measurement contract and claims.  
Wave 1: P01 admission, P02 UI, P03 catalog and P10 memory interface in parallel; coordinate shared consumers.  
Wave 2: P04 game core, P05 GPU contracts, P06 video, P07 Moonlight; P09 audio coordinates with all realtime owners. P08/P11 work on distinct providers/startup paths.  
Wave 3: land coordinated integrations, run full scenario matrix, fix audit findings, validate final SHA. Waves are dependency order, not artificial stopping points. Start independent tasks whenever their contracts are ready.

Shared ownership: P01 admission API; P02 Compose/telemetry presentation; P03 catalog SQL/index; P04 emulator runtime; P05 GPU/lease/fence; P06 video algorithms and backend integration; P07 Moonlight transport; P08 provider network/cache; P09 audio output; P10 global memory policy; P11 startup/build; P12 independent qualification; P00 coordinator. Cross-package changes require coordination, not duplicate abstractions.

## 6. Tracking

- [ ] P00 baseline reconciliation
- [ ] P01 resource admission
- [ ] P02 UI/input/OSD
- [ ] P03 ROM/catalog/artwork
- [ ] P04 local gaming
- [ ] P05 GPU infrastructure
- [ ] P06 video/HDR/SVP
- [ ] P07 Moonlight
- [ ] P08 network/providers
- [ ] P09 audio/DSP
- [ ] P10 memory/lifecycle
- [ ] P11 startup/energy/build
- [ ] P12 integrated measurement and deep audit

All boxes are deliberately open. This document creates work scope; it does not assert any optimisation is implemented or validated.
