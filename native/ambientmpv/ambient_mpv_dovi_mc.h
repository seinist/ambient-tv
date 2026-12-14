/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Private FFmpeg MediaCodec integration. Single-layer P5/P8/P10 and paired P7 MEL/FEL are admitted.
 * Strip RPU before hardware submission, attach the original parsed metadata
 * to the exact returned frame. No FIFO or last-metadata fallback.
 */
#ifndef AMBIENT_MPV_DOVI_MC_H
#define AMBIENT_MPV_DOVI_MC_H
#include <limits.h>
#include "config_components.h"
#include "libavutil/dovi_meta.h"
#include "libavutil/crc.h"
#include "libavutil/mathematics.h"
#include "libavutil/mem.h"
#include "ambient_mpv_dovi_au.h"
#include "ambient_mpv_hdr10plus_mc.h"
#include "ambient_dovi_tpb_wire.h"

#if CONFIG_HEVC_DECODER || CONFIG_AV1_DECODER
#include "dovi_rpu.h"
#endif
#if CONFIG_AV1_DECODER
#include "cbs.h"
#include "cbs_av1.h"
#include "av1_parse.h"
#include "itut35.h"
#endif
#define AMBIENT_MC_DOVI_CAPACITY 64
#define AMBIENT_MC_AV1_BATCH 8
struct ambient_mc_dovi_entry {
    int64_t pts;
    AVBufferRef *metadata;
    bool no_metadata; // explicitly validated split-track picture
    unsigned width,height; // exact AV1 spatial candidate geometry, zero for single-layer
};
struct ambient_mc_dovi {
    bool active,hdrplus,failed,split_track,tpb_experimental;
#if CONFIG_HEVC_DECODER || CONFIG_AV1_DECODER
    DOVIContext parser;
#endif
    struct ambient_mc_dovi_entry pending[AMBIENT_MC_DOVI_CAPACITY];
#if CONFIG_AV1_DECODER
    CodedBitstreamContext *av1;
    DOVIContext av1_spatial[3]; // independent RPU compression/reference state
    bool av1_needs_csd;
    AVPacket av1_ready[AMBIENT_MC_AV1_BATCH];
    unsigned av1_ready_next,av1_ready_count;
#endif
};

static inline void ambient_mc_dovi_flush(struct ambient_mc_dovi *b)
{
    for (unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++) {
        av_buffer_unref(&b->pending[i].metadata);
        b->pending[i]=(struct ambient_mc_dovi_entry){0};
    }
    b->failed=false;
#if CONFIG_AV1_DECODER
    for(unsigned i=0;i<AMBIENT_MC_AV1_BATCH;i++)av_packet_unref(&b->av1_ready[i]);
    b->av1_ready_next=b->av1_ready_count=0;
    if(b->av1){
        ff_cbs_flush(b->av1);b->av1_needs_csd=true;
        for(unsigned i=0;i<3;i++)ff_dovi_ctx_flush(&b->av1_spatial[i]);
    }
#endif
#if CONFIG_HEVC_DECODER || CONFIG_AV1_DECODER
    if (b->active && !b->hdrplus) ff_dovi_ctx_flush(&b->parser);
#endif
}
static inline void ambient_mc_dovi_close(struct ambient_mc_dovi *b)
{
    ambient_mc_dovi_flush(b);
#if CONFIG_HEVC_DECODER || CONFIG_AV1_DECODER
    if (b->active && !b->hdrplus) ff_dovi_ctx_unref(&b->parser);
#endif
    b->active=false;b->hdrplus=false;b->split_track=false;b->tpb_experimental=false;
#if CONFIG_AV1_DECODER
    if(b->av1)for(unsigned i=0;i<3;i++)ff_dovi_ctx_unref(&b->av1_spatial[i]);
    ff_cbs_close(&b->av1);
#endif
}
static inline bool ambient_mc_dovi_config_supported(const AVDOVIDecoderConfigurationRecord *cfg)
{
    if(!cfg || !cfg->bl_present_flag || !cfg->rpu_present_flag || cfg->dv_md_compression>1)
        return false;
    switch(cfg->dv_profile){
    case 5: return !cfg->el_present_flag && cfg->dv_bl_signal_compatibility_id==0;
    case 10: return !cfg->el_present_flag && (cfg->dv_bl_signal_compatibility_id==0 || cfg->dv_bl_signal_compatibility_id==1 ||
        cfg->dv_bl_signal_compatibility_id==2 || cfg->dv_bl_signal_compatibility_id==4);
    case 8: return !cfg->el_present_flag && (cfg->dv_bl_signal_compatibility_id==1 ||
        cfg->dv_bl_signal_compatibility_id==2 || cfg->dv_bl_signal_compatibility_id==4);
    // MEL and FEL share a configuration. The actual RPU must prove that
    // residual reconstruction is unnecessary before any EL is stripped.
    case 7: return cfg->el_present_flag && cfg->dv_bl_signal_compatibility_id==6;
    default: return false;
    }
}
#if CONFIG_AV1_DECODER
/* CBS knows the coded format even when the vendor decoder only exposes
 * AV_PIX_FMT_MEDIACODEC. Retain the sequence's source metadata and reject
 * an explicit conflicting color description instead of retagging pixels.
 */
