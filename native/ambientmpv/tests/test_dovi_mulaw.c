/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "../ambient_dovi_mulaw.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>

int main(void)
{
    const double mus[]={0,1e-14,1,10,100,255,1e9};
    float table[1024];
    for(unsigned m=0;m<sizeof(mus)/sizeof(mus[0]);m++){
        struct ambient_mulaw p={mus[m],0.75,512,511};
        double x,y,back;
        assert(ambient_mulaw_expand(p,p.offset,false,&x) && x==0);
        assert(ambient_mulaw_expand(p,p.offset+p.code_half_range,false,&x) && fabs(x-.75)<1e-12);
        assert(ambient_mulaw_expand(p,p.offset-p.code_half_range,false,&x) && fabs(x+.75)<1e-12);
        for(int i=-1000;i<=1000;i++){
            x=p.residual_max*i/1000.0;
            assert(ambient_mulaw_compress(p,x,&y));
            assert(ambient_mulaw_expand(p,y,false,&back));
            assert(fabs(back-x)<1e-10);
        }
        assert(ambient_mulaw_lut(p,10,false,table,1024));
        for(unsigned i=1;i<1024;i++)assert(table[i]>=table[i-1]);
        assert(table[512]==0 && table[1023]==0.75f);
        assert(ambient_mulaw_lut(p,10,true,table,1024));
        assert(table[512]==0 && table[513]>0 && table[511]<0);
        assert(fabsf(table[513]+table[511])<1e-7f);
        assert(!ambient_mulaw_lut(p,10,false,table,1023));
        assert(!ambient_mulaw_expand(p,NAN,false,&x));
        assert(!ambient_mulaw_expand(p,-1,false,&x));
    }
    struct ambient_mulaw p={1,1,128,128};
    double out;
    // Independent analytic vector: c^-1(192)=sqrt(2)-1.
    assert(ambient_mulaw_expand(p,192,false,&out) && fabs(out-(sqrt(2)-1))<1e-12);
    p.mu=-1;assert(!ambient_mulaw_expand(p,128,false,&out));
    p.mu=1;p.code_half_range=0;assert(!ambient_mulaw_expand(p,128,false,&out));
    p.code_half_range=128;p.residual_max=INFINITY;assert(!ambient_mulaw_expand(p,128,false,&out));
    puts("mu-law reference tests passed");return 0;
}
