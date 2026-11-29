#!/usr/bin/env python3
"""Stage opt-in HEVC and AV1 Dolby metadata extraction on pinned FFmpeg.

The HEVC decoder runs hevc_mp4toannexb; AV1 uses the pinned CBS parser.
Extract RPU before hardware submission; never send Dolby NALs or OBUs.
"""
from pathlib import Path
import shutil
import sys

root = Path(__file__).resolve().parents[1]
lavc = Path(sys.argv[1]) / "libavcodec"
shutil.copyfile(root / "native/vlc-aar/experimental/dovi_rpu_au.h",
                lavc / "ambient_mpv_dovi_au.h")
shutil.copyfile(root / "native/ambientmpv/ambient_mpv_dovi_mc.h",
                lavc / "ambient_mpv_dovi_mc.h")
shutil.copyfile(root / "native/ambientmpv/ambient_mpv_hdr10plus_mc.h",
                lavc / "ambient_mpv_hdr10plus_mc.h")
# The endpoint syntax is specified in US10701399B2 Annex A 2.4.2.
# Only normalized, contiguous interpolation curves are admitted. Convert
# them to the existing polynomial ABI instead of inventing a shader mode.
shutil.copyfile(root / "native/ambientmpv/ambient_dovi_linear.h",
                lavc / "ambient_dovi_linear.h")
rpudec = lavc / "dovi_rpudec.c"
d = rpudec.read_text()
if "Ambient endpoint inverse mapping" not in d:
    def stage(old, new):
        global d
        if d.count(old) != 1:
            raise SystemExit("Dolby linear mapping anchor mismatch: " + old[:80])
        d = d.replace(old, new, 1)
    stage('#include "dovi_rpu.h"',
          '#include "dovi_rpu.h"\n#include "ambient_dovi_linear.h" // Ambient endpoint inverse mapping')
    stage("            AVDOVIReshapingCurve *curve = &mapping->curves[c];\n            for (int i = 0; i < curve->num_pivots - 1; i++) {",
          """            AVDOVIReshapingCurve *curve = &mapping->curves[c];
            uint64_t endpoints[AV_DOVI_MAX_PIECES + 1] = {0};
            bool linear_curve = false;
            double float_endpoint = 0.0;
            for (int i = 0; i < curve->num_pivots - 1; i++) {""")
    stage("""                        if (linear_interp_flag) {
                            /* lack of documentation/samples */
                            avpriv_request_sample(s->logctx, "Dolby Vision "
                                                  "linear interpolation");
                            ff_dovi_ctx_unref(s);
                            return AVERROR_PATCHWELCOME;
                        }""",
          """                        if (linear_interp_flag) {
                            // The published syntax delta-codes successive endpoints.
                            // Mixed endpoint/polynomial curves have no unambiguous
                            // shared endpoint contract here. Reject them.
                            if (hdr->vdr_rpu_normalized_idc != 1 ||
                                (i && !linear_curve)) {
                                ff_dovi_ctx_unref(s);
                                return AVERROR_PATCHWELCOME;
                            }
                            linear_curve = true;
                            const uint64_t unit = UINT64_C(1) << hdr->coef_log2_denom;
                            int n = i == curve->num_pivots - 2 ? 2 : 1;
                            for (int j = 0; j < n; j++) {
                                int k = i + j;
                                uint64_t delta;
                                if (hdr->coef_data_type == RPU_COEFF_FLOAT) {
                                    union { uint32_t bits; float value; } f;
                                    if (get_bits_left(gb) < 32) {
                                        ff_dovi_ctx_unref(s);
                                        return AVERROR_INVALIDDATA;
                                    }
                                    f.bits = get_bits_long(gb, 32);
                                    if (!ambient_dovi_linear_float_endpoint(&float_endpoint, f.value,
                                        hdr->coef_log2_denom, &endpoints[k])) {
                                        ff_dovi_ctx_unref(s);
                                        return AVERROR_INVALIDDATA;
                                    }
                                    continue;
                                } else {
                                    // Normalized, nonnegative deltas cannot have
                                    // an integer portion. Reject before shifting.
                                    if (get_bits_left(gb) < 1 || get_ue_golomb_long(gb) != 0 ||
                                        get_bits_left(gb) < hdr->coef_log2_denom) {
                                        ff_dovi_ctx_unref(s);
                                        return AVERROR_INVALIDDATA;
                                    }
                                    delta = get_bits_long(gb, hdr->coef_log2_denom);
                                }
                                uint64_t prev = k ? endpoints[k-1] : 0;
                                if (get_bits_left(gb) < 0 || delta >= unit || prev >= unit - delta) {
                                    ff_dovi_ctx_unref(s);
                                    return AVERROR_INVALIDDATA;
                                }
                                endpoints[k] = prev + delta;
                            }
                            if (i == curve->num_pivots - 2) {
                                uint32_t max_code = (1u << hdr->bl_bit_depth) - 1;
                                for (int k = 0; k <= i; k++)
                                    if (!ambient_dovi_linear_coeff(curve->pivots[k], curve->pivots[k+1],
                                        max_code, endpoints[k], endpoints[k+1],
                                        hdr->coef_log2_denom, curve->poly_coef[k])) {
                                        ff_dovi_ctx_unref(s);
                                        return AVERROR_INVALIDDATA;
                                    }
                            }
                            break;
                        }""")
    stage("                    for (int k = 0; k <= curve->poly_order[i]; k++)",
          "                    if (linear_curve) { ff_dovi_ctx_unref(s); return AVERROR_PATCHWELCOME; }\n                    for (int k = 0; k <= curve->poly_order[i]; k++)")
    stage("                    int mmr_order_minus1 = get_bits(gb, 2);",
          "                    if (linear_curve) { ff_dovi_ctx_unref(s); return AVERROR_PATCHWELCOME; }\n                    int mmr_order_minus1 = get_bits(gb, 2);")
    rpudec.write_text(d)