static inline int ambient_mc_dovi_av1_signal(struct ambient_mc_dovi *b,AVCodecContext *avctx)
{
    CodedBitstreamAV1Context *c=b->av1->priv_data;
    const AV1RawSequenceHeader *seq=c->sequence_header;
    if(!seq)return 0;
    const AV1RawColorConfig *cc=&seq->color_config;
    if(!cc->high_bitdepth || cc->twelve_bit || cc->mono_chrome ||
        !cc->subsampling_x || !cc->subsampling_y)return AVERROR_INVALIDDATA;
    avctx->sw_pix_fmt=AV_PIX_FMT_YUV420P10;
    enum AVColorRange range=cc->color_range?AVCOL_RANGE_JPEG:AVCOL_RANGE_MPEG;
    if(avctx->color_range!=AVCOL_RANGE_UNSPECIFIED && avctx->color_range!=range)
        return AVERROR_INVALIDDATA;
    avctx->color_range=range;
    if(cc->color_description_present_flag){
        if(cc->color_primaries!=AVCOL_PRI_UNSPECIFIED){
            if(avctx->color_primaries!=AVCOL_PRI_UNSPECIFIED &&
                avctx->color_primaries!=cc->color_primaries)return AVERROR_INVALIDDATA;
            avctx->color_primaries=cc->color_primaries;
        }
        if(cc->transfer_characteristics!=AVCOL_TRC_UNSPECIFIED){
            if(avctx->color_trc!=AVCOL_TRC_UNSPECIFIED &&
                avctx->color_trc!=cc->transfer_characteristics)return AVERROR_INVALIDDATA;
            avctx->color_trc=cc->transfer_characteristics;
        }
        if(cc->matrix_coefficients!=AVCOL_SPC_UNSPECIFIED){
            if(avctx->colorspace!=AVCOL_SPC_UNSPECIFIED &&
                avctx->colorspace!=cc->matrix_coefficients)return AVERROR_INVALIDDATA;
            avctx->colorspace=cc->matrix_coefficients;
        }
    }
    enum AVChromaLocation loc=cc->chroma_sample_position==AV1_CSP_VERTICAL?AVCHROMA_LOC_LEFT:
        cc->chroma_sample_position==AV1_CSP_COLOCATED?AVCHROMA_LOC_TOPLEFT:AVCHROMA_LOC_UNSPECIFIED;
    if(loc!=AVCHROMA_LOC_UNSPECIFIED){
        if(avctx->chroma_sample_location!=AVCHROMA_LOC_UNSPECIFIED &&
            avctx->chroma_sample_location!=loc)return AVERROR_INVALIDDATA;
        avctx->chroma_sample_location=loc;
    }
    return 0;
}
static inline int ambient_mc_dovi_av1_csd(struct ambient_mc_dovi *b,AVCodecContext *avctx)
{
    CodedBitstreamFragment frag={0};
    int rc=0;
    if(avctx->extradata_size){
        rc=ff_cbs_read_extradata_from_codec(b->av1,&frag,avctx);
        // Static HDR metadata can remain in CSD; never pass Dolby T.35
        // or other unexamined metadata to the raw hardware decoder.
        for(int i=0;rc>=0 && i<frag.nb_units;i++){
            if(frag.units[i].type!=AV1_OBU_METADATA)continue;
            const AV1RawOBU *obu=frag.units[i].content;
            if(!obu || (obu->obu.metadata.metadata_type!=AV1_METADATA_TYPE_HDR_CLL &&
                obu->obu.metadata.metadata_type!=AV1_METADATA_TYPE_HDR_MDCV))rc=AVERROR_INVALIDDATA;
        }
    }
    ff_cbs_fragment_free(&frag);
    if(rc>=0)rc=ambient_mc_dovi_av1_signal(b,avctx);
    if(rc>=0)b->av1_needs_csd=false;
    return rc;
}
#endif
static inline int ambient_mc_dovi_init(struct ambient_mc_dovi *b, AVCodecContext *avctx)
{
#if CONFIG_HEVC_DECODER || CONFIG_AV1_DECODER
    const AVPacketSideData *side=av_packet_side_data_get(avctx->coded_side_data,
        avctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF);
    if ((avctx->codec_id!=AV_CODEC_ID_HEVC && avctx->codec_id!=AV_CODEC_ID_AV1) || !side ||
        side->size<sizeof(AVDOVIDecoderConfigurationRecord)) return AVERROR_INVALIDDATA;
    const AVDOVIDecoderConfigurationRecord *cfg=(const void *)side->data;
    if (!ambient_mc_dovi_config_supported(cfg) ||
        (avctx->codec_id==AV_CODEC_ID_AV1)!=(cfg->dv_profile==10)) return AVERROR_INVALIDDATA;
#if CONFIG_AV1_DECODER
    if(cfg->dv_profile==10){
        if(ff_cbs_init(&b->av1,AV_CODEC_ID_AV1,avctx)<0)return AVERROR_INVALIDDATA;
        int rc=ambient_mc_dovi_av1_csd(b,avctx);
        if(rc<0){ff_cbs_close(&b->av1);return rc;}
    }
#else
    if(cfg->dv_profile==10)return AVERROR(ENOSYS);
#endif
    b->hdrplus=false;
    b->parser.logctx=avctx;
    b->parser.cfg=*cfg;
#if CONFIG_AV1_DECODER
    if(b->av1)for(unsigned i=0;i<3;i++){
        b->av1_spatial[i].logctx=avctx;b->av1_spatial[i].cfg=*cfg;
    }
#endif
    b->active=true;
    return 0;
#else
    return AVERROR(ENOSYS);
#endif
}
/* Only an explicitly identified HEVC Profile 7 stream group may use
 * this mode. Normalize the record's presence flags for the RPU parser;
 * the independent track itself may contain no RPU on some/all pictures.
 * The pair filter, not an individual decoder, enforces exactly one RPU. */
