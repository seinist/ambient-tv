/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Experimental reference for EP4399874B1 Table 8 and equations 5, 9-12,
 * and US9066070B2 equation 6. Input is an isolated, exact-length Type-3
 * payload, NOT an RPU/NAL/EMDF container. Never enable playback from this
 * reference until container framing and color output are validated.
 */
#ifndef AMBIENT_DOVI_TPB_REFERENCE_H
#define AMBIENT_DOVI_TPB_REFERENCE_H
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <math.h>

#define AMBIENT_TPB_DIM 16
#define AMBIENT_TPB_COEFS (AMBIENT_TPB_DIM*AMBIENT_TPB_DIM*AMBIENT_TPB_DIM)
#define AMBIENT_TPB_PARTS 16
struct ambient_tpb_component {
    unsigned lo,hi,knots[3],degree[3],dim[3],count;
    uint8_t present[AMBIENT_TPB_COEFS];
    uint16_t bits[AMBIENT_TPB_COEFS];
};
struct ambient_tpb_partition {
    unsigned type;
    struct ambient_tpb_component channel[3];
};
struct ambient_tpb_payload {
    unsigned nx,ny;
    bool valid,preferred;
    unsigned eotf,param0,param1,depth,min_pq,max_pq;
    uint32_t param2;
    struct ambient_tpb_partition part[AMBIENT_TPB_PARTS];
};
struct ambient_tpb_reader { const uint8_t *data; size_t length,pos; bool ok; };
static inline uint32_t ambient_tpb_bits(struct ambient_tpb_reader *r,unsigned n)
{
    if(!r->ok || n>32 || n>r->length-r->pos){r->ok=false;return 0;}
    uint32_t v=0;
    while(n--){v=(v<<1)|((r->data[r->pos/8]>>(7-r->pos%8))&1u);r->pos++;}
    return v;
}
static inline unsigned ambient_tpb_ue(struct ambient_tpb_reader *r)
{
    unsigned n=0;
    while(r->ok && !ambient_tpb_bits(r,1))if(++n>5){r->ok=false;return 0;}
    if(!r->ok)return 0;
    return (1u<<n)-1+ambient_tpb_bits(r,n);
}
static inline bool ambient_tpb_parse(const uint8_t *data,size_t bytes,size_t bit_count,
                                    unsigned nx,unsigned ny,struct ambient_tpb_payload *out)
{
    if(!out)return false;
    out->valid=false;
    if(!data || !nx || !ny || nx>AMBIENT_TPB_PARTS || ny>AMBIENT_TPB_PARTS/nx ||
       bytes>2u*1024u*1024u || !bit_count || bit_count>bytes*8)return false;
    memset(out,0,sizeof(*out));out->nx=nx;out->ny=ny;
    struct ambient_tpb_reader r={data,bit_count,0,true};
    static const unsigned width[]={10,12,14,16};
    for(unsigned p=0;p<nx*ny;p++){
        struct ambient_tpb_partition *part=&out->part[p];
        part->type=ambient_tpb_bits(&r,3);
        if(!r.ok || part->type>=4)return false;
        bool clipping=ambient_tpb_bits(&r,1)!=0;
        for(unsigned c=0;c<3;c++){
            struct ambient_tpb_component *ch=&part->channel[c];
            ch->lo=clipping?ambient_tpb_bits(&r,10):0;
            ch->hi=clipping?ambient_tpb_bits(&r,10):1023;
            if(!r.ok || ch->lo>ch->hi)return false;
            bool shared=c && ambient_tpb_bits(&r,1);
            ch->count=1;
            for(unsigned k=0;k<3;k++){
                ch->knots[k]=shared?part->channel[c-1].knots[k]:ambient_tpb_ue(&r)+1;
                ch->degree[k]=shared?part->channel[c-1].degree[k]:ambient_tpb_ue(&r)+1;
                ch->dim[k]=ch->knots[k]+ch->degree[k]-1;
                if(!r.ok || ch->knots[k]<2 || ch->degree[k]>3 || ch->dim[k]>AMBIENT_TPB_DIM)return false;
                ch->count*=ch->dim[k];
            }
            for(unsigned k=0;k<ch->count;k++){
                ch->present[k]=shared?part->channel[c-1].present[k]:!ambient_tpb_bits(&r,1);
                if(ch->present[k])ch->bits[k]=ambient_tpb_bits(&r,width[part->type]);
                if(!r.ok)return false;
            }
        }
    }
    out->preferred=ambient_tpb_bits(&r,1)!=0;
    if(out->preferred){
        out->eotf=ambient_tpb_bits(&r,16);
        if(out->eotf>=36045 && out->eotf<=45875){
            out->param0=ambient_tpb_bits(&r,16);out->param1=ambient_tpb_bits(&r,16);
            out->param2=ambient_tpb_bits(&r,32);
        }
        out->depth=ambient_tpb_bits(&r,5);
        out->min_pq=ambient_tpb_bits(&r,12);out->max_pq=ambient_tpb_bits(&r,12);
        if(out->min_pq>out->max_pq)return false;
    }
    out->valid=r.ok && r.pos==r.length;
    return out->valid;
}
/* IEEE binary16 reference. Other sign/exponent/mantissa layouts are parsed
 * losslessly, but their bias/special-value rules have not been independently
 * established. Do not silently interpret them as IEEE encodings. */
