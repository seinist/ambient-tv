/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifdef HAVE_CONFIG_H
#include "config.h"
#endif
#include <vlc_common.h>
#include <vlc_configuration.h>
#include <vlc_plugin.h>
#include <vlc_filter.h>
#include <vlc_picture.h>
#include <math.h>
#include "ambientsvp_loader.h"
#include "svp_frame_mode.h"
#include "svp_retry.h"
#include "svp_planes.h"
#ifdef __ANDROID__
#include "svp_vlc_android.h"
#endif

static int Open(filter_t *filter);
vlc_module_begin()
    set_description(N_("Open-SVPFlow motion-compensated interpolation"))
    set_shortname("Open-SVPFlow")
    set_subcategory(SUBCAT_VIDEO_VFILTER)
    add_shortcut("ambientsvp")
    add_bool("ambientsvp-hwresident", false, N_("Experimental Android GPU-resident transport"), NULL)
    add_integer_with_range("ambientsvp-hdr-pass", 0, 0, 2, N_("HDR scene pass (0 off, 1 capture, 2 replay)"), NULL)
    add_string("ambientsvp-hdr-plan", NULL, N_("HDR scene plan"), NULL)
    add_string("ambientsvp-hdr-cache", NULL, N_("HDR scene cache"), NULL)
    add_string("ambientsvp-hdr-key", NULL, N_("HDR source SHA256"), NULL)
    add_float_with_range("ambientsvp-fps", 60., 5., 120., N_("Target frame rate"), NULL)
    add_integer_with_range("ambientsvp-preset", 0, 0, 4, N_("Quality preset"), NULL)
    add_integer_with_range("ambientsvp-backend", 0, 0, 2, N_("Compute backend"), NULL)
    add_integer_with_range("ambientsvp-threads", 0, 0, 8, N_("SVP threads"), NULL)
    add_integer_with_range("ambientsvp-artifacts", 0, 0, 3, N_("SVP artifacts"), NULL)
    add_integer_with_range("ambientsvp-scene", 0, 0, 3, N_("SVP scene"), NULL)
    add_integer_with_range("ambientsvp-algo", 0, 0, 23, N_("SVP algo"), NULL)
    add_integer_with_range("ambientsvp-block", 0, 0, 32, N_("SVP block"), NULL)
    add_integer_with_range("ambientsvp-overlap", 0, 0, 4, N_("SVP overlap"), NULL)
    add_integer_with_range("ambientsvp-pel", 0, 0, 4, N_("SVP pel"), NULL)
    add_integer_with_range("ambientsvp-search", 0, 0, 3, N_("SVP search"), NULL)
    add_bool("ambientsvp-parallel", false, N_("Motion search on its own thread"), NULL)
    add_bool("ambientsvp-gpumotion", false, N_("Motion search on the GPU"), NULL)
    add_integer_with_range("ambientsvp-frames", 0, 0, 2, N_("SVP frame mode (0 uniform, 1 1m, 2 2m)"), NULL)
    add_bool("ambientsvp-sceneblend", false, N_("Blend pictures at scene cuts"), NULL)

    set_callback_video_filter(Open)
vlc_module_end()

