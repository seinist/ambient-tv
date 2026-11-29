/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "../ambient_dovi_tpb_reference.h"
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
        if(type==3){for(unsigned c=0;c<3;c++)assert(fabs(out[c]-0.5)<1e-12);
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
    free(p);puts("Type-3 payload and mu-law reference tests passed");return 0;
}
