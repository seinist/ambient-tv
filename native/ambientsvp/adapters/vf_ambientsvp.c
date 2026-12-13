/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "config.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <libavutil/rational.h>
#include <libavutil/buffer.h>
#include <libavutil/version.h>
#include <libavutil/frame.h>
#include <libavutil/motion_vector.h>
#include "common/common.h"
#include "common/msg.h"
#include "common/tags.h"
#include "filters/filter.h"
#include "filters/filter_internal.h"
#include "filters/user_filters.h"
#include "video/mp_image.h"
#include "video/mp_image_pool.h"
#include "video/img_format.h"
#include "ambientsvp_loader.h"
#include "svp_frame_mode.h"
#include "svp_retry.h"
#include "svp_planes.h"
#if HAVE_VULKAN && LIBAVUTIL_VERSION_MAJOR == 61
#include <libplacebo/utils/libav.h>
#include "svp_mpv_vulkan.h"
#include "svp_mpv_fel_pair.h"
#define SVP_MPV_RESIDENT 1
#else
#define SVP_MPV_RESIDENT 0
#endif

struct opts { double fps, source; int preset, backend, threads, artifacts, scene, algo, block, overlap, pel, search, hwresident; int hdr_pass, seamless, parallel, codecmv, gpumotion, frames, sceneblend; char *hdr_plan,*hdr_cache,*hdr_key; };
struct priv {
    struct opts *opts; SvpApi api; AmbientSvp *engine;
    /* seamless=2: the engine runs on its own thread behind this pipeline (then engine is NULL). */
    AmbientSvpPipe *pipe;
    /* The pipeline is finishing its queued pictures before the ordinary path takes over. */
    bool pipe_retiring;
    AmbientSvpPrepare *preparation;
    struct mp_image *reference; uint8_t *buffer; size_t bytes;
    struct mp_image_pool *output_pool;
    struct mp_image_pool *download_pool;
    unsigned output_pool_count;
#if SVP_MPV_RESIDENT
    struct svp_vk_mpv *vk;
    struct svp_vk_prepare *vk_preparation;
    struct svp_fel_schedule fel;
    bool vk_disabled;
#endif
    bool eof, bypass; int width, height;
    /* Why frames pass through unchanged (metadata "passthrough"); 0 while the engine runs.
     * Kept separate from the engine's bypass_reason so only a real overload reads as one. */
    int passthrough;
    /* Timing-gap cool-down; survives the internal engine reset, cleared on seek. */
    SvpRetry retry;
    /* Resident generated-frame count at the last reset; "settled" counts from here. */
    uint64_t settle_base;
    /* seamless=1: the pending CPU preparation was started without warm-up originals. */
    bool prep_cold;
    /* seamless=1: monotonic start of the current hold (0: none) and its expiry. */
    int64_t hold_since; bool hold_expired;
    /* seamless: still on the first picture since creation or a seek. Only there the player
     * waits for video; a later rebuild (new geometry, recovery) must not freeze playback. */
    bool restart_open, restart_seen; double restart_pts;
    /* seamless=3: originals are presented while the pipelined engine warms up on the very same
     * pictures (see process_warm). warm_queue holds originals handed to the engine but not yet
     * presented; warm_last is the timestamp (us) of the last presented one. */
    bool warming, warm_flush, warm_has_last;
    /* The engine hit its overload bypass while warming: present the queued originals, then
     * rebuild once (warm_rebuild). warm_retried: that rebuild happened since start or seek. */
    bool warm_rebuild, warm_retried;
    int64_t warm_since, warm_last;
    struct mp_image *warm_queue[4]; int warm_count;
    /* Finished pictures at or before this timestamp were shown as originals: dropped. */
    bool skip_armed; int64_t skip_through;
    /* Diagnostics: duration (ms) of the last warm-up and whether it ended warm (1), timed out (2)
     * or was rebuilt after an overload while warming (3). */
    int64_t warm_ms; int warm_end;
    /* The engine's overload bypass (reason 1) is no longer final: after a cool-down that grows
     * with every attempt, the engine is rebuilt and SVP tries again (overload_due). Survives the
     * internal reset, cleared on seek. overload_since: monotonic start of the current cool-down. */
    int64_t overload_since; int overload_retries;
    /* The overload was far beyond reach (overload_hopeless): no rebuilds until the next seek,
     * the old "off until seek" behaviour; each rebuild only stuttered again. */
    bool overload_hopeless;
};
enum { PASS_NONE, PASS_FORMAT, PASS_UNAVAILABLE, PASS_TIMING, PASS_ERROR, PASS_STARTING };

__attribute__((visibility("default"))) int mpv_ambient_svp_abi(void);
int mpv_ambient_svp_abi(void) { return AMBIENTSVP_ABI; }
/* Marker: this filter understands seamless=1 (libambientmpv reports "mpv-svp-seamless"). */
__attribute__((visibility("default"))) extern const int ambient_mpv_svp_seamless;
/* 2: also seamless=3 (warm up in the background behind originals). */
const int ambient_mpv_svp_seamless = 2;
/* Marker: this filter understands parallel=1 (libambientmpv reports "mpv-svp-parallel"). */
__attribute__((visibility("default"))) extern const int ambient_mpv_svp_parallel;
const int ambient_mpv_svp_parallel = 1;
/* Marker: this filter understands gpumotion=1 (libambientmpv reports "mpv-svp-gpu-motion"). */
__attribute__((visibility("default"))) extern const int ambient_mpv_svp_gpu_motion;
const int ambient_mpv_svp_gpu_motion = 1;
/* Marker: this filter understands frames=0..2 and sceneblend=1 on the copying (CPU) path
 * (libambientmpv reports "mpv-svp-frame-mode" with an engine that knows them).
 * 2: frames= also times the GPU-resident route ("mpv-svp-frame-mode-resident"). */
__attribute__((visibility("default"))) extern const int ambient_mpv_svp_frame_mode;
const int ambient_mpv_svp_frame_mode = SVP_MPV_RESIDENT ? 2 : 1;
/* Marker: this filter understands codecmv=1 (libambientmpv reports "mpv-svp-codec-vectors"). */
__attribute__((visibility("default"))) extern const int ambient_mpv_svp_codecmv;
const int ambient_mpv_svp_codecmv = 1;

/*
 * seamless=1 hides the engine start instead of presenting originals next to it. While the
 * engine is being built the first picture after a start or seek is put back unread, so the
 * player keeps waiting for video (no audio runs ahead, nothing plays at the source cadence)
 * and the engine then interpolates from that very picture. The wait is polled in short
 * slices on the filter thread and bounded: after SVP_HOLD_MAX_NS the old behaviour
 * (originals pass through until the engine is ready) takes over, so a slow or failing
 * preparation can never stall playback. The caller attaches the filter only at a restart
 * point (before the first picture or followed by an exact seek).
 */
#define SVP_HOLD_MAX_NS INT64_C(2500000000)
#define SVP_HOLD_SLICE_NS 4000000L
static int64_t svp_mono_ns(void) {
    struct timespec t;
    if (clock_gettime(CLOCK_MONOTONIC, &t)) return 0;
    return (int64_t)t.tv_sec * INT64_C(1000000000) + t.tv_nsec;
}
static void svp_hold_end(struct priv *p) { p->hold_since = 0; }