static inline int ambient_mc_dovi_split_init(struct ambient_mc_dovi *b,AVCodecContext *avctx)
{
#if CONFIG_HEVC_DECODER
    const AVPacketSideData *side=av_packet_side_data_get(avctx->coded_side_data,
        avctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF);
    if(avctx->codec_id!=AV_CODEC_ID_HEVC || !side ||
        side->size<sizeof(AVDOVIDecoderConfigurationRecord))return AVERROR_INVALIDDATA;
    AVDOVIDecoderConfigurationRecord cfg=*(const AVDOVIDecoderConfigurationRecord *)side->data;
    if(cfg.dv_profile!=7 || cfg.dv_bl_signal_compatibility_id!=6 || cfg.dv_md_compression>1 ||
        (!cfg.bl_present_flag && !cfg.el_present_flag))return AVERROR_INVALIDDATA;
    cfg.bl_present_flag=cfg.el_present_flag=cfg.rpu_present_flag=1;
    b->parser.logctx=avctx;b->parser.cfg=cfg;
    b->active=true;b->hdrplus=false;b->split_track=true;
    return 0;
#else
    return AVERROR(ENOSYS);
#endif
}
static inline int ambient_mc_hdr10plus_init(struct ambient_mc_dovi *b,AVCodecContext *avctx)
{
    if(avctx->codec_id!=AV_CODEC_ID_HEVC ||
        av_packet_side_data_get(avctx->coded_side_data,avctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF))
        return AVERROR_INVALIDDATA;
    b->active=true;b->hdrplus=true;
    return 0;
}
/* Side-data configuration updates must reopen a fresh decoder. Never
 * let the vendor consume unexamined codec data on a raw metadata path. */
static inline bool ambient_mc_packet_configuration_changed(const AVPacket *pkt)
{
    return !pkt || av_packet_get_side_data(pkt,AV_PKT_DATA_NEW_EXTRADATA,NULL) ||
        av_packet_get_side_data(pkt,AV_PKT_DATA_DOVI_CONF,NULL);
}
static inline int ambient_mc_hdr10plus_packet(struct ambient_mc_dovi *b,AVCodecContext *avctx,AVPacket *pkt)
{
    if(!b->active || !b->hdrplus || b->failed || ambient_mc_packet_configuration_changed(pkt))return AVERROR_INVALIDDATA;
    AVBufferRef *metadata=NULL;
    int rc=ambient_mc_hdr10plus_edit(pkt,&metadata);
    if(rc<=0)return rc;
    if(pkt->pts==AV_NOPTS_VALUE || pkt->pts<0 || !avctx->pkt_timebase.num || !avctx->pkt_timebase.den ||
        av_rescale_q(av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q),AV_TIME_BASE_Q,avctx->pkt_timebase)!=pkt->pts){
        av_buffer_unref(&metadata);return AVERROR_INVALIDDATA;
    }
    unsigned slot=AMBIENT_MC_DOVI_CAPACITY;
    for(unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++){
        if(b->pending[i].metadata && b->pending[i].pts==pkt->pts){
            av_buffer_unref(&metadata);return AVERROR_INVALIDDATA;
        }
        if(!b->pending[i].metadata && slot==AMBIENT_MC_DOVI_CAPACITY)slot=i;
    }
    if(slot==AMBIENT_MC_DOVI_CAPACITY){av_buffer_unref(&metadata);return AVERROR(ENOBUFS);}
    b->pending[slot]=(struct ambient_mc_dovi_entry){.pts=pkt->pts,.metadata=metadata};
    return 0;
}
#if CONFIG_HEVC_DECODER || CONFIG_AV1_DECODER
/* MPV-specific strict access-unit scanner. Keep the shared VLC helper's
 * single-RPU contract unchanged. A type-3 companion must be the immediately
 * following NAL after a type-2 RPU, never a later AU or a second picture. */
