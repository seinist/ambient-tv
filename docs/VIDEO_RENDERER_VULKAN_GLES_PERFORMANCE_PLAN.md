# Video renderer performance and reliability programme (Vulkan + GLES)

Status: planning only; all implementation tasks are open. This document is the coordination contract for multiple agents, not evidence that features are implemented.

## Baseline and integration strategy

- Explicit historical starting point: merged PR [#538](https://github.com/seinist/ambient-tv/pull/538), merge commit `b656c4ba627fd8ecb043fcd51d61ddcc10045ec0` (Android R8 DNS/JSON Path fix). The programme branch originates from that exact commit, with main as its PR target.
- Main was already 434 commits ahead at planning time. Before implementation, the integration owner must merge current main into this programme branch, check ancestry, preserve all changes since #538 and record the actual benchmark baseline SHA. Do not revert newer renderer features or cherry-pick whole gaming branches.
- Study gaming PR [#583](https://github.com/seinist/ambient-tv/pull/583) at inspected head `f697e903b0ccb3ff19f1524f6e5916cb704d5b19`: patches 0312–0338, librashader 0006–0008, native frame slots, descriptor arenas, queue retirement, upload ranges and graph budgets. Recheck latest revisions and merge status before borrowing any implementation. Port principles selectively; no libretro or melonDS dependency in video and no assumption that gaming CI proves video correctness.
- Inventory already merged renderer PRs [#510](https://github.com/seinist/ambient-tv/pull/510), [#511](https://github.com/seinist/ambient-tv/pull/511), [#528](https://github.com/seinist/ambient-tv/pull/528), [#567](https://github.com/seinist/ambient-tv/pull/567). Reconcile the current main tree, including newer PRs; existing native optimizations are not new deliverables. Preserve #538 release minify/R8 gates.
- Scope: MPV, VLC, Media3/ExoPlayer, shared native AmbientSVP and GPU video effects on Android TV and phone. Include Vulkan, OpenGL ES/EGL, native hardware-decoder surface and CPU fallback; Android Auto only where existing playback paths are supported. Gaming/Moonlight are consumers of future common contracts, not mandatory migrations in this PR. No new runtime or graphics API imposed on a working direct Surface path.

## Goals and non-negotiable invariants

Reduce CPU/GPU work, allocation churn, memory footprint, latency, frame drops, power and thermal throttling; improve cadence and seek/resize reliability on low-end devices as well as fast GPUs. Treat GLES as a first-class backend, not merely Vulkan fallback. Maintain picture quality, audio/video sync, HDR metadata, subtitle/OSD ordering, resolution/refresh switching, renderer selection, saved settings and safe fallback. No mandatory CPU pixel roundtrip, no hidden extra full-frame RGB conversion, no forced Vulkan, no forced GLES, no unbounded queues, no unconditional global idle/finish per frame. Never recycle a resource before its exact producer/consumer retirement is established; external AHB reference alone is not a decoder picture lease. Device loss is terminal for a generation; timeout/OOM is not retirement proof. DRM/protected paths retain existing secure routing. No claimed zero-copy, HDR output or acceleration without observed evidence.

## Work allocation (parallel agents)

Each work package has one owner and its own branch from the synchronized programme branch; open small child PRs targeting the programme branch. Do not push unrelated changes to another agent's owned paths. Ownership is provisional until the coordinator inventories actual paths. Cross-cutting edits require a documented interface proposal and owner review. Integration owner alone edits shared build entry points, shared ABI, settings/strings and this plan's status table (others submit requests or focused child commits). Agents may implement internal changes before shared contracts merge, but do not merge incompatible interfaces. Worktree/branch isolation and independent tests required. Rebase or merge programme updates before integration and resolve conflicts without discarding changes. No merge to main until final approval and validation.

| ID | Owner / area | Primary paths or components (verify on synchronized tree) | Dependencies | State |
|---|---|---|---|---|
| A0 | Integration and contracts | programme docs, shared ABI/build/settings coordination | none | Open |
| A1 | Vulkan AHB ingress and memory | native/ambientsvp/src/ahb_vulkan.rs; shared memory/lease helpers | A0 | Open |
| A2 | GLES/EGL common performance | EGL/GLES native paths, shader and texture/FBO infrastructure; inventory first | A0 | Open |
| A3 | MPV renderer | native/ambientmpv, MPV adapter/preparation scripts, MpvPlaybackEngine | A0, A1/A2 contracts | Open |
| A4 | VLC renderer | native/vlc-aar/experimental, VLC adapter/patches and VLC backend | A0, A1/A2 contracts | Open |
| A5 | Media3 and Android surfaces | Media3 backend/effect chain, surface lifecycle | A0, A2 contracts | Open |
| A6 | SVP and compute filters | native/ambientsvp resident GPU, motion/synthesis, android_stream.rs (coordinate with A1) | A0, A1 | Open |
| A7 | HDR/color and multipass | HDR mapping, shader graph, scaling, deinterlace/denoise; coordinate renderer hooks with A3/A4/A5 | A0, A1/A2 | Open |
| A8 | Diagnostics and benchmarking | instrumentation, performance overlay, device runner, CI tests | A0; runs throughout | Open |
| A9 | Independent review/integration | cross-renderer regression, build/ABI/device and deep audit | all | Open |

### A0 — baseline, contracts, coordination
- [ ] Synchronize main, inventory render paths and exact dependencies (libplacebo, FFmpeg, Media3, Vulkan loader, EGL/GLES and NDK); record baseline build and capability matrix. Check existing work and avoid duplicates.
- [ ] Define neutral frame description: producer/device/queue generation, stable buffer identity when proven, visible crop vs coded extent, planes/stride/format/usage, PTS and duration, interlace flags, colorspace/range/chroma siting/transfer/primaries, HDR10+/DV metadata, acquire/release primitive and lease ownership. Explicit borrowed vs owned, secure vs ordinary and unsupported path.
- [ ] Define reusable policies for budgets, lifetime, capability checks, generation invalidation, fallback reasons and measured telemetry. Prefer small shared C++/Rust interfaces with stable C ABI only where justified; keep renderer-native devices/queues and language-specific adapters. Audit licensing before transferring GPL game code.
- [ ] Publish interface/version and ownership document; avoid global shared device, redundant libraries and circular dependencies. Preserve old ABI/native library compatibility; feature markers reflect actual implementation.
- [ ] Establish baseline and integration order; configure child PR CI with affected-test reruns, full final suite, protected release settings and no auto-merge.

### A1 — Vulkan import and resource management
- [ ] Concrete source audit finding: `native/ambientsvp/src/ahb_vulkan.rs` memory_type and `native/ambientsvp/src/android_stream.rs` compositor import exclude PROTECTED but not LAZILY_ALLOCATED. Verify after sync; exclude both for ordinary non-transient images, prefer device-local where compatible, keep legal fallback and test memory masks. VLC conversion_key.h already excludes both; do not regress this.
- [ ] Preflight actual enabled features, format/usage/YCbCr support, device/queue generation, external memory properties, importability, geometry, plane/chroma contracts, descriptor limits, protected-content guards. Never treat opaque vendor format as known NV12/P010.
- [ ] Implement bounded cache for repeated decoder allocations and compatible views/conversions. Retain AHB identity/reference, decoder lease and both sides' synchronization independently; use stable ID if available, conservative serialization or no reuse otherwise. Cache key includes generation, allocation identity, import format/usage/layout contract and conversion configuration. No cross-device handle reuse or concurrent import aliasing.
- [ ] Track actual allocation sizes (source, output, intermediate/history, descriptor/staging estimates separately); admission and eviction before allocation, evict only fully retired entries, backpressure on exhaustion, adaptive budgets and optional memory-budget extension when actually enabled. Avoid repeated failed probes; retry only on materially changed resources/generation.
- [ ] Fence-retired image/view/descriptor and command arenas, bounded in-flight slots, role-correct waits and ownership barriers; timeline where supported, binary/sync-FD fallback otherwise. Correct ownership of handles and FDs on partial creation/submission failures. Device-loss latch, quarantine on uncertain completion, no repeated waits on terminal device.
- [ ] Tests: memory flags/masks, identity reuse/ABA, incompatible formats, allocation budget overflow, all partial-failure paths, exact lease counts, stale callbacks, out-of-order completions and real GPU pixels; validate YUV/P010 and FP16.

### A2 — first-class GLES and EGL performance
- [ ] Inventory actual MPV/VLC GLES, Media3 GL effects, SurfaceTexture/external OES, EGLImage/AHB and compositor paths. Baseline GL call/transfer counts, CPU waits, GPU timings, shader compile spikes and extension availability.
- [ ] Cache EGLConfigs, programs, compiled/link variants and uniforms; optional driver-qualified program binaries with invalidation and bounded persistence. Reuse VAO/VBO, textures, samplers, FBOs and render targets; no per-frame compile/link or unnecessary glGet* state queries. Track context/share-group ownership; handle context loss and surface recreation.
- [ ] Prefer OES/EGLImage GPU-resident sampling; avoid glReadPixels, CPU locks and unnecessary uploads/blits. When upload is necessary, use reusable staging/PBO rings where verified beneficial, direct row-stride-aware uploads and optional persistent mapping only if supported. Check GL_UNPACK state, crop, odd dimensions, strides and vendor format limitations.
- [ ] Replace avoidable glFinish/glFlush and CPU polling with narrowly scoped EGLSync/GLsync/native-fence FD handoff and bounded waits; no unconditional finish per frame. Preserve Android producer/consumer ownership; defer destruction until exact retirement; safe fallback when extensions are unavailable.
- [ ] Batch redundant state changes, reuse render graph, fuse compatible color/scale/denoise passes, avoid needless full-resolution RGBA intermediates, use tile-friendly render target/load-store behavior and invalidate only truly disposable attachments. Keep temporal history, subtitles and alpha semantics correct. Prefer FP16/10-bit when negotiated; validate fragment precision and color transforms (no silent 8-bit HDR quantization).
- [ ] Optimize GLES/Vulkan bridge only on actual cross-API consumer demand; disable redundant bridge during single-API playback. Validate real EGL colorspace/config/surface support for SDR/HDR; preserve direct Surface and safe copy-back fallback. No assumption GLES 3.2 or every vendor extension is present.
- [ ] Tests: EGL/context recreation, no-render and pause, resize/rotation, format change, fence ownership, FBO completeness, resource counts, shader pixel parity; Mesa GLES tests plus actual Android driver and physical GPU timings where supported.

### A3 — MPV
- [ ] Audit gpu-next/libplacebo Vulkan, native Vulkan Video, MediaCodec AHB RGB/plane paths, OpenGL ES, copy-back and direct surface. Preserve existing decoder preference and explicit transport selection; expose actual transport independently.
- [ ] Integrate A1/A2 policies without replacing libplacebo's mature scheduler or caches; use imported images/timelines safely, eliminate redundant normalization/conversion/copy and unnecessary waits. Review shader hook admission, source/crop, hwdec fallback and queue lock ownership.
- [ ] Optimize shader compilation and cache reuse, frame-pool reuse and offscreen work, surface/swapchain generation, seek/flush, live recovery, rapid switch, pause/resume and refresh changes. Bounded OUT_OF_DATE recovery; keep old window/decoder only when safe.
- [ ] Validate external NV12/P010 planes, hardware/software decode, native Vulkan Video, GLES fallback, HDR10+/DV metadata and FEL pairing. Never infer metadata from presentation timing; preserve exact PTS. Audit build fingerprints and pinned MPV/FFmpeg patches.

### A4 — VLC
- [ ] Preserve Android native direct rendering, GLES/libplacebo, Vulkan AHB experiment and ordinary copy-back. Audit three-slot display owner, conversion_cache, decoder pictures, semaphores/fences and display/surface release.
- [ ] Improve cache admission and reuse of actual import/image/view/descriptor/pipeline, avoid full queue idle when exact retirement suffices; preserve consumer and decoder-picture lease independently.
- [ ] Optimize GLES conversion/upload and EGL interop; preserve libplacebo feature guards, crop, subtitles, OSD and deinterlace. Audit native display/SurfaceControl vs renderer-owned GPU output separately; no extra GPU path for already-efficient direct output.
- [ ] Harden error/stall fallback, swapchain recovery, stop/reopen, seek/flush and format change. Maintain opt-in guards for unqualified experimental HDR/driver paths; run linked AAR and all configured ABIs.

### A5 — Media3
- [ ] Keep direct hardware-decoder Surface playback unchanged when effects are off. Do not claim a public API for Vulkan decoder memory or CPU-copyback selection that does not exist.
- [ ] Audit Media3 GL effect chain, shader programmes, texture pools, unnecessary conversions, effect keys, timestamps and surface ownership; apply A2 where existing APIs allow. Consider optional GPU interop only with real supported API and separate opt-in validation.
- [ ] Preserve codec ordering, tunneling/direct output, DRM, exact frame timing where supported, audio sync, subtitles, render watchdog and fallback.
- [ ] Optimize effect toggles and pipeline rebuilds, resource reuse across compatible configurations, seek/release/surface changes and UI callback overhead. Test existing direct vs effect paths independently.

### A6 — AmbientSVP and compute
- [ ] Audit existing #528/#567 native scheduling, command/staging pooling, motion field caches, persistent pipeline cache, Vulkan resident and GLES/CPU options; improve only remaining gaps. Coordinate android_stream.rs with A1.
- [ ] Bounded pipeline overlap for decode/import, motion, synthesis and output; exact timestamps, lookahead and output cadence. No unsafe reuse of reference frames; explicit consumer retirement and backpressure, seek/bypass invalidation, device loss and fallback.
- [ ] Optimize descriptors, small uniform allocations, command reuse, upload/readback and workgroup selection; use GPU-resident fields and independent YUV planes where supported. Audit avoidable conversion and transfer, padded/odd planes, lower-half green corruption regressions.
- [ ] Optimize GLES compute/fragment alternatives only where supported and measured, and CPU fallback (SIMD/worker budgets) where necessary. Preserve existing SVP algorithms, quality, deterministic reference parity and adaptive modes. No forced new rendering API or unsupported UHD claims.
- [ ] Compare 24→48/60, 25→50, 30→60 and VFR/live; check temporal correctness, scene cuts, frame pacing, memory and power.

### A7 — HDR, color, scaling and filter graph
- [ ] Use shared contracts for SDR, HDR10/PQ, HLG and scRGB with per-frame metadata, real output capability, exact color transforms and GPU-native high precision. Preserve HDR10+ windows, DV P5/P7/P8/P10 supported mappings and unsupported-case fallback; preserve EL/BL PTS pairing and metadata on seek.
- [ ] Audit libplacebo/Media3/native filter graph before changes. Borrow #583 concepts: sampled-only inputs, bounded pass history/feedback, exact geometry and memory admission; do not replace libplacebo with librashader. Avoid duplicated effect stages; fuse only mathematically equivalent passes.
- [ ] Optimize scaling/upscalers (existing NNEDI3/ArtCNN/NIS/FSR where available), deband, denoise, BWDIF, color conversion, tone mapping and HDR passthrough. Use native YUV input where shader supports it and defer RGB conversion to appropriate stage. Preserve crop, chroma and luma correctness.
- [ ] GLES shader variants first-class where realistic: FP16 target verification, precision, transfer and output EGL support; graceful fallback on old hardware. Distinguish source transfer from output transfer. Dynamic metadata must not be silently lost or tone-mapped twice.
- [ ] Real GPU reference comparisons: ramps, patches, limited/full range, BT.709/BT.2020, SDR/PQ/HLG, HDR10+/DV reference fixtures where lawful, interlace cadence/TFF/BFF, chroma siting, odd/cropped/unaligned dimensions, temporal history reset.

### A8 — diagnostics, benchmark and CI
- [ ] Measure baseline and candidate on identical source, device, build configuration and settings. Warmup, repeated runs, same refresh/thermal conditions; capture median and p95/p99 frame times, CPU/GPU busy and wait, dropped/repeated frames, audio drift, allocation peak/steady state, cache hits/misses, import/bridge/copy counts, startup/seek latency, power/thermal where measurable. Report unavailable counters as unknown, not zero. Separate decode, processing and presentation. No GPU-wide blocking merely to collect timing.
- [ ] Extend existing Stats for Nerds with opt-in lightweight counters (not per-frame log spam), per-renderer and actual Vulkan/GLES/direct/copy path, transfer bytes, shader/cache/budget/recovery reason. Preserve existing settings, OSD and backups/sync integration when new preferences are introduced. A0 owns settings/schema edits.
- [ ] Native unit/host tests, sanitizer tests, Vulkan validation + Mesa real GPU/software-driver tests, EGL/GLES pixel tests, Android ABI build/link, Gradle/R8/minified release, existing renderer matrix and instrumentation. Extend existing device runner instead of duplicating it. Test low-memory, thermal, device-loss/timeout injection and unsupported features.
- [ ] Physical matrix: NVIDIA Shield, Philips Android TV, S905X4 (Mecool KT1 where available), Adreno/Mali phones and at least one limited GLES device; record exact GPU/driver/OS and ABI. Include 720p/1080p/2160p, 24/25/30/50/60 fps, interlaced TV, live/network, VOD, 8/10-bit and relevant codecs. Run Vulkan/GLES/direct/copy configurations independently. No claim of support or performance for untested devices.
- [ ] Report performance as before/after with raw artifacts, variability and explanation of tradeoffs. Candidate targets on supported measured workloads (not release claims): >=10% reduction in renderer CPU or p95 processing time on at least one bottleneck, fewer repeated allocations/copies, no material regression elsewhere. Investigate >5% regression beyond measured noise; correctness gates are absolute. Keep unsupported/experimental capabilities disabled unless validated.

### A9 — audit and integration
- [ ] Each child PR: code review, architecture audit, ABI/ownership/fallback review, tests and fixes before merge. Resolve all reproducible findings. Record exact head, changed files, commands, results, limitations, and next agent dependencies. During integration rerun failed checks plus affected tests; do not use prior success as evidence for changed revisions.
- [ ] Cross-agent review: interface/ABI compatibility; lifecycle/fence/semaphore/FD and handle ownership; memory budgets; shaders/color; CPU/GPU fallback; Android Surface/DRM; settings and translations; release packaging and licensing. Fault injection for OOM, lost device/context, timeout, malformed metadata, surface loss and partial submit. No hidden regressions in direct playback or existing renderer settings.
- [ ] Final full CI across supported ABIs and configurations, release R8, real pixel tests, end-to-end playback matrix and physical benchmark evidence. Fix and repeat deep audit until no relevant findings. Mark unresolved device-only checks as blockers to claiming validated device performance or enabling experimental paths.
- [ ] Keep programme PR draft until integrated, validated and explicitly approved for merge. No automatic release or forced merge.

## Agent execution protocol

1. Read this plan and current programme SHA, claim one work package in a PR comment (owner, scope, child branch and expected interfaces). Coordinator resolves overlap before touching shared files. Start with a concrete baseline finding and implementation, not a placeholder.
2. Maintain focused logical commits and continue through all assigned subtasks; do not wait for approval between independent tasks. Implement, test, audit, fix, re-test and update handoff. If blocked, record exact error and pursue other independent tasks.
3. At child PR handoff include: package ID; actual implementation and file list; baseline and candidate SHA; test commands and CI links; performance evidence; unverified assumptions; regressions/fallback and remaining issues. Report status separately as implemented, tested, validated or open.
4. Integration owner reviews dependencies and merges child PRs into programme branch, resolves conflicts, updates table and keeps main synchronized. Do not merge unrelated gaming work; no parallel agents editing same file without explicit coordination. Shared contract changes require migration of all affected consumers.
5. Final report includes before/after results per renderer/API/device, test matrix, remaining limitations and release gates. No synthetic/estimated numbers presented as measurements.

## Initial evidence and pointers

- Gaming: [0329 memory type filter](https://github.com/seinist/ambient-tv/blob/f697e903b0ccb3ff19f1524f6e5916cb704d5b19/scripts/patches/libretrodroid/0329-filter-incompatible-software-import-memory-types.patch), [0331 budgeted import eviction](https://github.com/seinist/ambient-tv/blob/f697e903b0ccb3ff19f1524f6e5916cb704d5b19/scripts/patches/libretrodroid/0331-budget-aware-software-import-eviction.patch), [0324 device loss](https://github.com/seinist/ambient-tv/blob/f697e903b0ccb3ff19f1524f6e5916cb704d5b19/scripts/patches/libretrodroid/0324-latch-native-present-device-loss-before-fence-wait.patch), [0333 WSI recovery](https://github.com/seinist/ambient-tv/blob/f697e903b0ccb3ff19f1524f6e5916cb704d5b19/scripts/patches/libretrodroid/0333-recover-software-wsi-out-of-date.patch).
- Video: `native/ambientsvp/src/ahb_vulkan.rs` (memory type filtering, per-job image import, converter cache), `native/ambientsvp/src/android_stream.rs` (compositor output and existing command/buffer pools), `native/vlc-aar/experimental/conversion_key.h` (already filters both unsafe memory types), `docs/mpv-frame-transport.md` (existing RGB/YUV transport and device runner).
- Observations are source-level findings, not benchmarks. #583 is draft at inspection; its own validation remains independent. All implementation and runtime tests in this programme are pending.
