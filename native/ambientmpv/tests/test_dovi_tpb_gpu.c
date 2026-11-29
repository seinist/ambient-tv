/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "../ambient_dovi_tpb_gpu.h"
#include <libplacebo/vulkan.h>
#include <libplacebo/shaders/colorspace.h>
#include <assert.h>
#include <stdio.h>
int main(void)
{
    pl_log log=pl_log_create(PL_API_VER,&(struct pl_log_params){.log_cb=pl_log_color,.log_level=PL_LOG_WARN});
    pl_vulkan vk=pl_vulkan_create(log,&(struct pl_vulkan_params){
        .allow_software=true,.queue_count=1,
        .instance_params=pl_vk_inst_params(.debug=true,
            .extensions=(const char *const[]){"VK_EXT_debug_utils"},.num_extensions=1),
    });
    assert(vk);pl_gpu gpu=vk->gpu;
    pl_dispatch dp=pl_dispatch_create(log,gpu);assert(dp);
    enum { W=64,H=32 };
    float input[W*H*4],output[W*H*4];
    for(unsigned i=0;i<W*H;i++){
        input[i*4]=(i%W)/(float)(W-1);
        input[i*4+1]=(i/W)/(float)(H-1);
        input[i*4+2]=((i*37)%1024)/1023.0f;
        input[i*4+3]=1.0f;
    }
    pl_fmt fmt=pl_find_fmt(gpu,PL_FMT_FLOAT,4,32,32,
        PL_FMT_CAP_SAMPLEABLE|PL_FMT_CAP_RENDERABLE|PL_FMT_CAP_HOST_READABLE);
    assert(fmt);
    pl_tex in=pl_tex_create(gpu,pl_tex_params(.w=W,.h=H,.format=fmt,.sampleable=true,.initial_data=input));
    pl_tex out=pl_tex_create(gpu,pl_tex_params(.w=W,.h=H,.format=fmt,.renderable=true,.host_readable=true));
    assert(in&&out);
    struct ambient_tpb_payload *p=calloc(1,sizeof(*p));assert(p);
    p->nx=p->ny=1;p->valid=true;p->part[0].type=3;
    for(unsigned pass=0;pass<3;pass++){
        for(unsigned c=0;c<3;c++){
            struct ambient_tpb_component *ch=&p->part[0].channel[c];
            ch->lo=c==0?128:0;ch->hi=c==2?900:1023;ch->count=1;
            for(unsigned a=0;a<3;a++){
                ch->knots[a]=3+a;ch->degree[a]=1+(a+c+pass)%3;
                ch->dim[a]=ch->knots[a]+ch->degree[a]-1;ch->count*=ch->dim[a];
            }
            for(unsigned i=0;i<ch->count;i++){
                ch->present[i]=(i+c)%5!=0;
                static const uint16_t co[]={0x3400,0x3800,0x3c00,0x3000,0xb000};
                ch->bits[i]=co[(i+2*c+pass)%5];
            }
        }
        assert(ambient_tpb_gpu_render(gpu,dp,p,0,in,out));
        assert(pl_tex_download(gpu,pl_tex_transfer_params(.tex=out,.ptr=output)));
        for(unsigned i=0;i<W*H;i++){
            double x[3]={input[i*4],input[i*4+1],input[i*4+2]},expected[3];
            assert(ambient_tpb_evaluate(p,0,x,expected));
            for(unsigned c=0;c<3;c++)assert(isfinite(output[i*4+c])&&fabs(output[i*4+c]-expected[c])<0.00005);
        }
#ifdef PL_AMBIENT_TPB_TAG
        struct pl_dovi_metadata dv={0};
        dv.ambient_tpb.tag=PL_AMBIENT_TPB_TAG;
        for(unsigned c=0;c<3;c++){
            const struct ambient_tpb_component *src=&p->part[0].channel[c];
            struct pl_ambient_tpb_channel *dst=&dv.ambient_tpb.channel[c];
            dv.ambient_tpb.low[c]=src->lo/1023.f;
            dv.ambient_tpb.high[c]=src->hi/1023.f;
            dst->count=src->count;assert(dst->count<=512);
            for(unsigned a=0;a<3;a++){dst->knots[a]=src->knots[a];dst->degree[a]=src->degree[a];}
            for(unsigned i=0;i<dst->count;i++){
                double v=0;
                if(src->present[i])assert(ambient_tpb_half(src->bits[i],&v));
                dst->coef[i]=v;
            }
        }
        pl_shader sh=pl_dispatch_begin(dp);
        assert(pl_shader_sample_direct(sh,pl_sample_src(.tex=in)));
        pl_shader_dovi_reshape(sh,&dv);
        assert(pl_dispatch_finish(dp,pl_dispatch_params(.shader=&sh,.target=out)));
        assert(pl_tex_download(gpu,pl_tex_transfer_params(.tex=out,.ptr=output)));
        for(unsigned i=0;i<W*H;i++){
            double x[3]={input[i*4],input[i*4+1],input[i*4+2]},expected[3];
            assert(ambient_tpb_evaluate(p,0,x,expected));
            for(unsigned c=0;c<3;c++)assert(isfinite(output[i*4+c])&&fabs(output[i*4+c]-expected[c])<0.00005);
        }
#endif
    }
    p->part[0].channel[0].bits[0]=0x7c00;
    p->part[0].channel[0].present[0]=1;
    assert(!ambient_tpb_gpu_render(gpu,dp,p,0,in,out));
    free(p);pl_gpu_finish(gpu);pl_tex_destroy(gpu,&in);pl_tex_destroy(gpu,&out);
    pl_dispatch_destroy(&dp);pl_vulkan_destroy(&vk);pl_log_destroy(&log);
    puts("Type-3 Vulkan reconstruction matches double precision oracle");return 0;
}
