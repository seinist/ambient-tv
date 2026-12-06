# System-wide Performance Programme 2 — validation and evidence contract

Companion to [the implementation plan](SYSTEMWIDE_PERFORMANCE_PROGRAMME_2.md). This is a measurement protocol and initial empty ledger, not completed validation. Audit baseline: 48cfa70097daaf3b6ba55d5d1b6918d82376f880.

## 1. Reproducible baseline and candidate

- Pin full Git SHAs, APK hashes, build variant, installed profile state, compiler/NDK/native patch and core/shader package hashes, ABI, Android build/driver, device, refresh/resolution/UI profile, renderer, codec, color mode, audio route, settings, fixture hashes and network/host versions. Redact secrets and personal media details.
- Build release-like baseline and candidate under equivalent toolchains and settings. If main or native artifacts change, determine affected comparisons and rebaseline. Do not compare debug against release, different drivers, thermal states or different workloads.
- Keep dedicated benchmark runs separate from profiled runs when instrumentation changes timing. Include an A/A calibration with identical APKs, record noise and pre-register scenario-specific improvement and non-regression margins before candidate results. Use the existing UI paired measurement infrastructure and extend equivalent provenance to other domains.
- Default minimum five valid paired runs per device/scenario for performance comparison, more if variance makes inference inconclusive. Alternate or randomize order, control cache state, temperature, refresh, power and host/network. Preserve raw runs, discard only with a documented preregistered invalidation reason, never selectively omit slow runs.
- Report median, p95/p99 as appropriate, paired differences, sample count, variability and uncertainty. Tail metrics require enough events; five runs alone do not validate p99. For correctness, exact/reference parity and bounded recovery take precedence over a faster result. For no-change decisions, retain raw evidence and rationale.
- Use monotonic time and explicit stream/session/decoder epochs. Distinguish frame callback, actual presentation and external input-to-photon. Device metrics marked unavailable are not zero and not passes.

## 2. Required physical device and workload coverage

Physical minimum: NVIDIA Shield, Amlogic S905X4 (e.g. Mecool KT1), Philips Android TV, representative Android phone. Add low-memory phone and supported Android Auto host where available. Host/native sanitizers, emulator and JVM are useful independent gates, not replacements. Mark unsupported capabilities N/A with evidence; missing devices or tests remain open. No automatic exception.

| ID | Scenario | Required variations | Primary measures / invariants |
|---|---|---|---|
| V01 | App startup/resume | cold/warm/hot, offline, disabled providers, WOL, pending scan, module first-use | first usable frame/input, CPU/IO, start tasks, no missing mandatory service |
| V02 | Home/sidebar/settings/details | held/reversed D-pad, fast scroll, touch, overlays/dialogs, focus/back, 1080p/4K UI and supported HDR | FrameTimeline jank, p95/p99 frame/input latency, recompositions, layout/draw, focus parity |
| V03 | Large game/catalog | 100/4k/20k/100k synthetic ROMs; all sorts/search, A–Z, grid/list, scan/metadata, duplicate names, offline | first viewport, query plans, hydrated rows, lock wait/hold, index size, peak heap, exact order |
| V04 | Artwork/feeds | cold/warm caches, fast focus, invalidation, auth/account switch, WOL, partial/full refresh | decode dimensions/time, bytes, cache hits, request amplification, correct images |
| V05 | Local gaming | representative fast/slow cores, N64/PSP/DS/Saturn/Dreamcast, SW/GLES/Vulkan, default/optimized/A57 as applicable, 50/60 Hz and supported rates | input latency, core/GPU/present p95/p99, frame misses, audio xruns, save/rewind and image parity |
| V06 | Renderer transport | Media3/MPV/VLC, direct Surface and admitted AHB/YUV/GLES/Vulkan/copy-back; 1080p/4K, 24–60+ FPS as supported | actual transport, copy/pass count, GPU timings/bytes, dropped/repeated frames, output parity |
| V07 | Video processing | SDR/HDR10/HDR10+/HLG/DV supported profiles, tone mapping, deinterlace, SVP, scalers/shaders, subtitles/zoom/crop | reference pixel/color/temporal parity, GPU and decoder timings, seek/format recovery |
| V08 | Moonlight | Windows/Linux Sunshine, wired/Wi-Fi, injected loss/reorder/jitter, H.264/HEVC/AV1, HDR, supported refresh, standard/experimental input | actual input-to-photon, queue/decoder/presentation, CPU, packet loss/recovery, A/V sync, no stuck input |
| V09 | Provider playback | Plex/Jellyfin/Emby/DLNA, SmartTube, Monogram, TVHeadend/IPTV, Spotify/Radio, local/SMB/NAS, trailers | time to first frame/audio, seek, stalls, network bytes/request counts, direct/transcode correctness |
| V10 | Audio/route | PCM mono/stereo/multichannel, supported encoded formats, HDMI/ARC/eARC/SPDIF/USB/Bluetooth/speaker; native game/Moonlight | callback p95/p99, xrun, drift, channel/sample/format parity, focus/pause/route intent |
| V11 | Concurrent pressure | navigation with active/minimized playback, game/Moonlight with queued scan/EPG/artwork/update, sustained input, memory/thermal events | critical deadline misses, optional progress, CPU/IO/heap/graphics, no starvation or owner leak |
| V12 | Lifecycle/soak | 2h repeated system/renderer/stream transitions, 8h mixed long-run, rotation, surface/context loss, native faults, process recreation | resource plateau/release, FD/thread/heap/graphics counts, crash/ANR, no stuck or orphan work |
| V13 | Device energy/build | idle/audio-only, UI/video/game/Moonlight workloads, battery phone, plugged TV, arm64/armv7 and other supported ABIs/flavours | power/energy where available, thermal throttling, APK/native size, startup/profile, distribution integrity |
| V14 | Settings/quality regression | all applicable platforms/providers, backup/sync, localization, HDR UI modes, accessibility, controller profiles, explicit user options | feature and semantic parity; no covert quality reduction, false capability or lost settings |

