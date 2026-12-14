#!/usr/bin/env python3
"""Stage private FEL pair ownership and reconstruction in the pinned MPV."""
import pathlib
import shutil
import sys
source = pathlib.Path(sys.argv[1])
adapter = pathlib.Path(__file__).resolve().parents[1] / "native/ambientsvp/adapters"
for directory in ("video/filter", "video/out"):
    shutil.copyfile(adapter / "svp_mpv_fel_pair.h", source / directory / "svp_mpv_fel_pair.h")
shutil.copyfile(adapter / "svp_mpv_fel_vo.h", source / "video/out/svp_mpv_fel_vo.h")
shutil.copyfile(adapter / "svp_placebo_quality.h", source / "video/out/svp_placebo_quality.h")
for name in ("ambientsvp_quality.h", "ambientsvp_vulkan.h"):
    shutil.copyfile(adapter.parent / "include" / name, source / "video/out" / name)
shutil.copyfile(adapter.parent / "include/ambientsvp_quality.h", source / "video/filter/ambientsvp_quality.h")
def patch(path, edits, marker):
    p = source / path
    s = p.read_text()
    if marker in s:
        # HDR spatial staging legitimately inserts a cleanup call inside
        # the FEL cleanup sequence. Validate the composed patch as well.
        composed = s.replace('    svp_hdr_spatial_destroy(gpu, &fp->svp_hdr);\n', '') if path == 'video/out/vo_gpu_next.c' else s
        for _, new in edits:
            if new not in composed:
                raise SystemExit("Incomplete SVP FEL staging: " + path)
        return
    for old, new in edits:
        if s.count(old) != 1:
            raise SystemExit("SVP FEL anchor mismatch: " + path + " " + old[:80])
        s = s.replace(old, new)
    p.write_text(s)