shutil.copyfile(root / "native/ambientmpv/ambient_mc_woven_contract.h",
                lavc / "ambient_mc_woven_contract.h")
p = lavc / "mediacodecdec.c"
s = p.read_text()
if "Ambient raw Dolby bridge" in s:
    raise SystemExit("Expected restored pinned decoder patch series")
def replace(old, new):
    global s
    if s.count(old) != 1:
        raise SystemExit("Dolby MediaCodec anchor mismatch: " + old[:100])
    s = s.replace(old, new, 1)
replace('#include "mediacodecdec_common.h"',
        '#include "mediacodecdec_common.h"\n#include "ambient_mpv_dovi_mc.h" // Ambient raw Dolby bridge\n#include "ambient_mc_woven_contract.h"')
replace("    AVPacket buffered_pkt;", """    AVPacket buffered_pkt;
    int ambient_raw_dovi, ambient_raw_hdrplus, ambient_raw_el, ambient_raw_split;
    char *ambient_field_reference;
    int ambient_woven_fields;
    unsigned woven_width, woven_height;
    bool woven_certified;
    struct ambient_woven_queue woven;
    struct ambient_mc_dovi dovi_bridge;""")
replace("    ff_mediacodec_dec_close(avctx, s->ctx);",
        "    ambient_mc_dovi_close(&s->dovi_bridge);\n    ff_mediacodec_dec_close(avctx, s->ctx);")
# MediaCodec exposes only an opaque hardware format. Preserve the actual
# coded format and chroma position from the HEVC parameter sets, especially
# for a virtual enhancement stream with no container pixel-format metadata.
replace("        avctx->profile = sps->ptl.general_ptl.profile_idc;",
        """        MediaCodecH264DecContext *raw = avctx->priv_data;
        if (raw->ambient_raw_dovi || raw->ambient_raw_hdrplus || raw->ambient_raw_el) {
            if (sps->chroma_format_idc != 1 || sps->bit_depth != 10 ||
                sps->bit_depth_chroma != 10) {
                ret = AVERROR_INVALIDDATA;
                goto done;
            }
            avctx->sw_pix_fmt = sps->pix_fmt;
            const H2645VUI *vui = &sps->vui.common;
            avctx->color_range = vui->video_signal_type_present_flag &&
                vui->video_full_range_flag ? AVCOL_RANGE_JPEG : AVCOL_RANGE_MPEG;
            if (vui->colour_description_present_flag) {
                avctx->color_primaries = vui->colour_primaries;
                avctx->color_trc = vui->transfer_characteristics;
                avctx->colorspace = vui->matrix_coeffs;
            }
            avctx->chroma_sample_location = vui->chroma_loc_info_present_flag ?
                vui->chroma_location : AVCHROMA_LOC_LEFT;
        }
        avctx->profile = sps->ptl.general_ptl.profile_idc;""")