/* Lifetime count of frames the resident path generated; 0 without it. */
static uint64_t svp_generated_frames(struct priv *p) {
#if SVP_MPV_RESIDENT
    if (p->vk) return p->vk->generated_frames;
#endif
    (void) p;
    return 0;
}
/*
 * seamless=3 ("warm up in the background"), host path behind the pipeline of seamless=2.
 * Playback never waits: while the engine is prepared originals pass through as with 0, and
 * once the pipeline runs, every source picture is handed to it and also presented unchanged.
 * Finished pictures at or before the last presented original are dropped. When the engine has
 * settled without bypass, a reserve of source pictures is queued and the next interpolated
 * picture after the last original is ready, presentation switches to the pipeline at that
 * picture: no repeated, missing or waited-for picture. After SVP_WARM_MAX_NS it switches
 * anyway (the pipeline then decides itself, like seamless=2). The same after every seek.
 */
#define SVP_WARM_AHEAD 3
#define SVP_WARM_MAX_NS INT64_C(6000000000)
static void warm_clear(struct priv *p) {
    for (int i = 0; i < p->warm_count; i++) mp_image_unrefp(&p->warm_queue[i]);
    p->warm_count = 0;
    p->warming = p->warm_flush = p->warm_has_last = p->warm_rebuild = false;
}
static bool warm_supported(struct priv *p) {
    return p->opts->seamless == 3 && p->api.pipe_peek_pts && !p->opts->hwresident;
}
static void warm_begin(struct priv *p) {
    warm_clear(p);
    p->skip_armed = false;
    if (!warm_supported(p)) return;
    p->warming = true;
    p->warm_since = svp_mono_ns();
    p->passthrough = PASS_STARTING;
}
static void discard_output(void *context, const uint8_t *data, size_t len) {
    (void) context; (void) data; (void) len;
}
/* Drops finished pictures at or before `through`. 0 ok, -1 the pipeline failed. */
static int pipe_skip_through(struct priv *p, int64_t through) {
    int64_t pts; int original;
    while (p->api.pipe_peek_pts(p->pipe, &pts) == 1 && pts <= through) {
        if (p->api.pipe_take(p->pipe, NULL, discard_output, &pts, &original) != 1) return -1;
    }
    return p->api.pipe_peek(p->pipe) < 0 ? -1 : 0;
}

static void reset(struct mp_filter *f) {
    struct priv *p = f->priv;
    warm_clear(p); p->skip_armed = false;
    p->settle_base = svp_generated_frames(p);
#if SVP_MPV_RESIDENT
    svp_vk_cancel_prepare(&p->vk_preparation);
    svp_vk_reset_history(p->vk);
    svp_fel_reset(&p->fel);
#endif
    svp_cancel_preparation(&p->api, &p->preparation);
    if (p->pipe) p->api.pipe_destroy(p->pipe);
    p->pipe = NULL; p->pipe_retiring = false;
    if (p->engine) p->api.destroy(p->engine);
    p->engine = NULL; mp_image_unrefp(&p->reference);
    free(p->buffer); p->buffer = NULL; p->bytes = 0;
    if (p->output_pool) mp_image_pool_clear(p->output_pool);
    if (p->download_pool) mp_image_pool_clear(p->download_pool);
    p->output_pool_count = 0;
    p->eof = p->bypass = false;
    p->passthrough = PASS_NONE;
}
/* A normal seek discards temporal state without rebuilding warm GPU
 * resources. A bypassed engine keeps the old explicit-seek retry behavior. */
static void seek_reset(struct mp_filter *f) {
    struct priv *p = f->priv;
    // Originals queued before the seek are never presented after it.
    warm_clear(p); p->skip_armed = false;
    p->warm_retried = false;
    p->overload_since = 0; p->overload_retries = 0; p->overload_hopeless = false;
    p->settle_base = svp_generated_frames(p);
    p->hold_since = 0; p->hold_expired = false;
    p->restart_open = true; p->restart_seen = false;
#if SVP_MPV_RESIDENT
    svp_vk_reset_history(p->vk);
    svp_fel_reset(&p->fel);
    p->vk_disabled = false;
#endif
    // Setup owns no decoder pictures. A seek invalidates copied CPU
    // history, not compatible shader/device resources. The next picture
    // still checks geometry and device identity before claiming the job.
    bool preparing = p->preparation != NULL;
#if SVP_MPV_RESIDENT
    preparing = preparing || p->vk_preparation != NULL;
#endif
    AmbientSvpStats stats = {0};
    if (preparing && !p->engine && !p->bypass && p->api.lib && p->api.enabled()) {
        if (p->preparation && p->api.prepare_start_warm) {
            if (p->api.prepare_discontinuity) p->api.prepare_discontinuity(p->preparation);
            else svp_cancel_preparation(&p->api, &p->preparation);
        }
        mp_image_unrefp(&p->reference);
        p->eof = false;
        p->passthrough = PASS_STARTING;
    } else if (p->pipe && !p->bypass && p->api.enabled()
        && !p->api.pipe_stats(p->pipe, &stats, &(int){0}) && !stats.bypass_reason
        && !p->api.pipe_reset(p->pipe)) {
        mp_image_unrefp(&p->reference);
        p->eof = false;
        p->passthrough = PASS_NONE;
        // seamless=3: after a seek, originals again until the engine is warm.
        warm_begin(p);
    } else if (p->engine && !p->bypass && p->api.enabled()
        && !p->api.stats(p->engine, &stats) && !stats.bypass_reason
        && !p->api.reset(p->engine)) {
        mp_image_unrefp(&p->reference);
        p->eof = false;
        p->passthrough = PASS_NONE;
    } else reset(f);
    svp_retry_clear(&p->retry);
}
static void destroy(struct mp_filter *f) {
    struct priv *p = f->priv; reset(f);
#if SVP_MPV_RESIDENT
    if (!svp_vk_destroy_state(p->vk)) {
        // Do not unload the library or free GPU resources still in flight.
        MP_WARN(f, "SVP resident GPU did not retire; retaining its resources until process teardown\\n");
        return;
    }
    p->vk = NULL;
#endif
    if (p->api.lib) dlclose(p->api.lib);
}
static bool eligible(struct mp_image *img) {
    return !(img->fields & MP_IMGFIELD_INTERLACED) && img->pts != MP_NOPTS_VALUE
        && img->w >= 32 && img->h >= 32 && img->w <= 3840 && img->h <= 2160
        && !(img->w % 2) && !(img->h % 2)
        && img->params.color.transfer != PL_COLOR_TRC_PQ && img->params.color.transfer != PL_COLOR_TRC_HLG
        && img->params.repr.sys != PL_COLOR_SYSTEM_DOLBYVISION && !img->enhancement_layer;
}
static bool supported(struct mp_image *img) {
    if ((img->imgfmt != IMGFMT_420P && img->imgfmt != IMGFMT_NV12) || !eligible(img))
        return false;
    bool nv12 = img->imgfmt == IMGFMT_NV12;
    for (int plane = 0; plane < (nv12 ? 2 : 3); plane++) {
        size_t width = plane == 0 || nv12 ? img->w : img->w / 2;
        if (!img->planes[plane] || !svp_stride_covers(img->stride[plane], width))
            return false;
    }
    return true;
}
/* Vulkan AVHWFramesContext exposes an actual transferable hardware image.
 * MPV's MediaCodec surface handle is NOT a hardware-buffer pointer and
 * cannot be downloaded by this helper. Leave it untouched. */
