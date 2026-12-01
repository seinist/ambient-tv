# UI performance programme — binding execution plan

Owner mandate, 2026-12-01: maximise real UI responsiveness and reduce CPU, GPU and RAM cost across Ambient TV without functional, visual or performance regression. Implement production hotpaths, not just diagnostics. This programme is independent of #613 (native video renderer) and must preserve and coordinate its contracts. Initial main baseline: 8499add417bc4f6966e0de698aec9205b2ea89ff. U0 pins the actual synchronized baseline before work; never overwrite newer main changes.

## Execution and integration rules

- U0 owns programme integration, shared interfaces, file ownership and dependency ledger. Each agent claims one substantial package in the parent PR, records exact baseline, files, dependencies and acceptance tests, works in an isolated branch with a draft child PR targeting this programme branch. No duplicate implementations, speculative rewrites, scope expansion, or audit-only completion. Shared file edits require coordination; one owner per file at a time. U10 independently reviews.
- Implement, run focused checks, audit functionality and architecture, fix findings, integrate and immediately continue the assigned checklist. Batch meaningful changes; intermediate commits use [skip ci] where supported, keeping child PRs draft. Do not change global workflows or bypass required checks. Skipped is not passed. Do not wait for hosted CI between development steps. Rerun failed jobs only during development where appropriate; final candidate requires full non-skipped CI.
- Preserve all current systems, user options, UI design, layout, animations, HDR/color, accessibility, input behavior, focus return, back navigation, offline/WOL, playback lifecycle, caching, credentials, data freshness, backup/sync and translations. No hiding regressions by lowering default quality, disabling effects, reducing functionality, weakening test gates, or moving work to another overloaded thread. Respect selected UI resolution/profile and device refresh rate. No unnecessary new libraries, renderer variants or broad dependency upgrades.
- Optimise the entire input → state → composition → layout → draw → HWUI → display chain. Measure real work and choose the best measured implementation. Do not port Compose to a custom Vulkan UI or duplicate the renderer. Coordinate surface, HDR, stats and GPU resource changes with #613 and gaming work.
- Prefer shared code that benefits all consumers, but preserve provider-specific semantics. Use immutable presentation snapshots only where genuinely immutable; never falsely annotate stability. Bound all caches, queues, histories and lifecycle ownership; cancel stale jobs; preserve authentication isolation and correctness.
- Keep a ledger: package, owner, production changes, commit, test command/results, before/after metrics and raw artifacts, audit findings/fixes, remaining blockers. No package is closed by helpers, mock tests or instrumentation alone. Unknown device results are not pass. No automatic release or merge without final evidence and owner authorization.

## Execution phase 2 — owner-directed completion of remaining packages (2026-12-01)

The owner directs all agents to prioritize substantial, end-to-end implementation and closure of the existing scope instead of accumulating more isolated micro-optimizations. This refines execution order; it does not relax the original acceptance gates or invalidate integrated work. Existing active file claims remain in force until explicitly released. Agents finish their current coherent batch, audit and integrate it, then immediately take the highest-priority unowned outstanding block. Work in parallel on distinct ownership boundaries, not on duplicate helpers.

### Priority A — four substantial implementation tracks, in parallel

| Track | Owner package | Required remaining production work and completion evidence |
| --- | --- | --- |
| Artwork pipeline | U3, coordinated with U9 | Trace complete request path from visible/focused card to cache lookup, limiter, prefetch, decode and delivery. Eliminate redundant primary/current observers and requests where safe; enforce visibility/focus prioritization, bounded outstanding work and stale-request cancellation; audit decode sizes, copies, cache eviction/trim and auth/URL/revision identity. Exercise cold/warm, fast scroll, size variants, offline/WOL, reconnect, account switch and refresh. Preserve artwork quality and continuity. |
| GPU/HWUI | U5, coordinated with #613 and U6 | Audit actual layout/draw/layer and RenderThread paths across shared cards, backgrounds, animations, dialogs, overlays and HDR/display hosts. Implement safe elimination of redundant intermediate surfaces, layers, clipping/masks, overdraw and invisible work where evidenced. Retain every visual effect and profile, timing, crop, SDR/HDR color and resolution. Validate rendered output and simultaneous video/game load. |
| Playback UI | U6, coordinated with U7 and #613 | Finish shared and provider-specific OSD/panel/seekbar paths beyond the already integrated Media3/MPV/VLC changes: TVHeadend/live timeshift, SmartTube/Monogram, Spotify/Radio, Files/DLNA, gaming and Moonlight. Isolate fast clocks, replace redundant engine/JNI queries and jobs with reliable events or bounded fallback. Preserve progress/resume, hidden functional consumers, NextUp, chapters, skip, subtitles, background playback and input. Exercise renderer-specific transitions and controls. |
| Startup and lifecycle | U8, coordinated with U2/U3 | Trace application initialization through first actionable content and focus; remove duplicated/noncritical eager work, prioritize active route and keep main-thread disk/network off hot paths. Audit retained backstack, service/observer lifetime, online checks, process recreation and background playback. Review canonical release startup/baseline profiles with reproducible launch evidence; no speculative build variants or profile changes. |