struct ambient_mc_rpu_pair {
    struct ambient_rpu_au primary;
    size_t companion_start,companion_size,strip_end;
};
static inline int ambient_mc_dovi_pair_au(const AVPacket *pkt,struct ambient_mc_rpu_pair *pair,
                                          bool mel,bool split)
{
    if (!pkt || !pair || !pkt->data || pkt->size<=0 || pkt->size>AMBIENT_FEL_AU_LIMIT)
        return AVERROR_INVALIDDATA;
    *pair=(struct ambient_mc_rpu_pair){0};
    struct ambient_rpu_au *au=&pair->primary;
    unsigned pictures=0,nals=0,previous=0;
    for (size_t cursor=0;cursor<(size_t)pkt->size;) {
        size_t data,end,prefix;
        size_t start=ambient_rpu_start_code(pkt->data,pkt->size,cursor,&prefix);
        if (++nals>4096 || !prefix || !ambient_fel_nal_bounds(pkt->data,pkt->size,cursor,0,&data,&end))
            return AVERROR_INVALIDDATA;
        unsigned type=(pkt->data[data]>>1)&63;
        unsigned current=0;
        if(type==63){
            if(!mel)return AVERROR_INVALIDDATA;
            au->has_nonbase_layer=true;
        }else if(type==62){
            if(pkt->data[data+1]!=1 || end-data<8 || end-data>65536 ||
                pkt->data[data+2]!=25)return AVERROR_INVALIDDATA;
            current=pkt->data[data+3]>>2;
            if(current==2 && !au->payload_size){
                au->nal_start=start;au->nal_end=end;
                au->payload_start=data+2;au->payload_size=end-data-2;
                pair->strip_end=end;
            }else if(current==3 && previous==2 && au->payload_size &&
                     !pair->companion_size && start==au->nal_end && !mel && !split){
                pair->companion_start=data+2;pair->companion_size=end-data-2;
                pair->strip_end=end;
            }else return AVERROR_INVALIDDATA;
        }else if(type<=31){
            if(end-data<3)return AVERROR_INVALIDDATA;
            au->has_vcl=true;
            if(pkt->data[data+2]&0x80){if(++pictures!=1)return AVERROR_INVALIDDATA;}
            else if(!pictures)return AVERROR_INVALIDDATA;
        }
        previous=current;
        cursor=end;
    }
    if(!au->has_vcl && !au->payload_size)return 0;
    if(pictures!=1)return AVERROR_INVALIDDATA;
    return au->payload_size?1:split?2:AVERROR_INVALIDDATA;
}
static inline int ambient_mc_dovi_au(const AVPacket *pkt,struct ambient_rpu_au *au,bool mel,bool split)
{
    struct ambient_mc_rpu_pair pair;
    int rc=ambient_mc_dovi_pair_au(pkt,&pair,mel,split);
    if(rc<0 || pair.companion_size)return AVERROR_INVALIDDATA;
    *au=pair.primary;
    return rc;
}
/* Strict common RPU CRC subset: prefix 0x19, type 3, 32-bit MPEG CRC,
 * terminal 0x80, optional Annex-B trailing zero padding. Validate the entire
 * unescaped envelope, without guessing where its Type-3 payload starts.
 * The legacy reconstruction is allowed only after the CRC check succeeds. */
static inline bool ambient_mc_dovi_companion_crc(const uint8_t *src,size_t bytes)
{
    if(!src || bytes<8 || bytes>65536)return false;
    uint8_t *rpu=av_malloc(bytes);
    if(!rpu)return false;
    size_t n=0;
    bool ok=ambient_rpu_unescape(src,bytes,rpu,bytes,&n);
    if(ok){
        while(n && !rpu[n-1])n--;
        ok=n>=8 && rpu[0]==25 && (rpu[1]>>2)==3 && rpu[n-1]==0x80 &&
            av_crc(av_crc_get_table(AV_CRC_32_IEEE),UINT32_MAX,rpu+1,n-2)==0;
    }
    av_free(rpu);
    return ok;
}
static inline bool ambient_mc_dovi_rpu_supported_pair(const DOVIContext *parser,bool companion)
{
    if(!parser || !parser->mapping || !parser->color)return false;
    const AVDOVIRpuDataHeader *h=&parser->header;
    const bool mel=parser->cfg.dv_profile==7,full=parser->cfg.dv_profile==5 ||
        (parser->cfg.dv_profile==10 && parser->cfg.dv_bl_signal_compatibility_id==0);
    bool residual=h->disable_residual_flag ? parser->mapping->nlq_method_idc==AV_DOVI_NLQ_NONE :
        mel && parser->cfg.el_present_flag && h->el_bit_depth==10 &&
        parser->mapping->nlq_method_idc==AV_DOVI_NLQ_LINEAR_DZ;
    // EP 4399874 B1 Table 6: 1 prefers identity; 2-4 and 31
    // use legacy mapping; 6-30 explicitly permit legacy when TPB is
    // unsupported. Mode 5 requires its own paired Type-3 RPU contract.
    unsigned ext=h->ext_mapping_idc_0_4;
    return residual && h->bl_bit_depth==10 &&
        !!h->bl_video_full_range_flag==full && (ext==5)==companion &&
        (ext!=1 || h->disable_residual_flag) &&
        !h->ext_mapping_idc_5_7 && (mel || !h->el_spatial_resampling_filter_flag);
}
static inline bool ambient_mc_dovi_rpu_supported(const DOVIContext *parser)
{
    return ambient_mc_dovi_rpu_supported_pair(parser,false);
}
static inline int ambient_mc_dovi_get_metadata_pair(DOVIContext *parser,AVDOVIMetadata **out,bool companion)
{
    if(!ambient_mc_dovi_rpu_supported_pair(parser,companion))return AVERROR_INVALIDDATA;
    int size=ff_dovi_get_metadata(parser,out);
    if(size<=0)return size;
    // Modify only this immutable picture snapshot, never the prediction or
    // use_prev_vdr_rpu state. Preserve display management and color matrices.
    if(parser->header.ext_mapping_idc_0_4==1){
        const AVDOVIRpuDataHeader *h=av_dovi_get_header(*out);
        if(h->coef_log2_denom<13 || h->coef_log2_denom>32){
            av_freep(out);return AVERROR_INVALIDDATA;
        }
        AVDOVIDataMapping *map=av_dovi_get_mapping(*out);
        for(unsigned c=0;c<3;c++){
            AVDOVIReshapingCurve *curve=&map->curves[c];
            memset(curve,0,sizeof(*curve));
            curve->num_pivots=2;curve->pivots[1]=1023;
            curve->mapping_idc[0]=AV_DOVI_MAPPING_POLYNOMIAL;
            curve->poly_order[0]=1;
            curve->poly_coef[0][1]=INT64_C(1)<<h->coef_log2_denom;
        }
    }
    return size;
}
static inline int ambient_mc_dovi_get_metadata(DOVIContext *parser,AVDOVIMetadata **out)
{
    return ambient_mc_dovi_get_metadata_pair(parser,out,false);
}
#endif
#if CONFIG_AV1_DECODER
/* Parse AV1 using the same pinned CBS parser as FFmpeg's native decoder.
 * A packet may contain reference-only pictures before its one displayed
 * picture. A show-existing header also counts as a display operation.
 * Hidden-picture RPUs advance the Dolby parser state but do not enter the
 * output PTS queue. Require an explicit RPU for each displayed picture;
 * never infer metadata from reference slots or attach one PTS to two outputs.
 */