# MPV's stock pair matcher regards an unknown timestamp as equal. That
# is unsafe for FEL: the EL carries a signed residual for exactly one BL.
# Keep the existing missing-layer fallback, but never combine unknown or
# non-finite times. A malformed BL is emitted unpaired, a malformed EL
# is discarded, and the next valid timestamps are matched normally.
patch("filters/f_enhancement_pair.c", [
    ("    bool el_seen;", "    bool el_seen;\n    bool ambient_split_reported;"),
    ('#include "video/mp_image.h"',
     '#include "video/mp_image.h"\n#include <math.h> // Ambient exact FEL timestamps\n#include <libavutil/frame.h>'),
    ("        struct mp_image *bl = p->bl_pending[0];\n        int cmp",
     """        struct mp_image *bl = p->bl_pending[0];
        if (!isfinite(bl->pts) || bl->pts == MP_NOPTS_VALUE) {
            take_head(&p->bl_pending, &p->num_bl_pending);
            if(bl->ambient_mc_fel){ talloc_free(bl); mp_filter_internal_mark_failed(f); return; }
            mp_image_unrefp(&bl->enhancement_layer);
            MP_WARN(f, "FEL base frame has no valid PTS; emitting without residual.\\n");
            mp_pin_in_write(out, MAKE_FRAME(MP_FRAME_VIDEO, bl));
            continue;
        }
        if (p->num_el_pending > 0 &&
            (!isfinite(p->el_pending[0]->pts) || p->el_pending[0]->pts == MP_NOPTS_VALUE)) {
            MP_WARN(f, "FEL enhancement frame has no valid PTS; dropping.\\n");
            pop_head(&p->el_pending, &p->num_el_pending);
            continue;
        }
        int cmp"""),
    ("        int cmp = p->num_el_pending > 0\n                ? pts_cmp(p->el_pending[0]->pts, bl->pts) : 0;",
     """        int cmp = p->num_el_pending > 0
                ? pts_cmp(p->el_pending[0]->pts, bl->pts) : 0;
        // The interleaved splitter mirrors both PTS and timebase. For
        // imported residual frames a neighboring timestamp is never a pair.
        if (bl->ambient_mc_fel && p->num_el_pending > 0) {
            double el_pts = p->el_pending[0]->pts;
            cmp = el_pts < bl->pts ? -1 : el_pts > bl->pts ? 1 : 0;
        }"""),
    ("            inherit_dovi_from_el(bl, el);",
     """            if (bl->ambient_mc_fel && (!el->ambient_mc_el || bl->ambient_mc_el ||
                el->ambient_mc_fel || bl->params.no_enhancement_layer ||
                bl->imgfmt != IMGFMT_VULKAN || el->imgfmt != IMGFMT_VULKAN ||
                el->enhancement_layer || el->ambient_svp_pair ||
                bl->ambient_mc_split!=el->ambient_mc_split ||
                (bl->ambient_mc_split ? (!!bl->dovi==!!el->dovi) : !!el->dovi) ||
                (el->fields&MP_IMGFIELD_INTERLACED) || (bl->fields&MP_IMGFIELD_INTERLACED) ||
                el->w<=0 || el->h<=0 || bl->w<=0 || bl->h<=0 ||
                !((el->w==bl->w && el->h==bl->h) ||
                ((bl->w|bl->h)%2==0 && el->w==bl->w/2 && el->h==bl->h/2)))) {
                talloc_free(bl); talloc_free(el); mp_filter_internal_mark_failed(f); return;
            }
            inherit_dovi_from_el(bl, el);
            if(bl->ambient_mc_fel && bl->ambient_mc_split) {
                if(!bl->dovi || bl->params.no_dovi ||
                    bl->params.repr.sys!=PL_COLOR_SYSTEM_DOLBYVISION ||
                    !bl->params.repr.dovi || !bl->params.repr.dovi->nlq_active) {
                    talloc_free(bl); talloc_free(el); mp_filter_internal_mark_failed(f); return;
                }
                // The RPU now belongs to the BL. EL is an original residual
                // codeword image, not a second Dolby Vision display image.
                if(el->dovi) {
                    int rpu=-1;
                    for(int i=0;i<bl->num_ff_side_data;i++){
                        if(bl->ff_side_data[i].type==AV_FRAME_DATA_DOVI_METADATA){
                            talloc_free(bl); talloc_free(el); mp_filter_internal_mark_failed(f); return;
                        }
                    }
                    for(int i=0;i<el->num_ff_side_data;i++){
                        if(el->ff_side_data[i].type!=AV_FRAME_DATA_DOVI_METADATA)continue;
                        if(rpu>=0){
                            talloc_free(bl); talloc_free(el); mp_filter_internal_mark_failed(f); return;
                        }
                        rpu=i;
                    }
                    if(rpu<0){
                        talloc_free(bl); talloc_free(el); mp_filter_internal_mark_failed(f); return;
                    }
                    MP_TARRAY_APPEND(NULL, bl->ff_side_data, bl->num_ff_side_data,
                        el->ff_side_data[rpu]);
                    memmove(el->ff_side_data+rpu,el->ff_side_data+rpu+1,
                        (el->num_ff_side_data-rpu-1)*sizeof(*el->ff_side_data));
                    el->num_ff_side_data--;
                    mp_image_params_restore_dovi_mapping(&el->params);
                    el->params.repr.dovi=NULL;
                    av_buffer_unref(&el->dovi);
                    if(!p->ambient_split_reported){
                        MP_INFO(f,"Ambient FEL separate-track RPU transferred\\n");
                        p->ambient_split_reported=true;
                    }
                }
            }"""),
    ("        if (!give_up)\n            return;",
     """        if(bl->ambient_mc_fel && (give_up || p->num_bl_pending>=QUEUE_MAX)) {
            mp_filter_internal_mark_failed(f); return;
        }
        if (!give_up)
            return;"""),
], "Ambient exact FEL timestamps")
patch("video/mp_image.h", [
    ("    struct mp_image *enhancement_layer;",
     "    struct mp_image *enhancement_layer;\n    bool ambient_mc_fel, ambient_mc_el, ambient_mc_split; // strict imported layer roles\n    struct AVBufferRef *ambient_svp_pair; // SVP FEL private source pair"),
], "SVP FEL private source pair")
patch("video/mp_image.c", [
    ("    mp_image_unrefp(&mpi->enhancement_layer);",
     "    mp_image_unrefp(&mpi->enhancement_layer);\n    av_buffer_unref(&mpi->ambient_svp_pair); // SVP FEL ownership"),
    ("    new->enhancement_layer = img->enhancement_layer\n        ? mp_image_new_ref(img->enhancement_layer) : NULL;",
     "    new->enhancement_layer = img->enhancement_layer\n        ? mp_image_new_ref(img->enhancement_layer) : NULL;\n    ref_buffer(&new->ambient_svp_pair);"),
    ("    new->enhancement_layer = NULL;\n    return new;",
     "    new->enhancement_layer = NULL;\n    new->ambient_svp_pair = NULL;\n    return new;"),
    ("    mp_image_setrefp(&dst->enhancement_layer, src->enhancement_layer);",
     "    mp_image_setrefp(&dst->enhancement_layer, src->enhancement_layer);\n    dst->ambient_mc_fel=src->ambient_mc_fel;\n    dst->ambient_mc_el=src->ambient_mc_el;\n    dst->ambient_mc_split=src->ambient_mc_split;\n    assign_bufref(&dst->ambient_svp_pair, src->ambient_svp_pair);"),
], "SVP FEL ownership")
patch("video/out/vo_gpu_next.c", [
    ("    struct hwdec_slot el_hwdec;",
     "    struct hwdec_slot el_hwdec;\n    bool ambient_fel_reported;\n    struct svp_fel_vo_cache *svp_fel; // SVP FEL renderer cache"),
    ("    pl_tex el_tex[4];",
     "    pl_tex el_tex[4];\n    pl_tex *svp_fel_el_uploads; // borrowed only by synchronous FEL reconstruction"),
    ("            el_ok = upload_planes_sw(vo, gpu, el, &fp->el_frame, fp->el_tex);",
     "            el_ok = upload_planes_sw(vo, gpu, el, &fp->el_frame,\n"
     "                                     fp->svp_fel_el_uploads ? fp->svp_fel_el_uploads : fp->el_tex);"),
    ("    struct pl_frame el_frame;",
     "    struct pl_frame el_frame;\n    pl_tex svp_fel_output;"),
    ("static bool map_frame(pl_gpu gpu, pl_tex *tex, const struct pl_source_frame *src,",
     '#include "svp_mpv_fel_vo.h"\n\nstatic bool map_frame(pl_gpu gpu, pl_tex *tex, const struct pl_source_frame *src,'),
    ("    fp->hwdec = ra_hwdec_get(&p->hwdec_ctx, mpi->imgfmt);",
     "    if (mpi->ambient_svp_pair && svp_fel_vo_map(p, vo, mpi, frame))\n        return true;\n\n    if (mpi->ambient_mc_fel && (!mpi->enhancement_layer || !mpi->enhancement_layer->ambient_mc_el)) {\n        MP_ERR(vo, \"Ambient FEL requires matching resident EL\\n\"); talloc_free(mpi); return false;\n    }\n    fp->hwdec = ra_hwdec_get(&p->hwdec_ctx, mpi->imgfmt);"),
    ("    return slot_reconfig(p, &p->el_hwdec, fp->el_hwdec, &el_mpi->params) &&\n           slot_acquire(p, &p->el_hwdec, bl_mpi, el_mpi, frame);",
     """    bool ok=slot_reconfig(p, &p->el_hwdec, fp->el_hwdec, &el_mpi->params) &&
           slot_acquire(p, &p->el_hwdec, bl_mpi, el_mpi, frame);
    if(ok && bl_mpi->ambient_mc_fel && el_mpi->ambient_mc_el && !p->ambient_fel_reported){
        p->ambient_fel_reported=true;
        MP_INFO(fp->vo, "Ambient FEL dual-resident BL/EL acquired\\n");
    }
    return ok;"""),
    ("        } else {\n            MP_WARN(vo, \"Failed setting up enhancement layer; \"",
     "        } else {\n            if (mpi->ambient_mc_fel) { MP_ERR(vo, \"Ambient FEL EL mapping failed\\n\"); talloc_free(mpi); return false; }\n            MP_WARN(vo, \"Failed setting up enhancement layer; \""),
    ("    slot_release_owner(p, &p->hwdec, mpi);",
     "    svp_fel_vo_retire_output(p, &fp->svp_fel_output);\n    pl_tex_destroy(gpu, &fp->svp_fel_output);\n    slot_release_owner(p, &p->hwdec, mpi);"),
    ("    // Drain any in-flight uploads.",
     "    svp_fel_vo_preflight_retirement(p); // SVP ownership before GPU teardown\n    // Drain any in-flight uploads."),
    ("    pl_queue_destroy(&p->queue); // destroy this first",
     "    pl_queue_destroy(&p->queue); // destroy this first\n    svp_fel_vo_destroy(p);"),
], "SVP FEL renderer cache")