### Priority B — complete remaining coverage without duplicating Priority A

- U1: finish remaining redundant focus/scroll/relocation work and evaluate modifier/pointer paths. Modifier.Node migration is conditional on proven behavior parity and benefit, not a mandatory rewrite. Cover held/reversed input, wrap, focus restoration, accessibility, touch and controllers.
- U2: finish provider screen/state boundaries, lifecycle-aware observation and draw/layout-only reads; pair with U6/U8 for playback and navigation. Verify no stale state or lost refresh.
- U4: finish large-library/EPG data preparation, cancellable sorting/filtering/grouping, lazy keys/content types, windowing and pagination across remaining providers. Preserve order and focus identity.
- U7: finish counter-demand and sampling deduplication, per-card update boundaries and idle/hidden resource lifetime. Coordinate visibility with U6; preserve history and requested metrics.
- U9: finish allocation/GC and retained native/bitmap/cache memory audit, bounded resources, trim and long-session behavior. Support the other tracks rather than creating a separate competing implementation.

### Coordination and final closure

- U0 maintains a single remaining-work ledger (file claims, dependencies, integrated SHAs, tests, evidence, blockers). Distinguish implementation complete from integration verified and device qualified. Reconcile current main and active renderer/gaming PRs without overwriting newer fixes. Do not mark the original package checkbox complete until its acceptance criteria are satisfied.
- U10 begins executable benchmark/validation infrastructure now, in parallel with implementation: reproducible pinned release-like A/B builds, fixture and device matrix, raw artifacts, frozen noise thresholds, at least five paired runs and exact-candidate measurement. Use the existing audit infrastructure and extend it into real tests rather than merely documenting a future procedure. Execute whatever the environment actually supports, report unavailable hardware/counters honestly, and keep physical gates open.
- No further isolated micro-optimization batches unless they resolve an actual remaining package requirement or a demonstrated regression/hotspot. Prefer coherent production changes, with focused tests and end-to-end audit. Finish the assigned block, fix findings, recheck, integrate and immediately continue the next outstanding block. Do not wait for another owner prompt or for full hosted CI after each intermediate commit.
- If checkout/build/device access is blocked, record the exact blocker, pursue permitted alternative validation, finish all independent implementation and test infrastructure, then retry. Never present modeled tests, skipped CI, added-but-unrun tests or static review as Android/device validation.
- Intermediate commits retain [skip ci] where supported; no global workflow changes, no force pushes and no required-check bypass. After implementation freeze, complete Android builds/tests, full scenario and backup/sync checks, physical paired CPU/GPU/RAM/frame/input measurements, final deep audit and fixes, and full non-skipped CI for the exact final SHA. Only then request merge authorization. No merge is authorized by this directive.

## Work packages

### U0 — integration and baseline (start first, parallel coordination)
- Inventory current main and active PRs touching common UI, gameplay, media and stats; reconcile #613, #583/#594 descendants, and other open changes without reverting newer fixes. Freeze commit, fixture dataset, devices, scenarios, compiler/configuration, power/thermal and refresh rate.
- Establish ownership for common modules, integration sequence, conflicts and shared benchmark schema. Record baseline and candidate APK build identity. Freeze metric noise and acceptance policy before comparisons; enforce per-device/per-scenario gates. Ensure documentation and migration of any changed settings/backup/sync contracts.
- Acceptance: pinned baseline, overlap/ownership ledger, reproducible test procedure, all child changes integrated, no duplicate paths.

