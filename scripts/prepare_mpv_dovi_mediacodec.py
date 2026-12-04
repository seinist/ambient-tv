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
for name in ("ambient_dovi_tpb_wire.h", "ambient_dovi_tpb_reference.h"):
    shutil.copyfile(root / "native/ambientmpv" / name, lavc / name)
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
    # Unknown RPU types are a no-op in the pinned parser. Strict consumers
    # must not silently reuse the previous Type-2 metadata after such a unit.
    stage('        av_log(s->logctx, AV_LOG_WARNING, "Unrecognized RPU type "',
          '        if (err_recognition & AV_EF_EXPLODE) {\n            ff_dovi_ctx_unref(s);\n            return AVERROR_PATCHWELCOME;\n        }\n        av_log(s->logctx, AV_LOG_WARNING, "Unrecognized RPU type "')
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
# The stock HEVC parser discards pic_struct 3/4; retain them separately
# without changing its public behavior for other callers. The private parser
# flag is set only by the qualified AHB route on its own parser context.
def patch_field_source(path, edits):
    src = path.read_text()
    for old, new in edits:
        if src.count(old) != 1:
            raise SystemExit("Woven parser anchor mismatch: " + str(path) + ": " + old[:80])
        src = src.replace(old, new, 1)
    path.write_text(src)

