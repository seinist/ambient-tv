#!/usr/bin/env python3
"""Exercise the shared binary semaphore pool with a mock Vulkan lifecycle."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_placebo_quality.h"
STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
typedef unsigned VkSemaphore;
typedef int pl_gpu;
#define VK_NULL_HANDLE 0
#define VK_SEMAPHORE_TYPE_BINARY 0
struct params {int type;};
#define pl_vulkan_sem_params(...) (&(struct params){__VA_ARGS__})
static unsigned created,destroyed,active,fail;
static unsigned state[100000];
static VkSemaphore pl_vulkan_sem_create(pl_gpu gpu,const struct params *p){
    assert(gpu==1&&p->type==0);
    if(fail)return 0;
    assert(created+1<100000);state[++created]=1;active++;return created;
}
static void pl_vulkan_sem_destroy(pl_gpu gpu,VkSemaphore *sem){
    assert(gpu==1&&*sem&&state[*sem]);state[*sem]=0;destroyed++;active--;*sem=0;
}
'''
MAIN = r'''
static void validate(struct svp_placebo_hold_pool *p){
    assert(p->count<=5);
    for(unsigned i=0;i<5;i++){
        if(i<p->count){assert(p->idle[i]&&state[p->idle[i]]==1);for(unsigned j=0;j<i;j++)assert(p->idle[i]!=p->idle[j]);}
        else assert(!p->idle[i]);
    }
}
static VkSemaphore acquire(struct svp_placebo_hold_pool *p){
    VkSemaphore s=svp_placebo_hold_acquire(1,p);
    if(s){assert(state[s]==1);state[s]=2;}
    validate(p);return s;
}
static void release(struct svp_placebo_hold_pool *p,VkSemaphore *s,bool consumed){
    assert(*s&&state[*s]==2);
    if(consumed)state[*s]=1;
    svp_placebo_hold_release(1,p,s,consumed);assert(!*s);validate(p);
}
int main(void){
    struct svp_placebo_hold_pool p={0};
    VkSemaphore jobs[4][5]={0};
    for(unsigned n=0;n<10000;n++){
        unsigned slot=n%4;
        for(unsigned j=0;j<5;j++)if(jobs[slot][j])release(&p,&jobs[slot][j],true);
        unsigned count=(n%3==0)?2:(n%3==1)?3:5;
        for(unsigned j=0;j<count;j++){jobs[slot][j]=acquire(&p);assert(jobs[slot][j]);}
        for(unsigned i=0;i<4;i++)for(unsigned j=0;j<5;j++)if(jobs[i][j]){
            assert(state[jobs[i][j]]==2);
            for(unsigned k=0;k<4;k++)for(unsigned l=0;l<5;l++)if(i!=k||j!=l)assert(jobs[i][j]!=jobs[k][l]);
        }
        if(n%7==0)for(unsigned j=0;j<count;j++)release(&p,&jobs[slot][j],false);
        validate(&p);
    }
    for(unsigned i=0;i<4;i++)for(unsigned j=0;j<5;j++)if(jobs[i][j])release(&p,&jobs[i][j],true);
    svp_placebo_hold_clear(1,&p);assert(!active&&created==destroyed);validate(&p);
    fail=1;assert(!acquire(&p));fail=0;
    VkSemaphore single[5];unsigned baseline=created;
    for(unsigned n=0;n<10000;n++){
        for(unsigned j=0;j<5;j++)single[j]=acquire(&p);
        for(unsigned j=0;j<5;j++)release(&p,&single[j],true);
    }
    assert(created-baseline==5);svp_placebo_hold_clear(1,&p);validate(&p);
    assert(!active&&created==destroyed);
    printf("20000 modeled batches, %u created/destroyed; steady state: 5 creations for 50000 acquisitions\n",created);
    return 0;
}
'''

class PlaceboHoldPoolTest(unittest.TestCase):
    def test_pool(self):
        src = SOURCE.read_text()
        start = src.index("#define SVP_PLACEBO_IDLE_HOLDS")
        end = src.index("static inline void svp_placebo_hold_clear(", start)
        helper = src[start:src.index("\n}", end)+2]
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(STUB + helper + "\n" + MAIN)
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined",
                            str(p / "test.c"), "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=10)

if __name__ == "__main__":
    unittest.main()
