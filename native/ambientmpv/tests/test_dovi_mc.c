/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Host test using the pinned FFmpeg parser and a mocked codec output port.
 * Real MediaCodec/AHB sampling still requires a physical Android device.
 */
#include <assert.h>
#include "libavcodec/avcodec.h"
#include "libavutil/dovi_meta.h"
#include "libavutil/mem.h"
#include "dovi_rpu.h"
typedef struct MediaCodecDecContext { int64_t pts; } MediaCodecDecContext;
static int ff_mediacodec_dec_receive(AVCodecContext *avctx,MediaCodecDecContext *s,
    AVFrame *frame,bool wait)
{
    (void)avctx;(void)wait;
    frame->pts=s->pts;
    return 0;
}
#include "ambient_mpv_dovi_mc.h"

static AVPacket *fixture(int64_t pts,unsigned peak)
{
    AVDOVIMetadata *m=av_dovi_metadata_alloc(NULL);
    assert(m);
    *av_dovi_get_header(m)=(AVDOVIRpuDataHeader){
        .rpu_type=2,.vdr_rpu_profile=1,.coef_data_type=RPU_COEFF_FIXED,
        .coef_log2_denom=13,.bl_bit_depth=10,.el_bit_depth=10,.vdr_bit_depth=12,
        .disable_residual_flag=1,
    };
    AVDOVIDataMapping *map=av_dovi_get_mapping(m);
    map->num_x_partitions=map->num_y_partitions=1;
    map->nlq_method_idc=AV_DOVI_NLQ_NONE;
    for(unsigned i=0;i<3;i++){
        AVDOVIReshapingCurve *c=&map->curves[i];
        c->num_pivots=2;c->pivots[1]=1023;c->mapping_idc[0]=AV_DOVI_MAPPING_POLYNOMIAL;
        c->poly_order[0]=1;c->poly_coef[0][1]=8192;
    }
    *av_dovi_get_color(m)=ff_dovi_color_default;
    av_dovi_get_color(m)->source_max_pq=peak;
    DOVIContext enc={0};enc.cfg.dv_profile=8;
    uint8_t *escaped=NULL;int n=0;
    assert(ff_dovi_rpu_generate(&enc,m,FF_DOVI_WRAP_NAL,&escaped,&n)==0);
    // One synthetic BL NAL and one genuine generated RPU. The BL bytes
    // are not decoded by the mock, only the packet contract is tested.
    const uint8_t prefix[]={0,0,0,1,0x26,1,0x80,0,0,0,1,0x7c,1};
    AVPacket *pkt=av_packet_alloc();
    assert(pkt && av_new_packet(pkt,sizeof(prefix)+n)==0);
    memcpy(pkt->data,prefix,sizeof(prefix));memcpy(pkt->data+sizeof(prefix),escaped,n);
    pkt->pts=pts;
    av_free(escaped);av_free(m);ff_dovi_ctx_unref(&enc);
    return pkt;
}
static unsigned take_peak(struct ambient_mc_dovi *b,AVCodecContext *ctx,int64_t pts)
{
    AVFrame *f=av_frame_alloc();assert(f);
    MediaCodecDecContext mock={pts};
    assert(ambient_mc_dovi_receive(b,ctx,&mock,f,false)==0);
    AVFrameSideData *side=av_frame_get_side_data(f,AV_FRAME_DATA_DOVI_METADATA);
    assert(side);
    unsigned peak=av_dovi_get_color((const AVDOVIMetadata *)side->data)->source_max_pq;
    av_frame_free(&f);
    return peak;
}
int main(void)
{
    AVCodecContext *ctx=avcodec_alloc_context3(NULL);assert(ctx);
    ctx->codec_id=AV_CODEC_ID_HEVC;ctx->pkt_timebase=(AVRational){1,1000};
    AVPacketSideData *side=av_packet_side_data_new(&ctx->coded_side_data,
        &ctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF,sizeof(AVDOVIDecoderConfigurationRecord),0);
    assert(side);
    AVDOVIDecoderConfigurationRecord *cfg=(void *)side->data;
    *cfg=(AVDOVIDecoderConfigurationRecord){.dv_profile=8,.dv_bl_signal_compatibility_id=1,
        .rpu_present_flag=1,.bl_present_flag=1};
    struct ambient_mc_dovi b={0};assert(ambient_mc_dovi_init(&b,ctx)==0);
    AVPacket *a=fixture(0,3000),*c=fixture(40,3500),*duplicate=fixture(40,3000);
    assert(ambient_mc_dovi_packet(&b,ctx,a)==0 && a->size==7);
    assert(ambient_mc_dovi_packet(&b,ctx,c)==0 && c->size==7);
    assert(ambient_mc_dovi_packet(&b,ctx,duplicate)<0);
    assert(take_peak(&b,ctx,40)==3500);
    assert(take_peak(&b,ctx,0)==3000);
    AVFrame *missing=av_frame_alloc();assert(missing);
    MediaCodecDecContext mock={40};
    assert(ambient_mc_dovi_receive(&b,ctx,&mock,missing,false)<0);
    assert(!av_frame_get_side_data(missing,AV_FRAME_DATA_DOVI_METADATA));
    AVPacket *pending=fixture(80,3200);
    assert(ambient_mc_dovi_packet(&b,ctx,pending)==0);
    ambient_mc_dovi_flush(&b);mock.pts=80;
    assert(ambient_mc_dovi_receive(&b,ctx,&mock,missing,false)<0);
    AVPacket *invalid=fixture(120,3200);invalid->data[invalid->size-2]^=1;
    assert(ambient_mc_dovi_packet(&b,ctx,invalid)<0);
    ambient_mc_dovi_close(&b);
    cfg->el_present_flag=1;
    assert(ambient_mc_dovi_init(&b,ctx)<0);
    av_packet_free(&a);av_packet_free(&c);av_packet_free(&duplicate);
    av_packet_free(&pending);av_packet_free(&invalid);av_frame_free(&missing);avcodec_free_context(&ctx);
}