static inline int ambient_mc_dovi_av1_packet(struct ambient_mc_dovi *b,AVCodecContext *avctx,AVPacket *pkt)
{
    if(!b->av1 || !pkt || pkt->size<=0 || pkt->size>AMBIENT_FEL_AU_LIMIT)return AVERROR_INVALIDDATA;
    // Decoder configuration changes need a new ordinary AV1 codec session;
    // never allow an unexamined CSD update to bypass the Dolby stripping path.
    if(ambient_mc_packet_configuration_changed(pkt))return AVERROR_INVALIDDATA;
    CodedBitstreamFragment frag={0};
    AVPacket edited={0};
    AVBufferRef *metadata[4]={0},*prefix=NULL;
    unsigned widths[4]={0},heights[4]={0};
    bool exact_geometry[4]={0};
    int rc=b->av1_needs_csd?ambient_mc_dovi_av1_csd(b,avctx):0;
    if(rc<0)goto done;
    rc=ff_cbs_read_packet(b->av1,&frag,pkt);
    if(rc<0)goto done;
    rc=ambient_mc_dovi_av1_signal(b,avctx);
    if(rc<0)goto done;
    if(frag.nb_units<=0 || frag.nb_units>4096){rc=AVERROR_INVALIDDATA;goto done;}
    rc=av_new_packet(&edited,pkt->size);
    if(rc<0)goto done;
    unsigned displayed=0,display_mask=0;size_t out=0;
    unsigned rpu_temporal=0,rpu_spatial=0;
    bool stripped=false;
    for(int i=0;i<frag.nb_units;i++){
        CodedBitstreamUnit *u=&frag.units[i];
        const AV1RawOBU *obu=u->content;
        // Spatial layers with distinct coded dimensions can be selected
        // using actual decoder output geometry; same-size layers cannot.
        unsigned spatial=obu?obu->header.spatial_id:0;
        if(spatial>=4){rc=AVERROR_INVALIDDATA;goto done;}
        if(prefix && (u->type==AV1_OBU_TEMPORAL_DELIMITER ||
            u->type==AV1_OBU_SEQUENCE_HEADER)){rc=AVERROR_INVALIDDATA;goto done;}
        if(u->type==AV1_OBU_FRAME || u->type==AV1_OBU_FRAME_HEADER){
            if(!obu){rc=AVERROR_INVALIDDATA;goto done;}
            const AV1RawFrameHeader *h=u->type==AV1_OBU_FRAME?&obu->obu.frame.header:&obu->obu.frame_header;
            if(h->show_frame || h->show_existing_frame){
                if((display_mask&(1u<<spatial)) || !prefix || rpu_spatial!=spatial ||
                    rpu_temporal!=obu->header.temporal_id){rc=AVERROR_INVALIDDATA;goto done;}
                widths[spatial]=(unsigned)h->frame_width_minus_1+1;
                heights[spatial]=(unsigned)h->frame_height_minus_1+1;
                exact_geometry[spatial]=h->render_width_minus_1==h->frame_width_minus_1 &&
                    h->render_height_minus_1==h->frame_height_minus_1;
                metadata[spatial]=prefix;prefix=NULL;
                display_mask|=1u<<spatial;displayed++;
            }else{
                if((display_mask&(1u<<spatial)) || (prefix &&
                    (rpu_spatial!=spatial || rpu_temporal!=obu->header.temporal_id))){
                    rc=AVERROR_INVALIDDATA;goto done;
                }
                // Parsing the RPU updates prediction/compression state.
                // Its snapshot belongs to a non-displayed picture, not
                // the later displayed frame, even when both share a packet.
                av_buffer_unref(&prefix);
            }
        }
        if(u->type==AV1_OBU_METADATA){
            if(!obu){rc=AVERROR_INVALIDDATA;goto done;}
            const AV1RawMetadata *m=&obu->obu.metadata;
            if(m->metadata_type==AV1_METADATA_TYPE_ITUT_T35){
                const AV1RawMetadataITUTT35 *t=&m->metadata.itut_t35;
                FFITUTT35 info={.country_code=t->itu_t_t35_country_code};
                int parsed=ff_itut_t35_parse_buffer(&info,t->payload,t->payload_size,FF_ITUT_T35_FLAG_COUNTRY_CODE);
                if(parsed<0){rc=parsed;goto done;}
                if(parsed>0 && info.provider_code==ITU_T_T35_PROVIDER_CODE_DOLBY){
                    DOVIContext *parser=spatial?&b->av1_spatial[spatial-1]:&b->parser;
                    if(prefix || (display_mask&(1u<<spatial)) ||
                        ff_dovi_rpu_parse(parser,info.payload,info.payload_size,AV_EF_CRCCHECK|AV_EF_EXPLODE)<0 ||
                        !ambient_mc_dovi_rpu_supported(parser)){rc=AVERROR_INVALIDDATA;goto done;}
                    AVDOVIMetadata *dv=NULL;
                    int bytes=ambient_mc_dovi_get_metadata(parser,&dv);
                    if(bytes<=0){rc=bytes<0?bytes:AVERROR_INVALIDDATA;goto done;}
                    prefix=av_buffer_create((uint8_t *)dv,bytes,NULL,NULL,0);
                    if(!prefix){av_free(dv);rc=AVERROR(ENOMEM);goto done;}
                    rpu_temporal=obu->header.temporal_id;rpu_spatial=spatial;stripped=true;
                    continue; // omit the complete Dolby OBU, retain unrelated metadata
                }
            }
        }
        if(!u->data || !u->data_size || u->data_size>(size_t)pkt->size-out){rc=AVERROR_INVALIDDATA;goto done;}
        memcpy(edited.data+out,u->data,u->data_size);out+=u->data_size;
    }
    if(prefix || !out){rc=AVERROR_INVALIDDATA;goto done;}
    if(!displayed){
        // Hidden-only packets can contain valid Dolby metadata. Strip it
        // before submission, but do not create an output metadata entry.
        if(stripped){
            av_shrink_packet(&edited,out);
            rc=av_packet_copy_props(&edited,pkt);
            if(rc<0)goto done;
            av_packet_unref(pkt);av_packet_move_ref(pkt,&edited);
        }
        rc=0;goto done;
    }
    if(pkt->pts==AV_NOPTS_VALUE || pkt->pts<0 ||
        !avctx->pkt_timebase.num || !avctx->pkt_timebase.den ||
        av_rescale_q(av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q),AV_TIME_BASE_Q,avctx->pkt_timebase)!=pkt->pts){
        rc=AVERROR_INVALIDDATA;goto done;
    }
    // More than one spatial output candidate is permitted only when
    // every layer's coded dimensions uniquely identify it. There must be
    // exactly one MediaCodec output per temporal unit, as in ordinary SVC.
    const bool geometry=display_mask!=1;
    if(geometry)for(unsigned i=0;i<4;i++)if(metadata[i]){
        if(!widths[i] || !heights[i] || !exact_geometry[i]){rc=AVERROR_INVALIDDATA;goto done;}
        for(unsigned j=i+1;j<4;j++)if(metadata[j] &&
            widths[i]==widths[j] && heights[i]==heights[j]){
            rc=AVERROR_INVALIDDATA;goto done;
        }
    }
    unsigned slots[4],available=0;
    for(unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++){
        if(b->pending[i].metadata && b->pending[i].pts==pkt->pts){rc=AVERROR_INVALIDDATA;goto done;}
        if(!b->pending[i].metadata && available<displayed)slots[available++]=i;
    }
    if(available<displayed){rc=AVERROR(ENOBUFS);goto done;}
    av_shrink_packet(&edited,out);
    rc=av_packet_copy_props(&edited,pkt);
    if(rc<0)goto done;
    av_packet_unref(pkt);av_packet_move_ref(pkt,&edited);
    unsigned n=0;
    for(unsigned i=0;i<4;i++)if(metadata[i]){
        b->pending[slots[n++]]=(struct ambient_mc_dovi_entry){.pts=pkt->pts,.metadata=metadata[i],
            .width=geometry?widths[i]:0,.height=geometry?heights[i]:0};
        metadata[i]=NULL;
    }
    rc=0;
