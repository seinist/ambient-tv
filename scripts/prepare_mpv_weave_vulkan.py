#!/usr/bin/env python3
"""Stage half-height Vulkan field weaving on the pinned interlace filter.

Explicit mode only. Input contract is already paired field pictures, with
known field order; no automatic MediaCodec qualification is implied.
"""
from pathlib import Path
import sys

root = Path(sys.argv[1])
edits = {
    "libavfilter/vf_interlace_vulkan.c": [
        ("    int lowpass;\n", "    int lowpass;\n    int ambient_half_fields;\n"),
        ("    SPEC_LIST_CREATE(sl, 2, 2*sizeof(int))",
         "    SPEC_LIST_CREATE(sl, 3, 3*sizeof(int))"),
        ("    SPEC_LIST_ADD(sl, 1, 32, planes);",
         "    SPEC_LIST_ADD(sl, 1, 32, planes);\n"
         "    SPEC_LIST_ADD(sl, 2, 32, s->ambient_half_fields);"),
        ("    /* Need both frames to filter */",
         """    if (s->ambient_half_fields) {
        AVHWFramesContext *fc = in->hw_frames_ctx ? (AVHWFramesContext *)in->hw_frames_ctx->data : NULL;
        if (!fc || in->width != inlink->w || in->height != inlink->h ||
            in->format != AV_PIX_FMT_VULKAN || in->pts == AV_NOPTS_VALUE ||
            in->repeat_pict || (in->flags & AV_FRAME_FLAG_CORRUPT) ||
            (s->cur && (s->cur->pts >= in->pts ||
             s->cur->hw_frames_ctx->data != in->hw_frames_ctx->data ||
             s->cur->color_range != in->color_range ||
             s->cur->colorspace != in->colorspace ||
             s->cur->color_trc != in->color_trc ||
             s->cur->color_primaries != in->color_primaries ||
             s->cur->chroma_location != in->chroma_location ||
             s->cur->repeat_pict || in->repeat_pict))) {
            err = AVERROR_INVALIDDATA;
            goto fail;
        }
    }

    /* Need both frames to filter */"""),
        ("    if (s->mode == MODE_TFF)\n        out->flags |= AV_FRAME_FLAG_TOP_FIELD_FIRST;",
         "    if (s->mode == MODE_TFF)\n        out->flags |= AV_FRAME_FLAG_TOP_FIELD_FIRST;\n"
         "    else\n        out->flags &= ~AV_FRAME_FLAG_TOP_FIELD_FIRST;"),
        ("    ol->frame_rate = av_mul_q(il->frame_rate, av_make_q(1, 2));",
         """    InterlaceVulkanContext *s = outlink->src->priv;
    if (s->ambient_half_fields) {
        /* NV12 and P010 field chroma planes must also have integral height. */
        if (s->lowpass != VLPF_OFF || (inlink->w & 1) || (inlink->h & 1) ||
            inlink->h <= 0 || inlink->h > INT_MAX / 2 ||
            (s->vkctx.output_format != AV_PIX_FMT_NV12 &&
             s->vkctx.output_format != AV_PIX_FMT_P010))
            return AVERROR(EINVAL);
        s->vkctx.output_height = inlink->h * 2;
    }
    ol->frame_rate = av_mul_q(il->frame_rate, av_make_q(1, 2));"""),
        ("    outlink->time_base = av_mul_q(inlink->time_base, av_make_q(2, 1));",
         "    outlink->time_base = s->ambient_half_fields ? inlink->time_base : av_mul_q(inlink->time_base, av_make_q(2, 1));"),
        ("    out->duration = av_rescale_q(1, av_inv_q(l->frame_rate), outlink->time_base);",
         """    if (s->ambient_half_fields) {
        if (in->pts < 0 || s->cur->pts < 0 || in->pts-s->cur->pts > INT64_MAX/2) {
            err=AVERROR_INVALIDDATA;
            goto fail;
        }
        out->duration=2*(in->pts-s->cur->pts);
    } else
        out->duration = av_rescale_q(1, av_inv_q(l->frame_rate), outlink->time_base);"""),
        ('    { "scan",', '    { "ambient_half_fields", "weave explicit half-height field textures", OFFSET(ambient_half_fields), AV_OPT_TYPE_BOOL, {.i64 = 0}, 0, 1, FLAGS },\n    { "scan",'),
    ],
    "libavfilter/vulkan/interlace.comp.glsl": [
        ("layout (constant_id = 1) const int planes = 0;",
         "layout (constant_id = 1) const int planes = 0;\n"
         "layout (constant_id = 2) const int ambient_half_fields = 0;"),
        ("    vec2 ipos = pos + vec2(0.5);",
         """    // In half-field mode each destination plane has twice the source
    // height. Read the exact corresponding source texel, including chroma.
    vec2 ipos = ambient_half_fields != 0 ?
        vec2(pos.x, pos.y / 2) + vec2(0.5) : pos + vec2(0.5);"""),
    ],
}
staged = {}
for path, changes in edits.items():
    p = root / path
    src = p.read_text()
    for old, new in changes:
        if src.count(new) == 1:
            continue
        if src.count(old) != 1:
            raise SystemExit(f"Vulkan weave anchor mismatch: {path}: {old[:80]}")
        src = src.replace(old, new, 1)
    staged[p] = src
for p, src in staged.items():
    if p.read_text() != src:
        p.write_text(src)