### U1 — D-pad, focus and input hotpaths (P0)
Primary: ui/common/RowColumnFocus.kt, ScrollListFocus.kt, RowColumnItemIndex.kt, BrowseFocus*, DpadNavigationAcceleration.kt, TvPointerFocusState.kt; coordinate GameLibraryScreen.kt with U4 and TvPolish.kt with U3/U5.
- Eliminate redundant focus requests, repeated scans, key-list allocation and unnecessary scroll/relocation; use cached indexes invalidated by real content/order changes. Preserve cyclic rows, wrapping, held keys, accelerated repeats, priority, focus sounds, touch/keyboard/companion/gamepad routing, focus after back/playback/refresh and empty/missing-item recovery.
- GameLibraryScreen currently copies sectionFocus and sectionPosition maps on focus changes; isolate live focus from broad composition and use bounded saveable per-section memory with correct process recreation and focus restoration. Preserve per-section state, current data and navigation semantics.
- Evaluate high-frequency composed modifiers and pointer handlers for stable nodes / callbacks; adopt Modifier.Node only if behavior parity and measurable reduction. Avoid focus coordinate snapshot writes on every layout; do not break detach/reuse.
- Acceptance: rapid alternating/held D-pad, grid/rows/list, sidebar transitions, focus restoration, pointer/keyboard/controller, touch and accessibility checks; improved or non-regressed input-to-present latency and allocation profiles, no skipped/doubled inputs or focus jumps.

### U2 — Compose state and invalidation (P0)
Primary: ui/home/HomeScreen.kt state boundaries (coordinate U4/U5), screen hosts, shared navigation/session state, provider screen state contracts.
- Profile recomposition and layout scope; partition frequently changing state (focus, progress, hero, network, player) from stable lists, menus and background. Move state reads into appropriate layout/draw phases where semantics permit. Use distinct projections and lifecycle-aware collectors; avoid per-frame composition and stale callback/state capture.
- Measure strong skipping, stability reports and collection equality; reuse immutable snapshots/stable keys and callbacks without freezing dynamic settings. No broad annotations or speculative rewrites.
- Acceptance: unchanged visual output, correct lifecycle/navigation/refresh, demonstrably reduced unrelated subtree recomposition and main-thread cost on representative screens.

### U3 — artwork, decode, caches and memory (P0)
Primary: ui/common/Artwork*, TvPolish.kt artwork sections, BrowseArtworkStartLimiter.kt, Coil integration, image identity/cache and provider adapters.
- TvPolish ArtworkImage observes global refresh.sources per card; project source/image-specific revisions and deduplicate subscriptions/requests without losing auth/header identity, source changes, signed URL continuity, Monogram revisions, focus crop, offline and recovery. Audit double primary/current network observers and expensive cache identity/lookups; retain bounded memory-key index and correct LRU behavior.
- Prioritise visible/focused requests, cap in-flight decode and prefetch, cancel stale work, avoid excessive bitmap copies or oversized decoding, reuse safe buffers. Preserve 1080-card option, HDR filter, progressive previews, back-navigation first-frame continuity and cache-only behavior. Ensure memory pressure/trim behavior and cache isolation.
- Acceptance: cold/warm images, fast navigation, refresh/auth changes, offline/WOL/reconnect, cache eviction and size variants, no wrong/stale/blank artwork; lower decode/allocation/peak memory or CPU without worse cache-hit latency, quality or network behavior.

### U4 — lazy layouts and data preparation (P1)
Primary: ui/common/ContentRow.kt, ui/home row indexing, ui/section, ui/browse, games/GameLibraryScreen.kt, provider browse/viewmodels; coordinate U1/U2.
- Reuse ContentRow itemKeys instead of duplicate construction; precompute row→item-key indexes for Home rather than rebuilding during composition. Move large sorting/filter/grouping/index work off main where safe, publish coherent snapshots with cancellation and generation checks.
- Review lazy keys/contentType, visible-window/prefetch budget, grid density and variable row measurement, pagination, list identity and large EPG/timeline. No full-library eager composition or unbounded caches. Preserve data order, filter/search, alphabet navigation, duplicate-item identity, focus recovery and playback return.
- Acceptance: large libraries and EPG, cold/warm scroll, pagination, search/sort/refresh races, poster/landscape/cinematic/list, handheld and TV; non-regressed first content and scroll performance, reduced allocations/CPU.