patch_field_source(lavc / "h264_parser.c", [
    ('#include "parser.h"', '#include "parser.h"\n#include "ambient_mc_woven_contract.h"'),
    ('            if (sps->timing_info_present_flag) {',
     '''            if (s->flags & AMBIENT_WOVEN_PARSER_FLAG) {
                if (p->picture_structure == PICT_FRAME) {
                    if (!sps->pic_struct_present_flag || !p->sei.picture_timing.present ||
                        (p->sei.picture_timing.pic_struct != H264_SEI_PIC_STRUCT_TOP_BOTTOM &&
                         p->sei.picture_timing.pic_struct != H264_SEI_PIC_STRUCT_BOTTOM_TOP))
                        s->field_order=AV_FIELD_UNKNOWN;
                } else {
                    bool top=p->picture_structure==PICT_TOP_FIELD;
                    s->field_order=top?AV_FIELD_TT:AV_FIELD_BB;
                    if (sps->pic_struct_present_flag && (!p->sei.picture_timing.present ||
                        p->sei.picture_timing.pic_struct!=(top?H264_SEI_PIC_STRUCT_TOP_FIELD:H264_SEI_PIC_STRUCT_BOTTOM_FIELD)))
                        s->field_order=AV_FIELD_UNKNOWN;
                }
                if (get_bits_left(&nal.gb)<0) s->field_order=AV_FIELD_UNKNOWN;
            }
            if (sps->timing_info_present_flag) {'''),
    ('            ff_h264_decode_seq_parameter_set(&nal.gb, avctx, &p->ps, 0);',
     '''            ret = ff_h264_decode_seq_parameter_set(&nal.gb, avctx, &p->ps, 0);
            if ((s->flags & AMBIENT_WOVEN_PARSER_FLAG) && ret < 0)
                goto fail;'''),
    ('            ff_h264_decode_picture_parameter_set(&nal.gb, avctx, &p->ps,\n                                                 nal.size_bits);',
     '''            ret = ff_h264_decode_picture_parameter_set(&nal.gb, avctx, &p->ps, nal.size_bits);
            if ((s->flags & AMBIENT_WOVEN_PARSER_FLAG) && ret < 0)
                goto fail;'''),
    ('            ff_h264_sei_decode(&p->sei, &nal.gb, &p->ps, avctx);',
     '''            ret = ff_h264_sei_decode(&p->sei, &nal.gb, &p->ps, avctx);
            if ((s->flags & AMBIENT_WOVEN_PARSER_FLAG) && ret < 0)
                goto fail;'''),
    ('    parse_nal_units(s, avctx, buf, buf_size);',
     '''    int ambient_parse_result = parse_nal_units(s, avctx, buf, buf_size);
    if ((s->flags & AMBIENT_WOVEN_PARSER_FLAG) && ambient_parse_result < 0)
        s->field_order = AV_FIELD_UNKNOWN;'''),
])
patch_field_source(lavc / "hevc/sei.h", [
    ('    int picture_struct;', '    int picture_struct;\n    int ambient_woven_timing;'),
    ('    sei->timecode.present = 0;',
     '    sei->picture_timing.ambient_woven_timing = 0;\n    sei->timecode.present = 0;'),
])
patch_field_source(lavc / "hevc/sei.c", [
    ('    if (sps->vui.frame_field_info_present_flag) {\n        int pic_struct = get_bits(gb, 4);',
     '''    if (sps->vui.frame_field_info_present_flag) {
        if (get_bits_left(gb) < 7)
            return AVERROR_INVALIDDATA;
        int pic_struct = get_bits(gb, 4);
        // Peek at source_scan_type and duplicate_flag without changing the
        // ordinary parser's bit position. Only explicit interlaced sources.
        int scan_duplicate = show_bits(gb, 3);
        if (h->ambient_woven_timing)
            h->ambient_woven_timing = -1;
        else
            h->ambient_woven_timing =
                ((pic_struct == 3 || pic_struct == 4 || (pic_struct>=9 && pic_struct<=12)) &&
                 !scan_duplicate) ? pic_struct : -1;'''),
])
patch_field_source(lavc / "hevc/parser.c", [
    ('#include "libavcodec/parser.h"', '#include "libavcodec/parser.h"\n#include "libavcodec/ambient_mc_woven_contract.h"'),
    ('    return 1; /* no need to evaluate the rest */',
     '''    if (s->flags & AMBIENT_WOVEN_PARSER_FLAG) {
        int timing = sei->picture_timing.ambient_woven_timing;
        s->field_order = AV_FIELD_UNKNOWN;
        s->picture_structure = AV_PICTURE_STRUCTURE_UNKNOWN;
        if (first_slice_in_pic_flag && sps == ps->sps_list[sei->active_seq_parameter_set_id] &&
            get_bits_left(gb) >= 0) {
            if (!sps->vui.field_seq_flag && (timing == 3 || timing == 4)) {
                s->picture_structure = AV_PICTURE_STRUCTURE_FRAME;
                s->field_order = timing == 3 ? AV_FIELD_TT : AV_FIELD_BB;
                s->repeat_pict = 1;
            } else if (sps->vui.field_seq_flag && timing >=9 && timing<=12) {
                bool top=timing==9 || timing==11;
                s->picture_structure=top?AV_PICTURE_STRUCTURE_TOP_FIELD:AV_PICTURE_STRUCTURE_BOTTOM_FIELD;
                s->field_order=top?AV_FIELD_TT:AV_FIELD_BB;
                // Private parser context only: preserve explicit pairing direction.
                s->repeat_pict=timing;
            }
        }
    }
    return 1; /* no need to evaluate the rest */'''),
    ('            ff_hevc_decode_nal_vps(gb, avctx, ps);',
     '''            ret = ff_hevc_decode_nal_vps(gb, avctx, ps);
            if ((s->flags & AMBIENT_WOVEN_PARSER_FLAG) && ret < 0)
                return ret;'''),
    ('            ff_hevc_decode_nal_sps(gb, avctx, ps, nal->nuh_layer_id, 1);',
     '''            ret = ff_hevc_decode_nal_sps(gb, avctx, ps, nal->nuh_layer_id, 1);
            if ((s->flags & AMBIENT_WOVEN_PARSER_FLAG) && ret < 0)
                return ret;'''),
    ('            ff_hevc_decode_nal_pps(gb, avctx, ps);',
     '''            ret = ff_hevc_decode_nal_pps(gb, avctx, ps);
            if ((s->flags & AMBIENT_WOVEN_PARSER_FLAG) && ret < 0)
                return ret;'''),
    ('            ff_hevc_decode_nal_sei(gb, avctx, sei, ps, nal->type);',
     '''            ret = ff_hevc_decode_nal_sei(gb, avctx, sei, ps, nal->type);
            if ((s->flags & AMBIENT_WOVEN_PARSER_FLAG) && ret < 0)
                return ret;'''),
    ('    if (!is_dummy_buf)\n        parse_nal_units(s, buf, buf_size, avctx);',
     '''    if (!is_dummy_buf) {
        int ambient_parse_result = parse_nal_units(s, buf, buf_size, avctx);
        if ((s->flags & AMBIENT_WOVEN_PARSER_FLAG) && ambient_parse_result != 1)
            s->field_order = AV_FIELD_UNKNOWN;
    }'''),
])
shutil.copyfile(root / "native/ambientmpv/ambient_mc_woven_cbs.h",
                lavc / "ambient_mc_woven_cbs.h")
