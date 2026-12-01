#!/usr/bin/env python3
"""Compare VLC HDR geometry publication with the former whole-metadata copy."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_vlc_hdr_display.h"
STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <math.h>
struct ambient_hdrplus_geometry {
    uint16_t left,top,right,bottom,center_x,center_y;
    uint16_t semimajor_inner,semimajor_outer,semiminor_outer;
    uint8_t angle,overlap;
};
struct ambient_hdrplus_window {struct ambient_hdrplus_geometry geometry; unsigned char other[240];};
struct ambient_hdrplus {unsigned window_count; struct ambient_hdrplus_window windows[3]; unsigned char grids[1254];};
struct svp_placebo_hdr {unsigned count; struct {uint64_t pixels;} results[3]; uint32_t rects[3][4],ellipses[3][3];int32_t shifts[3][2];};
'''
MAIN = r'''
static bool baseline(struct ambient_hdrplus *m,const struct svp_placebo_hdr *job,int w,int h){
    if(job->count!=m->window_count)return false;
    struct ambient_hdrplus updated=*m;
    for(unsigned i=1;i<job->count;i++){
        struct ambient_hdrplus_geometry *g=&updated.windows[i].geometry;
        const uint32_t *box=job->rects[i],*e=job->ellipses[i];
        int x=(int)g->center_x+job->shifts[i][0],y=(int)g->center_y+job->shifts[i][1];
        if(!job->results[i].pixels||box[0]+1>=box[2]||box[1]+1>=box[3]||box[2]>(uint32_t)w||box[3]>(uint32_t)h||
            x<0||y<0||x>=w||y>=h||!e[0]||e[0]>65535||!e[1]||e[1]>e[0]||e[2]>180||
            !g->semimajor_outer||(uint64_t)(box[2]-box[0])*(box[3]-box[1])<job->results[i].pixels)return false;
        unsigned inner=(unsigned)lround((double)g->semimajor_inner*e[0]/g->semimajor_outer);
        if(!inner||inner>e[0])return false;
        g->left=box[0];g->top=box[1];g->right=box[2]-1;g->bottom=box[3]-1;
        g->center_x=x;g->center_y=y;g->semimajor_inner=inner;g->semimajor_outer=e[0];g->semiminor_outer=e[1];g->angle=e[2];
    }
    *m=updated;return true;
}
static uint32_t state=0x9badcafe;
static uint32_t rng(void){state^=state<<13;state^=state>>17;state^=state<<5;return state;}
static void init(struct ambient_hdrplus *m,struct svp_placebo_hdr *j){
    memset(m,0,sizeof(*m));memset(j,0,sizeof(*j));
    m->window_count=j->count=3;
    for(unsigned i=0;i<3;i++){
        m->windows[i].geometry=(struct ambient_hdrplus_geometry){.center_x=100,.center_y=100,.semimajor_inner=20,.semimajor_outer=40,.semiminor_outer=20,.overlap=1};
        memset(m->windows[i].other,23+i,sizeof(m->windows[i].other));
        j->rects[i][0]=10;j->rects[i][1]=20;j->rects[i][2]=200;j->rects[i][3]=300;
        j->ellipses[i][0]=40;j->ellipses[i][1]=20;j->ellipses[i][2]=90;j->results[i].pixels=100;
    }
    memset(m->grids,0xa5,sizeof(m->grids));
}
int main(void){
    unsigned pass=0,fail=0;
    for(unsigned n=0;n<100000;n++){
        struct ambient_hdrplus orig,a,b;struct svp_placebo_hdr j;init(&orig,&j);
        orig.window_count=j.count=1+rng()%3;
        for(unsigned i=1;i<j.count;i++){
            j.shifts[i][0]=(int)(rng()%300)-150;j.shifts[i][1]=(int)(rng()%300)-150;
            if(rng()%5==0)j.rects[i][0]=rng()%250;
            if(rng()%5==0)j.ellipses[i][1]=rng()%60;
            if(rng()%7==0)j.results[i].pixels=0;
            if(rng()%7==0)orig.windows[i].geometry.semimajor_outer=0;
        }
        a=orig;b=orig;bool old=baseline(&a,&j,640,480),now=ambient_svp_hdr_apply_geometry(&b,&j,640,480);
        assert(old==now);assert(!memcmp(&a,&b,sizeof(a)));if(now)pass++;else fail++;
    }
    for(unsigned n=0;n<9;n++){
        struct ambient_hdrplus orig,m;struct svp_placebo_hdr j;init(&orig,&j);m=orig;int w=640,h=480;
        switch(n){case 0:j.rects[2][0]=UINT32_MAX;break;case 1:j.shifts[2][0]=INT32_MAX;break;case 2:j.shifts[2][1]=INT32_MIN;break;case 3:w=65537;break;case 4:h=-1;break;case 5:m.window_count=j.count=4;orig=m;break;case 6:m.window_count=j.count=0;orig=m;break;case 7:m.windows[2].geometry.semimajor_inner=65535;m.windows[2].geometry.semimajor_outer=1;j.ellipses[2][0]=65535;orig=m;break;case 8:j.results[2].pixels=UINT64_MAX;break;}
        assert(!ambient_svp_hdr_apply_geometry(&m,&j,w,h));assert(!memcmp(&m,&orig,sizeof(m)));
    }
    printf("100000 parity cases: %u accepted, %u rejected; 9 malformed/overflow rollback cases\n",pass,fail);
}
'''

class VlcHdrGeometryTest(unittest.TestCase):
    def test_geometry(self):
        src = SOURCE.read_text()
        start = src.index("static inline bool ambient_svp_hdr_update_geometry(")
        end = src.index("static inline bool ambient_svp_hdr_apply_stats(", start)
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(STUB+src[start:end]+MAIN)
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(p / "test.c"), "-lm", "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=15)

if __name__ == "__main__":
    unittest.main()
