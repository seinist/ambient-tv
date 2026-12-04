# SVP performance audit — 2026-12-04

Goal: maximum SVP throughput on the target TV (Philips TA1, MediaTek MT5896,
Mali-G57, MediaCodec NV21 through the RGB AHB import) without changing the
interpolated picture unless stated. Code-level audit of `native/ambientsvp`
(resident Vulkan engine, AHB import, MPV adapters) and the Kotlin policy.
No device measurement was available; every cost below is a model, not a
measurement. Section 4 lists the measurements that must come first.

## 1. Per-frame work on the zero-copy (resident) route

| Stage | Rate | Work |
|---|---|---|
| AHB import (`ahb_convert.comp`) | source fps | external-format YCbCr sample + RGBA8 store, full resolution. On the TA1 ~17 ms per frame latency is reported (#e0d59ee4), dominated by Mali's detile of the tiled decoder output. |
| Motion search (`analyse`, `MOTION`) | source fps | 3 full-grid passes, then one dispatch + buffer barrier per causal wave (`x+2y == wave`). |
| Quality refinement (`resident_quality.wgsl`) | source fps | snapshot (needs the complete motion field: global predictor), then again one dispatch + barrier per causal wave, then scene. |
| Masks (algorithm 13/21/23) | output fps | 1–3 small dispatches per distinct phase. |
| Synthesis | output fps | one full-resolution dispatch per output phase, including exact source ticks (phase 0). |
| MPV render (VO) | output fps | scaling, deband, user shaders (CAS, upscalers, grain) — all at the SVP output rate. |

Wave counts per source pair (both stages, `waves = gw + 2(gh-1)`):

| Preset | 1080p | 720p |
|---|---|---|
| Light (block 32, overlap 0) | 60×34 blocks, 126 waves, ≈ 257 dispatches + barriers | 84 waves, ≈ 173 |
| Balanced / Quality (block 16, step 12) | 160×90 blocks, 338 waves, ≈ 681 dispatches + barriers | 225 waves, ≈ 455 |

Quality (algorithm 23) adds the extended past/future pairs on top.

## 2. Findings

### Picture-exact (no change to the interpolated output)

**F1 — No driver pipeline cache for the resident engine (warm-up).**
`Pipeline::new` calls `create_compute_pipelines(vk::PipelineCache::null(), …)`.
Every new SVP instance (start, seek-triggered recreate, option change) lets the
Mali driver compile all resident pipelines from SPIR-V again: motion, snapshot,
quality, scene, three mask passes, synthesis, the AHB converter, HDR statistics.
WGSL→SPIR-V (naga) is only cached per process (`resident_spirv_cache.rs`).
The wgpu path already persists a driver cache through `pipeline_cache.rs`
(`ASVPC001` envelope, app cache dir). Using one `VkPipelineCache` per device,
loaded from and stored to that envelope, removes most of the compile time from
the SVP start/"Einschwingen" phase. Same pipelines, same results.

**F2 — Exact source ticks are synthesized.**
`svp_vk_pair_frames` emits every output tick through `svp_vk_interpolate`,
including phase 0 (output time == source time). The synthesis shader then
reproduces the source frame with a full-resolution dispatch and a new output
image. Share of synthesized outputs that are exact source ticks:
24→60: 20 %, 25→50 / 30→60: 50 %, 24→48: 50 %.
For SDR RGB input (the AHB route) the source image already has the output
format (Vulkan RGBA8, RGB full range), so a reference to the source frame with
the new pts can be emitted instead. The frame pools are unbounded
(`av_hwframe_ctx_alloc` without `initial_pool_size`), so holding the source a
little longer cannot starve the decoder. Excluded: HDR/dynamic metadata, scene
pass, YUV inputs (output format differs). Needs one check that the family
synthesis at phase 0 equals the source; if not, the source frame is the more
correct output anyway (original SVP also shows source frames at source ticks).

**F3 — Motion search reads RGBA8 on the RGB route.**
`px()` and the quality `rgb_code()` load full RGBA8 texels and compute luma per
sample. The AHB converter could store an additional R8 luma image in the same
pass (one extra 2 MB write at 1080p) with exactly the codes `px()` derives
(`round(dot(rgb, K)·255)`), cutting motion-search texture bandwidth to a
quarter. Bit-exact only if the stored value equals the shader's derivation;
the quality kernel also needs the chroma codes, so the RGB image stays bound
there. Moderate gain, moderate effort; measure F0 first.

**F4 — CPU recording cost per pair.** ~260 (Light) to ~680 (Balanced)
`vkCmdDispatch` + `vkCmdPipelineBarrier` calls are recorded per source frame on
the MPV filter thread. Roughly 0.5–2 ms CPU per source frame on Cortex-A55/A73
class cores. Not a GPU cost; only relevant if the filter thread is the limit.
Descriptor updates invalidate prerecorded secondary buffers, so a reuse needs
push descriptors (VK_KHR_push_descriptor). Low priority.

### Cost structure (decides what to optimize, not exact-safe changes)

**F5 — Causal wavefront = many tiny dependent dispatches.** Each wave holds at
most min(gh, ⌈gw/2⌉) cells per direction (Light 1080p: ≤ 30 cells, 60
workgroups of 64 lanes). The GPU is latency-bound: every barrier drains it
before the next small wave starts. On Mali each dependent compute job costs
roughly 5–20 µs of overhead, i.e. ~1.5–5 ms (Light) or ~4–14 ms (Balanced)
per source frame for barriers alone. The dependency is intrinsic (left, top,
top-right predictors) and the global predictor needs the complete motion field
before the quality stage, so the two stages cannot be interleaved. Inter-
workgroup spin waits are rightly avoided (no forward-progress guarantee).
Exact alternatives are limited; the cheap lever is the preset (Light has 2.7×
fewer barriers than Balanced at 1080p).

**F6 — Everything in the VO runs at the output rate.** With SVP at 60 fps, MPV
renders 2.5× as many frames as at 24 fps: scaling (lanczos, mitchell), deband
and every user shader (CAS, upscalers, grain) run per output frame. On a 4K
surface this can cost more than SVP itself. Two options:
- (a) Cheaper VO settings while SVP is active (quality trade-off, user choice).
- (b) Source-rate processing: apply deband/sharpening before the SVP filter
  (e.g. FFmpeg `libplacebo` filter on the Vulkan frames, if the FFmpeg build
  enables it — to be verified), so it runs at 24 fps. Changes the order
  (filter then interpolate), so not picture-exact.

**F7 — Target rate.** The target follows the display mode (60 Hz → 60 fps).
Synthesized frames per second: 24→60: 48 (36 new + 12 exact ticks, see F2);
24→48 would need 24. A 48/120 Hz-capable panel could halve synthesis and render
cost at better cadence; most TVs only offer 24/50/60, so this is a per-device
option, not a default.

## 3. Not issues (checked)

- No CPU fence wait in the SDR resident path: `svp_vk_reap(s,false)` is
  non-blocking; outputs are ordered by timeline semaphores. Blocking waits only
  for HDR metadata readback or when all job slots are full.
- Queue-lock wait measured ~0 on the TA1 (#e0d59ee4).
- Pair resources (descriptor pool, motion field) are recycled; no per-frame
  allocation in steady state. Output views are pooled.
- Mali-G57 meets the resident limits (`max_compute_work_group_size[0] ≥ 64`,
  RGBA8/R8/RG8 storage/sampled formats).
- SVP resident is eligible on the RGB route (`svp_vk_eligible_mode` accepts
  `AV_PIX_FMT_RGBA` with RGB full range), including NV21 sources after
  #e0d59ee4.

## 4. Measurement first (F0)

1. GPU timestamps (one `VkQueryPool` per pair) around: motion passes, motion
   waves, snapshot + quality waves, masks, each synthesis phase; plus the
   existing AHB stage timing. Log averages every 10 s like the import timing.
2. MPV `vo-passes` per-pass GPU times at the SVP output rate (already exposed
   through `renderingPasses()`), plus surface size.
3. Same clip on the TA1: SVP off / Light / Balanced, with and without CAS and
   deband; 1080p24 and 720p24.

## 5. Proposed order

| # | Change | Exact? | Expected effect |
|---|---|---|---|
| 1 | F0 GPU timestamps + periodic log | yes | Shows the real split (SVP vs import vs VO) |
| 2 | F1 persistent `VkPipelineCache` | yes | Shorter SVP start / warm-up after the first run |
| 3 | F2 source frame at exact ticks (SDR RGB) | yes* | −20 % (24→60) to −50 % (25→50, 30→60) synthesis dispatches |
| 4 | F3 R8 luma for motion search | yes* | Lower search bandwidth; worth it only if F0 shows search is bandwidth-bound |
| 5 | F6 SVP render profile or source-rate filters | no | Largest lever if F0 shows the VO dominates |

\* exact under the stated conditions; verified by a parity test.
