#!/usr/bin/env python3
"""Exercise FEL queue output transfer and fallback with modeled GPU retirement."""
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
#include <stdio.h>
#include <math.h>
#include <setjmp.h>
#define PL_API_VER 367
#define PL_HAVE_DOVI 1
#define PL_HAVE_VULKAN 1
#define SVP_PLACEBO_PENDING 4
typedef int pl_gpu;
struct texture {struct {int w,h,format;bool sampleable,renderable,storable;} params;bool pending,live;unsigned id;};
typedef struct texture *pl_tex;
struct quality {bool terminal_uncertain,device_lost;struct {pl_gpu gpu;int formats[2];} owner;uint64_t source_ids[4];};
struct svp_fel_vo_cache {int reconstruct;pl_tex sources[4],deferred[4];uint64_t ids[4];struct quality quality;};
struct priv {pl_gpu gpu;int pllog;struct svp_fel_vo_cache *svp_fel;};
struct vo {int dummy;};
struct frame_priv {pl_tex svp_fel_output;};
struct svp_fel_pair;
struct mp_image {int w,h;struct {int rotate,vflip;struct {int x0,y0,x1,y1;} crop;} params;struct frame_priv *priv;struct svp_fel_pair *pair;};
struct svp_fel_sources {struct mp_image *source[4];uint64_t ids[4];unsigned quality;};
struct svp_fel_pair {const struct svp_fel_sources *sources;float phase;};
struct pl_frame {pl_tex texture;void *user_data;};
static struct texture textures[64];
static unsigned created,destroyed,polls,render_calls,source_calls,fail_source,render_mode,loss_at_poll;
static bool fail_renderer;
static jmp_buf quarantine;
static void svp_fel_vo_quarantine(void){longjmp(quarantine,1);}
static pl_tex new_tex(int w,int h,int format){assert(created<64);pl_tex t=&textures[created++];*t=(struct texture){.params={w,h,format,true,true,true},.live=true,.id=created};return t;}
static void pl_tex_destroy(pl_gpu g,pl_tex *t){assert(g==1);if(*t){assert((*t)->live&&!(*t)->pending);(*t)->live=false;destroyed++;*t=NULL;}}
static bool svp_placebo_quality_poll_texture(pl_gpu g,struct quality *q,pl_tex t){assert(g==1&&t&&t->live);polls++;if(q->terminal_uncertain)return false;if(loss_at_poll==polls)q->device_lost=true;return !t->pending;}
static bool svp_placebo_quality_try_retire_texture(pl_gpu g,struct quality *q,pl_tex t){assert(g==1);return !q->terminal_uncertain&&!t->pending;}
static const struct svp_fel_pair *svp_fel_get(struct mp_image *m){return m->pair;}
static const struct svp_fel_sources *svp_fel_sources_get(const struct svp_fel_pair *p){return p?p->sources:NULL;}
static int pl_vulkan_get(pl_gpu g){return g==1;}
static int pl_renderer_create(int l,pl_gpu g){(void)l;assert(g==1);return !fail_renderer;}
static bool ambient_svp_quality_extended(const unsigned *q){return *q==23;}
static void svp_placebo_source_swaps(const uint64_t c[4],const uint64_t w[4],unsigned n,unsigned s[4]){(void)c;(void)w;(void)n;for(unsigned i=0;i<4;i++)s[i]=i;}
static bool svp_fel_vo_source(struct priv *p,struct vo *v,struct svp_fel_vo_cache *s,struct mp_image *m,uint64_t id,unsigned slot){(void)p;(void)v;source_calls++;if(fail_source==source_calls)return false;if(!s->sources[slot])s->sources[slot]=new_tex(m->w,m->h,7);s->ids[slot]=id;return true;}
static bool svp_placebo_quality_render(pl_gpu g,struct quality *q,pl_tex a,pl_tex b,pl_tex c,pl_tex d,pl_tex *out,float phase,const unsigned *options){
    (void)options;assert(g==1&&a&&b&&!!c==!!d&&phase>0&&phase<1);render_calls++;
    if(render_mode==1)return false;
    if(!*out)*out=new_tex(a->params.w,a->params.h,7);
    assert((*out)->live&&!(*out)->pending&&*out!=a&&*out!=b);
    if(render_mode==2)return false; // allocated but no native job
    if(render_mode==3){(*out)->pending=true;return false;} // failed but pending
    if(render_mode==4){q->device_lost=true;return false;}
    if(render_mode==5){q->terminal_uncertain=true;(*out)->pending=true;return false;}
    (*out)->pending=true;return true;
}
static struct pl_frame svp_fel_rgb(pl_tex t){return (struct pl_frame){.texture=t};}
'''
MAIN = r'''
static void reset(void){memset(textures,0,sizeof(textures));created=destroyed=polls=render_calls=source_calls=fail_source=render_mode=loss_at_poll=0;fail_renderer=false;}
static void cleanup(struct priv *p,struct frame_priv *fp){
    for(unsigned i=0;i<created;i++)textures[i].pending=false;
    p->svp_fel->quality.terminal_uncertain=false;
    if(fp->svp_fel_output)pl_tex_destroy(p->gpu,&fp->svp_fel_output);
    svp_fel_vo_reap_outputs(p,NULL,0,0);
    for(unsigned i=0;i<4;i++)pl_tex_destroy(p->gpu,&p->svp_fel->sources[i]);
    assert(created==destroyed);
}
static void cases(void){
    unsigned cases=0;
    // Cross all deferred completion, size, format and usage states, including
    // a texture with a still-live native ticket. Only one exact match moves.
    for(unsigned state=0;state<256;state++)for(unsigned phase=0;phase<3;phase++)for(unsigned mode=0;mode<5;mode++){
        reset();struct svp_fel_vo_cache s={.quality={.owner={1,{0,7}}}};struct priv p={1,0,&s};struct vo v={0};
        struct mp_image a={.w=640,.h=480},b=a;struct frame_priv fp={0};
        struct svp_fel_sources src={.source={&a,&b},.ids={1,2}};
        struct svp_fel_pair pair={&src,phase==0?0.f:phase==1?.5f:1.f};
        struct mp_image m={.w=640,.h=480,.priv=&fp,.pair=&pair};struct pl_frame frame={0};
        pl_tex first=NULL;
        for(unsigned i=0;i<4;i++){
            unsigned kind=(state>>(2*i))&3;
            s.deferred[i]=new_tex(kind==2?1280:640,480,kind==3?8:7);
            s.deferred[i]->pending=kind==1;
            if(!kind&&!first)first=s.deferred[i];
        }
        if(mode==1)fail_renderer=true;
        if(mode==2)fail_source=2;
        if(mode==3)render_mode=2;
        // The native bridge refuses a fifth in-flight ticket.
        if(mode==4)render_mode=state==85?1:3;
        if(state==85&&phase==1&&mode==0)render_mode=1;
        bool ok=svp_fel_vo_map(&p,&v,&m,&frame);
        assert(ok==(phase==1&&mode==0&&state!=85));
        if(ok){assert(fp.svp_fel_output==frame.texture&&frame.user_data==&m);if(first)assert(frame.texture==first);}
        else assert(!fp.svp_fel_output);
        for(unsigned i=0;i<4;i++)if(s.deferred[i])assert(s.deferred[i]->live&&s.deferred[i]->pending);
        cleanup(&p,&fp);cases++;
    }
    printf("%u combined reuse/fallback cases\n",cases);
}
static void steady(void){
    reset();struct svp_fel_vo_cache s={.quality={.owner={1,{0,7}}}};struct priv p={1,0,&s};struct vo v={0};
    struct mp_image a={.w=640,.h=480},b=a;struct frame_priv fp={0};struct svp_fel_sources src={.source={&a,&b},.ids={1,2}};struct svp_fel_pair pair={&src,.5f};struct mp_image m={.w=640,.h=480,.priv=&fp,.pair=&pair};struct pl_frame frame={0};
    for(unsigned i=0;i<10000;i++){
        assert(svp_fel_vo_map(&p,&v,&m,&frame));
        assert(fp.svp_fel_output&&fp.svp_fel_output->pending);
        pl_tex t=fp.svp_fel_output;
        svp_fel_vo_retire_output(&p,&fp.svp_fel_output);assert(!fp.svp_fel_output);
        t->pending=false; // signal before the following map
    }
    assert(created==3&&render_calls==10000&&destroyed==0);cleanup(&p,&fp);
    puts("10000 modeled deferred output transfers; one output allocation");
}
static void edge_cases(void){
    // Owner mismatch, missing format cache, incompatible usage, and loss
    // must not allow reuse. A prior candidate is cleaned if a later poll
    // discovers loss before submission.
    for(unsigned mode=0;mode<7;mode++){
        reset();struct svp_fel_vo_cache s={.quality={.owner={1,{0,7}}}};struct priv p={1,0,&s};struct vo v={0};
        struct mp_image a={.w=640,.h=480},b=a;struct frame_priv fp={0};struct svp_fel_sources src={.source={&a,&b},.ids={1,2}};
        struct svp_fel_pair pair={&src,.5f};struct mp_image m={.w=640,.h=480,.priv=&fp,.pair=&pair};struct pl_frame frame={0};
        pl_tex old=s.deferred[0]=new_tex(640,480,7);
        switch(mode){case 0:s.quality.owner.gpu=2;break;case 1:s.quality.owner.formats[1]=0;break;
            case 2:old->params.sampleable=false;break;case 3:old->params.renderable=false;break;case 4:old->params.storable=false;break;
            case 5:loss_at_poll=1;break;case 6:s.deferred[1]=new_tex(640,480,7);loss_at_poll=2;break;}
        bool ok=svp_fel_vo_map(&p,&v,&m,&frame);
        assert(ok==(mode<5));assert(!old->live);
        if(ok)assert(fp.svp_fel_output!=old);else assert(!fp.svp_fel_output&&!render_calls);
        cleanup(&p,&fp);
    }
    // Uncertain submission must quarantine rather than free native owners.
    reset();static struct svp_fel_vo_cache s;memset(&s,0,sizeof(s));s.quality.owner.gpu=1;s.quality.owner.formats[1]=7;
    struct priv p={1,0,&s};struct vo v={0};struct mp_image a={.w=640,.h=480},b=a;
    static struct frame_priv fp;fp=(struct frame_priv){0};struct svp_fel_sources src={.source={&a,&b},.ids={1,2}};
    struct svp_fel_pair pair={&src,.5f};struct mp_image m={.w=640,.h=480,.priv=&fp,.pair=&pair};struct pl_frame frame={0};
    s.deferred[0]=new_tex(640,480,7);render_mode=5;
    if(!setjmp(quarantine)){svp_fel_vo_map(&p,&v,&m,&frame);assert(0);}
    assert(s.quality.terminal_uncertain&&!fp.svp_fel_output&&textures[0].live&&textures[0].pending&&!destroyed);
    // Only the test can simulate a subsequent proof; real quarantine never returns.
    fp.svp_fel_output=&textures[0];cleanup(&p,&fp);
    puts("8 owner/usage/loss/quarantine cases");
}
int main(void){cases();steady();edge_cases();return 0;}
'''


def function(src, name):
    i = src.index(name)
    return src[i:src.index('\n}', i)+2]


class FelOutputReuseTest(unittest.TestCase):
    def test_output_lifetime(self):
        src = (ROOT / 'native/ambientsvp/adapters/svp_mpv_fel_vo.h').read_text()
        code = '\n'.join(function(src, name) for name in (
            'static inline void svp_fel_vo_reap_outputs(',
            'static inline void svp_fel_vo_retire_output(',
            'static inline bool svp_fel_vo_map(',
        ))
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / 'test.c').write_text(STUB+code+'\n'+MAIN)
            subprocess.run(['cc','-std=c11','-O2','-Wall','-Wextra','-Werror','-fsanitize=undefined','-fno-sanitize-recover=all',str(p/'test.c'),'-o',str(p/'test')],check=True)
            subprocess.run([str(p/'test')],check=True,timeout=10)


if __name__ == '__main__':
    unittest.main()