static struct mp_image *download_vulkan(struct priv *p, struct mp_image *img) {
    if (img->imgfmt != IMGFMT_VULKAN || !img->hwctx || !eligible(img))
        return NULL;
    int fmt = mp_image_hw_download_get_sw_format(img);
    if (fmt != IMGFMT_420P && fmt != IMGFMT_NV12)
        return NULL;
    struct mp_image *sw = mp_image_hw_download(img, p->download_pool);
    if (sw && (!supported(sw) || sw->w != img->w || sw->h != img->h))
        mp_image_unrefp(&sw);
    return sw;
}
static void pack(struct mp_image *img, uint8_t *dst) {
    int w = img->w, h = img->h;
    svp_copy_plane(dst, w, img->planes[0], img->stride[0], w, h);
    uint8_t *u = dst + w*h, *v = u + w*h/4;
    if (img->imgfmt == IMGFMT_420P) {
        svp_copy_plane(u, w/2, img->planes[1], img->stride[1], w/2, h/2);
        svp_copy_plane(v, w/2, img->planes[2], img->stride[2], w/2, h/2);
    } else for (int y = 0; y < h/2; y++) {
        svp_split_uv(u + y*w/2, v + y*w/2,
                     img->planes[1] + (ptrdiff_t)y*img->stride[1], w/2);
    }
}
/* codecmv=1: hand the decoder's motion vectors of this picture (software H.264 with
 * flags2=+export_mvs) to the engine just before its push; the engine matches them by pts. */
static void push_hints(struct priv *p, struct mp_image *img, int64_t pts) {
    if (!p->opts->codecmv || (p->pipe ? !p->api.pipe_push_hints : !p->api.push_hints)) return;
    for (int n = 0; n < img->num_ff_side_data; n++) {
        if (img->ff_side_data[n].type != AV_FRAME_DATA_MOTION_VECTORS || !img->ff_side_data[n].buf) continue;
        const AVBufferRef *buf = img->ff_side_data[n].buf;
        size_t count = buf->size / sizeof(AVMotionVector);
        if (!count) return;
        AmbientSvpMotionHint *hints = talloc_array(NULL, AmbientSvpMotionHint, count);
        if (!hints) return;
        const AVMotionVector *mv = (const AVMotionVector *)buf->data;
        for (size_t i = 0; i < count; i++)
            hints[i] = (AmbientSvpMotionHint){mv[i].dst_x, mv[i].dst_y, mv[i].w, mv[i].h,
                                              mv[i].motion_x, mv[i].motion_y, mv[i].motion_scale, mv[i].source};
        if (p->pipe) p->api.pipe_push_hints(p->pipe, pts, hints, count);
        else p->api.push_hints(p->engine, pts, hints, count);
        talloc_free(hints);
        return;
    }
}
static int fill_input(void *context, uint8_t *dst, size_t len) {
    struct mp_image *img = context;
    if (len != (size_t)img->w * img->h * 3 / 2) return -1;
    pack(img, dst);
    return 0;
}
/* MPV's pinned image pool retains backing allocations until the last
 * renderer reference is released. Cap retained images by both count and
 * byte budget; when all are busy, allocate a normal unpooled image. */
static struct mp_image *output_image(struct priv *p) {
    struct mp_image *out = mp_image_pool_get_no_alloc(p->output_pool, IMGFMT_420P, p->width, p->height);
    if (out) return out;
    out = mp_image_alloc(IMGFMT_420P, p->width, p->height);
    if (!out) return NULL;
    const size_t budget = 32u * 1024u * 1024u;
    if (p->output_pool_count < 6 && out->bufs[0] && out->bufs[0]->size > 0
        && out->bufs[0]->size <= budget / (p->output_pool_count + 1)) {
        mp_image_pool_add(p->output_pool, out);
        p->output_pool_count++;
        return mp_image_pool_get_no_alloc(p->output_pool, IMGFMT_420P, p->width, p->height);
    }
    return out;
}
/* Only write the Rust contiguous slice into a proven single AVBufferRef.
 * Never infer contiguity from adjacent plane addresses alone. */
static bool packed_output(struct mp_image *out, int w, int h, size_t bytes) {
    if (!out->bufs[0] || !mp_image_is_writeable(out)
        || out->stride[0] != w || out->stride[1] != w/2 || out->stride[2] != w/2)
        return false;
    uintptr_t base = (uintptr_t)out->bufs[0]->data, y = (uintptr_t)out->planes[0];
    size_t luma = (size_t)w*h;
    if (y < base || y-base > out->bufs[0]->size || bytes > out->bufs[0]->size-(y-base))
        return false;
    return (uintptr_t)out->planes[1] == y+luma
        && (uintptr_t)out->planes[2] == y+luma+luma/4;
}
struct svp_output_context { struct mp_image *out; bool filled; };
static void visit_output(void *context, const uint8_t *data, size_t len) {
    struct svp_output_context *dst = context;
    struct mp_image *out = dst->out;
    if (!data || len != (size_t)out->w * out->h * 3 / 2) return;
    for (int plane = 0; plane < 3; plane++) {
        if (!out->planes[plane] || !svp_stride_covers(out->stride[plane], out->w >> (plane != 0)))
            return;
    }
    for (int plane = 0, offset = 0; plane < 3; plane++) {
        int w = out->w >> (plane != 0), h = out->h >> (plane != 0);
        svp_copy_plane(out->planes[plane], out->stride[plane], data + offset, w, w, h);
        offset += w*h;
    }
    dst->filled = true;
}
static bool receive(struct mp_filter *f) {
    struct priv *p = f->priv;
    if (!p->engine || !p->reference) return false;
    if (p->api.ready) {
        int ready = p->api.ready(p->engine, p->eof);
        if (ready <= 0) {
            if (ready < 0) p->api.bypass(p->engine, 3);
            return false;
        }
    }
    struct mp_image *out = output_image(p);
    if (!out) { p->api.bypass(p->engine, 3); return false; }
    bool direct = packed_output(out, p->width, p->height, p->bytes);
    int64_t pts;
    bool visit = !direct && p->api.receive_visit;
    struct svp_output_context dst = {out, false};
    int r = visit ? p->api.receive_visit(p->engine, &dst, visit_output, &pts, p->eof)
                  : p->api.receive(p->engine, direct ? out->planes[0] : p->buffer, p->bytes, &pts, p->eof);
    if (r <= 0) {
        talloc_free(out);
        if (r < 0) p->api.bypass(p->engine, 3);
        return false;
    }
    if (!direct && !visit) visit_output(&dst, p->buffer, p->bytes);
    if (!direct && !dst.filled) {
        talloc_free(out);
        p->api.bypass(p->engine, 3);
        return false;
    }
    mp_image_copy_attributes(out, p->reference);
    out->pts = pts / 1000000.0;
    AmbientSvpStats stats = {0}; p->api.stats(p->engine, &stats);
    out->pkt_duration = 1.0 / (stats.bypass_reason ? p->opts->source : p->opts->fps);
    mp_pin_in_write(f->ppins[1], MAKE_FRAME(MP_FRAME_VIDEO, out));
    return true;
}
static void svp_pipe_wake(void *filter) { mp_filter_wakeup(filter); }
/* The pipeline failed: release it and pass originals through until the next reset. */
/* The engine bypassed for overload (reason 1): rebuild it once the cool-down passed (5 s,
 * doubling per attempt up to 60 s). The first seconds of a fresh engine are no overload
 * verdict (see the engine's start-up grace), so SVP keeps trying until it settles instead of
 * staying off until the next seek. Any other bypass reason is left alone. */
#define SVP_OVERLOAD_RETRY_NS 5000000000LL
#define SVP_OVERLOAD_RETRY_MAX_NS 60000000000LL
/* Retrying only helps a device that came close: when the engine's slower stage needed more
 * than twice a source frame per input, it ran below half real time (Philips TA1, 1080p30:
 * ~150 ms analysis per 33 ms frame) and no warm-up or rebuild gets it there. */