static inline bool ambient_tpb_half(uint16_t bits,double *out)
{
    unsigned exp=(bits>>10)&31,frac=bits&1023;
    if(!out || exp==31)return false;
    double x=exp?ldexp(1.0+frac/1024.0,(int)exp-15):ldexp(frac/1024.0,-14);
    *out=bits&0x8000?-x:x;return true;
}
/* Uniform knots, including exterior knots. Cardinal basis in units of h.
 * t is the coefficient index, start at t-degree, support is degree+1.
 * Stable piecewise evaluation on that support, no far-tail cancellation. */
static inline double ambient_tpb_basis(unsigned t,unsigned degree,unsigned knots,double x)
{
    if(degree<1 || degree>3 || knots<2 || t>=knots+degree-1 || !(x>=0 && x<=1))return 0;
    double z=x*(knots-1)+(double)degree-t;
    if(z<=0 || z>=degree+1)return 0;
    if(degree==1)return z<=1?z:2-z;
    if(degree==2){
        if(z>1.5)z=3-z;
        return z<=1?0.5*z*z:0.75-(z-1.5)*(z-1.5);
    }
    if(z>2)z=4-z;
    return z<=1?z*z*z/6:(4-6*(2-z)*(2-z)+3*(2-z)*(2-z)*(2-z))/6;
}
static inline bool ambient_tpb_evaluate(const struct ambient_tpb_payload *p,unsigned part_index,
                                        const double input[3],double out[3])
{
    if(!p || !p->valid || !input || !out || part_index>=p->nx*p->ny)return false;
    const struct ambient_tpb_partition *part=&p->part[part_index];
    if(part->type!=3)return false;
    double x[3],result[3];
    for(unsigned d=0;d<3;d++){
        if(!isfinite(input[d]))return false;
        x[d]=fmax(part->channel[d].lo/1023.0,fmin(part->channel[d].hi/1023.0,input[d]));
    }
    for(unsigned c=0;c<3;c++){
        const struct ambient_tpb_component *ch=&part->channel[c];
        double basis[3][AMBIENT_TPB_DIM];
        for(unsigned d=0;d<3;d++)for(unsigned i=0;i<ch->dim[d];i++)
            basis[d][i]=ambient_tpb_basis(i,ch->degree[d],ch->knots[d],x[d]);
        double sum=0;unsigned at=0;
        for(unsigned i=0;i<ch->dim[0];i++)for(unsigned j=0;j<ch->dim[1];j++)for(unsigned k=0;k<ch->dim[2];k++,at++){
            if(!ch->present[at])continue;
            double coeff;
            if(!ambient_tpb_half(ch->bits[at],&coeff))return false;
            sum+=coeff*basis[0][i]*basis[1][j]*basis[2][k];
        }
        if(!isfinite(sum))return false;
        result[c]=fmax(0,fmin(1,sum));
    }
    memcpy(out,result,sizeof(result));return true;
}
/* US9066070B2 Eq. 6, with explicitly supplied parameters, not inferred from
 * Dolby RPU bits. Use expm1/log1p for small mu; mu=0 is the linear limit. */
static inline bool ambient_mu_law_inverse(double y,double offset,double mu,double xmax,double lmax,double *out)
{
    if(!out || !isfinite(y) || !isfinite(offset) || !isfinite(mu) || !isfinite(xmax) || !isfinite(lmax) ||
        mu<0 || xmax<=0 || lmax<=0)return false;
    double z=(y-offset)/lmax;
    if(!(z>=-1 && z<=1))return false;
    double ratio=mu?expm1(fabs(z)*log1p(mu))/mu:fabs(z);
    double v=copysign(xmax*ratio,z);
    if(!isfinite(v))return false;
    *out=v;return true;
}
#endif