configure = lavc.parent / "configure"
patch_field_source(configure, [
    ('h264_mediacodec_decoder_select="h264_mp4toannexb_bsf h264_parser"',
     'h264_mediacodec_decoder_select="h264_mp4toannexb_bsf h264_parser cbs_h264"'),
    ('hevc_mediacodec_decoder_select="hevc_mp4toannexb_bsf hevc_parser"',
     'hevc_mediacodec_decoder_select="hevc_mp4toannexb_bsf hevc_parser cbs_h265"'),
])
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
        '#include "mediacodecdec_common.h"\n#include "ambient_mpv_dovi_mc.h" // Ambient raw Dolby bridge\n#include "ambient_mc_woven_contract.h"\n#include "ambient_mc_woven_cbs.h"')
replace("    AVPacket buffered_pkt;", """    AVPacket buffered_pkt;
    int ambient_raw_dovi, ambient_raw_hdrplus, ambient_raw_el, ambient_raw_split, ambient_tpb_experimental;
    char *ambient_field_reference;
    int ambient_woven_fields, ambient_woven_audit_height;
    unsigned woven_width, woven_height, woven_field_pts;
    struct ambient_woven_pair woven_pair;
    bool woven_certified;
    struct ambient_woven_queue woven;
    AVCodecParserContext *woven_parser;
    CodedBitstreamContext *woven_cbs;
    AVCodecContext *woven_parse_ctx;
    struct ambient_mc_dovi dovi_bridge;""")
