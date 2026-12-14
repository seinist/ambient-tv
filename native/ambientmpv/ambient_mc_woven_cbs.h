/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Private decoder-only all-slice identity check.
 */
#ifndef AMBIENT_MC_WOVEN_CBS_H
#define AMBIENT_MC_WOVEN_CBS_H
#include "config.h"
#include "ambient_mc_woven_contract.h"
#include "cbs.h"
#include "cbs_h264.h"
#include "cbs_h265.h"

struct ambient_woven_identity {
    unsigned pps,frame_num;
    bool field,bottom,reference,idr,reset,config;
};

static inline bool ambient_woven_cbs_picture(CodedBitstreamContext *cbs,
    const AVPacket *pkt,bool hevc,struct ambient_woven_identity *id)
{
    if(!cbs || !pkt || !id || pkt->size<=0 ||
        !ambient_woven_annexb_picture(pkt->data,pkt->size,hevc))return false;
    CodedBitstreamFragment frag={0};
    bool ok=false;
    unsigned count=0,last=0;
#if CONFIG_CBS_H264
    H264RawSliceHeader avc={0};
#endif
#if CONFIG_CBS_H265
    H265RawSliceHeader h265={0};
#endif
    if(ff_cbs_read_packet(cbs,&frag,pkt)<0 || frag.nb_units>8192)goto done;
    for(int i=0;i<frag.nb_units;i++){
        const CodedBitstreamUnit *u=&frag.units[i];
        if(!count && ((!hevc && (u->type==7||u->type==8)) ||
                       (hevc && u->type>=32 && u->type<=34)))id->config=true;
        if(!hevc){
#if CONFIG_CBS_H264
            if(u->type!=1 && u->type!=5)continue;
            const H264RawSlice *slice=u->content;
            const CodedBitstreamH264Context *ctx=cbs->priv_data;
            if(!slice || !ctx || !ctx->active_sps || !ctx->active_pps)goto done;
            const H264RawSliceHeader *x=&slice->header;
            if(ctx->active_pps->num_slice_groups_minus1 || x->redundant_pic_cnt ||
                ctx->active_sps->separate_colour_plane_flag)goto done;
            if(x->field_pic_flag && x->adaptive_ref_pic_marking_mode_flag){
                for(unsigned j=0;j<H264_MAX_MMCO_COUNT;j++){
                    unsigned op=x->mmco[j].memory_management_control_operation;
                    if(!op)break;
                    if(op==5)id->reset=true;
                }
            }
            if(!count){
                if(x->first_mb_in_slice)goto done;
                avc=*x;
                id->pps=x->pic_parameter_set_id;id->frame_num=x->frame_num;
                id->field=x->field_pic_flag;id->bottom=x->bottom_field_flag;
                id->reference=x->nal_unit_header.nal_ref_idc!=0;
                id->idr=u->type==5;
            }else if(x->first_mb_in_slice<=last ||
                x->pic_parameter_set_id!=avc.pic_parameter_set_id ||
                x->frame_num!=avc.frame_num || x->field_pic_flag!=avc.field_pic_flag ||
                x->bottom_field_flag!=avc.bottom_field_flag ||
                x->nal_unit_header.nal_unit_type!=avc.nal_unit_header.nal_unit_type ||
                !!x->nal_unit_header.nal_ref_idc!=!!avc.nal_unit_header.nal_ref_idc ||
                x->idr_pic_id!=avc.idr_pic_id || x->pic_order_cnt_lsb!=avc.pic_order_cnt_lsb ||
                x->delta_pic_order_cnt_bottom!=avc.delta_pic_order_cnt_bottom ||
                x->delta_pic_order_cnt[0]!=avc.delta_pic_order_cnt[0] ||
                x->delta_pic_order_cnt[1]!=avc.delta_pic_order_cnt[1])goto done;
            last=x->first_mb_in_slice;
#else
            goto done;
#endif
        }else{
#if CONFIG_CBS_H265
            if(u->type>31)continue;
            const H265RawSlice *slice=u->content;
            const CodedBitstreamH265Context *ctx=cbs->priv_data;
            if(!slice || !ctx || !ctx->active_sps || !ctx->active_pps)goto done;
            const H265RawSliceHeader *x=&slice->header;
            if(ctx->active_sps->separate_colour_plane_flag)goto done;
            if(!count){
                if(!x->first_slice_segment_in_pic_flag || x->dependent_slice_segment_flag)goto done;
                h265=*x;
                id->pps=x->slice_pic_parameter_set_id;
                id->field=ctx->active_sps->vui_parameters_present_flag && ctx->active_sps->vui.field_seq_flag;
                id->idr=u->type==19||u->type==20;
                // HEVC infers pic_output_flag=1 when PPS omits the field.
                // The pinned CBS reader leaves the unsignalled member zero.
                if(ctx->active_pps->output_flag_present_flag && !x->pic_output_flag)goto done;
            }else if(x->first_slice_segment_in_pic_flag || x->slice_segment_address<=last ||
                x->slice_pic_parameter_set_id!=h265.slice_pic_parameter_set_id ||
                x->nal_unit_header.nal_unit_type!=h265.nal_unit_header.nal_unit_type ||
                x->nal_unit_header.nuh_layer_id!=h265.nal_unit_header.nuh_layer_id ||
                x->nal_unit_header.nuh_temporal_id_plus1!=h265.nal_unit_header.nuh_temporal_id_plus1 ||
                (!x->dependent_slice_segment_flag &&
                 (x->slice_pic_order_cnt_lsb!=h265.slice_pic_order_cnt_lsb ||
                  (ctx->active_pps->output_flag_present_flag &&
                   x->pic_output_flag!=h265.pic_output_flag))))goto done;
            last=x->slice_segment_address;
#else
            goto done;
#endif
        }
        if(++count>4096)goto done;
    }
    ok=count>0;
done:
    ff_cbs_fragment_free(&frag);
    return ok;
}
#endif
