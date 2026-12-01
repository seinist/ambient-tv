#!/usr/bin/env python3
"""Compile shared production retirement helpers against a deterministic FIFO model."""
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
#include <setjmp.h>
#undef NULL
#define NULL 0
typedef uintptr_t pl_tex;
typedef int pl_gpu;
#define SVP_PLACEBO_PENDING 4
#define PL_HAVE_VULKAN 1
struct pending {unsigned count; pl_tex textures[5]; bool stats_token,ready; unsigned id;};
struct svp_placebo_quality {bool terminal_uncertain; unsigned pending_count; struct pending pending[4];};
static unsigned calls,trace[4],modes[4];
static bool svp_placebo_retire_one(pl_gpu gpu,struct svp_placebo_quality *s,unsigned i,unsigned wait){
    (void)gpu;assert(i==0 && s->pending_count && calls<4);
    struct pending *p=&s->pending[i];
    if(s->terminal_uncertain||p->stats_token)return false;
    trace[calls]=p->id;modes[calls++]=wait;
    if(!p->ready)return false;
    --s->pending_count;
    memmove(p,p+1,s->pending_count*sizeof(*p));
    s->pending[s->pending_count]=(struct pending){0};
    return true;
}
static bool old_retire(pl_gpu gpu,struct svp_placebo_quality *s,pl_tex texture,unsigned wait){
    if(s->terminal_uncertain)return false;
    while(s->pending_count){
        bool needed=texture==0;
        for(unsigned i=0;i<s->pending_count;i++)
            for(unsigned j=0;j<s->pending[i].count;j++)needed|=s->pending[i].textures[j]==texture;
        if(!needed)return true;
        if(wait==2 && s->pending[0].stats_token)return false;
        if(!svp_placebo_retire_one(gpu,s,0,wait))return false;
    }
    return true;
}
'''
MAIN = r'''
static unsigned destroyed[16],destroy_count,renderer_destroyed;
static void pl_tex_destroy(pl_gpu gpu,pl_tex *t){(void)gpu;if(*t){assert(*t<16);assert(!destroyed[*t]++);destroy_count++;*t=0;}}
static void pl_renderer_destroy(int *r){assert(*r==1);*r=0;renderer_destroyed++;}
struct svp_fel_vo_cache {struct svp_placebo_quality quality; pl_tex deferred[4],sources[4],uploads[4],el_uploads[4]; int reconstruct;};
struct priv {pl_gpu gpu; struct svp_fel_vo_cache *svp_fel;};
static jmp_buf quarantine;
static void svp_fel_vo_quarantine(void){longjmp(quarantine,1);}
static bool svp_placebo_quality_destroy(pl_gpu gpu,struct svp_placebo_quality *s){(void)gpu;return !s->pending_count&&!s->terminal_uncertain;}
'''
CASES = r'''
static void parity(void){
    unsigned n=0;
    for(unsigned len=0;len<=4;len++)for(unsigned membership=0;membership<(1u<<len);membership++)
    for(unsigned ready=0;ready<(1u<<len);ready++)for(unsigned stats=0;stats<(1u<<len);stats++)
    for(unsigned terminal=0;terminal<2;terminal++)for(unsigned mode=0;mode<=2;mode+=2)
    for(pl_tex tex=0;tex<=3;tex++){
        struct svp_placebo_quality a={.terminal_uncertain=terminal,.pending_count=len};
        for(unsigned i=0;i<len;i++)a.pending[i]=(struct pending){.count=3,.textures={2,(membership&(1u<<i))?1:2,2},.ready=!!(ready&(1u<<i)),.stats_token=!!(stats&(1u<<i)),.id=i+1};
        struct svp_placebo_quality b=a;
        calls=0;bool old=old_retire(0,&a,tex,mode);unsigned expected=calls,ids[4],waits[4];
        memcpy(ids,trace,calls*sizeof(*trace));memcpy(waits,modes,calls*sizeof(*modes));
        calls=0;bool now=mode?svp_placebo_quality_try_retire_texture(0,&b,tex):svp_placebo_quality_poll_texture(0,&b,tex);
        assert(old==now&&a.pending_count==b.pending_count&&calls==expected);
        assert(!memcmp(ids,trace,calls*sizeof(*trace))&&!memcmp(waits,modes,calls*sizeof(*modes)));
        for(unsigned i=0;i<a.pending_count;i++)assert(a.pending[i].id==b.pending[i].id);
        n++;
    }
    assert(n==74896);
}
static void teardown(void){
    struct priv p={0};p.svp_fel=calloc(1,sizeof(*p.svp_fel));assert(p.svp_fel);
    struct svp_fel_vo_cache *s=p.svp_fel;
    s->reconstruct=1;s->sources[0]=1;s->sources[3]=2;s->deferred[0]=3;s->deferred[2]=4;s->uploads[0]=5;s->el_uploads[3]=6;
    s->quality.pending_count=1;s->quality.pending[0]=(struct pending){.count=1,.textures={3},.ready=false,.id=1};
    calls=0;
    if(!setjmp(quarantine)){svp_fel_vo_destroy(&p);assert(0);}
    assert(p.svp_fel==s&&!destroy_count&&!renderer_destroyed&&s->deferred[0]==3&&s->uploads[0]==5&&s->el_uploads[3]==6);
    s->quality.pending[0].ready=true;calls=0;
    svp_fel_vo_destroy(&p);assert(!p.svp_fel&&destroy_count==6&&renderer_destroyed==1);
    svp_fel_vo_destroy(&p);assert(destroy_count==6);
}
int main(void){parity();teardown();return 0;}
'''


class PlaceboRetirementTest(unittest.TestCase):
    def test_fifo_and_teardown(self):
        quality = (ROOT / 'native/ambientsvp/adapters/svp_placebo_quality.h').read_text()
        fel = (ROOT / 'native/ambientsvp/adapters/svp_mpv_fel_vo.h').read_text()
        q = quality[quality.index('static inline unsigned svp_placebo_retirement_prefix('):]
        q = q.split('static inline void svp_placebo_quality_source_changed(', 1)[0]
        d = fel[fel.index('static inline void svp_fel_vo_destroy('):fel.index('static inline void svp_fel_vo_retire_output(')]
        start = fel.index('static inline void svp_fel_vo_trim_uploads(')
        trim = fel[start:fel.index("\n}", start)+2]
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / 'test.c').write_text(STUB + q + MAIN + trim + "\n" + d + CASES)
            subprocess.run(['cc', '-std=c11', '-Wall', '-Wextra', '-Werror', '-fsanitize=undefined', str(p / 'test.c'), '-o', str(p / 'test')], check=True)
            subprocess.run([str(p / 'test')], check=True, timeout=10)


if __name__ == '__main__':
    unittest.main()