### U5 — HWUI rendering, animation and GPU bandwidth (P1)
Primary: ui/common/MediaTile.kt, TvPolish.kt drawing sections, SkeletonPulse.kt, ui/home/HomeAmbientAnimation.kt, HomeHeroEffects.kt, HomeBackground.kt, ui/display, shared transitions.
- Profile RenderThread/HWUI, layer allocations, offscreen/saveLayer, masks, shadows, clipping, overdraw, blur and gradient/shader reuse. Reuse draw resources; keep animation state in graphicsLayer/draw callbacks where appropriate. Audit HDR UI and 1080/4K render-host lifecycle/surface transitions, avoid unnecessary intermediate full-screen surfaces. Preserve every selected visual effect, timing, crop, color and default quality.
- Stop invisible animations and rendering only where no visible/functional consumer exists; never throttle actual playback or input.
- Acceptance: visual capture parity SDR/HDR, all profiles, resolutions, refresh rates, focus scale/shadow, hero modes, overlays and transition/back; reduced RenderThread/GPU busy time or bandwidth and no increased frame misses/VRAM spikes.

### U6 — playback, seekbar, OSD and panels (P1)
Primary: ui/player, provider players, shared Player* and Unified* panels, games/GamePlayerScreen.kt, Moonlight UI; coordinate U7 and #613.
- Audit high-frequency engine/position/duration queries (e.g. PlayerScreen.kt periodic duration polling), seek preview/ack, controls visibility, progress drawing, NextUp, chapters, skip, subtitles, live timeshift, game OSD, touch and controller input. Prefer event-driven updates where reliable; bound required fallback polling and isolate fast clocks. Never suspend hidden consumers still needed for resume/progress, chapter/intro, automation, background or companion playback.
- Avoid full player recomposition, redundant JNI reads and duplicate jobs. Preserve direct Surface, playback transitions, audio-only/gapless, background/mini-player, HDR/motion paths and independent renderer behavior.
- Acceptance: Media3/MPV/VLC, local/NAS/streaming, seek and pause/resume, controls hidden/visible, panels and NextUp, gaming/Moonlight; no video/audio drops, increased input lag or functional regression under simultaneous GPU load.

### U7 — stats/telemetry and idle load (P1)
Primary: ui/performance/PerformanceOsd.kt, HardwarePerformanceCounters.kt, MediaPerformanceTelemetry.kt, PlaybackNerdStatsOverlay.kt and shared statistics graph components.
- Replace repeated graph history concatenation/filter/takeLast with bounded efficient storage and stable draw snapshots; preserve timestamp window, ordering, gaps and 241-point cap where applicable. Do not mutate published snapshots unsafely. Only collect requested hardware/thread/engine counters; deduplicate sampling, respect per-card intervals, cap allocation and formatting; split card redraw scopes. Stop invisible/covered/background collectors when unused.
- Audit other periodic UI jobs (clock, skeleton, connectivity, animations); preserve user-visible cadence, required background functionality and lifecycle.
- Acceptance: graph selection, card placement, multi-card modes, all metrics, thread selection, hidden/resumed lifecycle, correct samples and bounded history; compare overlay-on/off CPU, PSS and frame impact; no telemetry loss.

### U8 — cold/warm startup, navigation and lifecycle (P1)
Primary: application and MainActivity startup, shell/navigation, startup caches and services, Gradle/profile config; coordinate U2/U3.
- Trace cold/warm/hot launch and first usable frame. Defer noncritical work, avoid main-thread disk/network and repeated initialization, prioritise active destination, preserve splash/wake/error and restore semantics. Review Baseline/Startup Profiles and ART/R8 with canonical release build; add only compatible measured improvements and avoid new binary variants.
- Audit navigation retention, screen disposal, service/observer leaks, repeated online checks and backstack resource release; preserve state, process death, background playback and backup/sync.
- Acceptance: first actionable focus/content, cold/warm/hot startup, route transitions, deep links, network/offline and process death; reduced startup latency or memory with no regression elsewhere.

### U9 — JVM, RAM and cross-cutting hotspots (P1)
Primary: measured Kotlin/JVM hotpaths not already owned, shared data helpers, cache/memory lifecycle and allocation profiles.
- Use traces/allocation profiles to remove boxing, transient collections, repeated formatting, redundant Flow fan-out, dispatcher hops, synchronization and GC pressure. Audit bitmap/native memory, process PSS/RSS/Java heap, bounded caches, long-session retention and low-memory/trim recovery. Do not trade CPU/GPU cost for unbounded RAM or vice versa.
- Coordinate actual owner for common-file changes. Avoid premature micro-optimisations, unsafe pools, mutable aliasing, or compiler changes unsupported by release builds.
- Acceptance: reduced allocation rate or retained memory, GC pauses and CPU; long soak and low-memory correctness; no leak, cache regression or increased playback contention.