typedef struct {
    SvpApi api; AmbientSvp *engine; AmbientSvpConfig config;
    AmbientSvpPrepare *preparation;
    uint8_t *buffer; size_t bytes; bool bypass;
    bool parallel, gpu_motion;
    picture_t *reference;
    bool measure_rate;
    int rate_samples;
    int timing_resets;
    /* Cool-down after repeated timing gaps; kept across VLC's frequent flushes. */
    SvpRetry retry;
    vlc_tick_t rate_origin, rate_last;
} filter_sys_t;
// Lossless I420/NV12 packing; retain decoder padding/crop and output format.
static bool Transfer(picture_t *pic, uint8_t *data, int w, int h, bool pack) {
    const bool nv12 = pic->format.i_chroma == VLC_CODEC_NV12;
    if (!data || (!nv12 && pic->format.i_chroma != VLC_CODEC_I420)
        || w <= 0 || h <= 0 || pic->i_planes < (nv12 ? 2 : 3)
        || (pic->format.i_x_offset | pic->format.i_y_offset) & 1
        || pic->format.i_visible_width != (unsigned)w
        || pic->format.i_visible_height != (unsigned)h)
        return false;
    // Validate all plane windows before writing any pixels.
    for (int plane = 0; plane < (nv12 ? 2 : 3); plane++) {
        int shift = plane != 0;
        size_t factor = nv12 && shift ? 2 : 1;
        size_t x = (pic->format.i_x_offset >> shift) * factor;
        size_t y = pic->format.i_y_offset >> shift;
        if (!pic->p[plane].p_pixels || pic->p[plane].i_pitch <= 0 || pic->p[plane].i_lines <= 0
            || !svp_window_fits(pic->p[plane].i_pitch, pic->p[plane].i_lines,
                x, y, (w >> shift) * factor, h >> shift))
            return false;
    }
    for (int plane = 0, offset = 0; plane < 3; plane++) {
        int shift = plane != 0, pw = w >> shift, ph = h >> shift;
        int ox = pic->format.i_x_offset >> shift;
        int oy = pic->format.i_y_offset >> shift;
        ptrdiff_t pitch = pic->p[plane].i_pitch;
        if (nv12 && plane == 1) {
            uint8_t *u = data + offset, *v = u + pw*ph;
            if (!pack && svp_join_uv_tight(pic->p[1].p_pixels + (ptrdiff_t)oy*pitch + 2*ox,
                                           pitch, u, v, pw, ph))
                break;
            for (int y = 0; y < ph; y++) {
                uint8_t *uv = pic->p[1].p_pixels + (ptrdiff_t)(y+oy)*pitch + 2*ox;
                if (pack) svp_split_uv(u + y*pw, v + y*pw, uv, pw);
                else svp_join_uv(uv, u + y*pw, v + y*pw, pw);
            }
            break;
        }
        uint8_t *pixels = pic->p[plane].p_pixels + (ptrdiff_t)oy*pitch + ox;
        if (pack) svp_copy_plane(data + offset, pw, pixels, pitch, pw, ph);
        else svp_copy_plane(pixels, pitch, data + offset, pw, pw, ph);
        offset += pw*ph;
    }
    return true;
}
typedef struct {
    picture_t *picture;
    int w, h;
    bool filled;
} SvpFillContext;
static int FillInput(void *context, uint8_t *dst, size_t len) {
    SvpFillContext *src = context;
    if (len != (size_t)src->w * src->h * 3 / 2) return -1;
    return Transfer(src->picture, dst, src->w, src->h, true) ? 0 : -1;
}
static int PushPicture(filter_sys_t *s, picture_t *pic) {
    const int w = s->config.width, h = s->config.height;
    int64_t pts = US_FROM_VLC_TICK(pic->date);
    if (s->api.push_fill) {
        SvpFillContext context = {pic, w, h, false};
        return s->api.push_fill(s->engine, pts, &context, FillInput);
    }
    if (!Transfer(pic, s->buffer, w, h, true)) return -1;
    return s->api.push(s->engine, s->buffer, s->bytes, pts);
}
static void DropEngine(filter_t *f) {
    filter_sys_t *s = f->p_sys;
    svp_cancel_preparation(&s->api, &s->preparation);
    if (s->engine) s->api.destroy(s->engine);
    s->engine = NULL;
    if (s->reference) picture_Release(s->reference);
    s->reference = NULL;
}
static void Flush(filter_t *f) {
    filter_sys_t *s = f->p_sys;
    // VLC also flushes on dropped/late pictures and clock changes. Keep the
    // measured source rate and warm Vulkan pipelines: rebuilding either on
    // every flush creates a latency -> flush -> pipeline compilation loop.
    // Overload/error is sticky for this filter instance, including seeks.
    if (!s->api.enabled() || s->bypass)
        svp_cancel_preparation(&s->api, &s->preparation);
    else if (s->preparation && s->api.prepare_start_warm) {
        if (s->api.prepare_discontinuity) s->api.prepare_discontinuity(s->preparation);
        else svp_cancel_preparation(&s->api, &s->preparation);
    }
    if (s->engine) {
        AmbientSvpStats stats = {0};
        if (s->api.stats(s->engine, &stats) || stats.bypass_reason == 1 || stats.bypass_reason == 3)
            s->bypass = true;
        if (!s->api.enabled() || s->bypass || s->api.reset(s->engine)) DropEngine(f);
    }
    if (s->reference) picture_Release(s->reference);
    s->reference = NULL;
    s->rate_samples = 0; s->rate_origin = s->rate_last = VLC_TICK_INVALID;
    s->timing_resets = 0;
}
static void Close(filter_t *f) {
    filter_sys_t *s = f->p_sys; DropEngine(f); free(s->buffer);
    if (s->api.lib) dlclose(s->api.lib);
}
static void VisitOutput(void *context, const uint8_t *data, size_t len) {
    SvpFillContext *dst = context;
    if (!data || len != (size_t)dst->w * dst->h * 3 / 2) return;
    // Transfer only reads data in the unpack direction.
    dst->filled = Transfer(dst->picture, (uint8_t *)data, dst->w, dst->h, false);
}
static picture_t *Drain(filter_t *f, bool eof) {
    filter_sys_t *s = f->p_sys; picture_t *head = NULL, **tail = &head;
    if (!s->engine || !s->reference) return NULL;
    for (int n = 0; n < 60; n++) {
        if (s->api.ready) {
            int ready = s->api.ready(s->engine, eof);
            if (ready <= 0) {
                if (ready < 0) s->api.bypass(s->engine, 3);
                break;
            }
        }
        int64_t pts;
        picture_t *out = filter_NewPicture(f);
        if (!out) { s->api.bypass(s->engine, 3); break; }
        SvpFillContext context = {out, s->config.width, s->config.height, false};
        int r = s->api.receive_visit
            ? s->api.receive_visit(s->engine, &context, VisitOutput, &pts, eof)
            : s->api.receive(s->engine, s->buffer, s->bytes, &pts, eof);
        if (r <= 0) {
            picture_Release(out);
            if (r < 0) s->api.bypass(s->engine, 3);
            break;
        }
        if (!s->api.receive_visit) VisitOutput(&context, s->buffer, s->bytes);
        if (!context.filled) {
            picture_Release(out);
            s->api.bypass(s->engine, 3);
            break;
        }
        picture_CopyProperties(out, s->reference);
        out->date = VLC_TICK_FROM_US(pts);
        *tail = out; tail = &out->p_next;
    }
    return head;
}
static picture_t *Filter(filter_t *f, picture_t *pic) {
    filter_sys_t *s = f->p_sys;
    if (!pic) {
        svp_cancel_preparation(&s->api, &s->preparation);
        return Drain(f, true);
    }
    if (!s->api.enabled() || s->bypass || !pic->b_progressive || pic->date == VLC_TICK_INVALID) {
        DropEngine(f);
        return pic;
    }
    if (svp_retry_waiting(&s->retry)) return pic;
    if (!s->engine) {
        // Android MediaCodec may omit frame_rate in fmt_in (0/0). Measure
        // twelve consistent source PTS intervals; pass through during probing.
        // Do not guess 24 fps or smooth variable-rate/discontinuous sources.
        if (!s->config.source_num || !s->config.source_den) {
            vlc_tick_t delta = pic->date - s->rate_last;
            vlc_tick_t average = s->rate_samples ? (s->rate_last-s->rate_origin)/s->rate_samples : delta;
            if (s->rate_last == VLC_TICK_INVALID || delta <= 0 || delta > VLC_TICK_FROM_MS(200)
                || llabs(delta-average) > __MAX(VLC_TICK_FROM_MS(3),average/10)) {
                s->rate_origin=pic->date; s->rate_samples=0;
            } else if (++s->rate_samples >= 12) {
                uint64_t duration=US_FROM_VLC_TICK(pic->date-s->rate_origin);
                vlc_ureduce(&s->config.source_num,&s->config.source_den,
                    (uint64_t)s->rate_samples*1000000,duration,1000000);
                static const unsigned rates[][2]={{24000,1001},{24,1},{25,1},{30000,1001},{30,1},{50,1},{60000,1001},{60,1},{120000,1001},{120,1}};
                double fps=(double)s->config.source_num/s->config.source_den;
                for (size_t i=0;i<ARRAY_SIZE(rates);i++) if (fabs(fps-(double)rates[i][0]/rates[i][1])<fps*0.0005) {
                    s->config.source_num=rates[i][0]; s->config.source_den=rates[i][1]; break;
                }
            }
            s->rate_last=pic->date;
            return pic;
        }
        // Open() can only apply this check to a declared rate. A measured
        // source at or above the target is an ordinary passthrough, not an
        // unavailable engine: never start (GPU) preparation for it.
        if (s->measure_rate && (uint64_t)s->config.source_num * s->config.target_den
                >= (uint64_t)s->config.target_num * s->config.source_den) {
            s->bypass = true;
            msg_Dbg(f, "SVP measured source %u/%u >= target %u/%u; passing through",
                s->config.source_num, s->config.source_den, s->config.target_num, s->config.target_den);
            return pic;
        }
        SvpFillContext warm = {pic, s->config.width, s->config.height, false};
        int prepared = svp_prepare_engine(&s->api, &s->config, &s->preparation, &s->engine,
            US_FROM_VLC_TICK(pic->date), &warm, FillInput);
        if (prepared == 0) return pic;
        if (!s->engine) { s->bypass = true; msg_Warn(f, "SVP unavailable; passing through"); return pic; }
        // Optional engine modes (older engines lack them and keep the synchronous CPU search).
        // The GPU search excludes the parallel CPU search, so it is tried first.
        if (s->gpu_motion && s->api.set_gpu_motion)
            msg_Info(f, s->api.set_gpu_motion(s->engine, 1) == 0 ? "SVP GPU motion search on"
                : "SVP GPU motion search not possible here; CPU search");
        if (s->parallel && s->api.set_parallel)
            msg_Info(f, s->api.set_parallel(s->engine, 1) == 0 ? "SVP parallel analysis on"
                : "SVP parallel analysis not possible here; synchronous");
        msg_Info(f, "Open-SVPFlow %ux%u %u/%u -> %u/%u", s->config.width, s->config.height,
            s->config.source_num, s->config.source_den, s->config.target_num, s->config.target_den);
    }
    int r = PushPicture(s, pic);
    if (r == -3 && s->timing_resets++ < 5) {
        // The vout can skip source pictures while the first Vulkan pipelines
        // compile. Reset temporal history but retain compiled GPU resources.
        msg_Dbg(f,"SVP timing reset %d, input delta %lld us",s->timing_resets,
            (long long)(s->reference ? US_FROM_VLC_TICK(pic->date-s->reference->date) : 0));
        if (!s->api.reset(s->engine)) r=PushPicture(s, pic);
    }
    if (r == -3) {
        // Still discontinuous after the quick resets: pass through for a cool-down, then retry.
        DropEngine(f); svp_retry_gap(&s->retry); s->timing_resets = 0;
        msg_Warn(f, "SVP timing gap #%d; passing through for %d pictures, then retrying", s->retry.gaps, s->retry.cooldown);
        return pic;
    }
    if (r != 0) {
        DropEngine(f); s->bypass = true;
        msg_Warn(f, "SVP error %d; passing through for this instance", r); return pic;
    }
    svp_retry_frame_ok(&s->retry);
    if (s->reference) picture_Release(s->reference);
    s->reference = pic;
    return Drain(f, false);
}
static const struct vlc_filter_operations ops = {.filter_video = Filter, .flush = Flush, .close = Close};
static int Open(filter_t *f) {
    const video_format_t *v = &f->fmt_in.video;
#ifdef __ANDROID__
    if (v->i_chroma == VLC_CODEC_ANDROID_OPAQUE) {
        static const char *const resident_options[]={"fps","hwresident","preset","block","overlap","pel","search","artifacts","scene","algo","hdr-pass","hdr-plan","hdr-cache","hdr-key","frames",NULL};
        config_ChainParse(f,"ambientsvp-",resident_options,f->p_cfg);
        return svp_android_open(f);
    }
#endif
    // No high-bit-depth/HDR conversion just to enable an optional effect.
    if ((v->i_chroma != VLC_CODEC_I420 && v->i_chroma != VLC_CODEC_NV12)
        || f->fmt_out.video.i_chroma != v->i_chroma
        || v->i_visible_width < 32 || v->i_visible_width > 3840
        || v->i_visible_height < 32 || v->i_visible_height > 2160
        || (v->i_visible_width | v->i_visible_height | v->i_x_offset | v->i_y_offset) & 1
        || v->transfer == TRANSFER_FUNC_SMPTE_ST2084 || v->transfer == TRANSFER_FUNC_HLG) return VLC_EGENERIC;
    filter_sys_t *s = vlc_obj_calloc(VLC_OBJECT(f), 1, sizeof(*s));
    if (!s) return VLC_ENOMEM;
    f->p_sys = s;
    s->measure_rate = !v->i_frame_rate || !v->i_frame_rate_base;
    s->rate_last = s->rate_origin = VLC_TICK_INVALID;
    static const char *const options[] = {"fps", "preset", "backend", "threads", "artifacts", "scene", "algo", "block", "overlap", "pel", "search", "parallel", "gpumotion", "frames", "sceneblend", NULL};
    config_ChainParse(f, "ambientsvp-", options, f->p_cfg);
    s->parallel = var_InheritBool(f, "ambientsvp-parallel");
    s->gpu_motion = var_InheritBool(f, "ambientsvp-gpumotion");
    s->config = (AmbientSvpConfig){AMBIENTSVP_ABI, v->i_visible_width, v->i_visible_height, v->i_frame_rate, v->i_frame_rate_base,
        llround(var_InheritFloat(f, "ambientsvp-fps")*1000.), 1000, var_InheritInteger(f, "ambientsvp-preset"),
        var_InheritInteger(f, "ambientsvp-backend"), var_InheritInteger(f, "ambientsvp-threads"), var_InheritInteger(f, "ambientsvp-artifacts"), var_InheritInteger(f, "ambientsvp-scene"), var_InheritInteger(f, "ambientsvp-algo"), var_InheritInteger(f, "ambientsvp-block"), var_InheritInteger(f, "ambientsvp-overlap"), var_InheritInteger(f, "ambientsvp-pel"), var_InheritInteger(f, "ambientsvp-search")};
    if ((!s->measure_rate && (uint64_t)s->config.source_num * s->config.target_den >= (uint64_t)s->config.target_num * s->config.source_den)
        || !svp_load(&s->api)) { msg_Dbg(f,"SVP source >= target or library unavailable"); return VLC_EGENERIC; }
    /* Frame mode / scene blend only where the engine knows them (copying path). */
    s->config.scene = svp_scene_field(&s->api, (int)s->config.scene, (int)var_InheritInteger(f, "ambientsvp-frames"),
        var_InheritBool(f, "ambientsvp-sceneblend"));
    s->bytes = (size_t)s->config.width * s->config.height * 3 / 2;
    if (!s->api.push_fill || !s->api.receive_visit) {
        s->buffer = malloc(s->bytes);
        if (!s->buffer) { dlclose(s->api.lib); return VLC_ENOMEM; }
    }
    f->fmt_out.video.i_frame_rate = s->config.target_num;
    f->fmt_out.video.i_frame_rate_base = s->config.target_den;
    f->ops = &ops; return VLC_SUCCESS;
}