Include overlay off/on and stats interval variations in representative V02/V05–V10; ensure rate badges do not duplicate sampling. Test source/track/format/renderer replacement and cancellation in all relevant scenarios, not only happy paths. The actual existing feature matrix determines which combinations are valid.

## 3. Metrics and acceptance

| Domain | Required evidence | Acceptance direction |
|---|---|---|
| UI | Perfetto/FrameTimeline, FrameMetrics, real input event to displayed response; layout/draw/recomposition | materially improve targeted bottleneck beyond calibrated noise; no significant regression in other scenarios |
| Catalog | EXPLAIN QUERY PLAN, SQL timings, cursor rows, hydrated objects, lock wait/hold, migration/index size | bounded viewport materialization; exact matching/order; faster relevant large-library workload |
| GPU | per-pass timestamp queries/fence timing where available, actual format/transport, copies and byte counts, memory budget | reduced measured cost or justified no-change; no unsafe sync, color/precision/quality regression |
| Game | core/render/present times, controller/input-to-present, audio xrun, exact deterministic fixtures | reduced critical latency/jitter; no missed releases, timing, savestate or output regressions |
| Video | startup/seek/stall, frame drop/repeat, decode/presentation timings, reference images/metadata | no frame/audio loss or color/temporal regression; material measured improvement for selected workload |
| Moonlight | queue sizes/age, network/decoder timings, external input-to-photon, underruns | lower target latency while preserving resilience and quality, no input/ownership regression |
| Audio | callback timing, allocation/lock evidence, samples/PTS, actual route and channel impulses | no new clipping, lost frames or xruns; latency/CPU benefit where targeted |
| Memory | JVM/native/PSS/RSS/graphics/FDs/threads, cache bytes, peak and post-exit plateau | bounded budgets, no continuing leak; active resources not evicted unsafely |
| Network/I/O | request/retry counts, bytes, latency, throughput, cache identity | reduced redundant work, no stale/auth-crossing data or new stalls |
| Energy/startup/build | first usable UI, class/native init, wakeups, energy per fixed workload, thermal status, artifact size | improve targeted metric without shifting cost to first use or lowering quality; preserve ABI/distribution |

No invented fixed percentage guarantee: P00/P12 freeze per-scenario margins from A/A noise and user-visible requirements before comparing candidates. A regression beyond the margin must be fixed, reverted or explicitly accepted by the owner with quantified tradeoff. An optimisation with no material gain is not justified merely by lower theoretical complexity. Runtime correctness, security and feature parity are non-negotiable. Hardware-only evidence unavailable remains an open gate.

## 4. Regression and CI protocol

- Reuse existing Kotlin/JVM/Robolectric, Compose instrumentation, SQLite migration/query, native shader/renderer/core/audio tests and Moonlight validation scripts. Inventory actual commands and pinned source recipes during P00; do not assume a script name exists or equate source-only tests with Android builds.
- For each finding add or extend regression tests for exact production behavior: fail before/pass after where applicable, differential tests for algorithm changes, cancellation/ownership/fallback tests, real native execution or sanitizers where feasible. Document performance-only changes with calibrated before/after rather than fake failing correctness tests.
- Run targeted tests immediately after each coherent commit; review neighbouring call paths. During integration retry failed jobs only when previous successful evidence is still applicable to the exact relevant inputs. No weakened checks, dummy results or permanent skip filter.
- At final freeze remove temporary test filters; execute all required CI workflows/jobs for final SHA and supported ABI/build matrix. Report conclusions including cancelled/skipped/not run. Revalidate affected tests and full required final CI after further changes. CI success is not physical validation.
- For any blocked test record attempted command, exact error, environment, missing capability, independent work completed and retry conditions. If no access to physical device, report that plainly. Keep draft until gates met; no merge without separate authorization.

## 5. Evidence ledger (initial state)