### U10 — independent measurement, deep audit and final qualification (parallel setup, final gate)
Primary: app/src/androidTest/java/com/ambient/tv/ui/performance/UiPerformanceAudit.kt, related focus/renderer audits, scripts, benchmark documentation. Existing audit is diagnostic, not yet a release benchmark.
- Extend existing tests into repeatable A/B release-like measurements with production layouts, representative local and network fixtures, actual input, FrameMetrics and Perfetto FrameTimeline, HWUI/RenderThread traces, allocation and CPU/PSS/RSS/native/graphics memory, GPU counters where supported. Separate instrumentation overhead from candidate metrics; do not use simulated GPU results as hardware proof.
- Use at least 5 paired runs per stable scenario/configuration initially; increase if noisy. Interleave baseline/candidate order, reset appropriate caches for cold runs, warm-up consistently for warm runs, control refresh/resolution, thermal/power/firmware and fixture data. Report raw samples, p50/p95/p99, frame misses, allocation/GC, CPU time, memory peaks/steady-state, GPU and input-to-present. Freeze variability thresholds before candidate results, never widen to pass. Unsupported counters explicitly unavailable. Verify input event to actual presented frame, not just callback.
- Regression policy: reject any reproducible negative change beyond baseline noise in any required scenario/metric, even if aggregate improves; no functional or visual regression. Require at least one measurable benefit per performance change; if inconclusive, repeat or revert/defer rather than claim success. Evaluate combined candidate, not just isolated patches. CPU/GPU/RAM gains cannot excuse regression in latency, frame pacing, quality or another required resource metric.
- Final deep audit of every diff, shared ownership and contracts, race/cancellation, memory lifetimes, settings/backup/sync, device paths and feature parity. Fix and rerun affected tests until no relevant finding remains. Full non-skipped CI for exact final SHA, all supported build/ABI configurations, physical qualification and owner merge authorization. Do not mark complete or merge if required evidence is missing.

## Required scenario matrix

Cover Home, navigation/sidebar, Plex/Jellyfin/Emby/DLNA, SmartTube/Monogram, TVHeadend/EPG, Games/Moonlight, Spotify/Radio/visualizers, local/SMB/NAS, settings/dialogs/panels, screensaver and companion; Android TV, phone portrait/landscape and Android Auto where supported. Test all supported renderers and UI profiles, SDR/HDR, 1080p/4K, representative refresh rates, high and low density, large collections, warm/cold cache, fast D-pad/held/reversal, touch/mouse/controller/keyboard, back/focus restoration, process recreation, offline/reconnect/WOL, active playback/idle/minimized, overlay on/off, thermal and memory pressure, long-session soak. Physical minimum representative Shield, low-end Amlogic (e.g. Mecool), Philips TV and phone; document unavailable hardware, do not claim qualification. Android Auto supported paths must be covered by appropriate real or validated host tests; emulator results do not replace physical device gates. Compare UI-only and concurrent video/gaming workload. Device-specific exceptions need explicit owner approval, not automatic pass.

## Integration ordering

U0 pins baseline and allocates ownership; U10 establishes measurement concurrently. U1–U3 first priority; U4–U9 parallel where file ownership permits. Integrate coherent packages, run focused tests and audit each. U0 and U10 rebase/merge current main carefully at final freeze, rerun affected baselines if main changed, validate exact candidate; repeat fix/audit until clear. No final release or merge while blocked.

## Tracking

- [ ] U0 baseline and integration
- [ ] U1 focus/input
- [ ] U2 state/recomposition
- [ ] U3 artwork/cache
- [ ] U4 lazy/data
- [ ] U5 HWUI/GPU
- [ ] U6 OSD/player
- [ ] U7 telemetry/idle
- [ ] U8 startup/lifecycle
- [ ] U9 JVM/memory
- [ ] U10 deep audit and qualification

Initial source findings are hypotheses until measured; no production implementation or performance improvement is claimed by this planning commit.