#define SVP_OVERLOAD_HOPELESS_FACTOR 2
static bool overload_hopeless(struct priv *p, const AmbientSvpStats *stats) {
    if (stats->input_frames < 8 || p->opts->source <= 0) return false;
    uint64_t stage = stats->analysis_us > stats->synthesis_us ? stats->analysis_us : stats->synthesis_us;
    double per_input = (double)stage / (double)stats->input_frames;
    return per_input > SVP_OVERLOAD_HOPELESS_FACTOR * 1000000.0 / p->opts->source;
}
static bool overload_due(struct mp_filter *f, const AmbientSvpStats *stats) {
    struct priv *p = f->priv;
    if (stats->bypass_reason != 1) { p->overload_since = 0; return false; }
    if (p->overload_hopeless) return false;
    int64_t now = svp_mono_ns();
    if (!p->overload_since) {
        // Judged once, at the verdict: the engine's own costs up to the bypass.
        if (overload_hopeless(p, stats)) {
            p->overload_hopeless = true;
            MP_INFO(f, "SVP overload far beyond real time (%llu inputs, analysis %llu us, synthesis %llu us); off until the next seek\n",
                (unsigned long long)stats->input_frames, (unsigned long long)stats->analysis_us,
                (unsigned long long)stats->synthesis_us);
            return false;
        }
        p->overload_since = now; return false;
    }
    int shift = p->overload_retries < 4 ? p->overload_retries : 4;
    int64_t wait = SVP_OVERLOAD_RETRY_NS << shift;
    if (wait > SVP_OVERLOAD_RETRY_MAX_NS) wait = SVP_OVERLOAD_RETRY_MAX_NS;
    return now - p->overload_since >= wait;
}
static void overload_retry_log(struct mp_filter *f) {
    struct priv *p = f->priv;
    MP_INFO(f, "SVP overload bypass for %lld ms; rebuilding (attempt %d)\n",
        (long long)((svp_mono_ns() - p->overload_since) / 1000000), p->overload_retries + 1);
    p->overload_retries++;
    p->overload_since = 0;
}
static void pipe_failed(struct mp_filter *f) {
    struct priv *p = f->priv;
    reset(f); p->bypass = true; p->passthrough = PASS_ERROR;
    MP_WARN(f, "SVP pipeline failed; passing through until reset\n");
}
/* seamless=3: the engine's own overload bypass (reason 1) while warming. The first seconds
 * carry the start's load (display mode switch, decoder start-up, GPU setup), which is no
 * verdict on steady playback: the warm-up rebuilds once instead of switching into a bypass
 * that would last until the next seek. A second overload stays, like outside the warm-up. */
static bool warm_overloaded(struct priv *p) {
    AmbientSvpStats stats = {0}; int settled = 0;
    if (p->warm_retried || p->api.pipe_stats(p->pipe, &stats, &settled) || stats.bypass_reason != 1) return false;
    // A device far below real time stays off like before; a rebuild would only stall again.
    if (p->overload_hopeless || overload_hopeless(p, &stats)) { p->overload_hopeless = true; return false; }
    return true;
}
/* seamless=3: switch now? The engine is warm (or the bound passed), the reserve is queued and
 * the next finished picture follows the last presented original. */
static bool warm_ready(struct priv *p) {
    int64_t pts;
    if (!p->warm_has_last || p->api.pipe_peek_pts(p->pipe, &pts) != 1 || pts <= p->warm_last) return false;
    int64_t elapsed = svp_mono_ns() - p->warm_since;
    if (elapsed > SVP_WARM_MAX_NS) { p->warm_end = 2; return true; }
    AmbientSvpStats stats = {0}; int settled = 0;
    if (p->api.pipe_stats(p->pipe, &stats, &settled) || !settled || stats.bypass_reason) return false;
    if (p->warm_count < SVP_WARM_AHEAD) return false;
    p->warm_end = 1;
    return true;
}
static void warm_finish(struct mp_filter *f, const char *why) {
    struct priv *p = f->priv;
    p->warm_ms = (svp_mono_ns() - p->warm_since) / 1000000;
    if (p->warm_has_last) { p->skip_armed = true; p->skip_through = p->warm_last; }
    MP_INFO(f, "SVP warm-up %s after %lld ms; presenting interpolation\n", why, (long long)p->warm_ms);
    warm_clear(p);
    p->passthrough = PASS_NONE;
}
/* seamless=3 while warming (see warm_begin). */
static void process_warm(struct mp_filter *f) {
    struct priv *p = f->priv;
    if (mp_pin_in_needs_data(f->ppins[1])) {
        if (p->warm_has_last && pipe_skip_through(p, p->warm_last)) {
            pipe_failed(f); mp_filter_internal_mark_progress(f); return;
        }
        if (!p->warm_flush && warm_overloaded(p)) {
            // Stop feeding; the originals already handed over are still presented in order.
            MP_INFO(f, "SVP overloaded while warming up after %lld ms; rebuilding once\n",
                (long long)((svp_mono_ns() - p->warm_since) / 1000000));
            p->warm_flush = p->warm_rebuild = true;
        }
        if (!p->warm_flush && warm_ready(p)) {
            warm_finish(f, p->warm_end == 1 ? "settled" : "bound reached");
            mp_filter_internal_mark_progress(f); return;
        }
        if (p->warm_count) {
            struct mp_image *original = p->warm_queue[0];
            memmove(p->warm_queue, p->warm_queue + 1, sizeof(p->warm_queue[0]) * --p->warm_count);
            p->warm_last = llround(original->pts * 1000000.0); p->warm_has_last = true;
            mp_pin_in_write(f->ppins[1], MAKE_FRAME(MP_FRAME_VIDEO, original));
            mp_filter_internal_mark_progress(f); return;
        }
        if (p->warm_flush && p->warm_rebuild) {
            // Every original handed over was presented: a fresh engine warms up again behind
            // the next originals (the same start path as after a bypassed seek).
            p->warm_ms = (svp_mono_ns() - p->warm_since) / 1000000;
            p->warm_end = 3;
            reset(f);
            p->warm_retried = true;
            p->passthrough = PASS_STARTING;
            mp_filter_internal_mark_progress(f); return;
        }
        if (p->warm_flush) {
            // Every original handed over was presented; the ordinary pipeline path continues.
            p->warm_end = 0;
            warm_finish(f, "ended by the stream");
            mp_filter_internal_mark_progress(f); return;
        }
    }
    if (p->warm_flush || p->eof || p->pipe_retiring) return;
    while (p->warm_count < SVP_WARM_AHEAD && p->api.pipe_room(p->pipe)) {
        struct mp_frame frame = mp_pin_out_read(f->ppins[0]);
        if (!frame.type) return;
        struct mp_image *img = frame.type == MP_FRAME_VIDEO ? frame.data : NULL;
        if (!img || img->w != p->width || img->h != p->height || !supported(img) || !p->api.enabled()) {
            // End of stream, another format or the gate closed: present what is queued, then
            // the ordinary pipeline path handles this frame.
            mp_pin_out_unread(f->ppins[0], frame);
            p->warm_flush = true;
            mp_filter_internal_mark_progress(f); return;
        }
        struct mp_image *original = mp_image_new_ref(img);
        if (!original) { mp_pin_out_unread(f->ppins[0], frame); p->warm_flush = true; mp_filter_internal_mark_progress(f); return; }
        push_hints(p, img, llround(img->pts * 1000000.0));
        int r = p->api.pipe_push_fill(p->pipe, llround(img->pts * 1000000.0), img, fill_input);
        if (r == -2) { mp_image_unrefp(&original); mp_pin_out_unread(f->ppins[0], frame); return; }
        if (r != 0) {
            mp_image_unrefp(&original); mp_pin_out_unread(f->ppins[0], frame);
            pipe_failed(f); mp_filter_internal_mark_progress(f); return;
        }
        mp_image_unrefp(&p->reference); p->reference = img;
        p->warm_queue[p->warm_count++] = original;
        mp_filter_internal_mark_progress(f);
    }
}
/*
 * seamless=2, host path. Finished pictures are taken from the pipeline when the player
 * wants one; source pictures are handed over whenever the pipeline has room, also ahead of
 * demand, so the worker builds a small reserve. The worker wakes this filter for every
 * result and every consumed input, so returning without progress never stalls.
 */