Status vocabulary: OPEN; IMPLEMENTED (commit and active path); HOST-TESTED; CI-VALIDATED (exact SHA/job); DEVICE-VALIDATED (fixture/device/raw evidence); CLOSED (all applicable gates met or justified no-change); BLOCKED (precise blocker). These are separate evidence dimensions, not interchangeable.

| Finding | Owner | Current disposition | Implementation / tests / measurements |
|---|---|---|---|
| F01 | P03 | IMPLEMENTED bounded artwork hydration and off-Main navigation; isolated HOST-TESTED; Android/device OPEN | 1977c7f3, 62958b60, c2e03fff, fc8dac97, c1acf117, 5bfd68e1; full identity index remains O(n) |
| F02 | P03 | IMPLEMENTED selective substring candidate; isolated HOST-TESTED; Android/device OPEN | 1bbcaf87 + 57399283 |
| F03 | P03 | PARTIAL — cancellable reads, shorter membership queries, opt-in lock measurements; isolated HOST-TESTED | 61bd91b7, 969294f6, 57399283, e8a1992e, 140061c4, 30c7b1d1; actual Android scan/rebuild contention OPEN |
| F04 | P01/P02 | IMPLEMENTED; isolated HOST-TESTED (agent report); CI/device OPEN | 7e42874e + 08db6b5f |
| F05 | P07 | IMPLEMENTED; isolated HOST-TESTED and independent source review (agent reports); physical/CI OPEN | Agent 3 P07 report; Agent 2 independent review |
| F06 | P06 | IMPLEMENTED; isolated HOST-TESTED (agent report); CI/device OPEN | 7fed7fe2 + bb067eae |
| F07 | P07/P08 | IMPLEMENTED; HOST-TESTED (selection algorithm); device/CI OPEN | dea67812 + f8143978; see batch below |
| F08 | P11 | PARTIAL — event-driven EPG and package admission implemented (agent report); startup/device OPEN | 7168025e, 286b00ba, 69f089fd; Agent 2 continuing |
| F09 | P02/P06/P07 | PARTIAL — VLC/MPV/Media3 demanded counter sharing, Moonlight presentation and native timing caps implemented; CI/device OPEN | 6a6f9bb3, be99743e, 3c7d9ca9, dfb3889d, 2265555b; agent reports and reviews |

| Package | Owner role | Initial status |
|---|---|---|
| P00 | coordinator/baseline | OPEN |
| P01 | admission | OPEN |
| P02 | UI/input | OPEN |
| P03 | catalog | IN PROGRESS; F01/F02 implemented, F03 partial; independent/CI/device gates open |
| P04 | local gaming | OPEN |
| P05 | GPU ownership | Agent 4 assigned slice externally blocked on qualification; broader P05/P10 gates OPEN |
| P06 | video | Agent 4 assigned slice externally blocked on qualification; broader final gates OPEN |
| P07 | Moonlight | Assigned source implementation externally blocked on qualification; agent 3 report and independent reviews recorded; shared/final gates OPEN |
| P08 | network/providers | OPEN |
| P09 | audio | OPEN |
| P10 | memory/lifecycle | OPEN |
| P11 | startup/build | OPEN |
| P12 | independent validation | OPEN |

For every batch append or link a record: package/finding IDs, owner/path claim, baseline and candidate SHA, inherited task status, active production path, change and rationale, focused tests and outcomes, CI job URLs and conclusions, fixture/device/config hashes, raw benchmark artifact links, calibrated results, quality/fallback checks, audit findings/fixes, remaining blockers and next action. Do not store credentials, private host addresses, pairing data or user media in public artifacts.

## 6. Final closure checklist

- [ ] Prior programme reconciliation complete; no unresolved inherited relevant tasks.
- [ ] F01–F09 dispositions supported by actual source/test/measurement evidence.
- [ ] P01–P12 implementation and integration audit complete.
- [ ] Applicable V01–V14 scenarios pass with pinned raw baseline/candidate evidence.
- [ ] No unacceptable performance, quality, lifecycle or compatibility regression.
- [ ] Final exact-SHA full required CI successful; no skipped mandatory gate.
- [ ] Final independent deep audit corrected and affected validation repeated.
- [ ] Physical evidence and any explicit owner exceptions recorded accurately.
- [ ] Owner authorized merge separately.

Initial limitation: the December 5 audit was a targeted source review through GitHub, not an exhaustive checkout/build or physical benchmark. Existing baseline CI status is not a result of this new programme. No production changes or performance measurements are made by this documentation commit.


## 7. P00/P12 coordinator baseline — 2026-12-06

Audit pin remains `48cfa70097daaf3b6ba55d5d1b6918d82376f880`. Integration main snapshot `b4b85462f01332a56e511218f038b2d7fc364888` was merged into the programme branch at `7c415b65ea85bdc81125264bbfe36808a03b0fe0` using both parents and a non-force expected-head update. The two programme documents were the only branch changes; 33 main-side paths (SVP warm-up and native build cache) had no overlap. Rebaseline affected video/startup/build comparisons against the integration snapshot.

