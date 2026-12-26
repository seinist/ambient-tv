#!/usr/bin/env python3
"""Idempotently integrate the experimental Android Vulkan hwdec into pinned MPV."""
from pathlib import Path
import sys
import shutil

source = Path(sys.argv[1])
svp = Path(__file__).resolve().parents[1] / "native/ambientsvp"

def insert(path, old, new, marker):
    p = source / path
    text = p.read_text()
    if marker in text:
        if new not in text:
            raise RuntimeError(f"stale SVP integration in {path}")
        return
    if text.count(old) != 1:
        raise RuntimeError(f"unexpected MPV source for {path}: {old[:80]!r}")
    p.write_text(text.replace(old, new, 1))

# Stage the entire private header closure in the actual hwdec directory.
# The build does not search video/filter or video/out for quoted includes.
def stage_hwdec_headers(destination):
    import re
    destination.mkdir(parents=True, exist_ok=True)
    pending = [svp / "adapters" / "svp_mpv_mediacodec.h"]
    shared = svp.parent / "vlc-aar/experimental"
    hdr = destination / "hdr10plus"
    hdr.mkdir(exist_ok=True)
    for name in ("hdr10plus_payload.h", "hdr10plus_spatial_geometry.h"):
        shutil.copyfile(shared / name, hdr / name)
    copied = set()
    while pending:
        header = pending.pop()
        if header.name in copied:
            continue
        shutil.copyfile(header, destination / header.name)
        copied.add(header.name)
        for name in re.findall(r'^\s*#\s*include\s+"([^"]+)"', header.read_text(), re.M):
            if name.startswith(("ambientsvp", "svp_")):
                dependency = svp / "include" / name
                if not dependency.is_file():
                    dependency = svp / "adapters" / name
                if not dependency.is_file():
                    raise RuntimeError(f"Unresolved SVP hwdec header: {name}")
                pending.append(dependency)

stage_hwdec_headers(source / "video/out/hwdec")
if len(sys.argv) > 2 and sys.argv[2] == "--headers-only":
    sys.exit(0)

insert("video/out/gpu/hwdec.h",
       "    enum AVHWDeviceType device_type;",
       "    enum AVHWDeviceType device_type;\n    bool explicit_only; // SVP: never automatically choose experimental interop",
       "bool explicit_only; // SVP")
