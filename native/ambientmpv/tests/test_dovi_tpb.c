/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "../ambient_dovi_tpb.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>

struct writer {uint8_t data[1024];size_t pos;};
static void put(struct writer *w,unsigned n,unsigned value)
{
    assert(w->pos+n<=sizeof(w->data)*8);
    for(unsigned i=n;i;i--,w->pos++)
        w->data[w->pos/8]|=((value>>(i-1))&1)<<(7-w->pos%8);
}
static void ue(struct writer *w,unsigned v)
{
    unsigned n=0;for(unsigned x=v+1;x>1;x>>=1)n++;
    put(w,n,0);put(w,n+1,v+1);
}
static struct writer fixture(bool invalid,bool override)
{
    struct writer w={0};
    put(&w,3,3); // binary16
    put(&w,1,1); // explicit clip
    for(unsigned c=0;c<3;c++){
        put(&w,10,c==0?256:0);put(&w,10,1023);
        if(c)put(&w,1,1); // share the preceding basis and sparse mask
        else for(unsigned a=0;a<3;a++){ue(&w,1);ue(&w,0);}
        for(unsigned i=0;i<8;i++){
            // first four coefficients zero, remaining four all 1/2.
            if(!c)put(&w,1,i<4);
            if(i>=4)put(&w,16,invalid?0x7c00:0x3800);
        }
    }
    put(&w,1,override);
    return w;
}
int main(void)
{
    struct ambient_tpb *m=calloc(1,sizeof(*m));assert(m);
    struct writer w=fixture(false,false);
    assert(ambient_tpb_parse(m,w.data,w.pos,5,1,1));
    assert(m->channel[2].count==8 && m->channel[2].zero[3] && !m->channel[2].zero[4]);
    double x[3]={0.5,0.3,1},y[3];
    assert(ambient_tpb_eval(m,x,y));
    for(unsigned c=0;c<3;c++)assert(fabs(y[c]-.25)<1e-12);
    x[0]=0;assert(ambient_tpb_eval(m,x,y));
    for(unsigned c=0;c<3;c++)assert(fabs(y[c]-128.0/1023)<1e-12);
    x[0]=1;assert(ambient_tpb_eval(m,x,y));
    for(unsigned c=0;c<3;c++)assert(fabs(y[c]-.5)<1e-12);
    for(unsigned k=2;k<=AMBIENT_TPB_MAX_KNOTS;k++)for(unsigned d=1;d<=3;d++)
        for(unsigned s=0;s<=128;s++){
            double b[AMBIENT_TPB_AXIS],sum=0;
            unsigned n=ambient_tpb_basis((struct ambient_tpb_axis){k,d},s/128.0,b);
            assert(n==k+d-1);
            for(unsigned i=0;i<n;i++){assert(b[i]>=-1e-12);sum+=b[i];}
            assert(fabs(sum-1)<1e-12);
        }
    const unsigned edge=17;
    const size_t count=(size_t)edge*edge*edge*3;
    float *lut=malloc(count*sizeof(*lut));assert(lut);
    assert(ambient_tpb_lut(m,edge,lut,count));
    for(unsigned z=0;z<edge;z++)for(unsigned j=0;j<edge;j++)for(unsigned i=0;i<edge;i++){
        float want=(float)(0.5*fmax(256.0/1023,i/16.0));
        size_t pos=((size_t)z*edge*edge+j*edge+i)*3;
        for(unsigned c=0;c<3;c++)assert(fabsf(lut[pos+c]-want)<1e-7f);
    }
    assert(!ambient_tpb_lut(m,edge,lut,count-1));
    free(lut);
    for(size_t bits=0;bits<w.pos;bits++)assert(!ambient_tpb_parse(m,w.data,bits,5,1,1));
    assert(!ambient_tpb_parse(m,w.data,w.pos,6,1,1));
    assert(!ambient_tpb_parse(m,w.data,w.pos,5,2,1));
    struct writer bad=fixture(true,false);
    assert(!ambient_tpb_parse(m,bad.data,bad.pos,5,1,1));
    bad=fixture(false,true);
    assert(!ambient_tpb_parse(m,bad.data,bad.pos,5,1,1));
    float f;
    assert(ambient_tpb_half(0x0001,&f) && f==ldexpf(1,-24));
    assert(ambient_tpb_half(0xbc00,&f) && f==-1);
    assert(!ambient_tpb_half(0x7e00,&f));
    free(m);puts("Type-3 TPB reference tests passed");return 0;
}
