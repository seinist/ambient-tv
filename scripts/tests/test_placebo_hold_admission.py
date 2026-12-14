#!/usr/bin/env python3
"""Host checks for semaphore admission and terminal target guards."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_placebo_quality.h"
STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <stdio.h>
typedef unsigned VkSemaphore;
typedef int pl_gpu;
#define VK_NULL_HANDLE 0
#define VK_SEMAPHORE_TYPE_BINARY 0
struct params {int type;};
#define pl_vulkan_sem_params(...) (&(struct params){__VA_ARGS__})
static unsigned created,destroyed,active,fail_at,attempts;
static unsigned state[32];
static VkSemaphore pl_vulkan_sem_create(pl_gpu gpu,const struct params *p){
    assert(gpu==1&&p->type==0);
    if(++attempts==fail_at)return 0;
    assert(created+1<32);state[++created]=1;active++;return created;
}
static void pl_vulkan_sem_destroy(pl_gpu gpu,VkSemaphore *sem){
    assert(gpu==1&&*sem&&state[*sem]);state[*sem]=0;destroyed++;active--;*sem=0;
}
'''
TARGET = r'''
typedef unsigned pl_fmt;
struct texture_params {int w,h;pl_fmt format;bool sampleable,renderable,storable;};
struct texture {struct texture_params params;};
typedef struct texture *pl_tex;
#define pl_tex_params(...) (&(struct texture_params){__VA_ARGS__})
struct svp_placebo_quality {unsigned owner;bool device_lost,terminal_uncertain;};
static unsigned format_calls,retire_calls,recreate_calls;
static bool fail_format,fail_retire,lose_on_retire,uncertain_on_retire;
static struct texture replacement;
static pl_fmt svp_placebo_owner_format(unsigned *owner,pl_gpu gpu,bool storage){
    (void)owner;(void)storage;assert(gpu==1);format_calls++;return fail_format?0:1;
}
static bool svp_placebo_quality_try_retire_texture(pl_gpu gpu,struct svp_placebo_quality *s,pl_tex tex){
    assert(gpu==1&&tex);retire_calls++;s->device_lost=lose_on_retire;s->terminal_uncertain=uncertain_on_retire;return !fail_retire;
}
static bool pl_tex_recreate(pl_gpu gpu,pl_tex *tex,const struct texture_params *params){
    assert(gpu==1);recreate_calls++;replacement.params=*params;*tex=&replacement;return true;
}
'''
MAIN = r'''
static void admission(void){
    unsigned cases=0;
    for(unsigned n=1;n<=5;n++)for(unsigned pre=0;pre<=5;pre++)for(unsigned fail=0;fail<=6;fail++){
        created=destroyed=active=attempts=fail_at=0;
        struct svp_placebo_hold_pool p={0};
        for(unsigned i=0;i<pre;i++)p.idle[p.count++]=pl_vulkan_sem_create(1,pl_vulkan_sem_params(.type=0));
        VkSemaphore holds[5]={0};attempts=0;fail_at=fail;
        bool ok=svp_placebo_hold_batch(1,&p,holds,n);
        unsigned missing=n>pre?n-pre:0;
        assert(ok==(!fail||fail>missing));
        if(ok){
            for(unsigned i=0;i<n;i++){
                assert(holds[i]&&state[holds[i]]);
                for(unsigned j=0;j<i;j++)assert(holds[i]!=holds[j]);
            }
            for(unsigned i=0;i<n;i++)svp_placebo_hold_release(1,&p,&holds[i],true);
        }
        for(unsigned i=0;i<5;i++)assert(!holds[i]);
        svp_placebo_hold_clear(1,&p);assert(!active&&created==destroyed);cases++;
    }
    assert(cases==210);
}
static void targets(void){
    unsigned cases=0;
    for(unsigned bits=0;bits<512;bits++){
        struct svp_placebo_quality s={.device_lost=!!(bits&1),.terminal_uncertain=!!(bits&2)};
        struct texture old={{64,32,1,true,true,true}};
        pl_tex tex=bits&4?&old:NULL;
        bool same=!!(bits&8),storage=!!(bits&16);
        fail_format=!!(bits&32);fail_retire=!!(bits&64);lose_on_retire=!!(bits&128);uncertain_on_retire=!!(bits&256);
        int w=same?64:128;
        bool blocked=s.device_lost||s.terminal_uncertain;
        bool hit=!!tex&&same;
        bool success=!blocked&&!fail_format&&(hit||!tex||(!fail_retire&&!lose_on_retire&&!uncertain_on_retire));
        unsigned format=!blocked,retire=!blocked&&!fail_format&&!hit&&!!tex;
        unsigned recreate=success&&!hit;
        format_calls=retire_calls=recreate_calls=0;
        assert(svp_placebo_quality_target(1,&s,&tex,w,32,storage)==success);
        assert(format_calls==format&&retire_calls==retire&&recreate_calls==recreate);
        cases++;
    }
    assert(cases==512);
}
int main(void){admission();targets();puts("210 admission cases; 512 target cases");return 0;}
'''


def function(src, name):
    start = src.index(name)
    return src[start:src.index("\n}", start)+2]


class PlaceboHoldAdmissionTest(unittest.TestCase):
    def test_batch_and_target(self):
        src = SOURCE.read_text()
        pool = src[src.index("#define SVP_PLACEBO_IDLE_HOLDS"):src.index("\n}", src.index("static inline bool svp_placebo_hold_batch("))+2]
        target = function(src, "static inline bool svp_placebo_quality_target(")
        render = function(src, "static inline bool svp_placebo_quality_render_pass_ex(")
        assert render.index("svp_placebo_hold_batch(gpu,&s->hold_pool,holds,count)") < render.index("pl_vulkan_hold_ex(")
        assert "waits_consumed=result==1||result==2;" in render
        assert "svp_placebo_hold_release(gpu,&s->hold_pool,&holds[i],waits_consumed&&!s->device_lost);" in render
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(STUB+pool+"\n"+TARGET+target+"\n"+MAIN)
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined",
                            str(p / "test.c"), "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
