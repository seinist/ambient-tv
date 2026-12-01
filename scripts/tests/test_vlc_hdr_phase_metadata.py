#!/usr/bin/env python3
"""Exercise measured-phase metadata reuse with a modeled native GPU bridge."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_vlc_hdr_display.h"
STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <math.h>
#include <stdio.h>
typedef int pl_gpu;
typedef void *pl_tex;
#define SVP_PLACEBO_PENDING 4
struct ambient_hdrplus {float value;unsigned tag;unsigned char grid[1254];};
struct svp_placebo_hdr {float value;};
struct quality {unsigned pending_count,discarded_pending;};
struct ambient_svp_hdr_source {struct ambient_hdrplus hdrplus;pl_tex texture;};
struct ambient_svp_hdr_phase {bool valid,extended,legacy;float phase;unsigned slot;uint64_t token,index;pl_tex texture;struct ambient_hdrplus metadata;struct svp_placebo_hdr stats;};
struct ambient_svp_hdr_display {struct quality quality;struct ambient_svp_hdr_phase phases[4];struct ambient_svp_hdr_source sources[4];void *scene_pass;bool phase_group_valid;uint64_t phase_group,phase_ids[4];struct ambient_hdrplus metadata;};
struct ambient_svp_pair {unsigned phase_count,phase_slot;float group_phases[8],phase;uint64_t group_first,scene_index,a_id,b_id,past_id,future_id;int quality;};
static unsigned lerps,submits,prepares,collects,retire_calls,discards,last_collected;
static unsigned variants[64];
static bool defer_discard,allow_retire;
static bool fail_lerp,fail_prepare,fail_submit,fail_collect,fail_apply;
static int handles[12];
static bool ambient_svp_hdrplus_lerp(struct ambient_hdrplus *m,const struct ambient_hdrplus *a,const struct ambient_hdrplus *b,float phase,int w,int h){
    assert(w==640&&h==480);lerps++;if(fail_lerp)return false;
    *m=*a;m->value=a->value+(b->value-a->value)*phase;return true;
}
static bool ambient_svp_hdr_prepare_stats(struct svp_placebo_hdr *job,const struct ambient_hdrplus *m,const struct ambient_hdrplus *a,const struct ambient_hdrplus *b,int w,int h){
    assert(a&&b&&w==640&&h==480);prepares++;job->value=m->value;return !fail_prepare;
}
static bool svp_placebo_retire_one(pl_gpu g,struct quality *q,unsigned i,unsigned wait){
    (void)g;assert(i==0&&wait==0);retire_calls++;
    if(!allow_retire||!q->discarded_pending)return false;
    q->discarded_pending--;q->pending_count--;return true;
}
static struct ambient_svp_hdr_source *ambient_svp_hdr_source_at(struct ambient_svp_hdr_display *s,unsigned i){return &s->sources[i];}
static bool svp_placebo_quality_render_pass_ex(pl_gpu g,struct quality *q,pl_tex a,pl_tex b,pl_tex c,pl_tex d,pl_tex *out,float phase,const int *quality,struct svp_placebo_hdr *stats,void *pass,uint64_t index,bool capture,uint64_t *token){
    (void)g;(void)quality;(void)pass;(void)index;assert(a&&b&&stats&&!capture&&(!!c==!!d));assert(phase>=0&&phase<1);
    submits++;if(fail_submit)return false;assert(q->pending_count<4);q->pending_count++;assert(submits<64);variants[submits]=(a==b?1:c?4:2)+(pass?8:0);*out=&handles[4+(submits%8)];*token=submits;return true;
}
static void svp_placebo_discard_stats(struct quality *q,uint64_t token){
    assert(token&&q->pending_count);discards++;
    if(defer_discard)q->discarded_pending++;else q->pending_count--;
}
static void ambient_svp_hdr_discard_phases(struct ambient_svp_hdr_display *s){for(unsigned i=0;i<4;i++){if(s->phases[i].valid&&s->phases[i].token)svp_placebo_discard_stats(&s->quality,s->phases[i].token);s->phases[i].valid=false;s->phases[i].token=0;}s->phase_group_valid=false;}
static struct ambient_svp_hdr_phase *ambient_svp_hdr_find_phase(struct ambient_svp_hdr_display *s,unsigned slot){for(unsigned i=0;i<4;i++)if(s->phases[i].valid&&s->phases[i].slot==slot)return &s->phases[i];return NULL;}
static bool svp_placebo_collect_stats(pl_gpu g,struct quality *q,uint64_t token,struct svp_placebo_hdr *stats,void *pass,uint64_t index){(void)g;(void)stats;(void)pass;(void)index;assert(token&&q->pending_count);collects++;last_collected=token;q->pending_count--;return !fail_collect;}
static bool ambient_svp_hdr_apply_geometry(struct ambient_hdrplus *m,const struct svp_placebo_hdr *j,int w,int h){assert(m->value==j->value&&w==640&&h==480);return !fail_apply;}
static bool ambient_svp_hdr_apply_stats(struct ambient_hdrplus *m,const struct svp_placebo_hdr *j,int w,int h){return ambient_svp_hdr_apply_geometry(m,j,w,h);}
'''
MAIN = r'''
static void init(struct ambient_svp_hdr_display *s){
    memset(s,0,sizeof(*s));for(unsigned i=0;i<4;i++){s->sources[i].texture=&handles[i];s->sources[i].hdrplus.value=10+40*i;s->sources[i].hdrplus.tag=i+1;memset(s->sources[i].hdrplus.grid,11+i,sizeof(s->sources[i].hdrplus.grid));}
    lerps=submits=prepares=collects=retire_calls=discards=last_collected=0;
    defer_discard=allow_retire=false;memset(variants,0,sizeof(variants));fail_lerp=fail_prepare=fail_submit=fail_collect=fail_apply=false;
}
static void groups(void){
    for(unsigned n=1;n<=8;n++)for(unsigned legacy=0;legacy<2;legacy++)for(unsigned extended=0;extended<2;extended++)for(unsigned repeated=0;repeated<2;repeated++){
        struct ambient_svp_hdr_display s;init(&s);
        struct ambient_svp_hdr_source *a=&s.sources[0],*b=repeated?a:&s.sources[1];
        struct ambient_svp_pair p={.phase_count=n,.group_first=10,.a_id=1,.b_id=repeated?1:2,.past_id=3,.future_id=4};
        for(unsigned i=0;i<n;i++)p.group_phases[i]=(float)(i+1)/(n+1);
        unsigned misses=0,prefetches=0;
        for(unsigned i=0;i<n;i++){
            p.phase_slot=i;p.phase=p.group_phases[i];p.scene_index=10+i;
            const struct ambient_hdrplus *prepared=NULL;struct ambient_hdrplus expected=a->hdrplus;
            if(!repeated){assert(ambient_svp_hdrplus_lerp(&s.metadata,&a->hdrplus,&b->hdrplus,p.phase,640,480));expected=s.metadata;prepared=&s.metadata;}
            bool cached=ambient_svp_hdr_find_phase(&s,i)!=NULL;
            unsigned before=lerps,old_submits=submits;pl_tex out=NULL;
            assert(ambient_svp_hdr_measured_phase(1,&s,&p,a,b,extended,legacy,repeated,640,480,&out,prepared));
            assert(out&&s.metadata.value==expected.value&&s.metadata.tag==expected.tag&&!memcmp(s.metadata.grid,expected.grid,sizeof(expected.grid)));
            unsigned added=submits-old_submits;assert(added>=!cached);misses+=!cached;prefetches+=added-!cached;
            assert(lerps-before==(repeated?0:added-!cached));
        }
        assert(submits==n&&collects==n&&!s.quality.pending_count&&misses+prefetches==n);
    }
}
static void failures(void){
    for(unsigned mode=0;mode<7;mode++)for(unsigned prepared=0;prepared<2;prepared++){
        struct ambient_svp_hdr_display s;init(&s);struct ambient_svp_pair p={0};pl_tex out=NULL;
        struct ambient_svp_hdr_source *a=&s.sources[0],*b=&s.sources[1];
        p.phase=.5f;p.scene_index=1;p.a_id=1;p.b_id=2;
        assert(ambient_svp_hdrplus_lerp(&s.metadata,&a->hdrplus,&b->hdrplus,p.phase,640,480));lerps=0;
        fail_lerp=mode==0;fail_prepare=mode==1;fail_submit=mode==2;fail_collect=mode==3;fail_apply=mode==4;
        if(mode==5)s.quality.pending_count=4;
        if(mode==6){
            p.phase_count=8;p.group_first=1;p.group_phases[0]=p.phase;
            s.phase_group_valid=true;s.phase_group=1;s.phase_ids[0]=1;s.phase_ids[1]=2;
            for(unsigned i=0;i<4;i++){
                p.group_phases[i+1]=.75f;
                s.phases[i]=(struct ambient_svp_hdr_phase){.valid=true,.slot=i+1,.phase=.75f,.index=2+i};
            }
        }
        bool ok=ambient_svp_hdr_measured_phase(1,&s,&p,a,b,false,false,false,640,480,&out,prepared?&s.metadata:NULL);
        assert(ok==(mode==0&&prepared));assert(!!out==ok);
        assert(!prepared||!lerps);assert(mode!=5||!submits);assert(mode!=6||!submits);
    }
}
static void transitions(void){
    for(unsigned from=0;from<4;from++)for(unsigned to=0;to<4;to++){
        struct ambient_svp_hdr_display s;init(&s);s.scene_pass=&handles[0];
        struct ambient_svp_hdr_source *a=&s.sources[0];
        struct ambient_svp_pair p={.phase_count=4,.group_first=10,.scene_index=10,.a_id=1,.b_id=2,.past_id=3,.future_id=4,
            .group_phases={.25f,.5f,.75f,.875f},.phase=.25f};
        pl_tex out=NULL;
        assert(ambient_svp_hdr_measured_phase(1,&s,&p,a,from==2?a:&s.sources[1],from==1,from!=3,from==2,640,480,&out,NULL));
        assert(submits==4&&collects==1&&s.quality.pending_count==3);
        p.phase_slot=1;p.phase=.5f;p.scene_index=11;out=NULL;
        assert(ambient_svp_hdr_measured_phase(1,&s,&p,a,to==2?a:&s.sources[1],to==1,to!=3,to==2,640,480,&out,NULL));
        assert(out&&collects==2&&s.metadata.value==(to==2?10.f:30.f));
        assert(variants[last_collected]==(to==2?1u:to==1?4u:2u)+(to!=3?8u:0u));
        assert(discards==(from==to?0u:3u)&&submits==(from==to?4u:7u));
        ambient_svp_hdr_discard_phases(&s);assert(!s.quality.pending_count);
    }
}
static void phase_change(void){
    struct ambient_svp_hdr_display s;init(&s);
    struct ambient_svp_pair p={.phase_count=4,.group_first=10,.scene_index=10,.a_id=1,.b_id=2,
        .group_phases={.25f,.5f,.75f,.875f},.phase=.25f};
    pl_tex out=NULL;struct ambient_svp_hdr_source *a=&s.sources[0],*b=&s.sources[1];
    assert(ambient_svp_hdr_measured_phase(1,&s,&p,a,b,false,false,false,640,480,&out,NULL));
    p.phase_slot=1;p.phase=p.group_phases[1]=.625f;p.scene_index=11;
    assert(ambient_svp_hdr_measured_phase(1,&s,&p,a,b,false,false,false,640,480,&out,NULL));
    assert(discards==1&&submits==5&&last_collected==5&&s.metadata.value==35.f);
    p.phase_slot=2;p.phase=p.group_phases[2];p.scene_index=12;
    assert(ambient_svp_hdr_measured_phase(1,&s,&p,a,b,false,false,false,640,480,&out,NULL));
    assert(submits==5&&last_collected==3);
    ambient_svp_hdr_discard_phases(&s);assert(!s.quality.pending_count);
}
static void pending_retirement(void){
    struct ambient_svp_hdr_display s;init(&s);
    struct ambient_svp_pair p={.phase_count=4,.group_first=10,.scene_index=10,.a_id=1,.b_id=2,.past_id=3,.future_id=4,
        .group_phases={.25f,.5f,.75f,.875f},.phase=.25f};
    pl_tex out=NULL;struct ambient_svp_hdr_source *a=&s.sources[0],*b=&s.sources[1];
    assert(ambient_svp_hdr_measured_phase(1,&s,&p,a,b,false,false,false,640,480,&out,NULL));
    p.phase_slot=1;p.phase=.5f;p.scene_index=11;defer_discard=true;
    // Dropping metadata tokens does not imply completion of their GPU jobs.
    s.quality.pending_count++;out=NULL;
    assert(!ambient_svp_hdr_measured_phase(1,&s,&p,a,b,true,false,false,640,480,&out,NULL));
    assert(!out&&discards==3&&submits==4&&collects==1&&s.quality.pending_count==4&&s.quality.discarded_pending==3);
    allow_retire=true;
    assert(ambient_svp_hdr_measured_phase(1,&s,&p,a,b,true,false,false,640,480,&out,NULL));
    assert(out&&variants[last_collected]==4&&s.quality.discarded_pending==0&&collects==2);
    defer_discard=false;ambient_svp_hdr_discard_phases(&s);assert(s.quality.pending_count==1);
}
int main(void){groups();failures();transitions();phase_change();pending_retirement();puts("64 phase groups, 14 failure/admission cases, 16 variant transitions, 2 phase/retirement cases passed");return 0;}
'''

class VlcHdrPhaseMetadataTest(unittest.TestCase):
    def test_phase_reuse(self):
        src = SOURCE.read_text()
        block = src[src.index("static inline struct ambient_svp_hdr_phase *ambient_svp_hdr_submit_phase("):src.index("static inline bool ambient_svp_hdr_render_pair(")]
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(STUB+block+MAIN)
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-Wno-parentheses", "-fsanitize=undefined", "-fno-sanitize-recover=all", str(p / "test.c"), "-lm", "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=15)

if __name__ == "__main__":
    unittest.main()
