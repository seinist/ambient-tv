#!/usr/bin/env python3
"""Check exact 4-bit HDR grid quantization, including half-step boundaries."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_vlc_hdr_display.h"
STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
struct ambient_hdrplus_grid {uint8_t rows,cols,values[25][25];};
static inline bool baseline(struct ambient_hdrplus_grid *out,const struct ambient_hdrplus_grid *x,const struct ambient_hdrplus_grid *y,float t)
{
    if(x->rows!=y->rows||x->cols!=y->cols||x->rows>25||x->cols>25||
        (!!x->rows!=!!x->cols)||(x->rows&&x->rows<2)||(x->cols&&x->cols<2))return false;
    for(unsigned j=0;j<x->rows;j++)for(unsigned k=0;k<x->cols;k++){
        if(x->values[j][k]>15||y->values[j][k]>15)return false;
        out->values[j][k]=(uint8_t)roundf(x->values[j][k]+(y->values[j][k]-(float)x->values[j][k])*t);
    }
    return true;
}
'''
MAIN = r'''
static uint32_t state=0x9323576u;
static unsigned rng(void){state^=state<<13;state^=state>>17;state^=state<<5;return state;}
static void init(struct ambient_hdrplus_grid *a,struct ambient_hdrplus_grid *b,unsigned rows,unsigned cols,unsigned mode){
    a->rows=b->rows=rows;a->cols=b->cols=cols;
    for(unsigned j=0;j<25;j++)for(unsigned k=0;k<25;k++){
        a->values[j][k]=rng()%16;b->values[j][k]=(mode==0||(mode==1&&j%2==0))?a->values[j][k]:rng()%16;
    }
}
static void parity(void){
    unsigned accepted=0,rejected=0;
    for(unsigned i=0;i<100000;i++){
        struct ambient_hdrplus_grid a,b,x,y;
        init(&a,&b,2+rng()%24,2+rng()%24,i%3);
        switch(i%13){case 0:a.rows=0;break;case 1:a.cols=b.cols=1;break;case 2:a.rows=b.rows=26;break;case 3:a.values[rng()%a.rows][rng()%a.cols]=16;break;case 4:b.values[rng()%b.rows][rng()%b.cols]=255;break;case 5:a.rows=b.rows=a.cols=b.cols=0;break;case 6:a.values[0][0]=b.values[0][0]=16;break;default:break;}
        x=y=a;float t=(rng()%1001)/1000.f;
        bool old=baseline(&x,&a,&b,t),now=ambient_svp_hdr_lerp_grid(&y,&a,&b,t);
        assert(old==now);assert(!memcmp(&x,&y,sizeof(x)));if(old)accepted++;else rejected++;
    }
    printf("parity %u accepted %u rejected\n",accepted,rejected);
}
static void boundaries(void){
    struct ambient_hdrplus_grid a={.rows=16,.cols=16},b=a,x,y;
    for(unsigned i=0;i<16;i++)for(unsigned j=0;j<16;j++){a.values[i][j]=i;b.values[i][j]=j;}
    unsigned phases=0;
    for(unsigned i=0;i<16;i++)for(unsigned j=0;j<16;j++)if(i!=j){
        for(unsigned k=0;k<15;k++){
            float t=(k+0.5f-i)/((float)j-i);
            if(t<0||t>1)continue;
            for(int step=-4;step<=4;step++){
                float u=t;
                for(int q=0;q<abs(step);q++)u=nextafterf(u,step<0?0.f:1.f);
                x=y=a;assert(baseline(&x,&a,&b,u));assert(ambient_svp_hdr_lerp_grid(&y,&a,&b,u));assert(!memcmp(&x,&y,sizeof(x)));phases++;
            }
        }
    }
    for(unsigned i=0;i<10000;i++){
        uint32_t bits=rng()&0x3fffffffu;float t;memcpy(&t,&bits,sizeof(t));if(t>1.f)continue;
        x=y=a;assert(baseline(&x,&a,&b,t));assert(ambient_svp_hdr_lerp_grid(&y,&a,&b,t));assert(!memcmp(&x,&y,sizeof(x)));phases++;
    }
    const float invalid[]={NAN,INFINITY,-INFINITY,-0.01f,1.01f};
    for(unsigned i=0;i<sizeof(invalid)/sizeof(*invalid);i++){
        x=a;assert(!ambient_svp_hdr_lerp_grid(&x,&a,&b,invalid[i]));assert(!memcmp(&x,&a,sizeof(x)));
    }
    printf("%u boundary and arbitrary phase grids, %u pair comparisons\n",phases,phases*256);
}
int main(void){parity();boundaries();return 0;}
'''

class VlcHdrGridLerpTest(unittest.TestCase):
    def test_grid(self):
        src = SOURCE.read_text()
        start = src.index("static inline bool ambient_svp_hdr_lerp_grid(")
        helper = src[start:src.index("\n}", start)+2]
        start = src.index("static inline bool ambient_svp_hdrplus_lerp(")
        assert "if(!isfinite(t)||t<0.f||t>1.f)return false;" in src[start:src.index("*out=*a;", start)]
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(STUB+helper+"\n"+MAIN)
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined,float-cast-overflow", "-fno-sanitize-recover=all",
                            str(p / "test.c"), "-lm", "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=15)

if __name__ == "__main__":
    unittest.main()