static void process_pipe(struct mp_filter *f) {
    struct priv *p = f->priv;
    if (p->warming) { process_warm(f); return; }
    if (mp_pin_in_needs_data(f->ppins[1])) {
        if (p->skip_armed) {
            // The first pictures after a warm-up: those already shown as originals are dropped.
            int64_t pts;
            if (pipe_skip_through(p, p->skip_through)) { pipe_failed(f); mp_filter_internal_mark_progress(f); return; }
            if (p->api.pipe_peek_pts(p->pipe, &pts) == 1 || p->api.pipe_peek(p->pipe) == 2) p->skip_armed = false;
        }
        int next = p->api.pipe_peek(p->pipe);
        if (next < 0) { pipe_failed(f); mp_filter_internal_mark_progress(f); return; }
        if (next == 2) {
            int64_t ignored; int original;
            p->api.pipe_take(p->pipe, NULL, visit_output, &ignored, &original);
            if (p->eof) { p->eof = false; mp_pin_in_write(f->ppins[1], MP_EOF_FRAME); return; }
            if (p->pipe_retiring) reset(f);
            mp_filter_internal_mark_progress(f); return;
        }
        if (next == 1 && p->reference) {
            struct mp_image *out = output_image(p);
            if (!out) { pipe_failed(f); mp_filter_internal_mark_progress(f); return; }
            struct svp_output_context dst = {out, false};
            int64_t pts; int original = 0;
            if (p->api.pipe_take(p->pipe, &dst, visit_output, &pts, &original) != 1 || !dst.filled) {
                talloc_free(out); pipe_failed(f); mp_filter_internal_mark_progress(f); return;
            }
            mp_image_copy_attributes(out, p->reference);
            out->pts = pts / 1000000.0;
            out->pkt_duration = 1.0 / (original ? p->opts->source : p->opts->fps);
            mp_pin_in_write(f->ppins[1], MAKE_FRAME(MP_FRAME_VIDEO, out));
        }
    }
    // After the end of the stream nothing more is read until the drain marker arrived.
    if (p->eof || p->pipe_retiring || !p->api.pipe_room(p->pipe)) return;
    {
        // Overload bypass: finish what the pipeline holds in order, then the ordinary path
        // builds a fresh engine (and, with seamless=3, warms it up behind originals again).
        AmbientSvpStats stats = {0}; int settled = 0;
        if (!p->api.pipe_stats(p->pipe, &stats, &settled) && overload_due(f, &stats)) {
            overload_retry_log(f);
            if (p->api.pipe_drain(p->pipe)) pipe_failed(f);
            else p->pipe_retiring = true;
            mp_filter_internal_mark_progress(f); return;
        }
    }
    struct mp_frame frame = mp_pin_out_read(f->ppins[0]);
    if (!frame.type) return;
    if (frame.type == MP_FRAME_EOF) {
        if (p->api.pipe_drain(p->pipe)) { pipe_failed(f); mp_pin_out_unread(f->ppins[0], frame); }
        else p->eof = true;
        mp_filter_internal_mark_progress(f); return;
    }
    struct mp_image *img = frame.type == MP_FRAME_VIDEO ? frame.data : NULL;
    if (!img || img->w != p->width || img->h != p->height || !supported(img) || !p->api.enabled()) {
        // Another format, a non-video frame or the gate closed: finish what the pipeline
        // still holds in order, then let the ordinary path decide about this frame.
        mp_pin_out_unread(f->ppins[0], frame);
        if (p->api.pipe_drain(p->pipe)) pipe_failed(f);
        else p->pipe_retiring = true;
        mp_filter_internal_mark_progress(f); return;
    }
    push_hints(p, img, llround(img->pts * 1000000.0));
    int r = p->api.pipe_push_fill(p->pipe, llround(img->pts * 1000000.0), img, fill_input);
    if (r == -2) { mp_pin_out_unread(f->ppins[0], frame); return; }
    if (r != 0) { mp_pin_out_unread(f->ppins[0], frame); pipe_failed(f); mp_filter_internal_mark_progress(f); return; }
    mp_image_unrefp(&p->reference); p->reference = img;
    mp_filter_internal_mark_progress(f);
}
/* True: the picture was put back and the filter runs again shortly. False: not holding
 * (option off, or the bound was reached) and the caller presents the original as before. */
static bool svp_hold(struct mp_filter *f, struct mp_frame frame, bool resident) {
    struct priv *p = f->priv;
    // seamless=3 never holds on the host path; the resident path has no warm-up and holds like 2.
    bool holds = p->opts->seamless == 1 || p->opts->seamless == 2 || (p->opts->seamless == 3 && resident);
    if (!holds || p->hold_expired || !p->restart_open) return false;
    int64_t now = svp_mono_ns();
    if (!now) { p->hold_expired = true; return false; }
    if (!p->hold_since) p->hold_since = now;
    if (now - p->hold_since > SVP_HOLD_MAX_NS) {
        p->hold_expired = true; p->hold_since = 0;
        MP_WARN(f, "SVP seamless start exceeded its bound; presenting originals until ready\n");
        return false;
    }
    p->passthrough = PASS_STARTING;
    mp_pin_out_unread(f->ppins[0], frame);
    nanosleep(&(struct timespec){0, SVP_HOLD_SLICE_NS}, NULL);
    mp_filter_internal_mark_progress(f);
    return true;
}
/* CPU engine preparation. seamless=1 starts it without warm-up originals, because none are
 * presented while it runs; a started job keeps its kind until it is claimed or cancelled. */