replace("    ff_mediacodec_dec_close(avctx, s->ctx);",
        "    av_parser_close(s->woven_parser);\n    ff_cbs_close(&s->woven_cbs);\n    avcodec_free_context(&s->woven_parse_ctx);\n    ambient_mc_dovi_close(&s->dovi_bridge);\n    ff_mediacodec_dec_close(avctx, s->ctx);")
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
        } else if (sps->chroma_format_idc == 1 && sps->bit_depth == sps->bit_depth_chroma &&
                   (sps->bit_depth == 8 || sps->bit_depth == 10)) {
            // Ordinary 4:2:0: the opaque surface still has a coded format. The
            // Vulkan AHB import needs it, and an absent chroma location means
            // left siting (H.265 E.3.1), not "unknown".
            if (avctx->sw_pix_fmt == AV_PIX_FMT_NONE)
                avctx->sw_pix_fmt = sps->pix_fmt;
            if (avctx->chroma_sample_location == AVCHROMA_LOC_UNSPECIFIED)
                avctx->chroma_sample_location = sps->vui.common.chroma_loc_info_present_flag ?
                    sps->vui.common.chroma_location : AVCHROMA_LOC_LEFT;
        }
        avctx->profile = sps->ptl.general_ptl.profile_idc;""")
# H.264 has no raw dynamic-HDR path, but the same 4:2:0 coded format and
# default left chroma siting are needed for the Vulkan AHB import of SDR video.
replace("        avctx->profile = ff_h264_get_profile(sps);",
        """        if (sps->chroma_format_idc == 1 && sps->bit_depth_luma == sps->bit_depth_chroma &&
            (sps->bit_depth_luma == 8 || sps->bit_depth_luma == 10)) {
            if (avctx->sw_pix_fmt == AV_PIX_FMT_NONE)
                avctx->sw_pix_fmt = sps->bit_depth_luma == 10 ? AV_PIX_FMT_YUV420P10 : AV_PIX_FMT_YUV420P;
            if (avctx->chroma_sample_location == AVCHROMA_LOC_UNSPECIFIED)
                avctx->chroma_sample_location = sps->vui.chroma_loc_info_present_flag ?
                    sps->vui.chroma_location : AVCHROMA_LOC_LEFT;
        }
        avctx->profile = ff_h264_get_profile(sps);""")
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
        """    s->dovi_bridge.tpb_experimental = s->ambient_tpb_experimental && s->ambient_raw_dovi;
    if (s->ambient_woven_fields) {
        char fingerprint[256];
        const struct ambient_woven_device *qualification=NULL;\n        bool half_audit=s->ambient_woven_fields==2 && s->ambient_field_reference &&\n            s->ambient_woven_audit_height>=32 && s->ambient_woven_audit_height<=2160 &&\n            !(s->ambient_woven_audit_height&3) &&\n            (avctx->height==s->ambient_woven_audit_height || avctx->height==s->ambient_woven_audit_height/2);
        if ((avctx->codec_id != AV_CODEC_ID_MPEG2VIDEO && avctx->codec_id != AV_CODEC_ID_H264 &&\n             avctx->codec_id != AV_CODEC_ID_HEVC) ||
            (!half_audit && (s->ambient_field_reference || s->ambient_woven_fields!=1)) || s->ambient_raw_dovi ||
            s->ambient_raw_hdrplus || s->ambient_raw_el || s->ambient_raw_split ||
            !s->ctx->surface || !ambient_woven_fingerprint(fingerprint) ||
            (!half_audit && !(qualification=ambient_woven_lookup(fingerprint,s->ctx->codec_name,avcodec_get_name(avctx->codec_id),avctx->width,avctx->height)))) {
            ret = AVERROR_INVALIDDATA;
            goto done;
        }
        if (avctx->codec_id != AV_CODEC_ID_MPEG2VIDEO) {
            s->woven_parser = av_parser_init(avctx->codec_id);
            s->woven_parse_ctx = avcodec_alloc_context3(NULL);
            if (!s->woven_parser || !s->woven_parse_ctx) {
                ret = AVERROR(ENOMEM);
                goto done;
            }
            if (ff_cbs_init(&s->woven_cbs,avctx->codec_id,avctx)<0) {
                ret=AVERROR_INVALIDDATA;
                goto done;
            }
            s->woven_parse_ctx->codec_id = avctx->codec_id;
            s->woven_parse_ctx->pkt_timebase = avctx->pkt_timebase;
            s->woven_parser->flags |= PARSER_FLAG_COMPLETE_FRAMES | AMBIENT_WOVEN_PARSER_FLAG;
        }
        s->woven_certified = true;
        s->woven_width = avctx->width;
        s->woven_height = half_audit ? s->ambient_woven_audit_height : qualification->output_height ? qualification->output_height : avctx->height;
        s->woven_field_pts = half_audit ? 3 : qualification->field_output_pts;
    }
    if (s->ambient_field_reference && s->ctx->surface) {
        char fingerprint[256];
        const char *name=s->ctx->codec_name;
        // Never qualify a MIME-name fallback when the component cannot be identified.
        if (name && (strncmp(name,"OMX.",4)==0 || strncmp(name,"c2.",3)==0) &&
            ambient_woven_fingerprint(fingerprint))
            av_log(avctx,AV_LOG_INFO,"Ambient woven audit identity: %s|%s|%s|%dx%d\\n",
                fingerprint,name,avcodec_get_name(avctx->codec_id),avctx->width,avctx->height);
    }
    sdk_int = ff_Build_SDK_INT(avctx);""")
replace("static int mediacodec_receive_frame(AVCodecContext *avctx, AVFrame *frame)",
        """static bool ambient_mc_woven_picture(AVCodecContext *avctx, MediaCodecH264DecContext *s,
                                      const AVPacket *pkt, struct ambient_woven_field *info)
{
    if (avctx->codec_id == AV_CODEC_ID_MPEG2VIDEO)
        return ambient_woven_mpeg2_info(pkt->data,pkt->size,info);
    struct ambient_woven_identity identity={0};
    if (!s->woven_parser || !s->woven_parse_ctx ||
        !ambient_woven_cbs_picture(s->woven_cbs,pkt,avctx->codec_id==AV_CODEC_ID_HEVC,&identity))
        return false;
    AVCodecParserContext *parser=s->woven_parser;
    parser->field_order=AV_FIELD_UNKNOWN;
    parser->picture_structure=AV_PICTURE_STRUCTURE_UNKNOWN;
    parser->repeat_pict=-1;
    uint8_t *out=NULL;
    int size=0;
    int used=av_parser_parse2(parser,s->woven_parse_ctx,&out,&size,pkt->data,pkt->size,
                              pkt->pts,pkt->dts,pkt->pos);
    bool hevc=avctx->codec_id==AV_CODEC_ID_HEVC;
    if (used!=pkt->size || size!=pkt->size || !out ||
        parser->format!=AV_PIX_FMT_YUV420P || parser->width!=(int)s->woven_width ||
        parser->height<=0 ||
        (uint64_t)parser->height*(hevc && identity.field?2:1)!=s->woven_height ||
        (parser->field_order!=AV_FIELD_TT && parser->field_order!=AV_FIELD_BB))
        return false;
    bool top=parser->field_order==AV_FIELD_TT;
    if (identity.field) {
        if (parser->picture_structure!=(top?AV_PICTURE_STRUCTURE_TOP_FIELD:AV_PICTURE_STRUCTURE_BOTTOM_FIELD) ||
            (!hevc && (identity.bottom==top || parser->repeat_pict!=0)) ||
            (hevc && (parser->repeat_pict<9 || parser->repeat_pict>12)))return false;
    } else if (parser->picture_structure!=AV_PICTURE_STRUCTURE_FRAME || parser->repeat_pict!=1)return false;
    *info=(struct ambient_woven_field){.codec=hevc?AMBIENT_WOVEN_HEVC:AMBIENT_WOVEN_AVC,
        .field=identity.field,.top=top,.reference=identity.reference,.idr=identity.idr,
        .reset=identity.reset,.config=identity.config,.frame_num=identity.frame_num,.pps=identity.pps,
        .timing=hevc && identity.field?parser->repeat_pict:0,.poc=parser->output_picture_number};
    return true;
}

