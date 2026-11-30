/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Exercise the actual patched MPV libplacebo reshape against independently
 * generated patent-example RPU bytes and expected signal vectors.
 */
#include "../ambient_dovi_tpb_wire.h"
#include "dovi_patent_vectors.h"
#include <libplacebo/vulkan.h>
#include <libplacebo/dispatch.h>
#include <libplacebo/shaders/sampling.h>
#include <libplacebo/shaders/colorspace.h>
#include <assert.h>
#include <stdio.h>
#ifndef PL_AMBIENT_TPB_TAG
#error This regression requires the actual patched MPV libplacebo
#endif

static void map_wire(struct pl_dovi_metadata *dv,const struct ambient_tpb_wire *wire)
{
    memset(dv,0,sizeof(*dv));
    for(unsigned c=0;c<3;c++){
        dv->comp[c].num_pivots=2;
        dv->comp[c].pivots[1]=1;
        dv->comp[c].poly_coeffs[0][1]=1; // identity fallback, never TPB
        struct pl_ambient_tpb_channel *ch=&dv->ambient_tpb.channel[c];
        const struct ambient_tpb_wire_channel *src=&wire->channel[c];
        memcpy(ch->knots,src->knots,sizeof(ch->knots));
        memcpy(ch->degree,src->degree,sizeof(ch->degree));
        memcpy(ch->coef,src->coef,sizeof(ch->coef));
        ch->count=src->count;
        dv->ambient_tpb.low[c]=wire->low[c];dv->ambient_tpb.high[c]=wire->high[c];
    }
    dv->ambient_tpb.tag=PL_AMBIENT_TPB_TAG;
}
static void render(pl_gpu gpu,pl_dispatch dp,pl_tex in,pl_tex out,
                   struct pl_dovi_metadata *dv,float *pixels)
{
    pl_dispatch_reset_frame(dp);
    pl_shader sh=pl_dispatch_begin(dp);assert(sh);
    assert(pl_shader_sample_direct(sh,pl_sample_src(.tex=in)));
    pl_shader_dovi_reshape(sh,dv);
    assert(pl_dispatch_finish(dp,pl_dispatch_params(.shader=&sh,.target=out)));
    assert(pl_tex_download(gpu,pl_tex_transfer_params(.tex=out,.ptr=pixels)));
}
int main(void)
{
    pl_log log=pl_log_create(PL_API_VER,&(struct pl_log_params){.log_cb=pl_log_color,.log_level=PL_LOG_WARN});
    pl_vulkan vk=pl_vulkan_create(log,&(struct pl_vulkan_params){
        .allow_software=true,.queue_count=1,
        // Ubuntu 24.04's validation layers predate Vulkan 1.4. Exercise
        // the real renderer with a Vulkan 1.3 device/instance contract.
        .max_api_version=VK_API_VERSION_1_3,
        .instance_params=pl_vk_inst_params(.debug=true,.max_api_version=VK_API_VERSION_1_3,
            .extensions=(const char *const[]){"VK_EXT_debug_utils"},.num_extensions=1),
    });
    assert(vk);pl_gpu gpu=vk->gpu;
    pl_dispatch dp=pl_dispatch_create(log,gpu);assert(dp);
    pl_fmt fmt=pl_find_fmt(gpu,PL_FMT_FLOAT,4,32,32,
        PL_FMT_CAP_SAMPLEABLE|PL_FMT_CAP_RENDERABLE|PL_FMT_CAP_HOST_READABLE);
    assert(fmt);
    size_t tested=0;
    for(size_t i=0;i<sizeof(patent_vectors)/sizeof(*patent_vectors);i++){
        const struct patent_vector *v=&patent_vectors[i];
        if(!v->point_count)continue;
        struct ambient_tpb_wire wire;
        assert(ambient_tpb_wire_decode(v->rpu,v->rpu_bytes,v->format,1,1,&wire));
        struct pl_dovi_metadata dv;map_wire(&dv,&wire);
        float *input=calloc(v->point_count*4,sizeof(*input)),*output=calloc(v->point_count*4,sizeof(*output));
        assert(input&&output);
        for(size_t j=0;j<v->point_count;j++){
            for(unsigned c=0;c<3;c++)input[4*j+c]=v->points[j].in[c]/1023.f;
            input[4*j+3]=0.625f;
        }
        pl_tex in=pl_tex_create(gpu,pl_tex_params(.w=(int)v->point_count,.h=1,.format=fmt,
            .sampleable=true,.initial_data=input));
        pl_tex out=pl_tex_create(gpu,pl_tex_params(.w=(int)v->point_count,.h=1,.format=fmt,
            .renderable=true,.host_readable=true));
        assert(in&&out);
        render(gpu,dp,in,out,&dv,output);
        for(size_t j=0;j<v->point_count;j++){
            for(unsigned c=0;c<3;c++){
                if(!isfinite(output[4*j+c]) || fabs(output[4*j+c]-v->points[j].out[c])>5e-5){
                    fprintf(stderr,"%s sample %zu component %u: got %.9g expected %.9g\n",v->name,j,c,output[4*j+c],v->points[j].out[c]);
                    abort();
                }
            }
            assert(fabsf(output[4*j+3]-0.625f)<1e-6f);
        }
        tested+=v->point_count;
        // Invalid metadata must use the existing identity mapping instead.
        dv.ambient_tpb.channel[1].coef[0]=NAN;
        render(gpu,dp,in,out,&dv,output);
        for(size_t j=0;j<v->point_count*4;j++)assert(fabsf(input[j]-output[j])<5e-5f);
        pl_tex_destroy(gpu,&in);pl_tex_destroy(gpu,&out);free(input);free(output);
    }
    assert(tested==528);
    printf("Actual patched libplacebo Vulkan reshape: %zu independent patent-example signal vectors passed\n",tested);
    pl_gpu_finish(gpu);pl_dispatch_destroy(&dp);pl_vulkan_destroy(&vk);pl_log_destroy(&log);
    return 0;
}