### Ancestry and exact file equivalence at the audit pin

GitHub compare plus recursive Git tree blob identity (not patch-level or active-path certification):

| Prior PR | Merge/head ancestry | Changed paths identical / different / missing at audit pin |
|---|---|---|
| #583 | Merge commit ancestor; original head diverged | 1244 / 184 / 1 (1429) |
| #594 | Reported merged; reported merge commit diverged | 487 / 101 / 1 (589) |
| #613 | Closed unmerged; head diverged | 261 / 43 / 0 (304) |
| #642 | Closed unmerged; head diverged | 188 / 78 / 0 (266) |
| #644 | Closed unmerged; head diverged | 74 / 33 / 0 (107) |
| #494 | Merge commit ancestor; original head diverged | 168 / 81 / 0 (249) |
| #565 | Head and merge commit ancestors | 11 / 31 / 0 (42) |
| #574 | Reported merged; reported merge commit diverged | 35 / 31 / 0 (66) |
| #766 | Merge commit identical to audit pin | 14 / 0 / 0 (14) |

#594's missing path is .github/workflows/core-pin-audit.yml; verify replacement policy/coverage. Differing files and inherited tasks remain open pending semantic comparison and active-path tests. Identical blobs establish source presence only. Do not replay old branches.

### Concurrent integration boundaries

- #771 YouTube startup: open; sampled head `be4c149c7bc951db809d893a5694bab317c33294`. Owns first-video preparation, SmartTube auth/format/relay and renderer startup traces. Overlap includes AppPreferences, VLC/MPV controllers, playback service, SearchScreen, MediaTile, build.sh. P06/P08/P11 must reconcile current heads; no duplicate YouTube warm-up path.
- #532 modules: open; sampled head `6c72c8a4269325210cec60f041f88396f510f189`. Overlaps Application, SearchViewModel, app/build.gradle.kts, build.sh and pr-checks; preserve module runtime and Full/Modular packaging.
- #768 localization: open; sampled head `9e668ba7514266cb445904b50ba3be30dd78b2d7`. Avoid parallel resource rewrites, preserve resource keys and draft locale coverage. #765 public launch also remains open.
- Agent 1: P00/P12 ledger and integration; Agent 2: P01/F04 browse/home publication; Agent 3: P07/F05 Moonlight motion; Agent 4: P06/F06 VLC geometry. Exact claims and additional ownership in PR discussion. Remaining independent packages require assignment; shared interfaces follow the programme ownership map.

### Baseline harness inventory and limits