static int prepare_cpu(struct priv *p, const AmbientSvpConfig *cfg, struct mp_image *img) {
    if (!p->preparation)
        p->prep_cold = (p->opts->seamless == 1 || p->opts->seamless == 2) && !p->hold_expired &&
            p->api.prepare_start && p->api.prepare_poll;
    if (!p->prep_cold)
        return svp_prepare_engine(&p->api, cfg, &p->preparation, &p->engine,
            llround(img->pts * 1000000.0), img, fill_input);
    if (!p->preparation) {
        int rc = p->api.prepare_start(cfg, &p->preparation);
        if (rc <= 0) return rc;
    }
    int rc = p->api.prepare_poll(p->preparation, &p->engine);
    if (rc != 0) svp_cancel_preparation(&p->api, &p->preparation);
    return rc;
}
static void process(struct mp_filter *f) {
    struct priv *p = f->priv;
    if (p->pipe) { process_pipe(f); return; }
    if (!mp_pin_in_needs_data(f->ppins[1])) return;
#if SVP_MPV_RESIDENT
    if(p->api.lib && !p->api.enabled() && p->fel.previous){
        struct mp_image *prev=svp_fel_previous(&p->fel);
        if(!p->fel.previous)svp_fel_reset(&p->fel);
        mp_pin_in_write(f->ppins[1],MAKE_FRAME(MP_FRAME_VIDEO,prev));return;
    }
    struct mp_image *fel=svp_fel_take(&p->fel);
    if(fel){mp_pin_in_write(f->ppins[1],MAKE_FRAME(MP_FRAME_VIDEO,fel));return;}
    if (p->vk) {
        svp_vk_reap(p->vk, false);
        if(p->vk->capture_failed){
            p->vk->capture_failed=false;
            p->vk_disabled=true;
            MP_WARN(f,"HDR scene capture failed during deferred readback; no cache published\n");
        }
        if (!p->api.enabled()&&!p->vk->output_count&&!p->vk->queued_count) {
            svp_vk_scene_abort(p->vk);
            struct mp_image *previous = svp_vk_take_previous(p->vk);
            if (previous) { mp_pin_in_write(f->ppins[1], MAKE_FRAME(MP_FRAME_VIDEO, previous)); return; }
            svp_vk_reset_history(p->vk);
        }
        // Pull a ready decoded source while the oldest GPU HDR readback
        // is pending. The native output FIFO still presents ticks in order.
        while(!p->vk_disabled&&!p->eof&&p->api.enabled()&&svp_vk_can_prefetch(p->vk)){
            struct mp_frame prefetched=mp_pin_out_read(f->ppins[0]);
            if(!prefetched.type)break;
            if(prefetched.type!=MP_FRAME_VIDEO){mp_pin_out_unread(f->ppins[0],prefetched);break;}
            if(!svp_vk_prefetch(p->vk,prefetched.data)){
                mp_pin_out_unread(f->ppins[0],prefetched);break;
            }
        }
        struct mp_image *out = svp_vk_take_output(p->vk);
        if(p->vk->capture_failed||p->vk->gpu_stalled)p->vk_disabled=true;
        if (out) { mp_pin_in_write(f->ppins[1], MAKE_FRAME(MP_FRAME_VIDEO, out)); return; }
        if(p->eof&&p->vk->previous){svp_vk_eof(p->vk);mp_filter_internal_mark_progress(f);return;}
        if(p->eof&&p->vk->scene_pass){
            if(svp_vk_scene_complete(p->vk))MP_INFO(f,"HDR scene pass complete\n");
            else MP_WARN(f,"HDR scene pass incomplete; no cache published\n");
        }
    }
#endif
    if (receive(f)) return;
    if (p->eof) {
#if SVP_MPV_RESIDENT
        if(p->fel.previous){mp_pin_in_write(f->ppins[1],MAKE_FRAME(MP_FRAME_VIDEO,svp_fel_previous(&p->fel)));return;}
#endif
        mp_pin_in_write(f->ppins[1], MP_EOF_FRAME); p->eof = false; return;
    }
    struct mp_frame frame = mp_pin_out_read(f->ppins[0]);
    if (!frame.type) return;
#if SVP_MPV_RESIDENT
    if(frame.type==MP_FRAME_EOF && p->fel.previous){
        struct mp_image *prev=svp_fel_previous(&p->fel);
        mp_pin_in_write(f->ppins[1],MAKE_FRAME(MP_FRAME_VIDEO,prev));p->eof=true;return;
    }
    if (frame.type == MP_FRAME_EOF && p->vk && p->vk->previous) {
        svp_vk_eof(p->vk);
        p->eof = true; mp_filter_internal_mark_progress(f); return;
    }
#endif
    if (frame.type == MP_FRAME_EOF && p->engine) {
        p->eof = true; mp_filter_internal_mark_progress(f); return;
    }
    if (frame.type != MP_FRAME_VIDEO) {
        if (frame.type == MP_FRAME_EOF) {
            svp_cancel_preparation(&p->api, &p->preparation);
#if SVP_MPV_RESIDENT
            svp_vk_cancel_prepare(&p->vk_preparation);
#endif
        }
        mp_pin_in_write(f->ppins[1], frame); return;
    }
    struct mp_image *img = frame.data;
    // A held picture is read again with the same timestamp; any other one ends the restart.
    if (!p->restart_seen) { p->restart_seen = true; p->restart_pts = img->pts; }
    else if (img->pts != p->restart_pts) p->restart_open = false;
#if SVP_MPV_RESIDENT
    if(p->opts->hwresident&&!p->bypass&&p->api.lib&&p->api.enabled()&&
        svp_fel_eligible(img)&&!(p->vk&&p->vk->previous)){
        if(p->engine || p->preparation)reset(f);
        svp_vk_cancel_prepare(&p->vk_preparation);
        AmbientSvpQuality quality={.preset=p->opts->preset,.block=p->opts->block,.overlap=p->opts->overlap,
            .pel=p->opts->pel,.search=p->opts->search,.artifacts=p->opts->artifacts,.scene=p->opts->scene,
            .algorithm=p->opts->algo};
        if(svp_fel_push(&p->fel,img,p->opts->source,p->opts->fps,&quality)){
            p->passthrough=PASS_NONE;
            mp_filter_internal_mark_progress(f);return;
        }
    }
    if(p->fel.previous){
        struct mp_image *prev=svp_fel_previous(&p->fel);
        mp_pin_out_unread(f->ppins[0],frame);
        mp_pin_in_write(f->ppins[1],MAKE_FRAME(MP_FRAME_VIDEO,prev));return;
    }
    // Explicitly opt-in until the independent resident search has device
    // quality/performance validation. Never route MediaCodec surface handles
    // here; only actual FFmpeg Vulkan frames with supported plane views.
    int resident_mode;
    if (p->opts->hwresident && !p->vk_disabled && !p->bypass
        && p->api.lib && p->api.enabled() && svp_vk_eligible_mode(img,&resident_mode)) {
        if (p->engine || p->preparation) reset(f);
        // A normal format transition must drain the old source history
        // before consuming the new frame. Unlike a failed submit, this alone
        // does not disable the resident path for the rest of playback.
        if (p->vk && !p->opts->hdr_pass &&
            svp_vk_can_drain_transition(p->vk,img,resident_mode)) {
            struct mp_image *previous=svp_vk_take_previous(p->vk);
            mp_pin_out_unread(f->ppins[0],frame);
            mp_pin_in_write(f->ppins[1],MAKE_FRAME(MP_FRAME_VIDEO,previous));
            return;
        }
        if (p->vk && !svp_vk_matches_admitted(p->vk,img,resident_mode) && !p->vk->previous
            && !p->vk->gpu_stalled && !p->vk->output_count && !p->vk->queued_count &&
            !p->vk->metadata_job && !svp_vk_reap(p->vk, false) && !p->vk->gpu_stalled) {
            if (svp_vk_destroy_state(p->vk)) p->vk = NULL;
        }
        if (!p->vk) {
            AmbientSvpQuality quality={.preset=p->opts->preset,.block=p->opts->block,.overlap=p->opts->overlap,
                .pel=p->opts->pel,.search=p->opts->search,.artifacts=p->opts->artifacts,.scene=p->opts->scene,
                .algorithm=p->opts->algo};
            // The explicit HDR analysis pass must capture every source frame.
            // Ordinary playback can keep presenting originals while setup runs.
            if(p->opts->hdr_pass) {
                p->vk=svp_vk_new_admitted(p->api.lib,img,resident_mode,p->opts->source,p->opts->fps,&quality);
            } else {
                int prepared=svp_vk_prepare_admitted(&p->vk_preparation,&p->vk,p->api.lib,img,
                    resident_mode,p->opts->source,p->opts->fps,&quality);
                if(prepared==0){
                    if(svp_hold(f,frame,true))return;
                    p->passthrough=PASS_STARTING;
                    mp_pin_in_write(f->ppins[1],frame);return;
                }
                svp_hold_end(p);
            }
            if(p->vk&&p->opts->hdr_pass&&!svp_vk_scene_open(p->vk,p->api.lib,img,&quality,p->opts->hdr_pass,
                p->opts->hdr_plan,p->opts->hdr_cache,p->opts->hdr_key)){
                svp_vk_scene_signal_abort(p->opts->hdr_cache);
                MP_WARN(f,"HDR scene pass unavailable; no scene cache used\n");
                svp_vk_destroy_state(p->vk);p->vk=NULL;
            }
            if (p->vk) MP_INFO(f, "SVP native Vulkan resident path %dx%d %.6f -> %.6f\n",
                               img->w, img->h, p->opts->source, p->opts->fps);
        }
        // Frame mode on the resident route: only sent with the experimental switch on.
        if (p->vk) p->vk->frame_mode = svp_frame_mode_effective(p->opts->frames, p->opts->source, p->opts->fps);
        if (p->vk && svp_vk_feed_admitted(p->vk,img,resident_mode)) {
            p->passthrough = PASS_NONE;
            mp_filter_internal_mark_progress(f); return;
        }
        svp_vk_scene_abort(p->vk);
        if(p->opts->hdr_pass)svp_vk_scene_signal_abort(p->opts->hdr_cache);
        p->vk_disabled = true;
        MP_WARN(f, "SVP native Vulkan path unavailable; using existing transfer/passthrough\n");
    }
    svp_vk_cancel_prepare(&p->vk_preparation);
    if (p->vk && p->vk->previous) {
        // Preserve the last source frame at a transition/failure. Put the
        // new frame back so the existing path can handle it next time.
        svp_vk_scene_abort(p->vk);
        struct mp_image *previous = svp_vk_take_previous(p->vk);
        p->vk_disabled = true;
        mp_pin_out_unread(f->ppins[0], frame);
        mp_pin_in_write(f->ppins[1], MAKE_FRAME(MP_FRAME_VIDEO, previous));
        return;
    }
#endif
#if SVP_MPV_RESIDENT
    // A requested scene pass must never quietly become an unrelated CPU
    // interpolation path. Kotlin will retire it and reopen in single pass.
    if(p->opts->hdr_pass&&!p->vk_disabled){
        svp_vk_scene_signal_abort(p->opts->hdr_cache);
        p->vk_disabled=true;
    }
#endif
    if ((p->engine || p->preparation) && (img->w != p->width || img->h != p->height || !eligible(img))) reset(f);
    if (!p->bypass && p->passthrough == PASS_TIMING && svp_retry_waiting(&p->retry)) {
        mp_pin_in_write(f->ppins[1], frame); return;
    }
    if (!p->bypass && p->api.lib && p->api.enabled() && img->imgfmt == IMGFMT_VULKAN) {
        struct mp_image *sw = download_vulkan(p, img);
        if (sw) {
            // The download owns its software allocation and attributes.
            // Retire the hardware reference only after transfer succeeds.
            mp_frame_unref(&frame);
            frame = MAKE_FRAME(MP_FRAME_VIDEO, sw);
            img = sw;
        }
    }
    if ((p->engine || p->preparation) && !supported(img)) reset(f);
    if (p->bypass || !supported(img) || !p->api.lib || !p->api.enabled()) {
        int reason = p->passthrough;
        if (!p->bypass) reason = !p->api.lib ? PASS_UNAVAILABLE : !supported(img) ? PASS_FORMAT : PASS_NONE;
        if (p->engine || p->preparation) reset(f);
        p->passthrough = reason;
        mp_pin_in_write(f->ppins[1], frame); return;
    }
    if (!p->engine) {
        AVRational src = av_d2q(p->opts->source, 1001000), dst = av_d2q(p->opts->fps, 1001000);
        AmbientSvpConfig cfg = {AMBIENTSVP_ABI, img->w, img->h, src.num, src.den, dst.num, dst.den,
            p->opts->preset, p->opts->backend, p->opts->threads, p->opts->artifacts,
            svp_scene_field(&p->api, p->opts->scene, p->opts->frames, p->opts->sceneblend),
            p->opts->algo, p->opts->block, p->opts->overlap, p->opts->pel, p->opts->search};
        p->width = img->w; p->height = img->h; p->bytes = (size_t)img->w * img->h * 3 / 2;
        int prepared = prepare_cpu(p, &cfg, img);
        if (prepared == 0) {
            if (svp_hold(f, frame, false)) return;
            p->passthrough = PASS_STARTING;
            mp_pin_in_write(f->ppins[1], frame); return;
        }
        svp_hold_end(p);
        const bool legacy_buffer = !p->api.push_fill || !p->api.receive_visit;
        p->buffer = p->engine && legacy_buffer ? malloc(p->bytes) : NULL;
        if (!p->engine || (legacy_buffer && !p->buffer)) {
            reset(f); p->bypass = true; p->passthrough = PASS_UNAVAILABLE;
            MP_WARN(f, "SVP unavailable for this format/device; passing through\n");
            mp_pin_in_write(f->ppins[1], frame); return;
        }
        p->passthrough = PASS_NONE;
        MP_INFO(f, "Open-SVPFlow %dx%d %.6f -> %.6f\n", img->w, img->h, p->opts->source, p->opts->fps);
        // gpumotion=1: the motion search runs on the GPU (it then excludes parallel=1).
        if (p->opts->gpumotion && p->api.set_gpu_motion)
            MP_INFO(f, p->api.set_gpu_motion(p->engine, 1) == 0 ? "SVP GPU motion search on\n"
                : "SVP GPU motion search not possible here; CPU search\n");
        // parallel=1: the motion search runs on its own thread, one pair ahead of synthesis.
        if (p->opts->parallel && p->api.set_parallel)
            MP_INFO(f, p->api.set_parallel(p->engine, 1) == 0 ? "SVP parallel analysis on\n"
                : "SVP parallel analysis not possible here; synchronous\n");
        if ((p->opts->seamless == 2 || p->opts->seamless == 3) && !p->opts->hwresident && p->api.pipe_wrap) {
            p->pipe = p->api.pipe_wrap(&p->engine, svp_pipe_wake, f);
            if (p->pipe) {
                // The worker owns the engine now; this picture is its first input.
                free(p->buffer); p->buffer = NULL;
                MP_INFO(f, "SVP pipelined on its own thread\n");
                warm_begin(p);
                mp_pin_out_unread(f->ppins[0], frame);
                mp_filter_internal_mark_progress(f); return;
            }
            if (!p->engine) { pipe_failed(f); mp_pin_in_write(f->ppins[1], frame); return; }
        }
    }
    {
        // Overload bypass: the engine hands every queued original out before receive() runs
        // dry, so with an empty queue nothing is lost by rebuilding it here.
        AmbientSvpStats stats = {0};
        if (!p->api.stats(p->engine, &stats) && overload_due(f, &stats) && !stats.queued_frames) {
            overload_retry_log(f);
            reset(f);
            p->passthrough = PASS_STARTING;
            mp_pin_out_unread(f->ppins[0], frame);
            mp_filter_internal_mark_progress(f); return;
        }
    }
    int64_t pts = llround(img->pts * 1000000.0);
    push_hints(p, img, pts);
    int r;
    if (p->api.push_fill) r = p->api.push_fill(p->engine, pts, img, fill_input);
    else {
        pack(img, p->buffer);
        r = p->api.push(p->engine, p->buffer, p->bytes, pts);
    }
    if (r == -3) {
        // A PTS gap invalidates history, not compatible shader/device resources.
        AmbientSvpStats stats = {0};
        if (!p->api.stats(p->engine,&stats) && !stats.bypass_reason && !p->api.reset(p->engine)) {
            mp_image_unrefp(&p->reference);
            p->eof = false;
        } else reset(f);
        svp_retry_gap(&p->retry); p->passthrough = PASS_TIMING;
        MP_WARN(f, "SVP timing gap #%d; passing through for %d frames, then retrying\n", p->retry.gaps, p->retry.cooldown);
        mp_pin_in_write(f->ppins[1], frame); return;
    }
    if (r != 0) {
        reset(f); p->bypass = true; p->passthrough = PASS_ERROR;
        MP_WARN(f, "SVP input error %d; passing through until reset\n", r);
        mp_pin_in_write(f->ppins[1], frame); return;
    }
    svp_retry_frame_ok(&p->retry);
    p->passthrough = PASS_NONE;
    mp_image_unrefp(&p->reference); p->reference = img;
    mp_filter_internal_mark_progress(f);
}
static bool command(struct mp_filter *f, struct mp_filter_command *cmd) {
    struct priv *p = f->priv;
    if (cmd->type != MP_FILTER_COMMAND_GET_META) return false;
    struct mp_tags *tags = talloc_zero(NULL, struct mp_tags);
    AmbientSvpStats s = {0}; int pipe_settled = 0;
    if (p->pipe) p->api.pipe_stats(p->pipe, &s, &pipe_settled);
    else if (p->engine) p->api.stats(p->engine, &s);
    bool resident = false;
#if SVP_MPV_RESIDENT
    resident = (p->vk && p->vk->previous && !p->vk_disabled) || p->fel.previous;
#endif
    mp_tags_set_str(tags, "backend", resident || s.backend == 2 ? "vulkan" : s.backend == 1 ? "cpu" : "off");
    mp_tags_set_str(tags, "transport", resident ? "hardware-resident" : "host-i420");
#if SVP_MPV_RESIDENT
    if (p->fel.previous) {
        s.output_frames=p->fel.output_ticks;
        mp_tags_set_str(tags,"fel-scheduled-frames",talloc_asprintf(tags,"%llu",(unsigned long long)p->fel.output_ticks));
    } else if (resident && p->vk) {
        s.output_frames = p->vk->output_frames;
        // No GPU readback to count genuinely novel images. Generated
        // output ticks are exposed separately from novelty statistics.
        mp_tags_set_str(tags, "gpu-generated-frames", talloc_asprintf(tags, "%llu",
            (unsigned long long)p->vk->generated_frames));
        mp_tags_set_str(tags, "gpu-source-ticks", talloc_asprintf(tags, "%llu",
            (unsigned long long)p->vk->source_ticks));
    }
#endif
    /* bypass: engine reason only (1 overload, 2 gate, 3 engine error); passthrough: adapter reason. */
    mp_tags_set_str(tags, "bypass", talloc_asprintf(tags, "%u", p->engine || p->pipe ? s.bypass_reason : 0u));
    mp_tags_set_str(tags, "passthrough", talloc_asprintf(tags, "%d", p->passthrough));
    /* seamless=3: 1 while originals are shown during the warm-up; duration and end of the last one. */
    mp_tags_set_str(tags, "warming", p->warming ? "1" : "0");
    mp_tags_set_str(tags, "warm-ms", talloc_asprintf(tags, "%lld", (long long)p->warm_ms));
    mp_tags_set_str(tags, "warm-end", talloc_asprintf(tags, "%d", p->warm_end));
    /* settled: interpolation runs warm since start/seek. The engine decides on its own budget;
     * the resident path once two output-seconds were generated. 0 for engines without it. */
    int settled = 0;
    if (!p->bypass && p->passthrough == PASS_NONE) {
        if (resident) {
            uint64_t generated = svp_generated_frames(p);
            settled = generated >= p->settle_base && p->opts->fps > 0
                && generated - p->settle_base >= (uint64_t)(2.0 * p->opts->fps);
        } else if (p->pipe) {
            settled = pipe_settled == 1;
        } else if (p->engine && p->api.settled) {
            settled = p->api.settled(p->engine) == 1;
        }
    }
    mp_tags_set_str(tags, "settled", settled ? "1" : "0");
    mp_tags_set_str(tags, "interpolated-frames", talloc_asprintf(tags, "%llu", (unsigned long long)s.interpolated_frames));
    mp_tags_set_str(tags, "output-frames", talloc_asprintf(tags, "%llu", (unsigned long long)s.output_frames));
    mp_tags_set_str(tags, "analysis-us", talloc_asprintf(tags, "%llu", (unsigned long long)s.analysis_us));
    mp_tags_set_str(tags, "synthesis-us", talloc_asprintf(tags, "%llu", (unsigned long long)s.synthesis_us));
    /* Source pictures the engine took since its start/seek: analysis-us per input is the cost
     * of the motion search per source picture (Performance OSD); hopeless as in overload_due. */
    mp_tags_set_str(tags, "input-frames", talloc_asprintf(tags, "%llu", (unsigned long long)s.input_frames));
    mp_tags_set_str(tags, "overload-hopeless", p->overload_hopeless ? "1" : "0");
    if (p->opts->codecmv && p->api.codec_vector_pairs)
        mp_tags_set_str(tags, "codec-vector-pairs", talloc_asprintf(tags, "%llu",
            (unsigned long long)p->api.codec_vector_pairs()));
    *(struct mp_tags **)cmd->res = tags; return true;
}
static const struct mp_filter_info info = {.name = "ambientsvp", .priv_size = sizeof(struct priv),
    .process = process, .reset = seek_reset, .destroy = destroy, .command = command};