static int ambient_mc_receive(AVCodecContext *avctx, MediaCodecH264DecContext *s,
                              AVFrame *frame, bool wait)
{
    int rc = ambient_mc_dovi_receive(&s->dovi_bridge,avctx,s->ctx,frame,wait);
    if (rc < 0 || !s->woven_certified) return rc;
    struct ambient_woven_picture picture={0};
    if (frame->width <= 0 || frame->height <= 0 ||
        (unsigned)frame->width != s->woven_width || (uint64_t)frame->height*(s->woven_field_pts==3?2:1) != s->woven_height ||
        frame->format != AV_PIX_FMT_MEDIACODEC ||
        !ambient_woven_queue_take_info(&s->woven,frame->pts,&picture) ||
        (s->woven_field_pts==3 && (!picture.phase ||
          av_dict_set_int(&frame->metadata,"ambient.weave.phase",picture.phase,0)<0 ||
          av_dict_set_int(&frame->metadata,"ambient.weave.pair",picture.pair_pts,0)<0))) {
        s->dovi_bridge.failed = true;
        av_frame_unref(frame);
        return AVERROR_INVALIDDATA;
    }
    frame->flags |= AV_FRAME_FLAG_INTERLACED;
    if (picture.top_first) frame->flags |= AV_FRAME_FLAG_TOP_FIELD_FIRST;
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
            struct ambient_woven_field info={0};
            if (ambient_mc_packet_configuration_changed(pkt) ||
                !ambient_mc_woven_picture(avctx,s,pkt,&info) ||
                pkt->pts < 0 || avctx->pkt_timebase.num <= 0 || avctx->pkt_timebase.den <= 0 ||
                av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q) < 0 ||
                av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q) > INT64_MAX/1000 ||
                av_rescale_q(av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q),
                    AV_TIME_BASE_Q,avctx->pkt_timebase)!=pkt->pts ||
                (info.pts=pkt->pts,ambient_woven_pair_submit(&s->woven_pair,&s->woven,&info,s->woven_field_pts)<0)) {
                s->dovi_bridge.failed = true;
                av_packet_unref(pkt);
                return AVERROR_INVALIDDATA;
            }
        }
        if (ret == AVERROR_EOF && s->woven_certified && s->woven_pair.pending) {
            s->dovi_bridge.failed=true;
            return AVERROR_INVALIDDATA;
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
        "    ambient_mc_dovi_flush(&s->dovi_bridge);\n    memset(&s->woven,0,sizeof(s->woven));\n    memset(&s->woven_pair,0,sizeof(s->woven_pair));\n    if (s->woven_cbs) ff_cbs_flush(s->woven_cbs);\n    if (s->woven_parser) {\n        av_parser_close(s->woven_parser);\n        s->woven_parser=av_parser_init(avctx->codec_id);\n        if (s->woven_parser) s->woven_parser->flags |= PARSER_FLAG_COMPLETE_FRAMES | AMBIENT_WOVEN_PARSER_FLAG;\n    }\n    ff_mediacodec_dec_flush(avctx, s->ctx);")
