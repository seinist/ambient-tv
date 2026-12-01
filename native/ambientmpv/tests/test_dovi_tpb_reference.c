/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "../ambient_dovi_tpb_wire.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
struct writer {uint8_t data[1024];size_t pos;};
static void put(struct writer *w,unsigned n,uint32_t v)
{
    assert(w->pos+n<=sizeof(w->data)*8);
    while(n--){w->data[w->pos/8]|=((v>>n)&1u)<<(7-w->pos%8);w->pos++;}
}
static void ue(struct writer *w,unsigned v)
{
    unsigned n=0;for(unsigned x=v+1;x>1;x>>=1)n++;
    put(w,n,0);put(w,n+1,v+1);
}
static void fixture(struct writer *w,unsigned type,bool invalid)
{
    static const unsigned width[]={10,12,14,16};
    put(w,3,type);put(w,1,1);
    for(unsigned c=0;c<3;c++){
        put(w,10,c==0?256:0);put(w,10,1023);
        if(c)put(w,1,1); // shared basis and zero mask
        else for(unsigned k=0;k<3;k++){ue(w,1);ue(w,0);} // 2 knots, degree 1
        for(unsigned k=0;k<8;k++){
            bool present=k>=4;
            if(!c)put(w,1,!present);
            if(present)put(w,width[type],invalid?0x7c00:0x3c00); // binary16 1.0
        }
    }
    put(w,1,1);put(w,16,65535);put(w,5,12);put(w,12,0);put(w,12,3079);
}
int main(void)
{
    struct ambient_tpb_payload *p=calloc(1,sizeof(*p));assert(p);
    for(unsigned type=0;type<4;type++){
        struct writer w={0};fixture(&w,type,false);
        assert(ambient_tpb_parse(w.data,sizeof(w.data),w.pos,1,1,p));
        assert(p->preferred&&p->depth==12&&p->max_pq==3079);
        assert(p->part[0].channel[2].count==8&&p->part[0].channel[2].present[7]);
        double in[3]={0.5,0.2,0.8},out[3]={0};
        assert(ambient_tpb_evaluate(p,0,in,out)==(type==3));
        if(type==3){
            const unsigned edge=17;
            const size_t count=(size_t)edge*edge*edge*3;
            float *lut=malloc(count*sizeof(*lut));assert(lut);
            assert(ambient_tpb_reference_lut(p,0,edge,lut,count));
            for(unsigned z=0;z<edge;z++)for(unsigned y=0;y<edge;y++)for(unsigned x=0;x<edge;x++){
                float expect=(float)fmax(256.0/1023,x/16.0);
                size_t at=((size_t)z*edge*edge+y*edge+x)*3;
                for(unsigned c=0;c<3;c++)assert(fabsf(lut[at+c]-expect)<1e-7f);
            }
            assert(!ambient_tpb_reference_lut(p,0,edge,lut,count-1));
            free(lut);
            for(unsigned c=0;c<3;c++)assert(fabs(out[c]-0.5)<1e-12);
            in[0]=0;assert(ambient_tpb_evaluate(p,0,in,out));assert(fabs(out[0]-256.0/1023)<1e-12);}
        for(size_t n=1;n<w.pos;n++)assert(!ambient_tpb_parse(w.data,sizeof(w.data),n,1,1,p));
    }
    struct writer w={0};fixture(&w,3,true);assert(ambient_tpb_parse(w.data,sizeof(w.data),w.pos,1,1,p));
    double in[3]={0.5,0.2,0.8},out[3];assert(!ambient_tpb_evaluate(p,0,in,out));
    assert(!ambient_tpb_parse(w.data,sizeof(w.data),w.pos,17,1,p));
    for(unsigned deg=1;deg<=3;deg++)for(unsigned n=2;n<=12;n++)for(unsigned i=0;i<=1023;i++){
        double sum=0;for(unsigned k=0;k<n+deg-1;k++)sum+=ambient_tpb_basis(k,deg,n,i/1023.0);
        assert(fabs(sum-1)<1e-12);
    }
    for(unsigned m=0;m<3;m++)for(int i=-100;i<=100;i++){
        double mu=m==0?0:m==1?10:100,x=i/100.0;
        double y=512+511*copysign(mu?log1p(mu*fabs(x))/log1p(mu):fabs(x),x),v;
        assert(ambient_mu_law_inverse(y,512,mu,1,511,&v)&&fabs(v-x)<1e-12);
    }
    double v;assert(!ambient_mu_law_inverse(1024,512,10,1,511,&v));
    assert(!ambient_mu_law_inverse(512,512,-1,1,511,&v));
    // Exhaustively check field extraction and an EXPLICIT hypothetical
    // IEEE-like policy, not a claim about Dolby's undocumented bias.
    const unsigned eb[]={3,4,5,5},mb[]={6,7,8,10};
    for(unsigned type=0;type<4;type++){
        const struct ambient_tpb_float_policy policy={.bias=(1<<(eb[type]-1))-1,
            .subnormal=true,.implicit_one=true,.reserve_max_exp=true};
        for(unsigned bits=0;bits<(1u<<(1+eb[type]+mb[type]));bits++){
            struct ambient_tpb_float_fields f;
            assert(ambient_tpb_float_unpack(type,bits,&f));
            assert(((f.sign<<(eb[type]+mb[type]))|(f.exponent<<mb[type])|f.mantissa)==bits);
            double result;
            bool ok=ambient_tpb_float_decode(type,bits,&policy,&result);
            assert(ok==(f.exponent!=(1u<<eb[type])-1));
            if(ok){
                double expected=f.exponent?
                    ldexp((double)((1u<<mb[type])+f.mantissa),(int)f.exponent-policy.bias-(int)mb[type]):
                    ldexp((double)f.mantissa,1-policy.bias-(int)mb[type]);
                assert(result==(f.sign?-expected:expected));
            }
        }
        assert(!ambient_tpb_float_decode(type,0,NULL,&v));
    }
    struct writer prefix={0};
    put(&prefix,10,512);ue(&prefix,1);put(&prefix,13,2048);
    struct ambient_nlq_common common;
    assert(ambient_nlq_common_parse(prefix.data,sizeof(prefix.data),prefix.pos,10,false,13,&common));
    assert(common.offset==512&&common.vdr_in_max==1.25&&common.bits_used==prefix.pos);
    for(size_t n=1;n<prefix.pos;n++)assert(!ambient_nlq_common_parse(prefix.data,sizeof(prefix.data),n,10,false,13,&common));
    memset(&prefix,0,sizeof(prefix));put(&prefix,10,512);put(&prefix,32,0x3f800000);
    assert(ambient_nlq_common_parse(prefix.data,sizeof(prefix.data),prefix.pos,10,true,0,&common));
    assert(common.offset==512&&common.vdr_in_max==1.0&&common.bits_used==42);
    memset(&prefix,0,sizeof(prefix));put(&prefix,10,512);put(&prefix,32,0x7f800000);
    assert(!ambient_nlq_common_parse(prefix.data,sizeof(prefix.data),prefix.pos,10,true,0,&common));
    // Common-header candidate envelope, independently authored synthetic
    // payload with no preferred L0 override. Nonzero alignment is invalid.
    struct writer src={0},env={0};
    fixture(&src,3,false);
    // The test fixture ends in 46 bits of optional L0 fields after its flag.
    const size_t l0_bits=16+5+12+12;
    size_t body=src.pos-l0_bits-1;
    put(&env,8,25);put(&env,6,3);put(&env,11,0);
    for(size_t i=0;i<body;i++)put(&env,1,(src.data[i/8]>>(7-i%8))&1);
    put(&env,1,0);
    while(env.pos%8)put(&env,1,0);
    uint32_t crc=ambient_tpb_crc32(env.data+1,env.pos/8-1);
    put(&env,32,crc);put(&env,8,0x80);
    struct ambient_tpb_wire wire;
    assert(ambient_tpb_wire_decode(env.data,env.pos/8,0,1,1,&wire));
    assert(wire.channel[0].count==8 && wire.channel[0].coef[7]==1.0f);
    assert(!ambient_tpb_wire_decode(env.data,env.pos/8,1,1,1,&wire));
    assert(!ambient_tpb_wire_decode(env.data,env.pos/8,0,2,1,&wire));
    env.data[4]^=1;assert(!ambient_tpb_wire_decode(env.data,env.pos/8,0,1,1,&wire));
    free(p);puts("Type-3 payload and mu-law reference tests passed");return 0;
}