done:
    av_buffer_unref(&prefix);
    for(unsigned i=0;i<4;i++)av_buffer_unref(&metadata[i]);
    av_packet_unref(&edited);
    ff_cbs_fragment_free(&frag);
    return rc;
}
/* Split only complete, explicitly delimited temporal units with a
 * losslessly represented, bitstream-declared constant display interval.
 * A packet PTS alone cannot identify several displayed pictures. */
static inline bool ambient_mc_av1_interval(const AV1RawSequenceHeader *seq,
    AVRational timebase,int64_t step)
{
    if(!seq || !seq->timing_info_present_flag ||
        !seq->timing_info.equal_picture_interval || timebase.num<=0 || timebase.den<=0 || step<=0)
        return false;
    const AV1RawTimingInfo *t=&seq->timing_info;
    uint64_t ticks=(uint64_t)t->num_ticks_per_picture_minus_1+1;
    if(!t->num_units_in_display_tick || !t->time_scale ||
        ticks>INT64_MAX/t->num_units_in_display_tick)return false;
    AVRational interval;
    if(!av_reduce(&interval.num,&interval.den,ticks*t->num_units_in_display_tick,
                  t->time_scale,INT_MAX))return false;
    return av_rescale_q_rnd(1,interval,timebase,AV_ROUND_DOWN)==step &&
           av_rescale_q_rnd(1,interval,timebase,AV_ROUND_UP)==step;
}
static inline int ambient_mc_dovi_av1_batch(struct ambient_mc_dovi *b,AVCodecContext *avctx,AVPacket *pkt)
{
    if(!b->av1 || !pkt || pkt->size<=0 || pkt->size>AMBIENT_FEL_AU_LIMIT ||
        ambient_mc_packet_configuration_changed(pkt) || b->av1_ready_count)
        return AVERROR_INVALIDDATA;
    int offsets[AMBIENT_MC_AV1_BATCH+1]={0};
    unsigned count=1,nals=0;
    bool initial_delimiter=false;
    for(int pos=0;pos<pkt->size;){
        AV1OBU obu={0};
        int size=ff_av1_extract_obu(&obu,pkt->data+pos,pkt->size-pos,avctx);
        if(size<=0 || size>pkt->size-pos || ++nals>4096)return AVERROR_INVALIDDATA;
        if(obu.type==AV1_OBU_TEMPORAL_DELIMITER){
            if(!pos)initial_delimiter=true;
            else{
                if(!initial_delimiter || count==AMBIENT_MC_AV1_BATCH)return AVERROR_INVALIDDATA;
                offsets[count++]=pos;
            }
        }
        pos+=size;
    }
    if(count==1)return ambient_mc_dovi_av1_packet(b,avctx,pkt);
    // Per-packet side data cannot generally be distributed across displays.
    if(pkt->side_data_elems || pkt->pts==AV_NOPTS_VALUE || pkt->pts<0 ||
        pkt->duration<=0 || pkt->duration%count || pkt->pts>INT64_MAX-pkt->duration)
        return AVERROR_INVALIDDATA;
    const int64_t step=pkt->duration/count;
    offsets[count]=pkt->size;
    int rc=0;
    for(unsigned i=0;i<count;i++){
        AVPacket *unit=&b->av1_ready[i];
        rc=av_new_packet(unit,offsets[i+1]-offsets[i]);
        if(rc<0)goto fail;
        memcpy(unit->data,pkt->data+offsets[i],unit->size);
        rc=av_packet_copy_props(unit,pkt);
        if(rc<0)goto fail;
        unit->pts=pkt->pts+(int64_t)i*step;unit->duration=step;
        for(unsigned j=0;j<AMBIENT_MC_DOVI_CAPACITY;j++)
            if(b->pending[j].metadata && b->pending[j].pts==unit->pts){rc=AVERROR_INVALIDDATA;goto fail;}
        if(i){unit->dts=AV_NOPTS_VALUE;unit->flags&=~AV_PKT_FLAG_KEY;}
        rc=ambient_mc_dovi_av1_packet(b,avctx,unit);
        if(rc<0)goto fail;
        const CodedBitstreamAV1Context *c=b->av1->priv_data;
        bool display=false;
        for(unsigned j=0;j<AMBIENT_MC_DOVI_CAPACITY;j++)
            if(b->pending[j].metadata && b->pending[j].pts==unit->pts){display=true;break;}
        if(!display || !ambient_mc_av1_interval(c->sequence_header,avctx->pkt_timebase,step)){
            rc=AVERROR_INVALIDDATA;goto fail;
        }
    }
    av_packet_unref(pkt);av_packet_move_ref(pkt,&b->av1_ready[0]);
    b->av1_ready_next=1;b->av1_ready_count=count;
    return 0;
fail:
    // The CBS/Dolby state has consumed part of the aggregate. Do not retry
    // this packet or leak an unsubmitted display into a later session.
    ambient_mc_dovi_flush(b);b->failed=true;return rc;
}
#endif
/* The decoder consumes the already parsed/stripped remainder before it
 * obtains another demux packet. Never parse those units a second time. */