replace('static const AVOption ff_mediacodec_vdec_options[] = {',
        '''static const AVOption ff_mediacodec_vdec_options[] = {
    { "ambient_woven_fields", "Qualified native frame-coded woven surface contract",
      OFFSET(ambient_woven_fields), AV_OPT_TYPE_INT, {.i64 = 0}, 0, 2, VD },
    { "ambient_woven_audit_height", "Isolated separate-field reference full height",
      OFFSET(ambient_woven_audit_height), AV_OPT_TYPE_INT, {.i64 = 0}, 0, 2160, VD },
    { "ambient_field_reference", "Isolated woven-field audit reference (not a device capability)",
      OFFSET(ambient_field_reference), AV_OPT_TYPE_STRING, {.str = NULL}, 0, 0, VD },
    { "ambient_tpb_experimental", "Experimental common-envelope Type-3 binary16 reconstruction",
      OFFSET(ambient_tpb_experimental), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },
    { "ambient_raw_dovi", "Experimental HEVC/AV1 decoder with exact RPU side data",
      OFFSET(ambient_raw_dovi), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },
    { "ambient_raw_hdrplus", "Experimental HEVC HDR10+ raw decoder with exact SEI side data",
      OFFSET(ambient_raw_hdrplus), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },
    { "ambient_raw_split", "Experimental independent Profile 7 track metadata",
      OFFSET(ambient_raw_split), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },
    { "ambient_raw_el", "Experimental raw HEVC enhancement-layer decoder",
      OFFSET(ambient_raw_el), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },''')
p.write_text(s)
