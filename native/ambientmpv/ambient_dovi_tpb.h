/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Experimental Type-3 TPB payload/reference evaluator (EP4399874A1,
 * Table 8 and uniform exterior knots). No RPU envelope or GPU integration.
 * Narrow custom-mapping id 5, one partition, IEEE binary16 coefficients.
 * Other encodings and preferred display-metadata overrides fail closed.
 */
#ifndef AMBIENT_DOVI_TPB_H
#define AMBIENT_DOVI_TPB_H
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <math.h>
#include <string.h>
#define AMBIENT_TPB_MAX_KNOTS 16
#define AMBIENT_TPB_MAX_ORDER 3
#define AMBIENT_TPB_AXIS (AMBIENT_TPB_MAX_KNOTS+AMBIENT_TPB_MAX_ORDER-1)
#define AMBIENT_TPB_CAP (AMBIENT_TPB_AXIS*AMBIENT_TPB_AXIS*AMBIENT_TPB_AXIS)
struct ambient_tpb_axis { unsigned knots,degree; };
struct ambient_tpb_channel {
    struct ambient_tpb_axis axis[3];
    unsigned count;
    float coef[AMBIENT_TPB_CAP];
    uint8_t zero[AMBIENT_TPB_CAP];
};
struct ambient_tpb {
    uint16_t low[3],high[3];
    struct ambient_tpb_channel channel[3];
};
struct ambient_tpb_reader { const uint8_t *data; size_t bits,pos; bool error; };
static inline unsigned ambient_tpb_bits(struct ambient_tpb_reader *r,unsigned n)
{
    if(r->error || n>16 || r->pos>r->bits || n>r->bits-r->pos){r->error=true;return 0;}
    unsigned v=0;
    for(unsigned i=0;i<n;i++,r->pos++)
        v=(v<<1)|((r->data[r->pos/8]>>(7-r->pos%8))&1);
    return v;
}
static inline unsigned ambient_tpb_ue(struct ambient_tpb_reader *r)
{
    unsigned z=0;
    while(!ambient_tpb_bits(r,1)){
        if(r->error || ++z>8){r->error=true;return 0;}
    }
    return ((1u<<z)-1)+ambient_tpb_bits(r,z);
}
static inline bool ambient_tpb_half(unsigned v,float *out)
{
    unsigned e=(v>>10)&31,m=v&1023;
    if(e==31)return false;
    float f=e?ldexpf(1.0f+m/1024.0f,(int)e-15):ldexpf((float)m,-24);
    *out=v&0x8000?-f:f;
    return true;
}
static inline bool ambient_tpb_parse(struct ambient_tpb *out,const uint8_t *payload,
    size_t bits,unsigned mapping,unsigned partitions_x,unsigned partitions_y)
{
    if(!out || !payload || mapping!=5 || partitions_x!=1 || partitions_y!=1 ||
        bits<5 || bits>3u*AMBIENT_TPB_CAP*17u+512u)return false;
    memset(out,0,sizeof(*out));
    struct ambient_tpb_reader r={payload,bits,0,false};
    // The patent also describes custom 10/12/14-bit float layouts.
    // Only standardized binary16 is admitted until their exponent semantics
    // have independent vectors.
    if(ambient_tpb_bits(&r,3)!=3)return false;
    bool clip=ambient_tpb_bits(&r,1);
    for(unsigned c=0;c<3;c++){
        out->low[c]=clip?ambient_tpb_bits(&r,10):0;
        out->high[c]=clip?ambient_tpb_bits(&r,10):1023;
        if(out->low[c]>out->high[c])return false;
        struct ambient_tpb_channel *ch=&out->channel[c];
        bool share=c && ambient_tpb_bits(&r,1);
        if(share){
            const struct ambient_tpb_channel *prev=&out->channel[c-1];
            memcpy(ch->axis,prev->axis,sizeof(ch->axis));
            ch->count=prev->count;
            memcpy(ch->zero,prev->zero,ch->count);
        }else{
            ch->count=1;
            for(unsigned a=0;a<3;a++){
                unsigned k=ambient_tpb_ue(&r)+1,d=ambient_tpb_ue(&r)+1;
                if(r.error || k<2 || k>AMBIENT_TPB_MAX_KNOTS ||
                    d<1 || d>AMBIENT_TPB_MAX_ORDER)return false;
                ch->axis[a]=(struct ambient_tpb_axis){k,d};
                ch->count*=k+d-1;
            }
        }
        if(ch->count>AMBIENT_TPB_CAP)return false;
        for(unsigned i=0;i<ch->count;i++){
            if(!share)ch->zero[i]=ambient_tpb_bits(&r,1);
            if(!ch->zero[i] && !ambient_tpb_half(ambient_tpb_bits(&r,16),&ch->coef[i]))return false;
            if(r.error)return false;
        }
    }
    // Preferred alternative L0 metadata is deliberately not applied by
    // this reference subset. Caller must supply the exact payload bit count.
    if(ambient_tpb_bits(&r,1) || r.error || r.pos!=bits)return false;
    return true;
}
static inline unsigned ambient_tpb_basis(struct ambient_tpb_axis axis,double x,
    double out[AMBIENT_TPB_AXIS])
{
    if(axis.knots<2 || axis.knots>AMBIENT_TPB_MAX_KNOTS ||
        axis.degree<1 || axis.degree>AMBIENT_TPB_MAX_ORDER || !isfinite(x))return 0;
    const unsigned d=axis.degree,n=axis.knots+d-1;
    const double t=fmin(1.0,fmax(0.0,x))*(axis.knots-1);
    double b[AMBIENT_TPB_AXIS+AMBIENT_TPB_MAX_ORDER]={0};
    for(unsigned i=0;i<n+d;i++){
        double k=(double)i-d;
        b[i]=t>=k && t<k+1;
    }
    for(unsigned p=1;p<=d;p++)
        for(unsigned i=0;i<n+d-p;i++){
            double k=(double)i-d;
            b[i]=((t-k)*b[i]+(k+p+1-t)*b[i+1])/p;
        }
    memcpy(out,b,n*sizeof(*out));
    return n;
}
static inline bool ambient_tpb_eval(const struct ambient_tpb *m,const double input[3],double output[3])
{
    if(!m || !input || !output)return false;
    double x[3],result[3];
    for(unsigned a=0;a<3;a++){
        if(!isfinite(input[a]) || m->low[a]>m->high[a] || m->high[a]>1023)return false;
        x[a]=fmin(m->high[a]/1023.0,fmax(m->low[a]/1023.0,input[a]));
    }
    for(unsigned c=0;c<3;c++){
        const struct ambient_tpb_channel *ch=&m->channel[c];
        double b[3][AMBIENT_TPB_AXIS];
        unsigned n[3];
        for(unsigned a=0;a<3;a++)if(!(n[a]=ambient_tpb_basis(ch->axis[a],x[a],b[a])))return false;
        if(ch->count!=n[0]*n[1]*n[2] || ch->count>AMBIENT_TPB_CAP)return false;
        double v=0;
        // A degree-d basis has at most d+1 nonzero entries. Skip entire
        // inactive dimensions instead of scanning the complete tensor.
        for(unsigned i=0;i<n[0];i++)if(b[0][i]!=0)
            for(unsigned j=0;j<n[1];j++)if(b[1][j]!=0)
                for(unsigned k=0;k<n[2];k++)if(b[2][k]!=0){
                    unsigned idx=(i*n[1]+j)*n[2]+k;
                    if(!isfinite(ch->coef[idx]))return false;
                    v+=ch->coef[idx]*b[0][i]*b[1][j]*b[2][k];
                }
        if(!isfinite(v))return false;
        result[c]=v;
    }
    memcpy(output,result,sizeof(result));
    return true;
}
/* Normalized signal triplets, not display RGB. Axis 0 is the fastest
 * varying coordinate of the LUT (texture X). This is a CPU metadata-only
 * reference for a future renderer upload, not a decoded-image operation. */
static inline bool ambient_tpb_lut(const struct ambient_tpb *m,unsigned edge,
    float *rgb,size_t count)
{
    if(!m || !rgb || (edge!=17 && edge!=33) || count!=(size_t)edge*edge*edge*3)return false;
    for(unsigned c=0;c<3;c++){
        if(m->channel[c].count>AMBIENT_TPB_CAP)return false;
        for(unsigned i=0;i<m->channel[c].count;i++)
            if(!isfinite(m->channel[c].coef[i]))return false;
    }
    size_t i=0;
    for(unsigned z=0;z<edge;z++)for(unsigned y=0;y<edge;y++)for(unsigned x=0;x<edge;x++){
        double in[3]={x/(double)(edge-1),y/(double)(edge-1),z/(double)(edge-1)},out[3];
        if(!ambient_tpb_eval(m,in,out))return false;
        for(unsigned c=0;c<3;c++)rgb[i++]=(float)out[c];
    }
    return true;
}
#endif
