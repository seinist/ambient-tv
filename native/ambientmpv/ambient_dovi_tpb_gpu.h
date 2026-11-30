/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Experimental direct TPB shader for normalized base-layer codewords.
 * The caller supplies one validated partition and full-resolution normalized
 * Y/Cb/Cr samples, NOT RGB after Dolby color conversion. No picture readback.
 * No bitstream policy is implied; only binary16 coefficients are admitted.
 */
#ifndef AMBIENT_DOVI_TPB_GPU_H
#define AMBIENT_DOVI_TPB_GPU_H
#include "ambient_dovi_tpb_reference.h"
#include <libplacebo/dispatch.h>
#include <libplacebo/shaders/custom.h>
#include <libplacebo/shaders/sampling.h>
#include <stdlib.h>

#define AMBIENT_TPB_TEX_WIDTH 64
#define AMBIENT_TPB_TEX_HEIGHT (3 * 64)
static const char ambient_tpb_gpu_header[] =
    "float atpb_basis(int i,int deg,int knots,float x){"
    " float z=x*float(knots-1)+float(deg-i);"
    " if(z<=0.0||z>=float(deg+1))return 0.0;"
    " if(deg==1)return z<=1.0?z:2.0-z;"
    " if(deg==2){z=min(z,3.0-z);return z<=1.0?0.5*z*z:0.75-(z-1.5)*(z-1.5);}"
    " z=min(z,4.0-z);float a=2.0-z;"
    " return z<=1.0?z*z*z/6.0:(4.0-6.0*a*a+3.0*a*a*a)/6.0;"
    "}"
    "float atpb_channel(int c,vec3 x){"
    " ivec3 n=ivec3(atpb_knots[c]);ivec3 d=ivec3(atpb_degree[c]);"
    " ivec3 dim=n+d-ivec3(1);"
    " ivec3 start=ivec3(floor(x*vec3(n-ivec3(1))));"
    " float sum=0.0;"
    " for(int i=0;i<4;i++){int a=start.x+i;if(i>d.x||a>=dim.x)continue;"
    " float bx=atpb_basis(a,d.x,n.x,x.x);if(bx==0.0)continue;"
    " for(int j=0;j<4;j++){int b=start.y+j;if(j>d.y||b>=dim.y)continue;"
    " float by=atpb_basis(b,d.y,n.y,x.y);if(by==0.0)continue;"
    " for(int k=0;k<4;k++){int e=start.z+k;if(k>d.z||e>=dim.z)continue;"
    " float bz=atpb_basis(e,d.z,n.z,x.z);if(bz==0.0)continue;"
    " int idx=(a*dim.y+b)*dim.z+e;"
    " float coef=texelFetch(atpb_coef,ivec2(idx%64,idx/64+64*c),0).r;"
    " sum+=coef*bx*by*bz;"
    " }}}return clamp(sum,0.0,1.0);"
    "}";
static inline bool ambient_tpb_gpu_render(pl_gpu gpu,pl_dispatch dp,
    const struct ambient_tpb_payload *p,unsigned partition,pl_tex input,pl_tex output)
{
    if(!gpu || !dp || !p || !p->valid || !p->nx || !p->ny ||
        p->nx>AMBIENT_TPB_PARTS || p->ny>AMBIENT_TPB_PARTS/p->nx ||
        partition>=p->nx*p->ny || !input || !output || input==output ||
        !input->params.sampleable || !output->params.renderable ||
        input->params.w<=0 || input->params.h<=0 ||
        input->params.w!=output->params.w || input->params.h!=output->params.h ||
        input->params.d || output->params.d ||
        input->params.format->num_components<3 || output->params.format->num_components<3)
        return false;
    const struct ambient_tpb_partition *part=&p->part[partition];
    if(part->type!=3)return false;
    float *coeff=calloc(AMBIENT_TPB_TEX_WIDTH*AMBIENT_TPB_TEX_HEIGHT,sizeof(float));
    if(!coeff)return false;
    float knots[3][3],degree[3][3],low[3],high[3];
    for(unsigned c=0;c<3;c++){
        const struct ambient_tpb_component *ch=&part->channel[c];
        unsigned count=1;
        if(ch->lo>ch->hi || ch->hi>1023)goto invalid;
        low[c]=ch->lo/1023.0f;high[c]=ch->hi/1023.0f;
        for(unsigned a=0;a<3;a++){
            if(ch->knots[a]<2 || ch->knots[a]>AMBIENT_TPB_DIM ||
                ch->degree[a]<1 || ch->degree[a]>3 ||
                ch->dim[a]!=ch->knots[a]+ch->degree[a]-1 ||
                ch->dim[a]>AMBIENT_TPB_DIM)goto invalid;
            knots[c][a]=ch->knots[a];degree[c][a]=ch->degree[a];count*=ch->dim[a];
        }
        if(ch->count!=count || count>AMBIENT_TPB_COEFS)goto invalid;
        for(unsigned i=0;i<count;i++){
            double v=0;
            if(ch->present[i] && !ambient_tpb_half(ch->bits[i],&v))goto invalid;
            coeff[c*AMBIENT_TPB_COEFS+i]=(float)v;
        }
    }
    pl_fmt fmt=pl_find_fmt(gpu,PL_FMT_FLOAT,1,32,32,PL_FMT_CAP_SAMPLEABLE);
    if(!fmt)goto invalid;
    pl_tex tex=pl_tex_create(gpu,pl_tex_params(.w=AMBIENT_TPB_TEX_WIDTH,.h=AMBIENT_TPB_TEX_HEIGHT,
        .format=fmt,.sampleable=true,.initial_data=coeff));
    free(coeff);
    if(!tex)return false;
    struct pl_shader_desc desc={.desc={.name="atpb_coef",.type=PL_DESC_SAMPLED_TEX},.binding={.object=tex}};
    struct pl_shader_var vars[]={
        {.var=pl_var_vec3("atpb_knots"),.data=knots},
        {.var=pl_var_vec3("atpb_degree"),.data=degree},
        {.var=pl_var_vec3("atpb_low"),.data=low},
        {.var=pl_var_vec3("atpb_high"),.data=high},
    };
    vars[0].var.dim_a=vars[1].var.dim_a=3;
    pl_dispatch_reset_frame(dp);
    pl_shader sh=pl_dispatch_begin(dp);
    if(!sh){pl_tex_destroy(gpu,&tex);return false;}
    bool ok=pl_shader_sample_direct(sh,pl_sample_src(.tex=input)) && pl_shader_custom(sh,&(struct pl_custom_shader){
        .description="Ambient experimental Type-3 TPB reconstruction",
        .input=PL_SHADER_SIG_COLOR,.output=PL_SHADER_SIG_COLOR,
        .header=ambient_tpb_gpu_header,
        .body="vec3 atpb_x=clamp(color.rgb,atpb_low,atpb_high);"
              "color.rgb=vec3(atpb_channel(0,atpb_x),atpb_channel(1,atpb_x),atpb_channel(2,atpb_x));",
        .descriptors=&desc,.num_descriptors=1,.variables=vars,.num_variables=4,
    });
    if(ok)ok=pl_dispatch_finish(dp,pl_dispatch_params(.shader=&sh,.target=output));
    else pl_dispatch_abort(dp,&sh);
    pl_tex_destroy(gpu,&tex);
    return ok;
invalid:
    free(coeff);return false;
}
#endif
