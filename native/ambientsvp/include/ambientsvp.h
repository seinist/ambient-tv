/* SPDX-License-Identifier: Apache-2.0 */
#ifndef AMBIENTSVP_H
#define AMBIENTSVP_H
#include <stdint.h>
#include <stddef.h>
#ifdef __cplusplus
extern "C" {
#endif
#define AMBIENTSVP_ABI 2
typedef struct AmbientSvp AmbientSvp;
/* Clear temporal history after a seek; preserve GPU resources, lifetime
 * counters and safety bypass. Recreate the instance to retry after overload. */
int ambient_svp_reset(AmbientSvp *);
/* Optional: 1 once history is filled and a full source-second after setup ran on budget
 * with interpolation; 0 before that and after reset or bypass; -1 for NULL. */
int ambient_svp_settled(const AmbientSvp *);
/* All frames are tightly packed 8-bit I420. Timestamps are microseconds.
 * Calls for an instance must be serialized. Input is copied, output is caller-owned.
 * backend: 0 auto, 1 CPU, 2 Vulkan; preset: 0 auto, 1 light, 2 balanced, 3 quality, 4 adaptive.
 * Every preset bypasses interpolation on sustained overload. Queue size is bounded.
 */
typedef struct {
    uint32_t abi, width, height, source_num, source_den, target_num, target_den;
    uint32_t preset, backend, threads;
    /* 0 inherits preset. overlap: 1..4 maps to upstream 0..3.
     * scene bits 0..7: cut sensitivity 0..3; bits 8..15: frame mode (0 uniform, 1 "1m", 2 "2m";
     * "2m" below twice the source rate runs as "1m"); AMBIENTSVP_SCENE_BLEND: blend at cuts.
     * The extra bits need ambient_svp_scene_modes(); older engines reject them. */
    uint32_t artifacts, scene, algo, block, overlap, pel, search;
} AmbientSvpConfig;
#define AMBIENTSVP_SCENE_FRAME_MODE_SHIFT 8
#define AMBIENTSVP_SCENE_BLEND (1u << 16)
uint32_t ambient_svp_scene_modes(void);
typedef struct {
    uint64_t input_frames, output_frames, interpolated_frames;
    uint64_t analysis_us, synthesis_us;
    uint32_t queued_frames, backend, bypass_reason, preset;
} AmbientSvpStats;
/* NULL on unsupported configuration or unavailable explicitly selected backend. */
AmbientSvp *ambient_svp_create(const AmbientSvpConfig *config);
void ambient_svp_destroy(AmbientSvp *svp);
/* Optional Android async preparation, with no retained frame or player data.
 * Start: 1 started, 0 busy (retry later), -1 failure.
 * Poll: 1 engine claimed, 0 pending, -1 failure. Always cancel/release the
 * preparation handle once, even after claim. Calls must be serialized.
 * The native library must remain mapped until cancelled workers retire. */
typedef struct AmbientSvpPrepare AmbientSvpPrepare;
int ambient_svp_prepare_start(const AmbientSvpConfig *, AmbientSvpPrepare **);
int ambient_svp_prepare_poll(AmbientSvpPrepare *, AmbientSvp **);
void ambient_svp_prepare_cancel(AmbientSvpPrepare *);
/* 0 success, -1 invalid/error, -2 full (receive before pushing more input).
 * Discontinuous timestamps return -3; reset/recreate then resubmit the frame. */
int ambient_svp_push(AmbientSvp *svp, const uint8_t *i420, size_t len, int64_t pts_us);
/* Optional direct-fill entry point. The writer is called synchronously only
 * after input timing/capacity checks. It must fill exactly len bytes of I420,
 * return 0 on success, not retain dst and never re-enter this engine. */
typedef int (*AmbientSvpFill)(void *context, uint8_t *dst, size_t len);
int ambient_svp_push_fill(AmbientSvp *, int64_t pts_us, void *context, AmbientSvpFill);
/* Optional live-source warm-up: start_warm and step are paired. On 0,
 * present the original unchanged. The callback is called only when a
 * preallocated worker buffer is available, and never retained. On 1,
 * push the current source normally; prior passthrough PTS are excluded.
 * On -1, continue originals and cancel the job. Cancel on discontinuity. */
int ambient_svp_prepare_start_warm(const AmbientSvpConfig *, AmbientSvpPrepare **);
int ambient_svp_prepare_step(AmbientSvpPrepare *, int64_t, void *, AmbientSvpFill, AmbientSvp **);
/* Discard all warm source history after a seek/flush, preserving setup. */
void ambient_svp_prepare_discontinuity(AmbientSvpPrepare *);
 /* 1 output, 0 needs input/end of drain, -1 failure. Always drain before push.
 * eof=1 closes the input and drains the finite tail without extrapolation. */
int ambient_svp_receive(AmbientSvp *svp, uint8_t *i420, size_t len, int64_t *pts_us, int eof);
/* Optional allocation preflight: 1 may produce output, 0 needs input/end, -1 error. */
int ambient_svp_ready(AmbientSvp *, int eof);
/* Optional direct output visitor. Called synchronously exactly once for
 * each output, never for a need-input result. The borrowed packed I420
 * pointer is read-only and valid only during the callback; do not retain
 * it, re-enter SVP, or unwind. The destination must be ready beforehand. */
typedef void (*AmbientSvpVisit)(void *context, const uint8_t *src, size_t len);
int ambient_svp_receive_visit(AmbientSvp *, void *, AmbientSvpVisit, int64_t *, int);
/* Android API 29+ optional CPU-mappable YUV420 hardware buffers.
 * The caller owns a valid AHardwareBuffer reference throughout the call.
 * x/y select the even-aligned visible region of the configured dimensions.
 * acquire_fence is borrowed: -1 means the caller has synchronized access,
 * otherwise it must already be signaled; the engine never closes it.
 * -4 means unsupported/unready hardware buffer; no frame was consumed.
 * Protected, opaque and non-8-bit buffers are deliberately rejected.
 * Input copies directly into the engine's I420 allocation and unlocks before
 * analysis. Output writes directly into the caller's hardware allocation.
 * If release_fence is non-NULL, caller owns any returned fd (even on error)
 * and must wait/close it before reusing or presenting the buffer.
 * NULL requests synchronous unlock. Not Vulkan external-memory zero-copy.
 * Output -1 may have consumed an output: do not retry that timestamp.
 * Both symbols are optional; discover via dlsym on Android. */
struct AHardwareBuffer;
int ambient_svp_push_ahardwarebuffer(AmbientSvp *, struct AHardwareBuffer *,
                                    uint32_t x, uint32_t y, int acquire_fence, int64_t pts);
int ambient_svp_receive_ahardwarebuffer(AmbientSvp *, struct AHardwareBuffer *,
                                    uint32_t x, uint32_t y, int acquire_fence,
                                    int *release_fence, int64_t *pts, int eof);
int ambient_svp_stats(const AmbientSvp *svp, AmbientSvpStats *stats);

/* Optional pipelined front end for the host path (src/pipelined.rs). One worker thread owns
 * the engine; the adapter copies source pictures in and finished pictures out. wrap takes
 * over *engine and clears it; on failure it returns NULL and *engine stays a valid engine.
 * wake is called from the worker thread and must be thread-safe.
 * push_fill: 0 accepted, -2 no room yet, -1 failed. peek: 1 picture, 2 drain marker,
 * 0 nothing yet, -1 failed. take consumes what peek reported (same codes, no 0).
 * drain/reset: 0 ok, -1 failed (replace the pipeline). */
typedef struct AmbientSvpPipe AmbientSvpPipe;
AmbientSvpPipe *ambient_svp_pipe_wrap(AmbientSvp **engine, void (*wake)(void *), void *context);
void ambient_svp_pipe_destroy(AmbientSvpPipe *);
int ambient_svp_pipe_room(const AmbientSvpPipe *);
int ambient_svp_pipe_push_fill(AmbientSvpPipe *, int64_t pts_us, void *context, AmbientSvpFill);
int ambient_svp_pipe_peek(AmbientSvpPipe *);
/* 1 and *pts_us when a finished picture is next (it stays queued); otherwise as pipe_peek. */
int ambient_svp_pipe_peek_pts(AmbientSvpPipe *, int64_t *pts_us);
int ambient_svp_pipe_take(AmbientSvpPipe *, void *context, AmbientSvpVisit, int64_t *pts_us, int *bypass);
int ambient_svp_pipe_drain(AmbientSvpPipe *);
int ambient_svp_pipe_reset(AmbientSvpPipe *);
int ambient_svp_pipe_stats(const AmbientSvpPipe *, AmbientSvpStats *stats, int *settled);
/* Explicit runtime protection (thermal pressure / player dropped frames). */
void ambient_svp_bypass(AmbientSvp *svp, uint32_t reason);
/* Optional: motion search on its own thread, one pair ahead of the Vulkan synthesis.
 * 0 on, -1 not possible for this engine (it keeps running synchronously). */
int ambient_svp_set_parallel(AmbientSvp *svp, int enabled);
/* Optional: motion search on the GPU instead of the CPU analyser (not with parallel).
 * 0 on, -1 not possible for this engine (it keeps the CPU search). */
int ambient_svp_set_gpu_motion(AmbientSvp *svp, int enabled);
/* Optional codec vectors: the decoder's motion vectors of the picture with pts (FFmpeg
 * AVMotionVector fields; only past references are used), for that picture's push only. */
typedef struct {
    int32_t x, y, w, h, motion_x, motion_y, motion_scale, source;
} AmbientSvpMotionHint;
int ambient_svp_push_hints(AmbientSvp *svp, int64_t pts, const AmbientSvpMotionHint *hints, size_t count);
int ambient_svp_pipe_push_hints(AmbientSvpPipe *pipe, int64_t pts, const AmbientSvpMotionHint *hints, size_t count);
/* Pairs analysed from decoder motion vectors since process start. */
uint64_t ambient_svp_codec_vector_pairs(void);
uint32_t ambient_svp_abi(void);
int ambient_svp_enabled(void);
void ambient_svp_set_enabled(int enabled);
#ifdef __cplusplus
}
#endif
#endif
