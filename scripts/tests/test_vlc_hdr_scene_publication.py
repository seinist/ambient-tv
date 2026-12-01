#!/usr/bin/env python3
"""HDR scene replay parity and all-or-nothing publication, using native headers."""
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
STUB = r'''
#include <assert.h>
#include <stdio.h>
#include "hdr10plus_payload.h"
#include "svp_hdr_curve.h"
typedef struct {uint64_t first,end,brightest_frame;uint32_t maxscl[3],average,percentiles[9],fraction;} AmbientSvpHdrSceneResult;
typedef struct {uint32_t count,percentages[15],maxscl[3],average,percentiles[15],fraction;} AmbientSvpHdrLegacyWindow;
typedef struct {uint64_t first,end;uint32_t count;AmbientSvpHdrLegacyWindow windows[3];} AmbientSvpHdrLegacyScene;
'''
BASELINE = r'''
// Independent whole-snapshot reference for the two replay formats.
static bool baseline(struct ambient_hdrplus *m,const AmbientSvpHdrLegacyScene *r,const AmbientSvpHdrSceneResult *v1){
    if(!ambient_svp_hdr_scene_compatible(m))return false;
    if(m->version==1){
        if(!v1)return false;
        struct ambient_hdrplus_window *p=&m->windows[0];
        uint32_t schema[9];for(unsigned j=0;j<9;j++)schema[j]=p->histogram[j].percentage;
        if(!svp_hdr_scene_values_schema(v1->maxscl,v1->average,v1->percentiles,v1->fraction,schema))return false;
    }else if(!r||r->count!=m->window_count)return false;
    struct ambient_hdrplus updated=*m;
    for(unsigned i=0;i<updated.window_count;i++){
        struct ambient_hdrplus_window *p=&updated.windows[i];
        const AmbientSvpHdrLegacyWindow *v=&r->windows[i];
        unsigned n=m->version?9:v->count;
        const uint32_t *maxs=m->version?v1->maxscl:v->maxscl,*pct=m->version?v1->percentiles:v->percentiles;
        uint32_t average=m->version?v1->average:v->average,peak=0,last=0;
        if(!m->version&&(n>15||n!=p->histogram_count||v->fraction))return false;
        for(unsigned c=0;c<3;c++){if(maxs[c]>100000)return false;if(maxs[c]>peak)peak=maxs[c];p->maxscl[c]=maxs[c]/100000.f;}
        if(average>peak)return false;
        p->average=average/100000.f;p->fraction=m->version?v1->fraction/1000.f:0.f;
        for(unsigned j=0;j<n;j++){
            if(!m->version&&(v->percentages[j]!=p->histogram[j].percentage||pct[j]<last||pct[j]>peak))return false;
            last=pct[j];p->histogram[j].percentile=pct[j]/100000.f;
        }
        SvpHdrCurve curve={0};
        if(!isfinite(m->target_nits)||m->target_nits<0||(m->version&&!m->target_nits&&p->tone_mapping)||
            (m->target_nits&&!svp_hdr_curve(peak,average,n?last:peak,m->target_nits,&curve)))return false;
        p->tone_mapping=curve.count!=0;p->anchor_count=curve.count;
        p->knee_x=curve.knee_x/4095.f;p->knee_y=curve.knee_y/4095.f;
        memset(p->anchors,0,sizeof(p->anchors));
        for(unsigned j=0;j<curve.count;j++)p->anchors[j]=curve.anchors[j]/1023.f;
        if(!ambient_hdrplus_distribution_ordered(p,m->version)||(p->tone_mapping&&!ambient_hdrplus_usable_curve(p,m->target_nits)))return false;
    }
    *m=updated;return true;
}
'''
MAIN = r'''
static uint32_t rng_state=0x44a5ed1u;
static uint32_t rng(void){rng_state^=rng_state<<13;rng_state^=rng_state>>17;rng_state^=rng_state<<5;return rng_state;}
int main(void){
    const uint8_t schema[9]={1,5,10,25,50,75,90,95,99};
    const float targets[]={0.f,50.f,100.f,1000.f,10000.f,10001.f,-1.f,NAN,INFINITY};
    unsigned accepted[2]={0},rejected[2]={0};
    for(unsigned version=0;version<2;version++)for(unsigned n=0;n<50000;n++){
        struct ambient_hdrplus original={0},expected,actual;
        AmbientSvpHdrLegacyScene legacy={0};AmbientSvpHdrSceneResult scene={0};
        original.version=version;original.window_count=version?1:1+rng()%3;
        original.metadata_constraints_ok=true;original.target_nits=targets[rng()%9];
        memset(&original.targeted_grid,0x33,sizeof(original.targeted_grid));
        memset(&original.mastering_grid,0x88,sizeof(original.mastering_grid));
        legacy.count=original.window_count;
        for(unsigned i=0;i<3;i++){
            struct ambient_hdrplus_window *p=&original.windows[i];
            AmbientSvpHdrLegacyWindow *v=&legacy.windows[i];
            p->geometry.center_x=100+i;p->geometry.center_y=200+i;p->saturation_mapping=true;p->saturation_weight=7+i;
            p->histogram_count=version?9:rng()%16;v->count=p->histogram_count;
            p->tone_mapping=rng()%2;p->anchor_count=9;p->anchors[14]=0.3f;
            uint32_t peak=1000+rng()%99001;
            v->maxscl[0]=peak;v->maxscl[1]=peak/2;v->maxscl[2]=peak/3;v->average=peak/2;
            for(unsigned j=0;j<v->count;j++){
                p->histogram[j].percentage=version?schema[j]:(j+1)*100/(v->count+1);
                v->percentages[j]=p->histogram[j].percentage;v->percentiles[j]=(j+1)*peak/(v->count+1);
            }
        }
        memcpy(scene.maxscl,legacy.windows[0].maxscl,sizeof(scene.maxscl));scene.average=legacy.windows[0].average;
        memcpy(scene.percentiles,legacy.windows[0].percentiles,sizeof(scene.percentiles));scene.percentiles[1]=0;scene.percentiles[2]=255;scene.fraction=1+rng()%1000;
        // Force failures both before and after the first window has been prepared.
        unsigned last=original.window_count-1;
        switch(rng()%12){
            case 0:original.metadata_constraints_ok=false;break;
            case 1:legacy.windows[last].average=100001;scene.average=100001;break;
            case 2:legacy.windows[last].maxscl[2]=100001;scene.maxscl[2]=100001;break;
            case 3:legacy.windows[last].fraction=1;scene.fraction=0;break;
            case 4:legacy.windows[last].count=16;scene.percentiles[2]=999;break;
            case 5:legacy.windows[last].percentages[0]=101;scene.percentiles[8]=100001;break;
            case 6:legacy.count=4;break;
            default:break;
        }
        expected=original;actual=original;
        bool old=baseline(&expected,&legacy,&scene);
        bool now=version?ambient_svp_hdr_apply_scene(&actual,&scene):ambient_svp_hdr_apply_legacy_scene(&actual,&legacy);
        assert(old==now);
        if(now){assert(!memcmp(&actual,&expected,sizeof(actual)));accepted[version]++;}
        else{assert(!memcmp(&actual,&original,sizeof(actual)));rejected[version]++;}
    }
    assert(accepted[0]&&accepted[1]&&rejected[0]&&rejected[1]);
    printf("legacy %u/%u, v1 %u/%u accepted/rejected; untouched grids and rollback verified\n",accepted[0],rejected[0],accepted[1],rejected[1]);
    printf("metadata %zu bytes, window %zu bytes\n",sizeof(struct ambient_hdrplus),sizeof(struct ambient_hdrplus_window));
}
'''

class VlcHdrScenePublicationTest(unittest.TestCase):
    def test_replay(self):
        src = (ROOT / 'native/ambientsvp/adapters/svp_vlc_hdr_display.h').read_text()
        start = src.index('static inline void ambient_svp_hdr_store_curve(')
        helper = src[start:src.index('\n}',start)+2]
        replay = src[src.index('static inline bool ambient_svp_hdr_scene_compatible('):src.index('static inline bool ambient_svp_hdr_scene_replay(')]
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / 'test.c').write_text(STUB+helper+'\n'+replay+BASELINE+MAIN)
            subprocess.run(['cc','-std=c11','-O2','-Wall','-Wextra','-Werror','-fsanitize=undefined','-fno-sanitize-recover=all',
                            '-I',str(ROOT/'native/vlc-aar/experimental'),'-I',str(ROOT/'native/ambientsvp/include'),
                            str(p/'test.c'),'-lm','-o',str(p/'test')],check=True)
            subprocess.run([str(p/'test')],check=True,timeout=15)

if __name__ == '__main__':
    unittest.main()