static inline bool ambient_mc_dovi_take_av1_batch(struct ambient_mc_dovi *b,AVPacket *pkt)
{
#if CONFIG_AV1_DECODER
    if(!b->failed && b->av1_ready_next<b->av1_ready_count){
        av_packet_move_ref(pkt,&b->av1_ready[b->av1_ready_next++]);
        if(b->av1_ready_next==b->av1_ready_count)b->av1_ready_next=b->av1_ready_count=0;
        return true;
    }
#endif
    return false;
}
static inline int ambient_mc_dovi_packet(struct ambient_mc_dovi *b,AVCodecContext *avctx,AVPacket *pkt)
{
#if CONFIG_HEVC_DECODER || CONFIG_AV1_DECODER
    struct ambient_mc_rpu_pair pair={0};
    if (!b->active || b->hdrplus || b->failed || ambient_mc_packet_configuration_changed(pkt))return AVERROR_INVALIDDATA;
#if CONFIG_AV1_DECODER
    if(b->parser.cfg.dv_profile==10)return ambient_mc_dovi_av1_batch(b,avctx,pkt);
#endif
    const bool mel=b->parser.cfg.dv_profile==7;
    int picture=ambient_mc_dovi_pair_au(pkt,&pair,mel && !b->split_track,b->split_track);
    struct ambient_rpu_au au=pair.primary;
    // Parameter-only MEL packets may contain wrapped EL parameters.
    // They never reach the hardware decoder with those units attached.
    if(picture<0)return picture;
    if(!picture){
        if(!mel || !au.has_nonbase_layer)return 0;
        int ret=av_packet_make_writable(pkt);
        if(ret<0)return ret;
        size_t bytes=pkt->size;
        if(!ambient_fel_strip_el(pkt->data,&bytes))return AVERROR_INVALIDDATA;
        av_shrink_packet(pkt,bytes);return 0;
    }
    if (pkt->pts==AV_NOPTS_VALUE || pkt->pts<0 || !avctx->pkt_timebase.num ||
        !avctx->pkt_timebase.den) return AVERROR_INVALIDDATA;
    // MediaCodec's timestamp is in microseconds. Require a lossless roundtrip.
    int64_t pts=av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q);
    if (av_rescale_q(pts,AV_TIME_BASE_Q,avctx->pkt_timebase)!=pkt->pts)
        return AVERROR_INVALIDDATA;
    unsigned slot=AMBIENT_MC_DOVI_CAPACITY;
    for (unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++) {
        bool used=b->pending[i].metadata || b->pending[i].no_metadata;
        if (used && b->pending[i].pts==pkt->pts) return AVERROR_INVALIDDATA;
        if (!used && slot==AMBIENT_MC_DOVI_CAPACITY) slot=i;
    }
    if (slot==AMBIENT_MC_DOVI_CAPACITY) return AVERROR(ENOBUFS);
    if(picture==2){
        b->pending[slot]=(struct ambient_mc_dovi_entry){.pts=pkt->pts,.no_metadata=true};
        return 0;
    }
    uint8_t *rpu=av_mallocz(au.payload_size+AV_INPUT_BUFFER_PADDING_SIZE);
    if (!rpu) return AVERROR(ENOMEM);
    size_t written=0;
    int rc=ambient_rpu_unescape(pkt->data+au.payload_start,au.payload_size,rpu,au.payload_size,&written)
        ? ff_dovi_rpu_parse(&b->parser,rpu,written,AV_EF_CRCCHECK|AV_EF_EXPLODE)
        : AVERROR_INVALIDDATA;
    av_free(rpu);
    bool companion=pair.companion_size!=0;
    if (rc<0 || !ambient_mc_dovi_rpu_supported_pair(&b->parser,companion) ||
        (companion && !ambient_mc_dovi_companion_crc(pkt->data+pair.companion_start,pair.companion_size)) ||
        (b->split_track && b->parser.header.disable_residual_flag)) return AVERROR_INVALIDDATA;
    AVDOVIMetadata *metadata=NULL;
    int size=ambient_mc_dovi_get_metadata_pair(&b->parser,&metadata,companion);
    if (size<=0) return size<0?size:AVERROR_INVALIDDATA;
    if(companion && b->tpb_experimental && b->parser.header.disable_residual_flag){
        uint8_t *raw=av_malloc(pair.companion_size);
        struct ambient_tpb_wire *wire=av_mallocz(sizeof(*wire));
        size_t written=0;
        if(raw && wire && ambient_rpu_unescape(pkt->data+pair.companion_start,pair.companion_size,raw,pair.companion_size,&written) &&
           ambient_tpb_wire_decode(raw,written,b->parser.header.rpu_format,
                b->parser.mapping->num_x_partitions,b->parser.mapping->num_y_partitions,wire)){
            uint8_t *expanded=av_realloc(metadata,(size_t)size+sizeof(*wire));
            if(!expanded){av_free(raw);av_free(wire);av_free(metadata);return AVERROR(ENOMEM);}
            metadata=(AVDOVIMetadata*)expanded;
            memcpy(expanded+size,wire,sizeof(*wire));size+=sizeof(*wire);
        }
        av_free(raw);av_free(wire);
    }
    AVBufferRef *ref=av_buffer_create((uint8_t *)metadata,size,NULL,NULL,0);
    if (!ref) { av_free(metadata); return AVERROR(ENOMEM); }
    rc=av_packet_make_writable(pkt);
    if (rc<0) { av_buffer_unref(&ref); return rc; }
    memmove(pkt->data+au.nal_start,pkt->data+pair.strip_end,pkt->size-pair.strip_end);
    av_shrink_packet(pkt,pkt->size-(pair.strip_end-au.nal_start));
    if(mel && au.has_nonbase_layer){
        size_t bytes=pkt->size;
        if(!ambient_fel_strip_el(pkt->data,&bytes)){
            av_buffer_unref(&ref);return AVERROR_INVALIDDATA;
        }
        av_shrink_packet(pkt,bytes);
    }
    // Original PTS and other packet properties are unchanged.
    b->pending[slot]=(struct ambient_mc_dovi_entry){.pts=pkt->pts,.metadata=ref};
    return 0;