replace("    if (s->use_ndk_codec < 0)", """    if (s->ambient_raw_el && (avctx->codec_id != AV_CODEC_ID_HEVC || s->dolbyvision ||
        s->ambient_raw_dovi || s->ambient_raw_hdrplus)) return AVERROR_INVALIDDATA;
    if (s->ambient_raw_split) {
        if (s->dolbyvision || s->ambient_raw_hdrplus ||
            !(s->ambient_raw_dovi || s->ambient_raw_el) ||
            ambient_mc_dovi_split_init(&s->dovi_bridge,avctx)<0)
            return AVERROR_INVALIDDATA;
    } else if (s->ambient_raw_dovi || s->ambient_raw_hdrplus) {
        if (s->dolbyvision || (s->ambient_raw_dovi && s->ambient_raw_hdrplus) ||
            (s->ambient_raw_dovi ? ambient_mc_dovi_init(&s->dovi_bridge, avctx) :
                ambient_mc_hdr10plus_init(&s->dovi_bridge, avctx)) < 0)
            return AVERROR_INVALIDDATA;
    }
    if (s->use_ndk_codec < 0)""")
# The actual selected codec, not the requested codec name, must match a
# reviewed firmware/geometry tuple before any coded field metadata is used.
replace("    sdk_int = ff_Build_SDK_INT(avctx);",
        """    if (s->ambient_woven_fields) {
        char fingerprint[256];
        if (avctx->codec_id != AV_CODEC_ID_MPEG2VIDEO ||
            s->ambient_field_reference || s->ambient_raw_dovi ||
            s->ambient_raw_hdrplus || s->ambient_raw_el || s->ambient_raw_split ||
            !s->ctx->surface || !ambient_woven_fingerprint(fingerprint) ||
            !ambient_woven_match(fingerprint,s->ctx->codec_name,avctx->width,avctx->height)) {
            ret = AVERROR_INVALIDDATA;
            goto done;
        }
        s->woven_certified = true;
        s->woven_width = avctx->width;
        s->woven_height = avctx->height;
    }
    sdk_int = ff_Build_SDK_INT(avctx);""")
replace("static int mediacodec_receive_frame(AVCodecContext *avctx, AVFrame *frame)",
        """static int ambient_mc_receive(AVCodecContext *avctx, MediaCodecH264DecContext *s,
                              AVFrame *frame, bool wait)
{
    int rc = ambient_mc_dovi_receive(&s->dovi_bridge,avctx,s->ctx,frame,wait);
    if (rc < 0 || !s->woven_certified) return rc;
    bool top;
    if (frame->width <= 0 || frame->height <= 0 ||
        (unsigned)frame->width != s->woven_width || (unsigned)frame->height != s->woven_height ||
        frame->format != AV_PIX_FMT_MEDIACODEC ||
        !ambient_woven_queue_take(&s->woven,frame->pts,&top)) {
        s->dovi_bridge.failed = true;
        av_frame_unref(frame);
        return AVERROR_INVALIDDATA;
    }
    frame->flags |= AV_FRAME_FLAG_INTERLACED;
    if (top) frame->flags |= AV_FRAME_FLAG_TOP_FIELD_FIRST;
    else frame->flags &= ~AV_FRAME_FLAG_TOP_FIELD_FIRST;
    return rc;
}

static int mediacodec_receive_frame(AVCodecContext *avctx, AVFrame *frame)""")
# MediaCodec must consume a complete edited access unit at a time.
# Partial submission would reuse the same metadata PTS with an incomplete
# picture; treat it as a decoder failure rather than continue silently.
replace("            if (ret >= 0) {\n                s->buffered_pkt.size -= ret;",
        """            if (ret >= 0) {
                if ((s->ambient_raw_dovi || s->ambient_raw_hdrplus || s->ambient_raw_el || s->ambient_woven_fields) &&
                    ret != s->buffered_pkt.size) {
                    s->dovi_bridge.failed = true;
                    av_packet_unref(&s->buffered_pkt);
                    return AVERROR_INVALIDDATA;
                }
                s->buffered_pkt.size -= ret;""")
