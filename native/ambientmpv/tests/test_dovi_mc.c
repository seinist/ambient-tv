/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Host test using the pinned FFmpeg parser and a mocked codec output port.
 * Real MediaCodec/AHB sampling still requires a physical Android device.
 */
#include <assert.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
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

static AVDOVIMetadata *fixture_metadata(unsigned peak)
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
    return m;
}
static AVPacket *fixture(int64_t pts,unsigned peak)
{
    AVDOVIMetadata *m=fixture_metadata(peak);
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
static AVPacket *extra_picture(const AVPacket *original)
{
    const uint8_t second[]={0,0,0,1,0x26,1,0x80};
    AVPacket *pkt=av_packet_clone(original);assert(pkt);
    int end=pkt->size;
    assert(av_grow_packet(pkt,sizeof(second))==0);
    memcpy(pkt->data+end,second,sizeof(second));
    return pkt;
}
static void parameter_only(struct ambient_mc_dovi *b,AVCodecContext *ctx)
{
    const uint8_t aud[]={0,0,0,1,0x46,1,0x50};
    AVPacket *pkt=av_packet_alloc();assert(pkt&&av_new_packet(pkt,sizeof(aud))==0);
    memcpy(pkt->data,aud,sizeof(aud));pkt->pts=AV_NOPTS_VALUE;
    int rc=b->hdrplus?ambient_mc_hdr10plus_packet(b,ctx,pkt):ambient_mc_dovi_packet(b,ctx,pkt);
    assert(rc==0 && pkt->size==sizeof(aud) && !memcmp(pkt->data,aud,sizeof(aud)));
    for(unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++)assert(!b->pending[i].metadata);
    av_packet_free(&pkt);
}
static void test_hdr10plus(void)
{
    AVCodecContext *ctx=avcodec_alloc_context3(NULL);assert(ctx);
    ctx->codec_id=AV_CODEC_ID_HEVC;ctx->pkt_timebase=(AVRational){1,1000};
    struct ambient_mc_dovi b={0};assert(ambient_mc_hdr10plus_init(&b,ctx)==0);
    parameter_only(&b,ctx);
    AVDynamicHDRPlus *m=av_dynamic_hdr_plus_alloc(NULL);assert(m);
    m->application_version=1;m->num_windows=2;
    m->targeted_system_display_maximum_luminance=(AVRational){1000,1};
    for(unsigned i=0;i<2;i++){
        AVHDRPlusColorTransformParams *w=&m->params[i];
        for(unsigned j=0;j<3;j++)w->maxscl[j]=(AVRational){10000,100000};
        w->average_maxrgb=(AVRational){5000,100000};
        w->fraction_bright_pixels=(AVRational){0,1000};
        if(i){
            w->window_upper_left_corner_x=w->window_upper_left_corner_y=(AVRational){4,1};
            w->window_lower_right_corner_x=w->window_lower_right_corner_y=(AVRational){40,1};
            w->center_of_ellipse_x=w->center_of_ellipse_y=22;
            w->semimajor_axis_internal_ellipse=8;
            w->semimajor_axis_external_ellipse=16;
            w->semiminor_axis_external_ellipse=12;
            w->overlap_process_option=1;
        }
    }
    uint8_t *body=NULL;size_t n=0;
    assert(av_dynamic_hdr_plus_to_t35(m,&body,&n)==0);
    uint8_t rbsp[2048],ebsp[4096];size_t pos=0,out=0;
    const uint8_t other[]={144,4,1,2,3,4};
    const uint8_t sig[]={0xb5,0,0x3c,0,1,4};
    memcpy(rbsp,other,sizeof(other));pos+=sizeof(other);
    rbsp[pos++]=4;size_t size=n+sizeof(sig);
    while(size>=255){rbsp[pos++]=255;size-=255;}
    rbsp[pos++]=size;
    assert(pos+sizeof(sig)+n+1<sizeof(rbsp));
    memcpy(rbsp+pos,sig,sizeof(sig));pos+=sizeof(sig);
    memcpy(rbsp+pos,body,n);pos+=n;rbsp[pos++]=0x80;
    const uint8_t prefix[]={0,0,0,1,0x26,1,0x80,0,0,0,1,0x4e,1};
    memcpy(ebsp,prefix,sizeof(prefix));out=sizeof(prefix);
    assert(ambient_mc_sei_emit(ebsp,sizeof(ebsp),&out,rbsp,pos));
    AVPacket *pkt=av_packet_alloc();assert(pkt&&av_new_packet(pkt,out)==0);
    memcpy(pkt->data,ebsp,out);pkt->pts=80;
    AVPacket *multiple=extra_picture(pkt);
    assert(ambient_mc_hdr10plus_packet(&b,ctx,multiple)<0);
    av_packet_free(&multiple);
    assert(ambient_mc_hdr10plus_packet(&b,ctx,pkt)==0);
    assert(pkt->size==sizeof(prefix)+sizeof(other)+1);
    assert(!memcmp(pkt->data,prefix,sizeof(prefix)));
    assert(!memcmp(pkt->data+sizeof(prefix),other,sizeof(other)));
    assert(pkt->data[pkt->size-1]==0x80);
    AVFrame *frame=av_frame_alloc();assert(frame);
    MediaCodecDecContext mock={80};
    assert(ambient_mc_dovi_receive(&b,ctx,&mock,frame,false)==0);
    AVFrameSideData *side=av_frame_get_side_data(frame,AV_FRAME_DATA_DYNAMIC_HDR_PLUS);
    assert(side&&((AVDynamicHDRPlus *)side->data)->num_windows==2);
    assert(!av_frame_get_side_data(frame,AV_FRAME_DATA_DOVI_METADATA));
    assert(ambient_mc_hdr10plus_packet(&b,ctx,pkt)<0);
    ambient_mc_dovi_close(&b);av_frame_free(&frame);av_packet_free(&pkt);
    av_free(body);av_free(m);avcodec_free_context(&ctx);
}
/* Synthetic common-envelope test only: no assertion that the bytes are an
 * actual Dolby Type-3 payload. Uses an independent MPEG-2 CRC generator. */
static uint32_t companion_crc(const uint8_t *p,size_t n)
{
    uint32_t crc=UINT32_MAX;
    for(size_t i=0;i<n;i++){
        crc^=(uint32_t)p[i]<<24;
        for(unsigned j=0;j<8;j++)crc=(crc<<1)^((crc>>31)?UINT32_C(0x04c11db7):0);
    }
    return crc;
}
static void append_companion(AVPacket *pkt,bool corrupt)
{
    uint8_t raw[]={25,0x0c,0x55,0x22,0,0,0,0,0x80};
    uint32_t crc=companion_crc(raw+1,3);
    for(unsigned i=0;i<4;i++)raw[4+i]=crc>>(24-8*i);
    if(corrupt)raw[2]^=1;
    uint8_t escaped[32]={0,0,0,1,0x7c,1};unsigned n=6,zeros=0;
    for(unsigned i=0;i<sizeof(raw);i++){
        if(zeros>=2 && raw[i]<=3){escaped[n++]=3;zeros=0;}
        escaped[n++]=raw[i];zeros=raw[i]?0:zeros+1;
    }
    int old=pkt->size;
    assert(!av_grow_packet(pkt,n));memcpy(pkt->data+old,escaped,n);
}
static void tpb_put(uint8_t *raw,unsigned *bit,unsigned value,unsigned n)
{
    while(n--){
        raw[*bit/8]|=((value>>n)&1u)<<(7-*bit%8);
        ++*bit;
    }
}
static void append_tpb_companion(AVPacket *pkt,unsigned format)
{
    uint8_t raw[128]={0};unsigned bit=0;
    tpb_put(raw,&bit,25,8);tpb_put(raw,&bit,3,6);tpb_put(raw,&bit,format,11);
    tpb_put(raw,&bit,3,3);tpb_put(raw,&bit,0,1);
    for(unsigned c=0;c<3;c++){
        if(c)tpb_put(raw,&bit,1,1);
        else for(unsigned a=0;a<3;a++){
            tpb_put(raw,&bit,2,3);tpb_put(raw,&bit,1,1);
        }
        for(unsigned i=0;i<8;i++){
            if(!c)tpb_put(raw,&bit,0,1);
            tpb_put(raw,&bit,0x3800,16);
        }
    }
    tpb_put(raw,&bit,0,1);
    while(bit%8)tpb_put(raw,&bit,0,1);
    uint32_t crc=companion_crc(raw+1,bit/8-1);
    tpb_put(raw,&bit,crc,32);tpb_put(raw,&bit,0x80,8);
    uint8_t escaped[256]={0,0,0,1,0x7c,1};unsigned n=6,zeros=0;
    for(unsigned i=0;i<bit/8;i++){
        if(zeros>=2 && raw[i]<=3){escaped[n++]=3;zeros=0;}
        escaped[n++]=raw[i];zeros=raw[i]?0:zeros+1;
    }
    int old=pkt->size;
    assert(!av_grow_packet(pkt,n));memcpy(pkt->data+old,escaped,n);
}
static void test_extended_mapping(void)
{
    // Test actual generated/parsed type-2 syntax through the exact-PTS bridge.
    for(unsigned mode=0;mode<32;mode++){
        AVDOVIMetadata *m=fixture_metadata(3500);
        AVDOVIRpuDataHeader *h=av_dovi_get_header(m);
        h->ext_mapping_idc_0_4=mode;
        for(unsigned i=0;i<3;i++){
            AVDOVIReshapingCurve *curve=&av_dovi_get_mapping(m)->curves[i];
            curve->poly_coef[0][0]=1024;curve->poly_coef[0][1]=4096;
        }
        DOVIContext enc={0};enc.cfg.dv_profile=8;
        uint8_t *raw=NULL;int n=0;
        assert(ff_dovi_rpu_generate(&enc,m,FF_DOVI_WRAP_NAL,&raw,&n)==0);
        const uint8_t prefix[]={0,0,0,1,0x26,1,0x80,0,0,0,1,0x7c,1};
        AVPacket *pkt=av_packet_alloc();assert(pkt&&av_new_packet(pkt,sizeof(prefix)+n)==0);
        memcpy(pkt->data,prefix,sizeof(prefix));memcpy(pkt->data+sizeof(prefix),raw,n);pkt->pts=40;
        AVCodecContext *ctx=avcodec_alloc_context3(NULL);assert(ctx);
        ctx->codec_id=AV_CODEC_ID_HEVC;ctx->pkt_timebase=(AVRational){1,1000};
        AVPacketSideData *side=av_packet_side_data_new(&ctx->coded_side_data,
            &ctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF,sizeof(AVDOVIDecoderConfigurationRecord),0);
        assert(side);
        *(AVDOVIDecoderConfigurationRecord*)side->data=(AVDOVIDecoderConfigurationRecord){
            .dv_profile=8,.dv_bl_signal_compatibility_id=1,.rpu_present_flag=1,.bl_present_flag=1};
        struct ambient_mc_dovi b={0};assert(!ambient_mc_dovi_init(&b,ctx));
        int rc=ambient_mc_dovi_packet(&b,ctx,pkt);
        if(mode==5){
            assert(rc<0);
            AVPacket *bad=av_packet_clone(pkt);assert(bad);
            append_companion(bad,true);
            assert(ambient_mc_dovi_packet(&b,ctx,bad)<0);
            av_packet_free(&bad);
            ambient_mc_dovi_flush(&b);
            append_companion(pkt,false);
            struct ambient_mc_rpu_pair pair={0};
            assert(ambient_mc_dovi_pair_au(pkt,&pair,false,false)==1 && pair.companion_size);
            assert(ambient_mc_dovi_companion_crc(pkt->data+pair.companion_start,pair.companion_size));
            AVPacket *dup=av_packet_clone(pkt);assert(dup);
            append_companion(dup,false);
            assert(ambient_mc_dovi_packet(&b,ctx,dup)<0);
            av_packet_free(&dup);
            rc=ambient_mc_dovi_packet(&b,ctx,pkt);
        }
        {
            assert(rc==0 && pkt->size==7);
            AVFrame *f=av_frame_alloc();assert(f);
            MediaCodecDecContext mock={40};
            assert(!ambient_mc_dovi_receive(&b,ctx,&mock,f,false));
            AVFrameSideData *sd=av_frame_get_side_data(f,AV_FRAME_DATA_DOVI_METADATA);assert(sd);
            const AVDOVIMetadata *dv=(const AVDOVIMetadata*)sd->data;
            assert(av_dovi_get_header(dv)->ext_mapping_idc_0_4==mode);
            for(unsigned i=0;i<3;i++){
                const AVDOVIReshapingCurve *curve=&av_dovi_get_mapping(dv)->curves[i];
                assert(curve->poly_coef[0][0]==(mode==1?0:1024));
                assert(curve->poly_coef[0][1]==(mode==1?8192:4096));
                // The original parser mapping is not mutated.
                assert(b.parser.mapping->curves[i].poly_coef[0][0]==1024);
            }
            av_frame_free(&f);
        }
        if(mode==5){
            ambient_mc_dovi_flush(&b);b.tpb_experimental=true;
            av_packet_unref(pkt);assert(!av_new_packet(pkt,sizeof(prefix)+n));
            memcpy(pkt->data,prefix,sizeof(prefix));memcpy(pkt->data+sizeof(prefix),raw,n);
            pkt->pts=80;append_tpb_companion(pkt,h->rpu_format);
            assert(!ambient_mc_dovi_packet(&b,ctx,pkt)&&pkt->size==7);
            AVFrame *f=av_frame_alloc();assert(f);
            MediaCodecDecContext mock={80};
            assert(!ambient_mc_dovi_receive(&b,ctx,&mock,f,false));
            AVFrameSideData *sd=av_frame_get_side_data(f,AV_FRAME_DATA_DOVI_METADATA);assert(sd);
            assert(sd->size>=sizeof(AVDOVIMetadata)+sizeof(struct ambient_tpb_wire));
            struct ambient_tpb_wire wire;
            memcpy(&wire,sd->data+sd->size-sizeof(wire),sizeof(wire));
            assert(ambient_tpb_wire_valid(&wire));
            for(unsigned c=0;c<3;c++){
                assert(wire.channel[c].count==8);
                for(unsigned i=0;i<8;i++)assert(wire.channel[c].coef[i]==0.5f);
            }
            av_frame_free(&f);
        }
        ambient_mc_dovi_close(&b);avcodec_free_context(&ctx);av_packet_free(&pkt);
        av_free(raw);av_free(m);ff_dovi_ctx_unref(&enc);
    }
}
static void test_profiles(void)
{
    AVDOVIDecoderConfigurationRecord cfg={.dv_profile=8,.dv_bl_signal_compatibility_id=1,
        .bl_present_flag=1,.rpu_present_flag=1};
    assert(ambient_mc_dovi_config_supported(&cfg));
    cfg.dv_bl_signal_compatibility_id=2;assert(ambient_mc_dovi_config_supported(&cfg));
    cfg.dv_bl_signal_compatibility_id=4;assert(ambient_mc_dovi_config_supported(&cfg));
    cfg.dv_bl_signal_compatibility_id=3;assert(!ambient_mc_dovi_config_supported(&cfg));
    cfg.dv_profile=5;cfg.dv_bl_signal_compatibility_id=0;
    assert(ambient_mc_dovi_config_supported(&cfg));
    cfg.el_present_flag=1;assert(!ambient_mc_dovi_config_supported(&cfg));
    cfg.dv_profile=7;cfg.dv_bl_signal_compatibility_id=6;
    assert(ambient_mc_dovi_config_supported(&cfg));
    cfg.dv_profile=10;assert(!ambient_mc_dovi_config_supported(&cfg));
    cfg.dv_profile=7;
    AVDOVIDataMapping map={.nlq_method_idc=AV_DOVI_NLQ_NONE};
    AVDOVIColorMetadata color={0};
    DOVIContext parser={.cfg=cfg,.mapping=&map,.color=&color,
        .header={.disable_residual_flag=1,.bl_bit_depth=10,.el_spatial_resampling_filter_flag=1}};
    assert(ambient_mc_dovi_rpu_supported(&parser));
    parser.header.disable_residual_flag=0;assert(!ambient_mc_dovi_rpu_supported(&parser));
    parser.header.el_bit_depth=10;map.nlq_method_idc=AV_DOVI_NLQ_LINEAR_DZ;
    assert(ambient_mc_dovi_rpu_supported(&parser));
    parser.header.el_bit_depth=8;assert(!ambient_mc_dovi_rpu_supported(&parser));
    map.nlq_method_idc=AV_DOVI_NLQ_NONE;
    parser.header.disable_residual_flag=1;
    parser.cfg.dv_profile=5;parser.header.el_spatial_resampling_filter_flag=0;
    assert(!ambient_mc_dovi_rpu_supported(&parser));
    parser.header.bl_video_full_range_flag=1;assert(ambient_mc_dovi_rpu_supported(&parser));

    AVPacket *pkt=fixture(0,3000);
    const uint8_t el[]={0,0,0,1,0x7e,1,0x26,1,0x80};
    int before=pkt->size;
    assert(av_grow_packet(pkt,sizeof(el))==0);
    memcpy(pkt->data+before,el,sizeof(el));
    struct ambient_rpu_au au={0};
    assert(ambient_mc_dovi_au(pkt,&au,false,false)<0);
    assert(ambient_mc_dovi_au(pkt,&au,true,false)==1 && au.has_nonbase_layer);
    size_t bytes=pkt->size;
    assert(ambient_fel_strip_el(pkt->data,&bytes) && bytes==(size_t)before);
    av_packet_free(&pkt);
}
static AVPacket *split_picture(int64_t pts, bool with_rpu)
{
    const uint8_t prefix[]={0,0,0,1,0x26,1,0x80,0,0,0,1,0x7c,1};
    AVPacket *pkt=av_packet_alloc();assert(pkt);
    if(!with_rpu){
        assert(av_new_packet(pkt,7)==0);memcpy(pkt->data,prefix,7);
    }else{
        AVDOVIMetadata *m=fixture_metadata(3500);
        AVDOVIRpuDataHeader *h=av_dovi_get_header(m);
        h->disable_residual_flag=0;h->el_spatial_resampling_filter_flag=1;
        AVDOVIDataMapping *map=av_dovi_get_mapping(m);
        map->nlq_method_idc=AV_DOVI_NLQ_LINEAR_DZ;
        map->nlq_pivots[0]=0;map->nlq_pivots[1]=1023;
        for(unsigned i=0;i<3;i++){
            map->nlq[i].nlq_offset=512;
            map->nlq[i].vdr_in_max=8192;
            map->nlq[i].linear_deadzone_slope=8192;
            map->nlq[i].linear_deadzone_threshold=4096;
        }
        DOVIContext enc={0};enc.cfg.dv_profile=7;
        uint8_t *escaped=NULL;int n=0;
        assert(ff_dovi_rpu_generate(&enc,m,FF_DOVI_WRAP_NAL,&escaped,&n)==0);
        assert(av_new_packet(pkt,sizeof(prefix)+n)==0);
        memcpy(pkt->data,prefix,sizeof(prefix));memcpy(pkt->data+sizeof(prefix),escaped,n);
        av_free(escaped);av_free(m);ff_dovi_ctx_unref(&enc);
    }
    pkt->pts=pts;return pkt;
}
static void test_split_tracks(void)
{
    AVCodecContext *ctx[2]={avcodec_alloc_context3(NULL),avcodec_alloc_context3(NULL)};
    struct ambient_mc_dovi bridge[2]={0};
    for(unsigned i=0;i<2;i++){
        assert(ctx[i]);ctx[i]->codec_id=AV_CODEC_ID_HEVC;
        ctx[i]->pkt_timebase=(AVRational){1,1000};
        AVPacketSideData *side=av_packet_side_data_new(&ctx[i]->coded_side_data,
            &ctx[i]->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF,sizeof(AVDOVIDecoderConfigurationRecord),0);
        assert(side);
        *(AVDOVIDecoderConfigurationRecord *)side->data=(AVDOVIDecoderConfigurationRecord){
            .dv_profile=7,.dv_bl_signal_compatibility_id=6,
            .bl_present_flag=i==0,.el_present_flag=i==1,.rpu_present_flag=i==1};
        assert(ambient_mc_dovi_split_init(&bridge[i],ctx[i])==0);
        parameter_only(&bridge[i],ctx[i]);
    }
    for(unsigned i=0;i<2;i++){
        AVPacket *pkt=split_picture(40,i==1);
        assert(ambient_mc_dovi_packet(&bridge[i],ctx[i],pkt)==0 && pkt->size==7);
        AVPacket *duplicate=split_picture(40,i==1);
        assert(ambient_mc_dovi_packet(&bridge[i],ctx[i],duplicate)<0);
        av_packet_free(&duplicate);av_packet_free(&pkt);
    }
    assert(take_peak(&bridge[1],ctx[1],40)==3500);
    AVFrame *f=av_frame_alloc();assert(f);
    MediaCodecDecContext mock={40};
    assert(ambient_mc_dovi_receive(&bridge[0],ctx[0],&mock,f,false)==0);
    assert(!av_frame_get_side_data(f,AV_FRAME_DATA_DOVI_METADATA));
    AVPacket *later=split_picture(80,false);
    assert(ambient_mc_dovi_packet(&bridge[0],ctx[0],later)==0);
    ambient_mc_dovi_flush(&bridge[0]);
    av_frame_unref(f);mock.pts=80;
    assert(ambient_mc_dovi_receive(&bridge[0],ctx[0],&mock,f,false)<0);
    av_frame_free(&f);av_packet_free(&later);
    for(unsigned i=0;i<2;i++){
        ambient_mc_dovi_close(&bridge[i]);avcodec_free_context(&ctx[i]);
    }
}
#if CONFIG_AV1_DECODER
/* 32x32 10-bit keyframe generated with libaom (gray, one picture,
 * lag-in-frames=0). Sequence header and frame are real AV1 OBUs. */
static const uint8_t av1_picture[]={0x12,0x00,0x0a,0x0a,0x00,0x00,0x00,0x02,0x27,0xfe,0x6d,0x7c,0xa0,0x20,0x32,0x0b,0x10,0x00,0xc0,0x00,0x00,0x02,0x80,0x00,0x00,0x02,0xce};
static AVPacket *av1_fixture(int64_t pts,unsigned peak,bool duplicate)
{
    AVDOVIMetadata *m=fixture_metadata(peak);
    DOVIContext enc={0};enc.cfg.dv_profile=10;
    uint8_t *t35=NULL;int n=0;
    assert(ff_dovi_rpu_generate(&enc,m,FF_DOVI_WRAP_T35,&t35,&n)==0);
    uint8_t metadata[2048];size_t pos=0;
    assert(n>0 && n<2000);
    metadata[pos++]=0x2a; // metadata OBU, explicit size
    unsigned size=n+2;
    do {unsigned x=size&127;size>>=7;metadata[pos++]=x|(size?128:0);}while(size);
    metadata[pos++]=4; // ITU-T T.35
    memcpy(metadata+pos,t35,n);pos+=n;metadata[pos++]=0x80;
    AVPacket *pkt=av_packet_alloc();
    assert(pkt&&av_new_packet(pkt,sizeof(av1_picture)+pos*(duplicate?2:1))==0);
    memcpy(pkt->data,av1_picture,14);
    memcpy(pkt->data+14,metadata,pos);
    if(duplicate)memcpy(pkt->data+14+pos,metadata,pos);
    memcpy(pkt->data+14+pos*(duplicate?2:1),av1_picture+14,sizeof(av1_picture)-14);
    pkt->pts=pts;
    av_free(t35);av_free(m);ff_dovi_ctx_unref(&enc);
    return pkt;
}
/* Add an extension header to the Dolby metadata and/or frame OBU.
 * The actual coded payload and OBU length remain byte-for-byte unchanged. */
static AVPacket *av1_temporal_fixture(int64_t pts, unsigned metadata_id, unsigned frame_id)
{
    AVPacket *pkt=av1_fixture(pts,3200,false);
    const int frame= pkt->size-(sizeof(av1_picture)-14);
    assert(pkt->data[14]==0x2a && pkt->data[frame]==0x32);
    assert(av_grow_packet(pkt,2)==0);
    memmove(pkt->data+frame+3,pkt->data+frame+1,pkt->size-frame-3);
    pkt->data[frame+1]=0x36;
    pkt->data[frame+2]=frame_id<<5;
    memmove(pkt->data+16,pkt->data+15,frame-15);
    pkt->data[14]=0x2e;
    pkt->data[15]=metadata_id<<5;
    return pkt;
}
/* Re-serialize the real 10-bit sequence header with explicit 25 fps
 * timing. This is a declared interval, not an estimate from pkt duration. */
static AVPacket *av1_timed_fixture(int64_t pts,unsigned peak)
{
    CodedBitstreamContext *cbs=NULL;CodedBitstreamFragment frag={0};
    AVPacket *seq=av_packet_alloc();assert(seq && av_new_packet(seq,12)==0);
    memcpy(seq->data,av1_picture+2,12);
    assert(ff_cbs_init(&cbs,AV_CODEC_ID_AV1,NULL)==0);
    assert(ff_cbs_read_packet(cbs,&frag,seq)==0 && frag.nb_units==1);
    AV1RawOBU *obu=frag.units[0].content;assert(obu);
    AV1RawSequenceHeader *h=&obu->obu.sequence_header;
    assert(!h->reduced_still_picture_header);
    h->timing_info_present_flag=1;h->decoder_model_info_present_flag=0;
    h->timing_info=(AV1RawTimingInfo){.num_units_in_display_tick=1,.time_scale=25,
        .equal_picture_interval=1,.num_ticks_per_picture_minus_1=0};
    assert(ff_cbs_write_packet(cbs,seq,&frag)==0);
    AVPacket *base=av1_fixture(pts,peak,false),*pkt=av_packet_alloc();
    assert(pkt && av_new_packet(pkt,base->size-12+seq->size)==0);
    memcpy(pkt->data,base->data,2);
    memcpy(pkt->data+2,seq->data,seq->size);
    memcpy(pkt->data+2+seq->size,base->data+14,base->size-14);
    pkt->pts=pts;pkt->duration=40;
    av_packet_free(&base);av_packet_free(&seq);
    ff_cbs_fragment_free(&frag);ff_cbs_close(&cbs);
    return pkt;
}
static void test_av1_batch(struct ambient_mc_dovi *b,AVCodecContext *ctx)
{
    AVPacket *a=av1_timed_fixture(200,3000),*second=av1_timed_fixture(240,3500);
    int first_size=a->size;
    assert(av_grow_packet(a,second->size)==0);
    memcpy(a->data+first_size,second->data,second->size);a->duration=80;
    AVPacket *bad=av_packet_clone(a);assert(bad);bad->duration=82;
    assert(ambient_mc_dovi_packet(b,ctx,bad)<0);
    assert(!b->av1_ready_count);
    av_packet_free(&bad);
    ambient_mc_dovi_flush(b);
    assert(ambient_mc_dovi_packet(b,ctx,a)==0);
    assert(a->pts==200 && a->duration==40);
    AVPacket *next=av_packet_alloc();assert(next);
    assert(ambient_mc_dovi_take_av1_batch(b,next));
    assert(next->pts==240 && next->duration==40);
    assert(!ambient_mc_dovi_take_av1_batch(b,next));
    assert(take_peak(b,ctx,240)==3500&&take_peak(b,ctx,200)==3000);
    av_packet_free(&next);av_packet_free(&a);av_packet_free(&second);
    ambient_mc_dovi_flush(b);
}
static void test_av1_spatial_selection(struct ambient_mc_dovi *b,AVCodecContext *ctx)
{
    // Test the decoder-output contract independently of a hardware SVC decoder.
    for(unsigned scenario=0;scenario<3;scenario++){
        ambient_mc_dovi_flush(b);
        for(unsigned i=0;i<2;i++){
            size_t bytes=0;
            AVDOVIMetadata *m=av_dovi_metadata_alloc(&bytes);assert(m);
            av_dovi_get_color(m)->source_max_pq=3000+500*i;
            AVBufferRef *ref=av_buffer_create((uint8_t*)m,bytes,NULL,NULL,0);assert(ref);
            b->pending[i]=(struct ambient_mc_dovi_entry){.pts=400,.metadata=ref,
                .width=i && scenario!=2?1920:960,.height=i && scenario!=2?1080:540};
        }
        AVFrame *f=av_frame_alloc();assert(f);
        MediaCodecDecContext mock={400};
        f->width=scenario==0?1920:scenario==1?1280:960;
        f->height=scenario==0?1080:scenario==1?720:540;
        int rc=ambient_mc_dovi_receive(b,ctx,&mock,f,false);
        if(scenario==0){
            assert(rc==0);
            AVFrameSideData *side=av_frame_get_side_data(f,AV_FRAME_DATA_DOVI_METADATA);assert(side);
            assert(av_dovi_get_color((const AVDOVIMetadata*)side->data)->source_max_pq==3500);
            for(unsigned i=0;i<AMBIENT_MC_DOVI_CAPACITY;i++)assert(!b->pending[i].metadata);
            av_frame_unref(f);f->width=960;f->height=540;
            assert(ambient_mc_dovi_receive(b,ctx,&mock,f,false)<0);
        }else assert(rc<0);
        av_frame_free(&f);
    }
    ambient_mc_dovi_flush(b);
}
static void test_av1(void)
{
    AVCodecContext *ctx=avcodec_alloc_context3(NULL);assert(ctx);
    ctx->codec_id=AV_CODEC_ID_AV1;ctx->pkt_timebase=(AVRational){1,1000};
    AVPacketSideData *side=av_packet_side_data_new(&ctx->coded_side_data,
        &ctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF,sizeof(AVDOVIDecoderConfigurationRecord),0);
    assert(side);
    *(AVDOVIDecoderConfigurationRecord *)side->data=(AVDOVIDecoderConfigurationRecord){
        .dv_profile=10,.dv_bl_signal_compatibility_id=1,.rpu_present_flag=1,.bl_present_flag=1};
    // Real sequence header supplied only via CSD, as in an MP4 track.
    ctx->extradata=av_mallocz(12+AV_INPUT_BUFFER_PADDING_SIZE);assert(ctx->extradata);
    memcpy(ctx->extradata,av1_picture+2,12);ctx->extradata_size=12;
    struct ambient_mc_dovi b={0};assert(ambient_mc_dovi_init(&b,ctx)==0);
    assert(ctx->sw_pix_fmt==AV_PIX_FMT_YUV420P10);
    assert(ctx->color_range==AVCOL_RANGE_MPEG);
    test_av1_batch(&b,ctx);
    test_av1_spatial_selection(&b,ctx);
    AVPacket *a=av1_fixture(0,3000,false),*c=av1_fixture(40,3500,false);
    assert(ambient_mc_dovi_packet(&b,ctx,a)==0);
    assert(a->size==sizeof(av1_picture)&&!memcmp(a->data,av1_picture,sizeof(av1_picture)));
    assert(ambient_mc_dovi_packet(&b,ctx,c)==0);
    assert(take_peak(&b,ctx,40)==3500&&take_peak(&b,ctx,0)==3000);
    AVPacket *temporal=av1_temporal_fixture(60,1,1);
    assert(ambient_mc_dovi_packet(&b,ctx,temporal)==0);
    assert(take_peak(&b,ctx,60)==3200);
    assert(temporal->size==sizeof(av1_picture)+1 && temporal->data[14]==0x36 &&
        temporal->data[15]==0x20);
    av_packet_free(&temporal);
    AVPacket *mismatch=av1_temporal_fixture(65,1,0);
    assert(ambient_mc_dovi_packet(&b,ctx,mismatch)<0);
    av_packet_free(&mismatch);
    ambient_mc_dovi_flush(&b);
    AVPacket *two=av1_fixture(70,3200,false);
    const int old_size=two->size;
    assert(av_grow_packet(two,sizeof(av1_picture)-14)==0);
    memcpy(two->data+old_size,av1_picture+14,sizeof(av1_picture)-14);
    assert(ambient_mc_dovi_packet(&b,ctx,two)<0);
    av_packet_free(&two);
    ambient_mc_dovi_flush(&b);
    AVPacket *dup=av1_fixture(80,3200,true);
    assert(ambient_mc_dovi_packet(&b,ctx,dup)<0);
    ambient_mc_dovi_flush(&b);
    AVPacket *pending=av1_fixture(120,3200,false);
    // After flush the keyframe does not repeat the sequence header.
    // The parser must restore it from the original codec extradata.
    memmove(pending->data+2,pending->data+14,pending->size-14);
    av_shrink_packet(pending,pending->size-12);
    assert(ambient_mc_dovi_packet(&b,ctx,pending)==0);
    ambient_mc_dovi_flush(&b);
    AVFrame *f=av_frame_alloc();assert(f);
    MediaCodecDecContext mock={120};
    assert(ambient_mc_dovi_receive(&b,ctx,&mock,f,false)<0);
    assert(!av_frame_get_side_data(f,AV_FRAME_DATA_DOVI_METADATA));
    ambient_mc_dovi_flush(&b);
    ctx->color_range=AVCOL_RANGE_JPEG;
    AVPacket *wrong_range=av1_fixture(160,3200,false);
    assert(ambient_mc_dovi_packet(&b,ctx,wrong_range)<0);
    av_packet_free(&wrong_range);
    ambient_mc_dovi_close(&b);av_frame_free(&f);
    av_packet_free(&a);av_packet_free(&c);av_packet_free(&dup);av_packet_free(&pending);avcodec_free_context(&ctx);
}
/* Generated with libaom (32x32 yuv420p10, testsrc2, 24 frames,
 * lag-in-frames=19, auto-alt-ref=1, cpu-used=6, g=24, crf=35).
 * FFmpeg trace_headers reports 4 hidden frames before the displayed
 * frame in packet 1, and show_existing_frame=1 in packet 2. */
static const uint8_t av1_altref_key[]={
    0x12,0x00,0x0a,0x0a,0x00,0x00,0x00,0x02,0x27,0xfe,0x6d,0x7c,0xa0,0x20,0x32,0xf2,
    0x01,0x14,0x00,0x26,0x80,0x08,0x20,0x82,0x08,0x2e,0xba,0xcf,0x3a,0x99,0x38,0x48,
    0x2b,0x54,0x3e,0x4a,0x44,0x6d,0x5e,0xb1,0x86,0x9c,0x79,0xdb,0x19,0x4f,0x9d,0x09,
    0xcf,0x57,0x05,0x20,0xbc,0xfa,0xb6,0xab,0xf1,0xf3,0x69,0x18,0x54,0xc7,0x66,0x7c,
    0xb1,0x8d,0x95,0xfb,0xb6,0xd2,0x2c,0x7e,0x9b,0x96,0xdf,0x73,0x7c,0x43,0xbe,0x9b,
    0xbc,0xda,0x3a,0x3e,0xc4,0x42,0xe1,0xce,0x66,0x48,0x99,0xee,0x55,0xc6,0x6f,0xb3,
    0x84,0x27,0xec,0xfe,0x26,0xea,0x84,0x3c,0x09,0xf9,0x29,0xa2,0x5f,0xa0,0x93,0xf7,
    0x28,0x8a,0x6f,0xb3,0xff,0xe2,0x1a,0xb0,0x5e,0x45,0xa6,0x79,0x78,0x58,0x68,0xca,
    0xb8,0x13,0x5d,0x32,0xfb,0x17,0x88,0xe3,0xb9,0xdd,0xb6,0xc3,0x6f,0x66,0x99,0xff,
    0xcb,0x18,0xba,0xd2,0x31,0xc8,0xf8,0x03,0x91,0x9a,0xb0,0x05,0xec,0xc5,0x07,0x27,
    0x14,0x4b,0x28,0xff,0xf9,0x04,0x87,0x5c,0x94,0x9d,0x72,0x07,0xdf,0x98,0x07,0x9f,
    0x08,0x57,0xe6,0x67,0xb4,0x5c,0x44,0x18,0x16,0x01,0x15,0x3d,0x99,0x70,0xfc,0xd9,
    0x5e,0x1f,0x1d,0x38,0x61,0x1f,0xf8,0x5e,0x47,0x9b,0xf3,0xc5,0xf6,0x49,0x04,0x27,
    0x48,0x19,0xb0,0x34,0x7d,0xed,0xed,0x63,0xe8,0x74,0x41,0x02,0x9f,0xee,0x58,0x85,
    0x3d,0x99,0xc6,0xbd,0x27,0x87,0x95,0x1a,0xca,0x70,0x11,0x38,0x75,0x4b,0xf1,0xda,
    0xda,0xa5,0xb9,0x40,0x1e,0x81,0xee,0x79,0x30,0x08,0xfc,0x8e,0x46,0x5c,0xb2,0xbf,
    0x81,0x7d,0x40,
};
static const uint8_t av1_altref_multi[]={
    0x12,0x00,0x32,0x5c,0x29,0x08,0x70,0x20,0x00,0x00,0x11,0xa7,0x80,0x10,0x40,0x00,
    0x08,0x2e,0x08,0x80,0x00,0xd1,0x3b,0x33,0x97,0xce,0x30,0x68,0x37,0x20,0x4e,0x51,
    0x8d,0x6f,0x61,0x1d,0x5f,0xb3,0x57,0x2d,0xd7,0x36,0xaf,0x96,0x19,0x7d,0x60,0x4a,
    0x68,0x50,0x5e,0xf3,0x77,0x23,0xfb,0x6d,0x39,0x66,0xfe,0x03,0x50,0xe5,0xc0,0x94,
    0xe6,0x84,0x47,0xd0,0x3b,0xb9,0xd4,0xdc,0xbe,0x5c,0x18,0x6d,0x77,0xb2,0x92,0x7e,
    0x69,0xeb,0x4f,0xb9,0xb8,0xb0,0x4c,0x15,0x38,0x5d,0x1b,0xc7,0x9e,0x2a,0xa7,0xaf,
    0x32,0x4b,0x29,0x04,0x70,0x40,0x00,0x00,0x51,0xa7,0xc0,0x10,0x40,0x02,0x08,0x2e,
    0xb8,0x80,0x00,0xca,0xb8,0x06,0xdd,0xfb,0xca,0x25,0x96,0xa3,0x98,0x4b,0x98,0x2d,
    0xb5,0xab,0x5f,0x55,0xa3,0x62,0xec,0x2b,0x06,0xc0,0xe7,0x6e,0x60,0xf0,0x4e,0xbf,
    0x96,0x24,0x5f,0x6e,0xfd,0x91,0xd6,0xee,0xf9,0x2b,0x46,0xe8,0xd3,0x21,0xf6,0x32,
    0x12,0x8e,0x4e,0xb2,0xdc,0x24,0x93,0xe7,0x58,0x99,0x5e,0x86,0xf3,0x32,0x13,0x29,
    0x02,0x40,0x80,0x00,0x20,0x51,0xab,0xa0,0x10,0x40,0x02,0x09,0x00,0x00,0x80,0x00,
    0x7b,0x80,0x32,0x12,0x29,0x01,0x41,0x00,0x00,0x34,0x51,0xae,0x20,0x10,0x40,0x02,
    0x09,0x00,0x00,0x80,0x00,0x79,0x32,0x12,0x33,0x01,0xe4,0x00,0x10,0x8c,0x86,0xc6,
    0x00,0x41,0x00,0x08,0x28,0x00,0x07,0x00,0x8f,0xc0,
};
static const uint8_t av1_altref_show[]={
    0x12,0x00,0x1a,0x01,0xc8,
};
static AVPacket *av1_wrap_display(const uint8_t *base,size_t len,size_t display,
    int64_t pts,unsigned peak)
{
    AVPacket *rpu=av1_fixture(pts,peak,false);
    size_t rpu_size=rpu->size-sizeof(av1_picture);
    AVPacket *pkt=av_packet_alloc();
    assert(display<len && pkt && av_new_packet(pkt,len+rpu_size)==0);
    memcpy(pkt->data,base,display);
    memcpy(pkt->data+display,rpu->data+14,rpu_size);
    memcpy(pkt->data+display+rpu_size,base+display,len-display);
    pkt->pts=pts;
    av_packet_free(&rpu);
    return pkt;
}
static void test_av1_altref(void)
{
    AVCodecContext *ctx=avcodec_alloc_context3(NULL);assert(ctx);
    ctx->codec_id=AV_CODEC_ID_AV1;ctx->pkt_timebase=(AVRational){1,1000};
    AVPacketSideData *side=av_packet_side_data_new(&ctx->coded_side_data,
        &ctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF,sizeof(AVDOVIDecoderConfigurationRecord),0);
    assert(side);
    *(AVDOVIDecoderConfigurationRecord *)side->data=(AVDOVIDecoderConfigurationRecord){
        .dv_profile=10,.dv_bl_signal_compatibility_id=1,.rpu_present_flag=1,.bl_present_flag=1};
    struct ambient_mc_dovi b={0};assert(ambient_mc_dovi_init(&b,ctx)==0);
    const uint8_t *bases[]={av1_altref_key,av1_altref_multi,av1_altref_show};
    const size_t sizes[]={sizeof(av1_altref_key),sizeof(av1_altref_multi),sizeof(av1_altref_show)};
    const size_t displays[]={14,214,2};
    for(unsigned i=0;i<3;i++){
        AVPacket *pkt=av1_wrap_display(bases[i],sizes[i],displays[i],i*40,3000+i*100);
        if(i==1){
            // Insert a distinct RPU before the first hidden reference
            // picture as well as the RPU before the actual display.
            AVPacket *both=av1_wrap_display(pkt->data,pkt->size,2,pkt->pts,3900);
            av_packet_free(&pkt);pkt=both;
        }
        assert(ambient_mc_dovi_packet(&b,ctx,pkt)==0);
        assert(pkt->size==sizes[i]&&!memcmp(pkt->data,bases[i],sizes[i]));
        av_packet_free(&pkt);
    }
    assert(take_peak(&b,ctx,80)==3200&&take_peak(&b,ctx,0)==3000&&take_peak(&b,ctx,40)==3100);
    ambient_mc_dovi_close(&b);avcodec_free_context(&ctx);
}
#endif
#ifdef AMBIENT_TEST_ENDPOINT_RPU
/* This symbol exists only in the isolated host test encoder. */
void ambient_test_set_endpoint_mode(int enabled);
static void test_endpoint_rpu(void)
{
    AVCodecContext *ctx=avcodec_alloc_context3(NULL);assert(ctx);
    ctx->codec_id=AV_CODEC_ID_HEVC;ctx->pkt_timebase=(AVRational){1,1000};
    AVPacketSideData *side=av_packet_side_data_new(&ctx->coded_side_data,
        &ctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF,sizeof(AVDOVIDecoderConfigurationRecord),0);
    assert(side);
    *(AVDOVIDecoderConfigurationRecord *)side->data=(AVDOVIDecoderConfigurationRecord){
        .dv_profile=8,.dv_bl_signal_compatibility_id=1,.rpu_present_flag=1,.bl_present_flag=1};
    for(unsigned mode=0;mode<4;mode++){
        AVDOVIMetadata *m=fixture_metadata(3500);
        AVDOVIRpuDataHeader *h=av_dovi_get_header(m);
        h->vdr_rpu_normalized_idc=1;
        h->coef_data_type=(mode==1||mode==3)?RPU_COEFF_FLOAT:RPU_COEFF_FIXED;
        h->coef_log2_denom=h->coef_data_type==RPU_COEFF_FLOAT?32:13;
        const int64_t unit=INT64_C(1)<<h->coef_log2_denom;
        AVDOVIDataMapping *map=av_dovi_get_mapping(m);
        for(unsigned i=0;i<3;i++){
            AVDOVIReshapingCurve *curve=&map->curves[i];
            curve->num_pivots=3;
            curve->pivots[1]=512;curve->pivots[2]=1023;
            curve->mapping_idc[1]=AV_DOVI_MAPPING_POLYNOMIAL;
            curve->poly_order[1]=1;
            curve->poly_coef[0][0]=mode==3?unit*7/8:unit/8;
            curve->poly_coef[0][1]=0;
            curve->poly_coef[1][0]=mode==3?-unit/2:unit/4;
            curve->poly_coef[1][1]=mode==3?-unit/4:mode==2?unit:unit/2;
        }
        DOVIContext enc={0};enc.cfg.dv_profile=8;
        uint8_t *escaped=NULL;int n=0;
        ambient_test_set_endpoint_mode(1);
        assert(ff_dovi_rpu_generate(&enc,m,FF_DOVI_WRAP_NAL,&escaped,&n)==0);
        ambient_test_set_endpoint_mode(0);
        const uint8_t prefix[]={0,0,0,1,0x26,1,0x80,0,0,0,1,0x7c,1};
        AVPacket *pkt=av_packet_alloc();
        assert(pkt && av_new_packet(pkt,sizeof(prefix)+n)==0);
        memcpy(pkt->data,prefix,sizeof(prefix));memcpy(pkt->data+sizeof(prefix),escaped,n);
        pkt->pts=40;
        struct ambient_mc_dovi bridge={0};assert(ambient_mc_dovi_init(&bridge,ctx)==0);
        int rc=ambient_mc_dovi_packet(&bridge,ctx,pkt);
        if(mode==2)assert(rc<0);
        else{
            assert(rc==0 && pkt->size==7);
            AVFrame *f=av_frame_alloc();assert(f);
            MediaCodecDecContext mock={40};
            assert(ambient_mc_dovi_receive(&bridge,ctx,&mock,f,false)==0);
            AVFrameSideData *sd=av_frame_get_side_data(f,AV_FRAME_DATA_DOVI_METADATA);assert(sd);
            const AVDOVIDataMapping *decoded=av_dovi_get_mapping((const AVDOVIMetadata*)sd->data);
            const int64_t y[3]={mode==3?unit*7/8:unit/8,unit*3/8,mode==3?unit/8:unit*7/8};
            for(unsigned i=0;i<3;i++)for(unsigned j=0;j<2;j++){
                const AVDOVIReshapingCurve *curve=&decoded->curves[i];
                assert(curve->poly_order[j]==1 && curve->num_pivots==3);
                const unsigned left=curve->pivots[j],right=curve->pivots[j+1];
                for(unsigned code=left;code<=right;code++){
                    long double value=curve->poly_coef[j][0]+(long double)curve->poly_coef[j][1]*code/1023;
                    long double reference=((long double)y[j]*(right-code)+(long double)y[j+1]*(code-left))/(right-left);
                    long double diff=value-reference;assert(diff>=-2.0L && diff<=2.0L);
                }
            }
            av_frame_free(&f);
        }
        ambient_mc_dovi_close(&bridge);
        av_packet_free(&pkt);av_free(escaped);av_free(m);ff_dovi_ctx_unref(&enc);
    }
    avcodec_free_context(&ctx);
}
#endif
/* Independently published, hash-pinned RPU corpus. The actual RPU is not
 * generated by our writer. A synthetic BL header only drives the mock port;
 * no claim of actual decoded video, calibrated color or device validation. */
static void test_external_rpu(const char *file,unsigned profile)
{
    FILE *f=fopen(file,"rb");assert(f);
    assert(!fseek(f,0,SEEK_END));long n=ftell(f);
    assert(n>=25 && n<65536 && !fseek(f,0,SEEK_SET));
    uint8_t *raw=av_mallocz(n+AV_INPUT_BUFFER_PADDING_SIZE);assert(raw);
    assert(fread(raw,1,n,f)==(size_t)n);fclose(f);
    size_t off=0;
    while(off<(size_t)n && raw[off]==0)off++;
    if(off && off<(size_t)n && raw[off]==1)off++;
    if(off+2<(size_t)n && raw[off]==0x7c && raw[off+1]==1)off+=2;
    assert(off<(size_t)n && raw[off]==25);
    uint8_t *rpu=av_mallocz(n+AV_INPUT_BUFFER_PADDING_SIZE);assert(rpu);
    size_t written=0;
    assert(ambient_rpu_unescape(raw+off,n-off,rpu,n,&written));
    DOVIContext direct={0};
    direct.cfg=(AVDOVIDecoderConfigurationRecord){.dv_profile=profile,
        .dv_bl_signal_compatibility_id=profile==7?6:profile==8?1:0,
        .rpu_present_flag=1,.bl_present_flag=1,.el_present_flag=profile==7};
    assert(ff_dovi_rpu_parse(&direct,rpu,written,AV_EF_CRCCHECK|AV_EF_EXPLODE)==0);
    assert(direct.header.bl_bit_depth==10 && direct.mapping && direct.color);
    assert(!!direct.header.bl_video_full_range_flag==(profile==5));
    if(profile==7)assert(!direct.header.disable_residual_flag && direct.mapping->nlq_method_idc==AV_DOVI_NLQ_LINEAR_DZ);
    AVDOVIMetadata *reference=NULL;
    assert(ff_dovi_get_metadata(&direct,&reference)>0 && reference);
    AVCodecContext *ctx=avcodec_alloc_context3(NULL);assert(ctx);
    ctx->codec_id=AV_CODEC_ID_HEVC;ctx->pkt_timebase=(AVRational){1,1000};
    AVPacketSideData *side=av_packet_side_data_new(&ctx->coded_side_data,
        &ctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF,sizeof(AVDOVIDecoderConfigurationRecord),0);
    assert(side);*(AVDOVIDecoderConfigurationRecord*)side->data=direct.cfg;
    struct ambient_mc_dovi bridge={0};assert(ambient_mc_dovi_init(&bridge,ctx)==0);
    const uint8_t prefix[]={0,0,0,1,0x26,1,0x80,0,0,0,1,0x7c,1};
    AVPacket *pkt=av_packet_alloc();assert(pkt);
    assert(av_new_packet(pkt,sizeof(prefix)+n-off)==0);
    memcpy(pkt->data,prefix,sizeof(prefix));memcpy(pkt->data+sizeof(prefix),raw+off,n-off);
    pkt->pts=80;
    assert(ambient_mc_dovi_packet(&bridge,ctx,pkt)==0 && pkt->size==7);
    AVFrame *frame=av_frame_alloc();assert(frame);
    MediaCodecDecContext mock={80};
    assert(ambient_mc_dovi_receive(&bridge,ctx,&mock,frame,false)==0);
    AVFrameSideData *sd=av_frame_get_side_data(frame,AV_FRAME_DATA_DOVI_METADATA);assert(sd);
    const AVDOVIMetadata *actual=(const AVDOVIMetadata*)sd->data;
    const AVDOVIDataMapping *a=av_dovi_get_mapping(actual),*b=av_dovi_get_mapping(reference);
    assert(av_dovi_get_color(actual)->source_max_pq==av_dovi_get_color(reference)->source_max_pq);
    assert(a->nlq_method_idc==b->nlq_method_idc);
    for(unsigned ch=0;ch<3;ch++){
        const AVDOVIReshapingCurve *x=&a->curves[ch],*y=&b->curves[ch];
        assert(x->num_pivots==y->num_pivots && x->num_pivots>=2);
        for(unsigned j=0;j<x->num_pivots;j++)assert(x->pivots[j]==y->pivots[j]);
        for(unsigned j=0;j+1<x->num_pivots;j++){
            assert(x->mapping_idc[j]==y->mapping_idc[j]);
            if(x->mapping_idc[j]==AV_DOVI_MAPPING_POLYNOMIAL){
                assert(x->poly_order[j]==y->poly_order[j]);
                for(unsigned k=0;k<=x->poly_order[j];k++)assert(x->poly_coef[j][k]==y->poly_coef[j][k]);
            }else{
                assert(x->mapping_idc[j]==AV_DOVI_MAPPING_MMR && x->mmr_order[j]==y->mmr_order[j]);
                assert(x->mmr_constant[j]==y->mmr_constant[j]);
                for(unsigned k=0;k<x->mmr_order[j];k++)for(unsigned l=0;l<7;l++)
                    assert(x->mmr_coef[j][k][l]==y->mmr_coef[j][k][l]);
            }
        }
        if(profile==7){
            assert(a->nlq[ch].nlq_offset==b->nlq[ch].nlq_offset);
            assert(a->nlq[ch].vdr_in_max==b->nlq[ch].vdr_in_max);
            assert(a->nlq[ch].linear_deadzone_slope==b->nlq[ch].linear_deadzone_slope);
            assert(a->nlq[ch].linear_deadzone_threshold==b->nlq[ch].linear_deadzone_threshold);
        }
    }
    ambient_mc_dovi_close(&bridge);av_packet_free(&pkt);av_frame_free(&frame);
    avcodec_free_context(&ctx);av_free(reference);ff_dovi_ctx_unref(&direct);av_free(rpu);av_free(raw);
    printf("External profile %u RPU transport: %s\n",profile,file);
}

int main(int argc,char **argv)
{
    if(argc==3){test_external_rpu(argv[1],(unsigned)atoi(argv[2]));return 0;}
    assert(argc==1);
#ifdef AMBIENT_TEST_ENDPOINT_RPU
    test_endpoint_rpu();
#endif
#if CONFIG_AV1_DECODER
    test_av1();
    test_av1_altref();
#endif
    test_profiles();
    test_extended_mapping();
    test_split_tracks();
    test_hdr10plus();
    AVCodecContext *ctx=avcodec_alloc_context3(NULL);assert(ctx);
    ctx->codec_id=AV_CODEC_ID_HEVC;ctx->pkt_timebase=(AVRational){1,1000};
    AVPacketSideData *side=av_packet_side_data_new(&ctx->coded_side_data,
        &ctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF,sizeof(AVDOVIDecoderConfigurationRecord),0);
    assert(side);
    AVDOVIDecoderConfigurationRecord *cfg=(void *)side->data;
    *cfg=(AVDOVIDecoderConfigurationRecord){.dv_profile=8,.dv_bl_signal_compatibility_id=1,
        .rpu_present_flag=1,.bl_present_flag=1};
    struct ambient_mc_dovi b={0};assert(ambient_mc_dovi_init(&b,ctx)==0);
    parameter_only(&b,ctx);
    AVPacket *a=fixture(0,3000),*c=fixture(40,3500),*duplicate=fixture(40,3000);
    AVPacket *changed=av_packet_clone(a);assert(changed);
    assert(av_packet_new_side_data(changed,AV_PKT_DATA_NEW_EXTRADATA,8));
    assert(ambient_mc_dovi_packet(&b,ctx,changed)<0);
    av_packet_free(&changed);
    AVPacket *multiple=extra_picture(a);
    assert(ambient_mc_dovi_packet(&b,ctx,multiple)<0);
    av_packet_free(&multiple);
    assert(ambient_mc_dovi_packet(&b,ctx,a)==0 && a->size==7);
    assert(ambient_mc_dovi_packet(&b,ctx,c)==0 && c->size==7);
    assert(ambient_mc_dovi_packet(&b,ctx,duplicate)<0);
    assert(take_peak(&b,ctx,40)==3500);
    assert(take_peak(&b,ctx,0)==3000);
    AVFrame *missing=av_frame_alloc();assert(missing);
    MediaCodecDecContext mock={40};
    assert(ambient_mc_dovi_receive(&b,ctx,&mock,missing,false)<0);
    assert(!av_frame_get_side_data(missing,AV_FRAME_DATA_DOVI_METADATA));
    ambient_mc_dovi_flush(&b);
    AVPacket *pending=fixture(80,3200);
    assert(ambient_mc_dovi_packet(&b,ctx,pending)==0);
    ambient_mc_dovi_flush(&b);mock.pts=80;
    assert(ambient_mc_dovi_receive(&b,ctx,&mock,missing,false)<0);
    ambient_mc_dovi_flush(&b);
    AVPacket *invalid=fixture(120,3200);invalid->data[invalid->size-2]^=1;
    assert(ambient_mc_dovi_packet(&b,ctx,invalid)<0);
    ambient_mc_dovi_close(&b);
    cfg->el_present_flag=1;
    assert(ambient_mc_dovi_init(&b,ctx)<0);
    av_packet_free(&a);av_packet_free(&c);av_packet_free(&duplicate);
    av_packet_free(&pending);av_packet_free(&invalid);av_frame_free(&missing);avcodec_free_context(&ctx);
}
