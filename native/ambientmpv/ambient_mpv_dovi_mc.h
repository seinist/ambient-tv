/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Private FFmpeg MediaCodec integration. Only single-layer P8.1 is admitted.
 * Strip RPU before hardware submission, attach the original parsed metadata
 * to the exact returned frame. No FIFO or last-metadata fallback.
 */
#ifndef AMBIENT_MPV_DOVI_MC_H
#define AMBIENT_MPV_DOVI_MC_H
#include "config_components.h"
#include "libavutil/dovi_meta.h"
#include "libavutil/mathematics.h"
#include "libavutil/mem.h"
#include "ambient_mpv_dovi_au.h"
#include "ambient_mpv_hdr10plus_mc.h"

#if CONFIG_HEVC_DECODER
#include "dovi_rpu.h"
#endif
#define AMBIENT_MC_DOVI_CAPACITY 64
struct ambient_mc_dovi_entry {
    int64_t pts;
    AVBufferRef *metadata;
};
struct ambient_mc_dovi {
    bool active,hdrplus,failed;
#if CONFIG_HEVC_DECODER
    DOVIContext parser;
#endif
    struct ambient_mc_dovi_entry pending[AMBIENT_MC_DOVI_CAPACITY];
};

static inline void ambient_mc_dovi_flush(struct ambient_mc_dovi *b)
{
    for (unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++)
        av_buffer_unref(&b->pending[i].metadata);
    b->failed=false;
#if CONFIG_HEVC_DECODER
    if (b->active && !b->hdrplus) ff_dovi_ctx_flush(&b->parser);
#endif
}
static inline void ambient_mc_dovi_close(struct ambient_mc_dovi *b)
{
    ambient_mc_dovi_flush(b);
#if CONFIG_HEVC_DECODER
    if (b->active && !b->hdrplus) ff_dovi_ctx_unref(&b->parser);
#endif
    b->active=false;b->hdrplus=false;
}
static inline int ambient_mc_dovi_init(struct ambient_mc_dovi *b, AVCodecContext *avctx)
{
#if CONFIG_HEVC_DECODER
    const AVPacketSideData *side=av_packet_side_data_get(avctx->coded_side_data,
        avctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF);
    if (avctx->codec_id!=AV_CODEC_ID_HEVC || !side ||
        side->size<sizeof(AVDOVIDecoderConfigurationRecord)) return AVERROR_INVALIDDATA;
    const AVDOVIDecoderConfigurationRecord *cfg=(const void *)side->data;
    if (cfg->dv_profile!=8 || cfg->dv_bl_signal_compatibility_id!=1 ||
        !cfg->bl_present_flag || !cfg->rpu_present_flag || cfg->el_present_flag ||
        cfg->dv_md_compression>1) return AVERROR_INVALIDDATA;
    b->hdrplus=false;
    b->parser.logctx=avctx;
    b->parser.cfg=*cfg;
    b->active=true;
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
static inline int ambient_mc_hdr10plus_packet(struct ambient_mc_dovi *b,AVCodecContext *avctx,AVPacket *pkt)
{
    if(!b->active || !b->hdrplus || b->failed)return AVERROR_INVALIDDATA;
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
    b->pending[slot]=(struct ambient_mc_dovi_entry){pkt->pts,metadata};
    return 0;
}
#if CONFIG_HEVC_DECODER
/* Require exactly one recognized RPU on each base-layer picture and reject
 * unknown type-62/63 units as well. The BSF supplies Annex B, not hvcC. */
static inline int ambient_mc_dovi_au(const AVPacket *pkt,struct ambient_rpu_au *au)
{
    if (!pkt || pkt->size<=0 || pkt->size>AMBIENT_FEL_AU_LIMIT)
        return AVERROR_INVALIDDATA;
    enum ambient_rpu_status status=ambient_rpu_find(pkt->data,pkt->size,0,au);
    if(status==AMBIENT_RPU_INVALID || au->has_nonbase_layer)
        return AVERROR_INVALIDDATA;
    unsigned pictures=0,nals=0;
    for (size_t cursor=0;cursor<(size_t)pkt->size;) {
        size_t data,end,prefix;
        size_t start=ambient_rpu_start_code(pkt->data,pkt->size,cursor,&prefix);
        if (++nals>4096 || !prefix || !ambient_fel_nal_bounds(pkt->data,pkt->size,cursor,0,&data,&end))
            return AVERROR_INVALIDDATA;
        unsigned type=(pkt->data[data]>>1)&63;
        if (type>=62 && (type!=62 || status!=AMBIENT_RPU_FOUND ||
                         start!=au->nal_start || end!=au->nal_end))
            return AVERROR_INVALIDDATA;
        if(type<=31){
            if(end-data<3)return AVERROR_INVALIDDATA;
            if(pkt->data[data+2]&0x80){if(++pictures!=1)return AVERROR_INVALIDDATA;}
            else if(!pictures)return AVERROR_INVALIDDATA;
        }
        cursor=end;
    }
    if(!au->has_vcl && status==AMBIENT_RPU_NONE)return 0;
    return pictures==1 && status==AMBIENT_RPU_FOUND?1:AVERROR_INVALIDDATA;
}
#endif
static inline int ambient_mc_dovi_packet(struct ambient_mc_dovi *b,AVCodecContext *avctx,AVPacket *pkt)
{
#if CONFIG_HEVC_DECODER
    struct ambient_rpu_au au={0};
    if (!b->active || b->hdrplus || b->failed)return AVERROR_INVALIDDATA;
    int picture=ambient_mc_dovi_au(pkt,&au);
    if(picture<=0)return picture;
    if (pkt->pts==AV_NOPTS_VALUE || pkt->pts<0 || !avctx->pkt_timebase.num ||
        !avctx->pkt_timebase.den) return AVERROR_INVALIDDATA;
    // MediaCodec's timestamp is in microseconds. Require a lossless roundtrip.
    int64_t pts=av_rescale_q(pkt->pts,avctx->pkt_timebase,AV_TIME_BASE_Q);
    if (av_rescale_q(pts,AV_TIME_BASE_Q,avctx->pkt_timebase)!=pkt->pts)
        return AVERROR_INVALIDDATA;
    unsigned slot=AMBIENT_MC_DOVI_CAPACITY;
    for (unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++) {
        if (b->pending[i].metadata && b->pending[i].pts==pkt->pts) return AVERROR_INVALIDDATA;
        if (!b->pending[i].metadata && slot==AMBIENT_MC_DOVI_CAPACITY) slot=i;
    }
    if (slot==AMBIENT_MC_DOVI_CAPACITY) return AVERROR(ENOBUFS);
    uint8_t *rpu=av_mallocz(au.payload_size+AV_INPUT_BUFFER_PADDING_SIZE);
    if (!rpu) return AVERROR(ENOMEM);
    size_t written=0;
    int rc=ambient_rpu_unescape(pkt->data+au.payload_start,au.payload_size,rpu,au.payload_size,&written)
        ? ff_dovi_rpu_parse(&b->parser,rpu,written,AV_EF_CRCCHECK|AV_EF_EXPLODE)
        : AVERROR_INVALIDDATA;
    av_free(rpu);
    if (rc<0 || !b->parser.mapping || !b->parser.color) return AVERROR_INVALIDDATA;
    const AVDOVIRpuDataHeader *h=&b->parser.header;
    if (!h->disable_residual_flag || h->bl_bit_depth!=10 ||
        h->bl_video_full_range_flag || h->ext_mapping_idc_0_4 ||
        h->ext_mapping_idc_5_7 || h->el_spatial_resampling_filter_flag ||
        b->parser.mapping->nlq_method_idc!=AV_DOVI_NLQ_NONE)
        return AVERROR_INVALIDDATA;
    AVDOVIMetadata *metadata=NULL;
    int size=ff_dovi_get_metadata(&b->parser,&metadata);
    if (size<=0) return size<0?size:AVERROR_INVALIDDATA;
    AVBufferRef *ref=av_buffer_create((uint8_t *)metadata,size,NULL,NULL,0);
    if (!ref) { av_free(metadata); return AVERROR(ENOMEM); }
    rc=av_packet_make_writable(pkt);
    if (rc<0) { av_buffer_unref(&ref); return rc; }
    memmove(pkt->data+au.nal_start,pkt->data+au.nal_end,pkt->size-au.nal_end);
    av_shrink_packet(pkt,pkt->size-(au.nal_end-au.nal_start));
    // Original PTS and other packet properties are unchanged.
    b->pending[slot]=(struct ambient_mc_dovi_entry){pkt->pts,ref};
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
    for (unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++) {
        struct ambient_mc_dovi_entry *e=&b->pending[i];
        if (!e->metadata || e->pts!=frame->pts) continue;
        enum AVFrameSideDataType type=b->hdrplus?AV_FRAME_DATA_DYNAMIC_HDR_PLUS:AV_FRAME_DATA_DOVI_METADATA;
        if (av_frame_get_side_data(frame,type) ||
            (b->hdrplus && av_frame_get_side_data(frame,AV_FRAME_DATA_DOVI_METADATA)) ||
            av_frame_get_side_data(frame,AV_FRAME_DATA_DOVI_RPU_BUFFER) ||
            !av_frame_new_side_data_from_buf(frame,type,e->metadata))
            break;
        e->metadata=NULL;
        return rc;
    }
    b->failed=true;
    av_frame_unref(frame);
    return AVERROR_INVALIDDATA;
}
#endif
