#!/usr/bin/env python3
"""Stage the opt-in P8.1 BL-only MediaCodec decoder path on pinned FFmpeg.

The HEVC MediaCodec decoder already runs hevc_mp4toannexb. Extract and
parse RPU before sending each AU; never give Dolby NALs to the hardware.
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
        '#include "mediacodecdec_common.h"\n#include "ambient_mpv_dovi_mc.h" // Ambient raw Dolby bridge')
replace("    AVPacket buffered_pkt;", """    AVPacket buffered_pkt;
    int ambient_raw_dovi, ambient_raw_hdrplus;
    struct ambient_mc_dovi dovi_bridge;""")
replace("    ff_mediacodec_dec_close(avctx, s->ctx);",
        "    ambient_mc_dovi_close(&s->dovi_bridge);\n    ff_mediacodec_dec_close(avctx, s->ctx);")
replace("    if (s->use_ndk_codec < 0)", """    if (s->ambient_raw_dovi || s->ambient_raw_hdrplus) {
        if (s->dolbyvision || (s->ambient_raw_dovi && s->ambient_raw_hdrplus) ||
            (s->ambient_raw_dovi ? ambient_mc_dovi_init(&s->dovi_bridge, avctx) :
                ambient_mc_hdr10plus_init(&s->dovi_bridge, avctx)) < 0)
            return AVERROR_INVALIDDATA;
    }
    if (s->use_ndk_codec < 0)""")
# Wrap all output paths including drain; an exact association is mandatory.
s = s.replace("ff_mediacodec_dec_receive(avctx, s->ctx, frame, false)",
              "ambient_mc_dovi_receive(&s->dovi_bridge, avctx, s->ctx, frame, false)")
s = s.replace("ff_mediacodec_dec_receive(avctx, s->ctx, frame, true)",
              "ambient_mc_dovi_receive(&s->dovi_bridge, avctx, s->ctx, frame, true)")
replace("        ret = ff_decode_get_packet(avctx, &s->buffered_pkt);",
        """        ret = ff_decode_get_packet(avctx, &s->buffered_pkt);
        if (ret >= 0 && (s->ambient_raw_dovi || s->ambient_raw_hdrplus)) {
            ret = s->ambient_raw_dovi ? ambient_mc_dovi_packet(&s->dovi_bridge, avctx, &s->buffered_pkt) :
                ambient_mc_hdr10plus_packet(&s->dovi_bridge, avctx, &s->buffered_pkt);
            if (ret < 0) {
                s->dovi_bridge.failed = true;
                av_packet_unref(&s->buffered_pkt);
                return ret;
            }
        }""")
replace("    ff_mediacodec_dec_flush(avctx, s->ctx);",
        "    ambient_mc_dovi_flush(&s->dovi_bridge);\n    ff_mediacodec_dec_flush(avctx, s->ctx);")
replace('static const AVOption ff_mediacodec_vdec_options[] = {',
        '''static const AVOption ff_mediacodec_vdec_options[] = {
    { "ambient_raw_dovi", "Experimental P8.1 base-layer decoder with exact RPU side data",
      OFFSET(ambient_raw_dovi), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },
    { "ambient_raw_hdrplus", "Experimental HEVC HDR10+ raw decoder with exact SEI side data",
      OFFSET(ambient_raw_hdrplus), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, VD },''')
p.write_text(s)
