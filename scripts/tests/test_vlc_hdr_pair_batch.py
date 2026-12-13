#!/usr/bin/env python3
"""Compile actual VLC HDR group ownership/scheduler with fault-injecting picture stubs."""
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdatomic.h>
#include <math.h>
#include <stdio.h>
typedef int64_t vlc_tick_t;
#define US_FROM_VLC_TICK(x) (x)
#define VLC_TICK_FROM_US(x) (x)
#define VLC_SUCCESS 0
#define AMBIENT_SVP_PAIR_ID 42
typedef struct {uint32_t preset,block,overlap,pel,search,artifacts,scene,algorithm;} AmbientSvpQuality;
static bool ambient_svp_quality_extended(const AmbientSvpQuality *q){return q->algorithm==23||(!q->algorithm&&q->preset==3);}
struct ambient_svp_scene_config {atomic_uint refs;atomic_bool aborted,ended;};
static unsigned scene_holds,scene_releases;
static void ambient_svp_scene_config_hold(struct ambient_svp_scene_config *c){if(c){atomic_fetch_add(&c->refs,1);scene_holds++;}}
static void ambient_svp_scene_config_release(struct ambient_svp_scene_config *c){if(c){assert(atomic_fetch_sub(&c->refs,1)>1);scene_releases++;}}
struct vlc_ancillary {unsigned refs;void *data;void (*free_cb)(void *);};
typedef struct picture {unsigned refs;vlc_tick_t date;struct picture *p_next;struct vlc_ancillary *anc;} picture_t;
static unsigned live_pictures,live_anc,live_batches,holds,releases,attempt,fail_at;
static bool fail(void){return ++attempt==fail_at;}
static void *batch_malloc(size_t n){if(fail())return NULL;void *p=malloc(n);assert(p);live_batches++;return p;}
static void batch_free(void *p){assert(p&&live_batches);live_batches--;free(p);}
static picture_t *new_pic(vlc_tick_t date){picture_t *p=calloc(1,sizeof(*p));assert(p);p->refs=1;p->date=date;live_pictures++;return p;}
static picture_t *picture_Hold(picture_t *p){assert(p&&p->refs);p->refs++;holds++;return p;}
static void vlc_ancillary_Release(struct vlc_ancillary *a){assert(a&&a->refs);if(!--a->refs){a->free_cb(a->data);free(a);live_anc--;}}
static void picture_Release(picture_t *p){assert(p&&p->refs);releases++;if(!--p->refs){if(p->anc)vlc_ancillary_Release(p->anc);free(p);live_pictures--;}}
static picture_t *picture_Clone(picture_t *p){if(fail())return NULL;assert(!p->anc);return new_pic(p->date);}
static struct vlc_ancillary *vlc_ancillary_CreateWithFreeCb(void *data,unsigned id,void (*cb)(void *)){assert(id==42);if(fail())return NULL;struct vlc_ancillary *a=malloc(sizeof(*a));assert(a);*a=(struct vlc_ancillary){1,data,cb};live_anc++;return a;}
static int picture_AttachAncillary(picture_t *p,struct vlc_ancillary *a){if(fail())return -1;assert(!p->anc);a->refs++;p->anc=a;return 0;}
#define malloc batch_malloc
#define free batch_free
'''
SCHEDULE_STUB = r'''
#undef malloc
#undef free
typedef struct {struct {bool (*enabled)(void);} api;picture_t *previous,*older,*lookahead;uint64_t previous_id,older_id,lookahead_id,tick;vlc_tick_t origin;double source,target;int frame_mode;AmbientSvpQuality quality;struct ambient_svp_scene_config *scene;} SvpHdrSchedule;
typedef struct {SvpHdrSchedule *p_sys;} filter_t;
static uint64_t ids=1;
static bool enabled(void){return true;}
static bool svp_hdr_eligible(picture_t *p){return p&&p->date>0&&!p->anc;}
static bool svp_hdr_compatible(picture_t *a,picture_t *b){return a&&b;}
static uint64_t svp_hdr_new_id(void){return ids++;}
static picture_t *svp_hdr_fallback(SvpHdrSchedule *s,picture_t *pic){
    if(s->scene)atomic_store(&s->scene->aborted,true);
    picture_t *head=s->previous,**tail=&head;
    if(head)tail=&head->p_next;
    if(s->lookahead){*tail=s->lookahead;tail=&s->lookahead->p_next;}
    *tail=pic;
    if(s->older)picture_Release(s->older);
    s->previous=s->older=s->lookahead=NULL;s->tick=0;
    s->previous_id=s->older_id=s->lookahead_id=0;
    return head;
}
'''
CASES = r'''
static void clear(void){assert(!live_pictures&&!live_anc&&!live_batches);attempt=fail_at=holds=releases=scene_holds=scene_releases=0;}
static void release_list(picture_t *p){while(p){picture_t *n=p->p_next;picture_Release(p);p=n;}}
static void group_cases(void){
    for(unsigned count=1;count<=8;count++)for(unsigned ext=0;ext<2;ext++)for(unsigned scene=0;scene<2;scene++)for(unsigned reverse=0;reverse<2;reverse++){
        clear();picture_t *src[4]={new_pic(1),new_pic(2),new_pic(3),new_pic(4)},*out[8]={0};
        struct ambient_svp_scene_config c={.refs=1};AmbientSvpQuality q={.algorithm=ext?23:0};float phases[8]={0};
        for(unsigned i=0;i<count;i++)phases[i]=(float)i/count;
        struct ambient_svp_pair_batch *b=ambient_svp_pair_batch_new(src[0],src[1],1,2,&q,ext?src[2]:NULL,3,ext?src[3]:NULL,4,scene?&c:NULL,50,phases,count,true);
        assert(b&&holds==(ext?4:2)&&scene_holds==scene&&live_batches==1);
        for(unsigned i=0;i<count;i++){out[i]=new_pic(10+i);assert(ambient_svp_attach_batch_phase(out[i],b,i));}
        ambient_svp_pair_batch_release(b);for(unsigned i=0;i<4;i++)picture_Release(src[i]);
        for(unsigned i=0;i<count;i++){
            unsigned slot=reverse?count-i-1:i;struct ambient_svp_pair *p=out[slot]->anc->data;
            assert(p->a->date==1&&p->b->date==2&&p->phase==phases[slot]&&p->phase_slot==slot&&p->phase_count==count&&p->group_first==50);
            assert(!memcmp(p->group_phases,phases,sizeof(phases)));assert(!!p->past==ext&&!!p->future==ext);
            assert(p->scene==(scene?&c:NULL));assert(p->scene_index==(scene?50+slot:0));assert(p->scene_pair_end==(scene?50+count:0));assert(p->scene_final==(scene&&slot+1==count));
            picture_Release(out[slot]);assert(live_batches==(i+1<count));
        }
        assert(atomic_load(&c.refs)==1&&scene_holds==scene_releases);clear();
    }
}
static void scheduler_cases(void){
    for(unsigned ext=0;ext<2;ext++)for(unsigned scene=0;scene<2;scene++)for(unsigned ratio=2;ratio<=8;ratio++){
        clear();struct ambient_svp_scene_config c={.refs=1};
        SvpHdrSchedule s={.api={enabled},.source=25,.target=25*ratio,.quality={.algorithm=ext?23:0},.scene=scene?&c:NULL};filter_t f={&s};
        uint64_t expected_tick=0;unsigned outputs=0;
        for(unsigned n=0;n<12;n++){
            picture_t *head=svp_hdr_filter(&f,new_pic(100000+n*40000));
            for(picture_t *p=head;p;p=p->p_next){struct ambient_svp_pair *a=p->anc->data;assert(p->date==100000+llround(expected_tick*1000000.0/s.target));assert(a->group_first+a->phase_slot==expected_tick);if(scene)assert(a->scene_index==expected_tick&&!a->scene_final);expected_tick++;outputs++;}
            release_list(head);
        }
        picture_t *rest=svp_hdr_filter(&f,NULL);bool final=false;
        for(picture_t *p=rest;p;p=p->p_next)if(p->anc){struct ambient_svp_pair *a=p->anc->data;assert(p->date==100000+llround(expected_tick*1000000.0/s.target));if(scene)assert(a->scene_index==expected_tick);if(a->scene_final){assert(!p->p_next);final=true;}expected_tick++;outputs++;}
        release_list(rest);assert(!s.previous&&!s.older&&!s.lookahead);assert(!scene||(!ext||final));assert(!scene||atomic_load(&c.ended));assert(atomic_load(&c.refs)==1&&outputs>0);clear();
    }
}
static void allocation_failures(void){
    for(unsigned ext=0;ext<2;ext++)for(unsigned ratio=2;ratio<=8;ratio++)for(unsigned failpoint=1;failpoint<=1+3*ratio;failpoint++){
        clear();struct ambient_svp_scene_config c={.refs=1};SvpHdrSchedule s={.api={enabled},.source=25,.target=25*ratio,.quality={.algorithm=ext?23:0},.scene=&c};filter_t f={&s};
        assert(!svp_hdr_filter(&f,new_pic(100000)));if(ext)assert(!svp_hdr_filter(&f,new_pic(140000)));
        attempt=0;fail_at=failpoint;picture_t *head=svp_hdr_filter(&f,new_pic(ext?180000:140000));
        assert(head&&!head->anc&&head->date==100000&&head->p_next&&head->p_next->date==140000);
        assert(!s.previous&&!s.lookahead&&!s.older&&atomic_load(&c.aborted));
        release_list(head);assert(atomic_load(&c.refs)==1);clear();
    }
}
int main(void){group_cases();scheduler_cases();allocation_failures();puts("64 group lifetime cases; 28 scheduler sequences; 224 allocation failure cases");return 0;}
'''

class VlcHdrPairBatchTest(unittest.TestCase):
    def test_batch(self):
        pair = (ROOT / 'native/ambientsvp/adapters/svp_vlc_hdr_pair.h').read_text()
        schedule = (ROOT / 'native/ambientsvp/adapters/svp_vlc_hdr_schedule.h').read_text()
        batch = pair[pair.index('struct ambient_svp_pair_batch;'):pair.rindex('#endif')]
        filter_code = schedule[schedule.index('static picture_t *svp_hdr_filter('):schedule.index('static const struct vlc_filter_operations')]
        # The scheduler snaps phases with the shared frame-mode helper (mode 0 here: unchanged).
        frame_mode = (ROOT / 'native/ambientsvp/include/svp_frame_mode.h').read_text()
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / 'test.c').write_text(STUB+frame_mode+batch+SCHEDULE_STUB+filter_code+CASES)
            subprocess.run(['cc','-std=c11','-O2','-Wall','-Wextra','-Werror','-fsanitize=undefined','-fno-sanitize-recover=all',str(p/'test.c'),'-lm','-o',str(p/'test')],check=True)
            subprocess.run([str(p/'test')],check=True,timeout=10)

if __name__ == '__main__':
    unittest.main()