Audit-pin PR checks [run 47519927376](https://github.com/seinist/ambient-tv/actions/runs/47519927376) returned 13 successful jobs: local-audio-native, updater-policy, games-changes, unit-tests, core-policy, slang-preset-api, native-slang-runtime (four ABIs), native-vulkan-abis (armeabi-v7a, x86, x86_64). This is not a full native/distribution or final candidate matrix. Inspect workflow conditions and arm64 coverage independently. Existing tree contains scripts/capture_ui_performance_ab.py, scripts/benchmark_ui_matrix.py, scripts/test_ui_performance_device.sh, scripts/run_core_benchmark.py, scripts/validate_core_device_matrix.py, scripts/moonlight_device_validation.py, scripts/benchmark_svp_resident_android.sh, scripts/test_frame_transport_device.sh, scripts/test_game_audio.py and dedicated CI workflows for core qualification, Moonlight, SVP, VLC, MPV, SmartTube and native ABIs.

Local attempt: `git ls-remote https://github.com/seinist/ambient-tv.git HEAD` failed with DNS resolution error; `command -v adb` and `command -v gradle` returned no executable; host `kotlinc` is available. Connector GitHub read/write works. Full local checkout, APK build, Android/physical runs, raw A/A calibration, installed artifact hashes and scenario margins remain OPEN/BLOCKED until accessible checkout/build and devices. No hardware gate passed. P00/P12 remain OPEN (partial baseline, not complete).


### F07 / P07+P08 — Agent 1, bounded Moonlight global search

- Commits [dea67812](https://github.com/seinist/ambient-tv/commit/dea67812e6efb58bd71abb980dfc591e9404fe0b), [f8143978](https://github.com/seinist/ambient-tv/commit/f814397867b6d5952108447a6c947287456f0e5f). Active path: SearchViewModel.cachedMoonlightResults, both initial search and metadata/trust refresh. Small match sets (<=256) stable-sort; larger sets retain a bounded heap of 60 plus at most 256 temporary candidates. Only selected results become MoonlightBrowseGame instances and look up artwork. Cancellation is checked per host/app and selected result; existing suspendResult and query revision/source-identity gates remain unchanged.
- Host execution: kotlinc compiled helper blob `b99a6c5463c01c0997396ac576c5c1b87b82d9f5` (verified by git hash-object) and standalone differential harness. 880 cases (11 sizes including 255/256/257, 16 seeds, five limits), cutoff ties, zero consumption, negative limit passed. Repository JUnit coverage added; full Android/JUnit integration not run locally.
- Exploratory host timings (microseconds/op; seven alternating pairs, median, warmed JVM, synthetic mixed-case Unicode titles; full stable sort vs bounded helper only, not Android or end-to-end search): 30: 2.02/2.24; 60: 4.57/5.03; 100: 9.46/9.91; 1,000: 170.71/51.46; 10,000: 3925.98/359.54; 100,000 stress: 52735.49/2709.17. Small cases show modest helper overhead; actual production now avoids full result hydration. No calibrated A/A noise or physical performance acceptance claimed. Keep V04/V08/V09/V14 open.
- Self-audit: exact case-insensitive comparator and encounter-order ties preserved, no changes to source selection/account identity; #532's SearchViewModel patch touches provider/module availability, not cachedMoonlightResults. Removed redundant result copy in follow-up. Independent review, exact-SHA Android CI, actual catalog distribution and physical measurements remain open.


### P00 lineage correction and initial cross-agent evidence

The actual integration commit [9bcbebcc](https://github.com/seinist/ambient-tv/commit/9bcbebccad212f663fa37a7bf3a9c86b8d16d594) explicitly consolidates #594, #613, #642 and #644 into #583. This explains their differing ancestry; do not treat them as simply missing because the original PRs are closed without merge. Its message also explicitly excludes full final catalog CI and physical qualification. All nine prior PRs now have source-identity counts above; differing paths still need semantic and exercised-path review by the respective owners.

The only missing path in #583/#594, core-pin-audit.yml, was removed by [aa251f3e](https://github.com/seinist/ambient-tv/commit/aa251f3e7f16f1a0a1b27aefc09b5d6e7b900886), "Remove obsolete and duplicate GitHub Actions checks." The manual command remains in build.sh (cores-audit), scripts/update_cores.py (--audit-pins) and source-policy tests. The removed workflow performed upstream pin checks and uploaded logs; its full remote audit coverage is not equivalent to local policy tests. Preserve owner workflow decision; record any required pin verification separately.

Agent-reported interim evidence (not independent coordinator test execution):
- F04: 7e42874e + 08db6b5f, revision-driven cancellable quiet windows for Home partial/final/TV, 160 ms quiet + 1 s maximum wait; isolated Kotlin/coroutine smoke tests passed. P01 continues admission/fairness audit.
- F06: 7fed7fe2 + bb067eae, lifecycle-scoped VLC geometry events with stable-format 500 ms fallback and three 250 ms change samples; generation guard, 54 isolated Kotlin assertions. Device recovery/latency remains open.
- F09 VLC slice: 6a6f9bb3, one audio/native track read instead of two per snapshot, one video read, shared panel decision, no native reads when blocked; agent reports 768 isolated assertions. Shared renderer/watchdog/OSD telemetry audit remains open.
- See [PR discussion](https://github.com/seinist/ambient-tv/pull/769) for claims, exact tests and evidence. These are not closure decisions.


### P03 — Agent 1, cancellable catalog reads and compact local browse projection

- Baseline integration snapshot `7c415b65`; implementation commits [61bd91b7](https://github.com/seinist/ambient-tv/commit/61bd91b7), [969294f6](https://github.com/seinist/ambient-tv/commit/969294f6), [4255e713](https://github.com/seinist/ambient-tv/commit/4255e713), [66569acb](https://github.com/seinist/ambient-tv/commit/66569acb), [77c541fb](https://github.com/seinist/ambient-tv/commit/77c541fb). Scope: GameCatalogLock/Reads, local repository/query/browse item, local ViewModel/screen, shared GameLibraryBrowseControls and corresponding tests. Shared RoMM controls are included only to preserve their original behavior.
- F03: cancellable lock acquisition for reads, unchanged exclusive mutation ownership; obsolete section/search/sort requests cancel promptly rather than wait behind older queries. Same-selection scan/metadata revisions still conflate, preserving progress and focus. Android CancellationSignal is passed to the active SQLite read; stale interrupt retry remains supported. Standalone Kotlin/JVM lock harness: 2,800 checks, including 200 genuinely queued read cancellations. Coroutine harness: 1,101 checks, covering selection cancellation, revision conflation, simulated Android SQL cancellation/retry. Both rerun successfully. The Android signal was simulated; actual native SQLite cancellation and real contention/hold-time measurements are OPEN. Serialization itself has not been eliminated.
- F01: local browse SQL projects 12 presentation columns instead of 23 full columns; explicit activation resolves the full current ROM record asynchronously. Local browse cards preserve filename, favorite, artwork and cover ratio, stable membership/order/ties, focus identity and lifecycle cancellation. All ordered compact rows are still materialized: bounded viewport/keyset hydration and A–Z/focus-safe windowing are OPEN. No claim of bounded total catalog memory.
- Exact query blob `dde3c3d60ff4501b04553f916ec922970c3f7223` compiled with kotlinc and generated both SQL projections. Host SQLite differential fixture: 240 synthetic rows, overlapping memberships, Unicode and literal wildcard searches, sort/direction/limits; 4,320 query pairs returned identical ordered presentation tuples. Exploratory host SQLite + Python row-materialization median of five alternating pairs (full vs compact, milliseconds): 4,000 rows 15.2/9.8; 20,000 rows 112.9/72.5; 100,000 rows 733.1/510.1. These are isolated synthetic host diagnostics, not calibrated A/A, Android, Compose, memory or first-viewport measurements.
- Integration self-audit identified shared GameLibraryUiState also serving RoMM. Corrected in 66569acb: retain complete RoMM games, separate nullable localBrowseCards and shared presentationGames, preserve header count/cover preview, cancel activation on disposal and recheck cancellation before surfacing errors. Added explicit separation regression test in 77c541fb. Android/Robolectric tests committed but not executed locally. No claim of complete cross-platform validation.
- CI snapshot on intermediate exact SHA `7168025e9650d38cfe7a8f27528f6c1058e23a61`: [PR checks](https://github.com/seinist/ambient-tv/actions/runs/47615273909), 3 successful checks, 17 queued/in progress, full-distribution skipped across 21 checks. Subsequent commits invalidate an exact-final-SHA conclusion. Full final CI and device V03 remain OPEN. Local Git checkout DNS / SDK / Gradle / adb limitations unchanged. No merge or terminal package decision.
- Remaining P03: F02 substring search/index candidate with exact Unicode/literal parity and measured cost; F01 bounded viewport hydration and focus/alphabet/scan behavior; F03 real contention/lock hold measurements and any justified ownership redesign; independent review, Android integration and physical V02/V03/V04/V11/V14 evidence.


### F02/P03 and independent audit correction — portable selective substring index

- Commits [1bbcaf87](https://github.com/seinist/ambient-tv/commit/1bbcaf87), [57399283](https://github.com/seinist/ambient-tv/commit/57399283). Active repository readCatalog chooses an optional narrow covering B-tree scan over two signed 64-bit ASCII trigram masks. The union over all four existing normalized keys is a necessary, not sufficient, condition; the selected title mode and raw filename must still pass the original bound instr predicates. Hash collisions/cross-field candidates cannot add results. All existing ORDER BY and tie-breaks remain intact.
- Measured selection of alternative: host SQLite 3.46.1 FTS5 positional trigram index added ~44.6 MB at 100k in a reduced fixture; detail=none added ~6.4 MB, but actual NUL-containing rows demonstrated a missing substring after NUL and Android FTS5/trigram availability is not universal. Chosen portable fixed-size signatures do not require FTS5 or a tokenizer. Malformed/oversized stored keys have all-one masks; short/non-ASCII-only/unsafe queries, single-bit signatures, catalogs below 2,048, bounded/section/folder/file queries and broad candidate sets use legacy SQL. Candidate count is capped at min(total/3,8192) before admission; this is a covering index scan, not logarithmic arbitrary-substring lookup.
- Database schema v12: add nullable signature columns and covering index, no policy-version bump/forced full projection rebuild. Old NULL rows pass every candidate test. New/changed projection rows write signatures atomically; direct search-key UPDATE trigger invalidates them. Optional maintenance begins after successful local browse publication, uses P01 idle gate and cancellable serialized 128-row transactions; no catalog revision or ROM/NAS access. Audit correction removes unnecessary empty write, prevents canceled queued maintenance from continuing, preserves mutation ownership and makes secondary systemIds SQL/cursor cancellation explicit. Schema migration from old versions is covered by added repository tests; older APK downgrade is not newly supported.
- Exact final Kotlin blob `55deb1bbb8a1968b5bdae7f47b245d1c9b27fe80` reconstructed and hash-verified; kotlinc/JVM harness passed 414,272 assertions (random substrings over mixed Unicode, unsafe/short, sign bits and candidate limits). SQLite host fixture generated masks with that exact Kotlin helper. 2,160 ordered differential query pairs across three title modes, four sections, three sorts, both directions, limits and literal terms; direct key-update invalidation and NULL/deletion fallback passed. Repository JUnit/Robolectric tests committed, not run as an Android suite.
- Exploratory host timings (ms; five alternating pairs, median, in-memory SQLite 3.46.1, synthetic entries with folder join and five selected card fields; includes candidate admission probe; not a full app/Android benchmark or calibrated A/A). 4k: mario 2.861/2.098, mario world 1.868/0.509, championship 2.658/1.459, abcxyz 2.156/0.502. 20k: mario 26.996/17.160, mario world 38.150/3.112, championship 25.922/9.116, abcxyz 17.976/2.663. 100k: mario world 145.999/16.670, abcxyz 139.525/14.692; broad mario/championship fall back (221.831/211.547 and 186.710/205.311, noisy host timings including probe). Three-character terms now bypass probe; no general non-regression claim.
- Fixture size before/after extra allocation at 4k 3.45/+0.43 MB, 20k 17.16/+2.16 MB, 100k 86.30/+10.86 MB; 100k nullable-column/index migration 67.32 ms and synthetic SQL fill 534.4 ms (host, in-memory, not Android flash or Kotlin maintenance cost). EXPLAIN: original scan game_query_title_auto; candidate uses covering game_query_search_masks, rowid PK lookups and temporary ORDER BY B-tree. Additional index pages/write cost and calibrated low-end device acceptance remain open. No result or quality cap was introduced.
- Independent Agent 2 F07 review at exact helper blob b99a6c54: 15,400 differential cases pass; no actionable algorithm finding. Independent P03 activation/RoMM review at 81ef688d: no shape regression identified; flagged non-cancellable systemIds and potentially long index repair; first corrected in 57399283, atomic index repair remains an explicit F03 limitation. See PR discussion for evidence; no Android certification. F02 independent review requested; V03 and final gates remain open.


### F01/P03 — bounded local artwork hydration; main reconciliation

- Implementation: [1977c7f3](https://github.com/seinist/ambient-tv/commit/1977c7f3), [62958b60](https://github.com/seinist/ambient-tv/commit/62958b60), [c2e03fff](https://github.com/seinist/ambient-tv/commit/c2e03fff), [fc8dac97](https://github.com/seinist/ambient-tv/commit/fc8dac97). Large local selections retain the ordered lightweight identity/title/geometry index and hydrate at most 96 initial artwork cards, prioritizing still-present active/focused IDs. Subsequent queries use bound stable IDs in batches of at most 64; no OFFSET walk. The cache retains composed active leases plus at most 96 inactive LRU cards. Small catalogs and small filtered selections retain the direct compact path; RoMM and Moonlight are unchanged. Full ROM record still resolves only on activation. Total identity/index materialization remains O(n), not a bounded total-memory or first-viewport claim. Artwork outside the initial window may briefly show the existing placeholder until hydration.
- Audit: keyed Compose observation to window identity, reject card metadata mismatches across snapshot revisions, cancel obsolete window owners, recheck actual active demand before subsequent batches, and keep the live owner on non-parent interruption. Corrected filename-style small-selection fixture and checked direct compact-path selection. Added repository and cache regression coverage; Android/Robolectric execution remains pending.
- Host execution: exact Git blobs `c1caf0ec7c42ed6ae2bd9a9a758f68664eaa8796` (cache), `34c30277a7a7a8a3ebee264af77bbf2a75b55936` (index), `29ff3d23a982df52281fa34399abf20b17438ff7` (card) reconstructed, hash-verified and compiled with kotlinc + JVM coroutines; minimal domain/revision/artwork stubs. 185,002 assertions passed: 100,000 identities, 1,000 randomized initial-window selections, 30,000 randomized lease transitions, idempotent close, duplicate compositions, demand membership, LRU cap, pinned cards and revision identity. This is not Compose/device/Android SQL execution or measured peak memory.
- Main integration [7c1f8c4e](https://github.com/seinist/ambient-tv/commit/7c1f8c4e) has parents 9d47783d and main 7ecd436f (#771). Exact recursive tree reconciliation of 51 main paths; 47 non-overlapping main changes copied by blob, four overlapping Kotlin files reconciled (18 hunks across AppPreferences, MPV controller, MPV engine and VLC view). VLC startup picture trace inserted ahead of runtimeStats without replacing the programme counter snapshot path. Non-force expected-head update; GitHub confirmed mergeable=true. Independent Agent 4 integration review requested. No PR merge performed.
- Remaining: independent review of F01/F02, exact-head Android/CI and actual device validation of A–Z/focus, cover loading and first viewport, lock contention/hold-time, migration I/O and low-end memory. Full final CI and physical V02/V03/V04/V11/V14 remain open. No P03 or programme completion decision.


### F03/P03 — folder membership query plans, lock measurement and off-Main navigation

- [e8a1992e](https://github.com/seinist/ambient-tv/commit/e8a1992e): exact counts over unique folder membership (including overlapping assignments) and eligible display rows. Unfiltered counts use the existing membership PK first; filtered counts use at most two bounded 2,048-row covering-index probes to select membership-first for a small folder/popular system, otherwise retain original system-filtered EXISTS. No new schema or result limit. Missing cover/backdrop/title predicates retain semantics. Sidebar uses signal-aware browseSystemIds and rechecks caller activity before publishing. [140061c4](https://github.com/seinist/ambient-tv/commit/140061c4) also avoids re-enumerating configured source IDs for every folder.
- Host SQLite 3.46.1: extracted committed gameFolderCountSql function compiled with kotlinc; 160 generated legacy/candidate SQL pairs verified against independently computed expected counts (100k display candidates, overlap, missing projections, absent/rare systems, literal injection-shaped folder ID, artwork kinds). Actual projection index shapes, reduced ancillary tables; warm synthetic fixture, not full Android schema/runtime. Seven alternating pairs (median ms, including bounded selection probes): 1k-member folder/all games 34.170→0.732; same folder/common system 12.768→1.680; missing artwork/common system 14.221→2.198; 100k-member folder/all games 46.121→25.445. Rare system falls back with probe overhead 0.005→0.034 ms; large filtered missing-artwork falls back 43.109→48.161 ms (includes host noise). No general non-regression claim.
- Controlled host contention experiment, shared SQLite connection under an exclusive Python thread lock, 40 alternating pairs with a waiting mutation. Same 100k fixture, 1k-member folder/common system missing-artwork query. Query lock hold median/p95 14.717/17.069→1.990/2.778 ms; waiting mutation median/p95 14.800/17.407→2.062/2.842 ms. This measures a specific synthetic workload with actual threads/SQL, not Android queryLock, NAS or complete scan. Atomic final scan/rebuild transaction semantics retained; splitting publication without a validated coherent snapshot would be unsafe.
- [140061c4](https://github.com/seinist/ambient-tv/commit/140061c4), [30c7b1d1](https://github.com/seinist/ambient-tv/commit/30c7b1d1): detailed diagnostic log tag `game-catalog-lock` observes successful outermost serialized/interruptible ownership, wait/hold totals/maxima and >=16ms counts. No clock sampling with detailed logs disabled; nested ownership counted once, cancelled queued reads never count as acquisitions. No periodic task, report at 64 operations and at least 1s or after 5s on next completed operation; callback outside lock, no user identifiers. Exact blobs `01a69d9ed52c5b9ccc398673631113d6da78845a`, `33af2e92509569e65c0509df91a0dd97ecf17ae2` verified and compiled with kotlinc -Werror. PASS 5,200 assertions/400 groups incl 200 genuinely queued contention and cancellation scenarios, disabled clocks, reentrancy, rate cap, failed diagnostic sink. Android production lock logs and actual scan/rebuild hold/peak heap still OPEN.
- [c1acf117](https://github.com/seinist/ambient-tv/commit/c1acf117), [5bfd68e1](https://github.com/seinist/ambient-tv/commit/5bfd68e1): scan-order retention, ordered IDs, ID-position lookup, first-occurrence alphabet and primitive median cover ratio prepared on Dispatchers.Default, obsolete selection rechecked before publication; cached view changes reuse exact prepared index. Local Compose consumes prepared indices directly, remote callers retain fallback path; no structural equality of the prepared index on Main. Exact helper blob `021b2d1553bb6c5ab740181642f6e40be933f46f` and domain blob `01a30d81955485451d695954fff699c67c306551` verified, kotlinc -Werror + JVM PASS 5,071 assertions (duplicate IDs, Unicode initial buckets, special Float values, empty/100k inputs, cancellation checkpoint; cover fallback stub). Synthetic 100k aggregate preparation warmed median 21.893→11.634 ms, not UI/device measurement. Full identity index O(n), row-mode grouping and remaining Compose list comparisons not eliminated. Repository regression tests committed but not Android-executed.

### P00/P12 agent evidence reconciliation (not coordinator-executed tests)

- Agent 3: P07 assigned implementation dispositioned; BLOCKED_EXTERNAL at 5b0999b7 for Android/native/Sunshine/device measurements. Independent Agent 2 motion/input/presentation review no actionable findings. Agent 4 independent cross-review of audio focus/queue generation and owner-idle waits at 839150f7 found no actionable issue, executed 1,402 isolated assertions with exact focus/idle blobs. Agent 3 reports additional 8,100 host assertions for audio/idle. Preserve native leases and actual generation/renderer cleanup. No P07 hardware closure.
- Agent 4: independent #771 main reconciliation reviewed; 511d14a0 fixed VLC startup displayed-picture read epoch/owner race (agent reports 768 isolated host assertions); assigned P05/P06 renderer/native slice BLOCKED_EXTERNAL at 839150f7. Earlier 20 implementation commits, native timing caps and resident/GPU optimizations require actual Rust/Android/Vulkan CI and V06/V07/V09/V12/V14 evidence. No speculative quality/synchronization reductions. Shared P10 memory interface remains OPEN.
- Agent 2: P01/P11 continues, typed session/pressure admission, supplementary scan lane events, idle-gated geometry/package work and event-driven EPG slice; agent reports 9,000 assertions in last documented checkpoint. F01/F02 independent review still requested. #532 and #768 remain separate open integrations; no unauthorized merge.
- Local coordinator environment rechecked: git ls-remote still DNS failure, kotlinc available, Gradle/adb/Android SDK/device not available. Mandatory CI and physical acceptance remain OPEN. P00/P12 and overall programme IN_PROGRESS.