insert("video/out/gpu/hwdec.c",
       "extern const struct ra_hwdec_driver ra_hwdec_vulkan;",
       "extern const struct ra_hwdec_driver ra_hwdec_vulkan;\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_svp_vulkan;\n#endif",
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_svp_vulkan;")
insert("video/out/gpu/hwdec.c",
       '#include "config.h"',
       '#include "config.h"\n#include <libavutil/version.h> // SVP interop version guard',
       "SVP interop version guard")
insert("video/out/gpu/hwdec.c",
       "#if HAVE_VULKAN\n    &ra_hwdec_vulkan,",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_svp_vulkan,\n#endif\n#if HAVE_VULKAN\n    &ra_hwdec_vulkan,",
       "    &ra_hwdec_mediacodec_svp_vulkan,")
insert("video/out/gpu/hwdec.c",
       "            load_add_hwdec(ctx, devs, ra_hwdec_drivers[n], true);",
       "            if (!ra_hwdec_drivers[n]->explicit_only) // SVP explicit all guard\n"
       "                load_add_hwdec(ctx, devs, ra_hwdec_drivers[n], true);",
       "SVP explicit all guard")
insert("video/out/gpu/hwdec.c",
       "        const struct ra_hwdec_driver *drv = ra_hwdec_drivers[i];\n        for (int j = 0; drv->imgfmts[j]; j++) {",
       "        const struct ra_hwdec_driver *drv = ra_hwdec_drivers[i];\n"
       "        if (drv->explicit_only) continue; // SVP explicit lazy guard\n"
       "        for (int j = 0; drv->imgfmts[j]; j++) {",
       "SVP explicit lazy guard")
# Add the independent YUV driver without invalidating the older RGB patch.
insert("video/out/gpu/hwdec.c",
       "extern const struct ra_hwdec_driver ra_hwdec_vulkan;",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_planes_vulkan;\n#endif\n"
       "extern const struct ra_hwdec_driver ra_hwdec_vulkan;",
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_planes_vulkan;")
insert("video/out/gpu/hwdec.c",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_svp_vulkan,",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_planes_vulkan,\n#endif\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_svp_vulkan,",
       "    &ra_hwdec_mediacodec_planes_vulkan,")
insert("video/out/gpu/hwdec.c",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_planes_vulkan;",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_hdr10plus_vulkan;\n#endif\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_planes_vulkan;",
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_hdr10plus_vulkan;")
insert("video/out/gpu/hwdec.c",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_planes_vulkan,",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_hdr10plus_vulkan,\n#endif\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_planes_vulkan,",
       "    &ra_hwdec_mediacodec_hdr10plus_vulkan,")
insert("video/out/gpu/hwdec.c",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_hdr10plus_vulkan;",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_dovi_vulkan;\n#endif\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_hdr10plus_vulkan;",
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_dovi_vulkan;")
insert("video/out/gpu/hwdec.c",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_hdr10plus_vulkan,",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_dovi_vulkan,\n#endif\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_hdr10plus_vulkan,",
       "    &ra_hwdec_mediacodec_dovi_vulkan,")
# Half-size RGB SVP route for slow GPUs (2x2 averaged in the AHB conversion).
insert("video/out/gpu/hwdec.c",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_dovi_vulkan;",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_svp_half_vulkan;\n#endif\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_dovi_vulkan;",
       "extern const struct ra_hwdec_driver ra_hwdec_mediacodec_svp_half_vulkan;")
insert("video/out/gpu/hwdec.c",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_dovi_vulkan,",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_svp_half_vulkan,\n#endif\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    &ra_hwdec_mediacodec_dovi_vulkan,",
       "    &ra_hwdec_mediacodec_svp_half_vulkan,")
p = source / "video/out/hwdec/hwdec_vulkan.c"
suffix = '\n#if HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n#include "svp_mpv_mediacodec.h"\n#endif\n'
# An explicit exported marker is compiled only with the actual driver.
marker = '\n#if HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n__attribute__((visibility("default"))) const int ambient_mpv_svp_resident = 1;\n#endif\n'
if marker not in p.read_text():
    p.write_text(p.read_text() + marker)
planes_marker = '\n#if HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n__attribute__((visibility("default"))) const int ambient_mpv_planes_resident = 1;\n#endif\n'
if planes_marker not in p.read_text():
    p.write_text(p.read_text() + planes_marker)
dovi_marker = '\n#if HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n__attribute__((visibility("default"))) const int ambient_mpv_dovi_resident = 1;\n#endif\n'
if dovi_marker not in p.read_text():
    p.write_text(p.read_text() + dovi_marker)
if suffix not in p.read_text():
    p.write_text(p.read_text() + suffix)
insert("video/decode/vd_lavc.c", "#include <float.h>",
       '#include "config.h" // SVP decoder guard\n#include <libavutil/version.h>\n#include <float.h>',
       "SVP decoder guard")
# Explicit EL role, never infer from timestamps or decoder order.
insert("video/decode/vd_lavc.c", "    int hwdec_fail_count;",
       "    int hwdec_fail_count;\n    bool ambient_av1_rpu_reported;", "bool ambient_av1_rpu_reported;")
insert("demux/stheader.h", "    bool dv_el_present;     // BL and EL interleaved in this stream (Profile 7)",
       "    bool dv_el_present;     // BL and EL interleaved in this stream (Profile 7)\n"
       "    bool ambient_dovi_el; // independent Dolby enhancement decoder\n"
       "    bool ambient_dovi_separate; // validated independent P7 tracks",
       "bool ambient_dovi_el;")
# A raw split session is enabled only for a demuxer-declared Dolby stream
# group whose two actual configuration records identify compatible P7 roles.
insert("demux/demux_lavf.c",
       "    el_sh->dependent_track = true;\n}\n#endif\n\nstatic void handle_stream_groups",
       """    el_sh->dependent_track = true;
    const AVPacketSideData *bs=av_packet_side_data_get(bl_st->codecpar->coded_side_data,
        bl_st->codecpar->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF);
    const AVPacketSideData *es=av_packet_side_data_get(el_st->codecpar->coded_side_data,
        el_st->codecpar->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF);
    if(bs && es && bs->size>=sizeof(AVDOVIDecoderConfigurationRecord) &&
        es->size>=sizeof(AVDOVIDecoderConfigurationRecord) &&
        bl_st->codecpar->codec_id==AV_CODEC_ID_HEVC && el_st->codecpar->codec_id==AV_CODEC_ID_HEVC){
        const AVDOVIDecoderConfigurationRecord *bc=(const void *)bs->data,*ec=(const void *)es->data;
        if(bc->dv_profile==7 && ec->dv_profile==7 && bc->bl_present_flag && ec->el_present_flag &&
            bc->dv_bl_signal_compatibility_id==6 && ec->dv_bl_signal_compatibility_id==6 &&
            bc->dv_md_compression<=1 && bc->dv_md_compression==ec->dv_md_compression &&
            (bc->rpu_present_flag || ec->rpu_present_flag)){
            bl_sh->codec->ambient_dovi_separate=true;
            el_sh->codec->ambient_dovi_separate=true;
        }
    }
}
#endif

static void handle_stream_groups""", "bl_sh->codec->ambient_dovi_separate=true;")
insert("filters/f_enhancement_pair.c",
       "    p->el_dec = mp_decoder_wrapper_create(f, el_sh);",
       "    el_sh->codec->ambient_dovi_el = true;\n"
       "    p->el_dec = mp_decoder_wrapper_create(f, el_sh);",
       "el_sh->codec->ambient_dovi_el = true;")
insert("video/decode/vd_lavc.c",
       "static AVBufferRef *hwdec_create_dev(struct mp_filter *vd,",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "AVBufferRef *mp_svp_mediacodec_decoder_device(AVBufferRef *,bool,bool);\n"
       "#endif\nstatic AVBufferRef *hwdec_create_dev(struct mp_filter *vd,",
       "AVBufferRef *mp_svp_mediacodec_decoder_device(")
insert("video/decode/vd_lavc.c",
       "        if (hw_ctx && hw_ctx->av_device_ref)\n            return av_buffer_ref(hw_ctx->av_device_ref);",
       "        if (hw_ctx && hw_ctx->av_device_ref) {\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "            return mp_svp_mediacodec_decoder_device(hw_ctx->av_device_ref,ctx->codec->ambient_dovi_el,ctx->codec->ambient_dovi_separate);\n"
       "#else\n            return av_buffer_ref(hw_ctx->av_device_ref);\n#endif\n        }",
       "mp_svp_mediacodec_decoder_device(hw_ctx->av_device_ref")
insert("video/decode/vd_lavc.c",
       "static void init_avctx(struct mp_filter *vd);",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "int mp_svp_mediacodec_guard_options(AVBufferRef *,AVCodecContext *);\n"
       "#endif\nstatic void init_avctx(struct mp_filter *vd);",
       "int mp_svp_mediacodec_guard_options(")
insert("video/decode/vd_lavc.c",
       "    mp_set_avopts(vd->log, avctx, lavc_param->avopts);",
       """    // Ambient MediaCodec-private routing options are intentionally unavailable
    // after fallback to a normal software or Vulkan decoder. Keep diagnostics
    // for invalid values, unknown generic options and missing MediaCodec options.
    for (char **kv = lavc_param->avopts; kv && kv[0]; kv += 2) {
        const char *key = kv[0];
        bool mc_private = !strcmp(key, "hw_min_height") ||
            !strcmp(key, "h264_sw_max_height") || !strcmp(key, "dolbyvision") ||
            !strcmp(key, "source_primaries") || !strcmp(key, "source_trc") ||
            !strcmp(key, "source_colorspace");
        if (mc_private && !strstr(lavc_codec->name, "_mediacodec") &&
            !av_opt_find(avctx, key, NULL, 0, AV_OPT_SEARCH_CHILDREN))
            continue;
        mp_set_avopts(vd->log, avctx, (char *[]){kv[0], kv[1], NULL});
    }
"""
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    if (mp_svp_mediacodec_guard_options(ctx->hwdec_dev,avctx)<0) {\n"
       '        MP_ERR(vd, "Ambient raw HDR decoder option mismatch\\n");\n'
       "        goto error;\n    }\n#endif",
       "Ambient raw HDR decoder option mismatch")
insert("video/decode/vd_lavc.c",
       "static int decode_frame(struct mp_filter *vd)",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "int mp_svp_mediacodec_convert(AVBufferRef *,AVCodecContext *,AVFrame *,AVRational);\n"
       "bool mp_svp_mediacodec_weave_incomplete(AVBufferRef *);\n"
       "#endif\nstatic int decode_frame(struct mp_filter *vd)",
       "int mp_svp_mediacodec_convert(")
insert("video/decode/vd_lavc.c",
       "    if (ret < 0) {\n        if (ret == AVERROR_EOF) {",
       "    if (ret < 0) {\n        if (ret == AVERROR_EOF) {\n"
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "            if (mp_svp_mediacodec_weave_incomplete(ctx->hwdec_dev)) {\n"
       '                MP_WARN(vd, "Incomplete Vulkan field pair at EOF; decoder fallback\\n");\n'
       "                ctx->hwdec_failed = true;\n"
       "                return AVERROR_INVALIDDATA;\n"
       "            }\n"
       "#endif",
       "Incomplete Vulkan field pair at EOF")
insert("video/decode/vd_lavc.c",
       "    struct mp_image *mpi = mp_image_from_av_frame(ctx->pic);",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    int ambient_import=mp_svp_mediacodec_convert(ctx->hwdec_dev,avctx,ctx->pic,ctx->codec_timebase);\n"
       "    if (ambient_import==4) { av_frame_unref(ctx->pic); return 0; }\n"
       "    if (ambient_import<0) {\n"
       '        MP_WARN(vd, "SVP MediaCodec Vulkan import failed; falling back to another decoder\\n");\n'
       "        av_frame_unref(ctx->pic);\n"
       "        ctx->hwdec_failed = true;\n"
       "        return AVERROR_EXTERNAL;\n"
       "    }\n#endif\n"
       "    struct mp_image *mpi = mp_image_from_av_frame(ctx->pic);",
       "SVP MediaCodec Vulkan import failed")
insert("video/decode/vd_lavc.c",
       "    if (mpi->imgfmt == IMGFMT_CUDA && !mpi->planes[0]) {",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    mpi->ambient_mc_el=ambient_import==2;\n"
       "    mpi->ambient_mc_fel=ambient_import==3;\n"
       "    mpi->ambient_mc_split=(ambient_import==2 || ambient_import==3) && ctx->codec->ambient_dovi_separate;\n"
       "    if (ambient_import>0 && avctx->codec_id==AV_CODEC_ID_AV1 && mpi->dovi && !ctx->ambient_av1_rpu_reported) {\n"
       "        ctx->ambient_av1_rpu_reported=true; MP_INFO(vd, \"Ambient P10 raw AV1 RPU mapped\\n\");\n"
       "    }\n"
       "    if (mpi->ambient_mc_fel && !mpi->ambient_mc_split && (!mpi->dovi || mpi->params.repr.sys!=PL_COLOR_SYSTEM_DOLBYVISION)) {\n"
       "        talloc_free(mpi); av_frame_unref(ctx->pic); ctx->hwdec_failed=true; return AVERROR_EXTERNAL;\n"
       "    }\n#endif\n"
       "    if (mpi->imgfmt == IMGFMT_CUDA && !mpi->planes[0]) {",
       "mpi->ambient_mc_fel=ambient_import==3;")
insert("video/out/vulkan/context.c",
       "    const char *opt_extensions[] = {",
       "    const char *opt_extensions[] = {\n#ifdef __ANDROID__\n"
       '        "VK_ANDROID_external_memory_android_hardware_buffer", // SVP external memory\n'
       '        "VK_EXT_queue_family_foreign",\n'
       '        "VK_KHR_external_semaphore_fd",\n#endif',
       "SVP external memory")
insert("video/out/vulkan/context.c",
       "        .uniformAndStorageBuffer16BitAccess = true,",
       "        .uniformAndStorageBuffer16BitAccess = true,\n#ifdef __ANDROID__\n"
       "        .samplerYcbcrConversion = true, // SVP optional Android sampling\n#endif",
       "SVP optional Android sampling")
insert("video/out/vulkan/context.c",
       "            .shaderInt16 = true,",
       "            .shaderInt16 = true,\n#ifdef __ANDROID__\n"
       "            .shaderStorageImageExtendedFormats = true, // SVP optional raw YUV storage\n#endif",
       "SVP optional raw YUV storage")

# The FFmpeg frames ref does not own libplacebo's VkDevice. Register the
# actual renderer and retire its asynchronous setup before freeing the GPU.
insert("video/out/vulkan/context.c",
       '#include "context.h"',
       '#include "context.h"\n#include <libavutil/version.h>\n'
       '#if LIBAVUTIL_VERSION_MAJOR == 61\n'
       'void mp_ambient_svp_vk_owner_register(VkDevice device);\n'
       'void mp_ambient_svp_vk_owner_retire(VkDevice device);\n#endif',
       "void mp_ambient_svp_vk_owner_register(")
insert("video/out/vulkan/context.c",
       "    vk->gpu = vk->vulkan->gpu;",
       "    // SVP preparation owner registration\n"
       "#if LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    mp_ambient_svp_vk_owner_register(vk->vulkan->device);\n#endif\n"
       "    vk->gpu = vk->vulkan->gpu;",
       "SVP preparation owner registration")
insert("video/out/vulkan/context.c",
       "    if (ctx->ra) {\n        pl_gpu_finish(vk->gpu);",
       "    // SVP preparation owner retirement before any renderer destruction\n"
       "#if LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    if (vk->vulkan) mp_ambient_svp_vk_owner_retire(vk->vulkan->device);\n#endif\n"
       "    if (ctx->ra) {\n        pl_gpu_finish(vk->gpu);",
       "SVP preparation owner retirement")

# Observe the real video queue independently of the audio/playback clock.
insert("player/command.c",
       "static int mp_property_avsync(void *ctx, struct m_property *prop,",
       """static int ambient_video_frames(void *ctx, struct m_property *prop, int action, void *arg)
{
    MPContext *mpctx = ctx;
    return m_property_int64_ro(action, arg, mpctx->shown_vframes);
}
static int ambient_video_pts(void *ctx, struct m_property *prop, int action, void *arg)
{
    MPContext *mpctx = ctx;
    if (mpctx->video_pts == MP_NOPTS_VALUE)
        return M_PROPERTY_UNAVAILABLE;
    return m_property_double_ro(action, arg, mpctx->video_pts);
}
static int mp_property_avsync(void *ctx, struct m_property *prop,""",
       "static int ambient_video_frames(")
insert("player/command.c",
       '    {"avsync", mp_property_avsync},',
       '    {"ambient-video-frames", ambient_video_frames},\n'
       '    {"ambient-video-pts", ambient_video_pts},\n'
       '    {"avsync", mp_property_avsync},',
       '"ambient-video-frames"')

insert("video/decode/vd_lavc.c", "static void reset_avctx(struct mp_filter *vd)",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "void mp_svp_mediacodec_weave_reset(AVBufferRef *);\n"
       "#endif\nstatic void reset_avctx(struct mp_filter *vd)",
       "void mp_svp_mediacodec_weave_reset(")
insert("video/decode/vd_lavc.c",
       "    if (ctx->avctx && avcodec_is_open(ctx->avctx))\n        avcodec_flush_buffers(ctx->avctx);",
       "#if HAVE_VULKAN && HAVE_ANDROID_MEDIA_NDK && LIBAVUTIL_VERSION_MAJOR == 61\n"
       "    mp_svp_mediacodec_weave_reset(ctx->hwdec_dev);\n"
       "#endif\n    if (ctx->avctx && avcodec_is_open(ctx->avctx))\n        avcodec_flush_buffers(ctx->avctx);",
       "mp_svp_mediacodec_weave_reset(ctx->hwdec_dev)")

# Type-3 private transport is staged alongside the decoder and renderer.
for name in ("ambient_dovi_tpb_wire.h", "ambient_dovi_tpb_reference.h"):
    shutil.copyfile(svp.parent / "ambientmpv" / name, source / "video" / name)
insert("video/mp_image.c", "#include \"mp_image.h\"",
       "#include \"mp_image.h\"\n#ifdef PL_AMBIENT_TPB_TAG\n#include \"ambient_dovi_tpb_wire.h\"\n#endif",
       '"ambient_dovi_tpb_wire.h"')
insert("video/mp_image.c", "            pl_map_avdovi_metadata(&dst->params.color, &dst->params.repr,\n                                   (void *)dst->dovi->data, metadata);",
       "            pl_map_avdovi_metadata(&dst->params.color, &dst->params.repr,\n                                   (void *)dst->dovi->data, metadata);\n#ifdef PL_AMBIENT_TPB_TAG\n            // The decoder appends only a frame-owned, exact-PTS snapshot.\n            // Keep the legacy mapping intact as a fallback for invalid tails.\n            if (src->format == AV_PIX_FMT_VULKAN &&\n                sd->size >= sizeof(*metadata) + sizeof(struct ambient_tpb_wire) &&\n                av_dovi_get_header(metadata)->ext_mapping_idc_0_4 == 5 &&\n                av_dovi_get_header(metadata)->disable_residual_flag) {\n                struct ambient_tpb_wire wire;\n                memcpy(&wire, sd->data + sd->size - sizeof(wire), sizeof(wire));\n                if (ambient_tpb_wire_valid(&wire)) {\n                    struct pl_dovi_metadata *pl = (void *) dst->dovi->data;\n                    memcpy(pl->ambient_tpb.low, wire.low, sizeof(wire.low));\n                    memcpy(pl->ambient_tpb.high, wire.high, sizeof(wire.high));\n                    for (int c = 0; c < 3; c++) {\n                        struct pl_ambient_tpb_channel *ch = &pl->ambient_tpb.channel[c];\n                        memcpy(ch->knots, wire.channel[c].knots, sizeof(ch->knots));\n                        memcpy(ch->degree, wire.channel[c].degree, sizeof(ch->degree));\n                        ch->count = wire.channel[c].count;\n                        memcpy(ch->coef, wire.channel[c].coef, sizeof(ch->coef));\n                    }\n                    pl->ambient_tpb.tag = PL_AMBIENT_TPB_TAG;\n                }\n            }\n#endif",
       "pl->ambient_tpb.tag = PL_AMBIENT_TPB_TAG;")
