/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "../ambient_mc_woven_contract.h"
#include "../ambient_dovi_linear.h"
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>

int main(int argc,char **argv)
{
    // One picture start, picture coding extension (frame, TFF, no repeat)
    // and one slice. The parser does not claim to decode the picture.
    uint8_t au[]={0,0,1,0,0,0, 0,0,1,0xb5,0x80,0,3,0x80,0,
                 0,0,1,1,0x80};
    bool top=false;
    assert(ambient_woven_mpeg2_picture(au,sizeof(au),&top) && top);
    au[13]=0;
    assert(ambient_woven_mpeg2_picture(au,sizeof(au),&top) && !top);
    au[13]=2;assert(!ambient_woven_mpeg2_picture(au,sizeof(au),&top));
    au[13]=0;au[12]=1;assert(!ambient_woven_mpeg2_picture(au,sizeof(au),&top));
    au[12]=3;au[14]=0x80;assert(!ambient_woven_mpeg2_picture(au,sizeof(au),&top));
    au[14]=0;assert(!ambient_woven_mpeg2_picture(au,15,&top));
    const uint8_t avc[]={0,0,0,1,0x67,0x42,0,0,1,0x68,0x80,0,0,1,0x65,0x80};
    const uint8_t hevc[]={0,0,1,0x40,1,0x80,0,0,1,0x26,1,0x80};
    const uint8_t two[]={0,0,1,0x65,0x80,0,0,1,0x41,0x80};
    const uint8_t incomplete[]={0,0,1,0x41,0x40};
    const uint8_t layer[]={0,0,1,0x27,1,0x80};
    const uint8_t late_sei[]={0,0,1,0x26,1,0x80,0,0,1,0x50,1,0x80};
    assert(ambient_woven_annexb_picture(avc,sizeof(avc),false));
    assert(ambient_woven_annexb_picture(hevc,sizeof(hevc),true));
    assert(!ambient_woven_annexb_picture(two,sizeof(two),false));
    const uint8_t multi[]={0,0,1,0x65,0x80,0,0,1,0x65,0x40};
    const uint8_t hevc_multi[]={0,0,1,0x26,1,0x80,0,0,1,0x26,1,0x40};
    assert(ambient_woven_annexb_picture(multi,sizeof(multi),false));
    assert(ambient_woven_annexb_picture(hevc_multi,sizeof(hevc_multi),true));
    assert(!ambient_woven_annexb_picture(incomplete,sizeof(incomplete),false));
    assert(!ambient_woven_annexb_picture(layer,sizeof(layer),true));
    assert(!ambient_woven_annexb_picture(late_sei,sizeof(late_sei),true));
    assert(!ambient_woven_annexb_picture(avc,sizeof(avc)-1,false));
    struct ambient_woven_field mf={0};
    au[12]=1;assert(ambient_woven_mpeg2_info(au,sizeof(au),&mf)&&mf.field&&mf.top);
    au[12]=2;assert(ambient_woven_mpeg2_info(au,sizeof(au),&mf)&&mf.field&&!mf.top);
    au[12]=3;
    struct ambient_woven_queue pairq={0};
    struct ambient_woven_pair pair={0};
    struct ambient_woven_field a={.codec=AMBIENT_WOVEN_AVC,.field=true,.top=true,.reference=true,
        .frame_num=7,.pps=2,.poc=10,.pts=40};
    struct ambient_woven_field b=a;b.top=false;b.poc=11;b.pts=60;
    assert(ambient_woven_pair_submit(&pair,&pairq,&a,0)<0);
    assert(ambient_woven_pair_submit(&pair,&pairq,&a,1)==0);
    assert(!ambient_woven_queue_take(&pairq,40,&top));
    assert(ambient_woven_pair_submit(&pair,&pairq,&b,1)==1);
    assert(!ambient_woven_queue_take(&pairq,60,&top));
    assert(!ambient_woven_queue_put(&pairq,60,false));
    assert(ambient_woven_queue_take(&pairq,40,&top)&&top);
    struct ambient_woven_picture info={0};
    assert(ambient_woven_pair_submit(&pair,&pairq,&a,3)==0);
    assert(ambient_woven_queue_take_info(&pairq,40,&info) && info.phase==1 && info.pair_pts==40 && info.top_first);
    assert(!ambient_woven_queue_take_info(&pairq,40,&info));
    assert(ambient_woven_pair_submit(&pair,&pairq,&b,3)==1);
    assert(ambient_woven_queue_take_info(&pairq,60,&info) && info.phase==2 && info.pair_pts==40 && info.top_first);
    assert(!ambient_woven_queue_take_info(&pairq,60,&info));
    a.codec=b.codec=AMBIENT_WOVEN_HEVC;a.top=false;b.top=true;a.timing=12;b.timing=9;
    assert(ambient_woven_pair_submit(&pair,&pairq,&a,2)==0);
    b.timing=11;assert(ambient_woven_pair_submit(&pair,&pairq,&b,2)<0);
    b.timing=9;assert(ambient_woven_pair_submit(&pair,&pairq,&b,2)==1);
    assert(ambient_woven_queue_take(&pairq,60,&top)&&!top);
    a.codec=b.codec=AMBIENT_WOVEN_MPEG2;a.frame_num=b.frame_num=17;
    assert(ambient_woven_pair_submit(&pair,&pairq,&a,1)==0);
    b.frame_num=18;assert(ambient_woven_pair_submit(&pair,&pairq,&b,1)<0);
    memset(&pair,0,sizeof(pair));assert(!pair.pending);
    struct ambient_woven_queue q={0};
    assert(ambient_woven_queue_put(&q,40,true));
    assert(ambient_woven_queue_put(&q,0,false));
    assert(!ambient_woven_queue_put(&q,40,false));
    assert(!ambient_woven_queue_take(&q,39,&top));
    assert(ambient_woven_queue_take(&q,0,&top) && !top);
    assert(ambient_woven_queue_take(&q,40,&top) && top);
    assert(!ambient_woven_queue_take(&q,40,&top));
    assert(!ambient_woven_match("unqualified","mpeg2","mpeg2video",1920,1080));
    assert(!ambient_woven_match("unqualified","h264","h264",1920,1080));
    assert(!ambient_woven_match("unqualified","hevc","hevc",1920,1080));
    assert(!ambient_woven_match("unqualified","generic",NULL,1920,1080));
    assert(!ambient_woven_firmware("unqualified"));
    for(unsigned i=0;i<AMBIENT_WOVEN_QUEUE;i++)assert(ambient_woven_queue_put(&q,i,true));
    assert(!ambient_woven_queue_put(&q,AMBIENT_WOVEN_QUEUE,true));

    double sum=0;
    uint64_t endpoint=99;
    assert(ambient_dovi_linear_float_endpoint(&sum,0x1p-33f,32,&endpoint) && endpoint==0);
    assert(ambient_dovi_linear_float_endpoint(&sum,0x1p-33f,32,&endpoint) && endpoint==1);
    sum=0;
    assert(ambient_dovi_linear_float_endpoint(&sum,0.75f,32,&endpoint) && endpoint==3221225472ULL);
    assert(!ambient_dovi_linear_float_endpoint(&sum,0.25f,32,&endpoint));
    assert(sum==0.75 && endpoint==3221225472ULL);
    assert(!ambient_dovi_linear_float_endpoint(&sum,NAN,32,&endpoint));
    assert(!ambient_dovi_linear_float_endpoint(&sum,INFINITY,32,&endpoint));
    assert(ambient_dovi_linear_float_endpoint(&sum,-0.25f,32,&endpoint) && endpoint==2147483648ULL);
    assert(!ambient_dovi_linear_float_endpoint(&sum,-0.75f,32,&endpoint));
    assert(!ambient_dovi_linear_float_endpoint(&sum,0.1f,33,&endpoint));
    sum=0;
    assert(ambient_dovi_linear_float_endpoint(&sum,0x1.fffffep-1f,32,&endpoint));
    assert(endpoint==4294967040ULL);

    int64_t c[3];
    assert(ambient_dovi_linear_coeff(0,1023,1023,1024,7168,13,c));
    assert(c[0]==1024 && c[1]==6144 && c[2]==0);
    assert(ambient_dovi_linear_coeff(128,896,1023,1024,7168,13,c));
    assert(c[0]==0 && c[1]==8184);
    assert(ambient_dovi_linear_coeff(0,65535,65535,0,UINT32_MAX,32,c));
    assert(c[1]==UINT32_MAX);
    assert(!ambient_dovi_linear_coeff(128,128,1023,0,10,13,c));
    assert(ambient_dovi_linear_coeff(0,1023,1023,9,8,13,c));
    assert(c[0]==9 && c[1]==-1);
    // Compare each integer codeword to independent rational interpolation.
    for(unsigned depth=13;depth<=32;depth+=19){
        uint64_t unit=UINT64_C(1)<<depth;
        for(unsigned direction=0;direction<2;direction++){
            uint64_t a=direction?unit*7/8:unit/8,b=direction?unit/8:unit*7/8;
            assert(ambient_dovi_linear_coeff(128,896,1023,a,b,depth,c));
            for(unsigned x=128;x<=896;x++){
                long double expected=((long double)a*(896-x)+(long double)b*(x-128))/768;
                long double got=c[0]+(long double)c[1]*x/1023;
                assert(got-expected>=-2 && got-expected<=2);
            }
        }
    }
    assert(!ambient_dovi_linear_coeff(0,1023,1023,0,8192,13,c));

    // Optional real MPEG-2 elementary stream: check each access unit
    // including the actual coded field flags. Used for host encoder tests.
    if(argc==3){
        FILE *f=fopen(argv[1],"rb");assert(f);
        assert(fseek(f,0,SEEK_END)==0);long n=ftell(f);
        assert(n>0 && n<16*1024*1024 && fseek(f,0,SEEK_SET)==0);
        uint8_t *buf=malloc((size_t)n);assert(buf);
        assert(fread(buf,1,(size_t)n,f)==(size_t)n);fclose(f);
        size_t start=0;unsigned pics=0;
        bool want=argv[2][0]=='T';
        for(size_t i=0;i+3<(size_t)n;i++){
            if(buf[i] || buf[i+1] || buf[i+2]!=1 || buf[i+3])continue;
            if(pics++){
                assert(ambient_woven_mpeg2_picture(buf+start,i-start,&top) && top==want);
                start=i;
            }
        }
        assert(pics && ambient_woven_mpeg2_picture(buf+start,(size_t)n-start,&top) && top==want);
        free(buf);
    }
    puts("woven/linear helper tests passed");
    return 0;
}