#else
    return AVERROR(ENOSYS);
#endif
}
static inline int ambient_mc_dovi_receive(struct ambient_mc_dovi *b,AVCodecContext *avctx,
    MediaCodecDecContext *ctx,AVFrame *frame,bool wait)
{
    if(b->failed)return AVERROR_INVALIDDATA;
    int rc=ff_mediacodec_dec_receive(avctx,ctx,frame,wait);
    if (rc<0 || !b->active) return rc;
    struct ambient_mc_dovi_entry *match=NULL;
    for (unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++) {
        struct ambient_mc_dovi_entry *e=&b->pending[i];
        if ((!e->metadata && !e->no_metadata) || e->pts!=frame->pts) continue;
        if(e->width && (frame->width<=0 || frame->height<=0 ||
            e->width!=(unsigned)frame->width || e->height!=(unsigned)frame->height))continue;
        if(match){match=NULL;goto failed;}
        match=e;
    }
    if(match){
        enum AVFrameSideDataType type=b->hdrplus?AV_FRAME_DATA_DYNAMIC_HDR_PLUS:AV_FRAME_DATA_DOVI_METADATA;
        if (av_frame_get_side_data(frame,type) ||
            (b->hdrplus && av_frame_get_side_data(frame,AV_FRAME_DATA_DOVI_METADATA)) ||
            av_frame_get_side_data(frame,AV_FRAME_DATA_DOVI_RPU_BUFFER) ||
            (match->metadata && !av_frame_new_side_data_from_buf(frame,type,match->metadata)))
            goto failed;
        match->metadata=NULL;
        // The hardware chose one spatial output. Retire the other
        // candidates atomically; a second output at this PTS fails closed.
        for(unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++){
            struct ambient_mc_dovi_entry *e=&b->pending[i];
            if(e==match || ((e->metadata || e->no_metadata) && e->pts==frame->pts)){
                av_buffer_unref(&e->metadata);*e=(struct ambient_mc_dovi_entry){0};
            }
        }
        return rc;
    }
failed:
    b->failed=true;
    av_frame_unref(frame);
    return AVERROR_INVALIDDATA;
}
#endif