# Wrap all output paths including drain; an exact association is mandatory.
s = s.replace("ff_mediacodec_dec_receive(avctx, s->ctx, frame, false)",
              "ambient_mc_receive(avctx, s, frame, false)")
s = s.replace("ff_mediacodec_dec_receive(avctx, s->ctx, frame, true)",
              "ambient_mc_receive(avctx, s, frame, true)")
replace("        ret = ff_decode_get_packet(avctx, &s->buffered_pkt);",
        """        bool ambient_prepared=ambient_mc_dovi_take_av1_batch(&s->dovi_bridge,&s->buffered_pkt);
        ret = ambient_prepared?0:ff_decode_get_packet(avctx, &s->buffered_pkt);
        if (ret >= 0 && s->woven_certified) {
            AVPacket *pkt = &s->buffered_pkt;
            bool top;
            if (ambient_mc_packet_configuration_changed(pkt) ||
                !ambient_woven_mpeg2_picture(pkt->data,pkt->size,&top) ||
                pkt->pts < 0 || avctx->pkt_timebase.num <= 0 || avctx->pkt_timebase.den <= 0 ||
                av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q) < 0 ||
                av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q) > INT64_MAX/1000 ||
                av_rescale_q(av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q),
                    AV_TIME_BASE_Q,avctx->pkt_timebase)!=pkt->pts ||
                !ambient_woven_queue_put(&s->woven,pkt->pts,top)) {
                s->dovi_bridge.failed = true;
                av_packet_unref(pkt);
                return AVERROR_INVALIDDATA;
            }
        }
        if (ret >= 0 && s->ambient_raw_el && ambient_mc_packet_configuration_changed(&s->buffered_pkt)) {
            s->dovi_bridge.failed = true;
            av_packet_unref(&s->buffered_pkt);
            return AVERROR_INVALIDDATA;
        }
        if (ret >= 0 && !ambient_prepared && (s->ambient_raw_dovi || s->ambient_raw_hdrplus || s->ambient_raw_split)) {
            ret = (s->ambient_raw_dovi || s->ambient_raw_split) ? ambient_mc_dovi_packet(&s->dovi_bridge, avctx, &s->buffered_pkt) :
                ambient_mc_hdr10plus_packet(&s->dovi_bridge, avctx, &s->buffered_pkt);
            if (ret < 0) {
                s->dovi_bridge.failed = true;
                av_packet_unref(&s->buffered_pkt);
                return ret;
            }
        }""")
replace("    ff_mediacodec_dec_flush(avctx, s->ctx);",
        "    ambient_mc_dovi_flush(&s->dovi_bridge);\n    memset(&s->woven,0,sizeof(s->woven));\n    ff_mediacodec_dec_flush(avctx, s->ctx);")
replace('static const AVOption ff_mediacodec_vdec_options[] = {',
        '''static const AVOption ff_mediacodec_vdec_options[] = {
    { "ambient_woven_fields", "Qualified native MPEG-2 woven surface contract",
      OFFSET(ambient_woven_fields), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },
    { "ambient_field_reference", "Isolated woven-field audit reference (not a device capability)",
      OFFSET(ambient_field_reference), AV_OPT_TYPE_STRING, {.str = NULL}, 0, 0, VD },
    { "ambient_raw_dovi", "Experimental HEVC/AV1 decoder with exact RPU side data",
      OFFSET(ambient_raw_dovi), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },
    { "ambient_raw_hdrplus", "Experimental HEVC HDR10+ raw decoder with exact SEI side data",
      OFFSET(ambient_raw_hdrplus), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },
    { "ambient_raw_split", "Experimental independent Profile 7 track metadata",
      OFFSET(ambient_raw_split), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },
    { "ambient_raw_el", "Experimental raw HEVC enhancement-layer decoder",
      OFFSET(ambient_raw_el), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },''')
p.write_text(s)