static struct mp_filter *create(struct mp_filter *parent, void *options) {
    struct mp_filter *f = mp_filter_create(parent, &info);
    if (!f) { talloc_free(options); return NULL; }
    struct priv *p = f->priv; p->opts = talloc_steal(p, options); svp_load(&p->api);
    p->output_pool = mp_image_pool_new(p);
    p->download_pool = mp_image_pool_new(p);
    p->restart_open = true;
    mp_filter_add_pin(f, MP_PIN_IN, "in"); mp_filter_add_pin(f, MP_PIN_OUT, "out"); return f;
}
#define OPT_BASE_STRUCT struct opts
static const m_option_t options[] = {
    {"fps", OPT_DOUBLE(fps), M_RANGE(5, 120)}, {"source", OPT_DOUBLE(source), M_RANGE(5, 120)},
    {"preset", OPT_INT(preset), M_RANGE(0, 4)}, {"backend", OPT_INT(backend), M_RANGE(0, 2)},
    {"threads", OPT_INT(threads), M_RANGE(0, 8)},
    {"artifacts", OPT_INT(artifacts), M_RANGE(0, 3)},
    {"scene", OPT_INT(scene), M_RANGE(0, 3)},
    {"algo", OPT_INT(algo), M_RANGE(0, 23)},
    {"block", OPT_INT(block), M_RANGE(0, 32)},
    {"overlap", OPT_INT(overlap), M_RANGE(0, 4)},
    {"pel", OPT_INT(pel), M_RANGE(0, 4)},
    {"search", OPT_INT(search), M_RANGE(0, 3)},
    {"hwresident", OPT_INT(hwresident), M_RANGE(0, 1)},
    {"hdr-pass", OPT_INT(hdr_pass), M_RANGE(0, 2)},
    {"seamless", OPT_INT(seamless), M_RANGE(0, 3)},
    {"parallel", OPT_INT(parallel), M_RANGE(0, 1)},
    {"gpumotion", OPT_INT(gpumotion), M_RANGE(0, 1)},
    {"codecmv", OPT_INT(codecmv), M_RANGE(0, 1)},
    {"frames", OPT_INT(frames), M_RANGE(0, 2)},
    {"sceneblend", OPT_INT(sceneblend), M_RANGE(0, 1)},
    {"hdr-plan", OPT_STRING(hdr_plan)}, {"hdr-cache", OPT_STRING(hdr_cache)}, {"hdr-key", OPT_STRING(hdr_key)},
    {0}
};
const struct mp_user_filter_entry vf_ambientsvp = {
    .desc = {.name = "ambientsvp", .description = "Open-SVPFlow motion-compensated interpolation",
        .priv_size = sizeof(struct opts), .priv_defaults = &(const struct opts){.fps = 60, .source = 24}, .options = options},
    .create = create,
};
