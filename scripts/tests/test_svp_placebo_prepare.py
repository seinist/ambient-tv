"""Exercise the Android libplacebo SVP preparation state machine on a host."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_placebo_quality.h"
STUB = r"""
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <stdatomic.h>
#include <sys/resource.h>
typedef uintptr_t VkInstance;
typedef uintptr_t VkPhysicalDevice;
typedef uintptr_t VkDevice;
typedef void *PFN_vkGetInstanceProcAddr;
typedef struct { unsigned preset; } AmbientSvpQuality;
typedef struct { unsigned preset,w; } AmbientSvpVk;
typedef const struct {
    VkInstance instance;
    VkPhysicalDevice phys_device;
    VkDevice device;
    PFN_vkGetInstanceProcAddr get_proc_addr;
    struct {uint32_t index;} queue_compute;
} *pl_vulkan;
struct svp_placebo_quality {
    struct svp_placebo_prepare *preparation;
    bool prepare_failed;
    AmbientSvpVk *engine;
    int w,h;
    AmbientSvpQuality options;
    AmbientSvpVk *(*create)(VkInstance,VkPhysicalDevice,VkDevice,PFN_vkGetInstanceProcAddr,
        uint32_t,uint32_t,uint32_t,const AmbientSvpQuality *);
    void (*destroy)(AmbientSvpVk *);
    int (*prewarm)(const AmbientSvpVk *,uint32_t,uint32_t);
};
static atomic_uint builds, destroys, warmed, warm_calls;
static int prewarm(const AmbientSvpVk *e,uint32_t family,uint32_t flags){
    assert(e&&family==7&&(flags==2||flags==3));
    atomic_fetch_or(&warmed,flags);atomic_fetch_add(&warm_calls,1);return 0;
}
static pthread_mutex_t lock=PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t changed=PTHREAD_COND_INITIALIZER;
static bool allowed, fail_build;
static AmbientSvpVk *create(VkInstance i,VkPhysicalDevice p,VkDevice d,PFN_vkGetInstanceProcAddr get,
    uint32_t w,uint32_t h,uint32_t mode,const AmbientSvpQuality *options)
{
    (void)get;assert(i==1&&p==2&&d==3&&mode==3&&h==64);
    pthread_mutex_lock(&lock);
    atomic_fetch_add(&builds,1);
    pthread_cond_broadcast(&changed);
    while(!allowed)pthread_cond_wait(&changed,&lock);
    bool fail=fail_build;
    pthread_mutex_unlock(&lock);
    if(fail)return NULL;
    AmbientSvpVk *e=malloc(sizeof(*e));assert(e);
    *e=(AmbientSvpVk){options->preset,w};return e;
}
static void destroy(AmbientSvpVk *e){assert(e);atomic_fetch_add(&destroys,1);free(e);}
"""
MAIN = r"""
static void release_build(bool fail){
    pthread_mutex_lock(&lock);fail_build=fail;allowed=true;
    pthread_cond_broadcast(&changed);pthread_mutex_unlock(&lock);
}
static void wait_build(unsigned n){
    pthread_mutex_lock(&lock);
    while(atomic_load(&builds)<n)pthread_cond_wait(&changed,&lock);
    pthread_mutex_unlock(&lock);
}
static void wait_done(struct svp_placebo_quality *s){
    while(!atomic_load_explicit(&s->preparation->done,memory_order_acquire)){}
}
static atomic_bool retired;
static void *retire(void *arg){
    svp_placebo_prepare_finish(arg,false);
    atomic_store(&retired,true);return NULL;
}
int main(void){
    struct svp_placebo_quality a={.create=create,.destroy=destroy,.prewarm=prewarm};
    struct svp_placebo_quality b={.create=create,.destroy=destroy,.prewarm=prewarm};
    const AmbientSvpQuality light={1}, quality={3};
    const typeof(*((pl_vulkan)0)) vk={1,2,3,NULL,{7}};
    assert(svp_placebo_prepare_engine(&a,&vk,64,64,&light,false,false)==0);
    wait_build(1);
    assert(svp_placebo_prepare_engine(&a,&vk,64,64,&light,false,false)==0&&!a.engine);
    assert(svp_placebo_prepare_engine(&a,&vk,128,64,&quality,false,true)==0&&!a.engine);
    assert(svp_placebo_prepare_engine(&b,&vk,64,64,&light,false,false)==0&&!b.preparation);
    assert(atomic_load(&a.preparation->cancelled));
    release_build(false);wait_done(&a);
    assert(atomic_load(&warm_calls)==0&&atomic_load(&destroys)==1);
    assert(!a.preparation->result);
    // A changed key discards the old empty engine, never publishes it.
    assert(svp_placebo_prepare_engine(&a,&vk,128,64,&quality,false,true)==0);
    wait_done(&a);
    assert(svp_placebo_prepare_engine(&a,&vk,128,64,&quality,false,true)==1);
    assert(a.engine&&a.engine->preset==3&&a.engine->w==128);
    assert(atomic_load(&warmed)==3&&atomic_load(&warm_calls)==1);
    assert(atomic_load(&destroys)==1);
    destroy(a.engine);a.engine=NULL;
    // Compilation failure is latched for the exact key, not retried per frame.
    release_build(true);
    assert(svp_placebo_prepare_engine(&b,&vk,64,64,&light,false,false)==0);
    wait_done(&b);
    assert(svp_placebo_prepare_engine(&b,&vk,64,64,&light,false,false)==-1);
    unsigned n=atomic_load(&builds);
    assert(svp_placebo_prepare_engine(&b,&vk,64,64,&light,false,false)==-1);
    assert(atomic_load(&builds)==n);
    // An explicit scene analysis must not skip source frames.
    release_build(false);
    assert(svp_placebo_prepare_engine(&b,&vk,64,64,&light,true,true)==1);
    destroy(b.engine);b.engine=NULL;
    // Owner retirement waits for the worker and destroys its unclaimed result.
    pthread_mutex_lock(&lock);allowed=false;pthread_mutex_unlock(&lock);
    assert(svp_placebo_prepare_engine(&a,&vk,64,64,&light,false,false)==0);
    wait_build(n+2);
    struct svp_placebo_prepare *retiring=a.preparation;
    pthread_t owner;assert(!pthread_create(&owner,NULL,retire,&a));
    while(!atomic_load_explicit(&retiring->cancelled,memory_order_acquire)){}
    assert(!atomic_load(&retired));
    release_build(false);assert(!pthread_join(owner,NULL));
    assert(atomic_load(&retired)&&!a.preparation&&!a.engine);
    assert(atomic_load(&destroys)==4&&atomic_load(&warm_calls)==1);
    // A→B→A while the first A's driver call is blocked: discard A rather
    // than latching a cancellation as a failure or claiming the old result.
    n=atomic_load(&builds);
    pthread_mutex_lock(&lock);allowed=false;pthread_mutex_unlock(&lock);
    assert(svp_placebo_prepare_engine(&a,&vk,64,64,&light,false,false)==0);
    wait_build(n+1);
    assert(svp_placebo_prepare_engine(&a,&vk,128,64,&quality,false,true)==0);
    assert(svp_placebo_prepare_engine(&a,&vk,64,64,&light,false,false)==0);
    release_build(false);wait_done(&a);
    assert(atomic_load(&warm_calls)==1&&atomic_load(&destroys)==5);
    assert(!a.preparation->result);
    assert(svp_placebo_prepare_engine(&a,&vk,64,64,&light,false,false)==0);
    wait_done(&a);
    assert(svp_placebo_prepare_engine(&a,&vk,64,64,&light,false,false)==1);
    assert(a.engine&&a.engine->preset==1&&a.engine->w==64);
    assert(atomic_load(&builds)==n+2&&atomic_load(&warm_calls)==2);
    destroy(a.engine);a.engine=NULL;
    assert(atomic_load(&destroys)==6);
    return 0;
}
"""


class SvpPlaceboPrepareTest(unittest.TestCase):
    def test_prepare_claim_reconfigure_and_retire(self):
        src = SOURCE.read_text()
        body = src[src.index("struct svp_placebo_prepare {"):
                   src.index("#endif\n// Retire native image views")]
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(STUB + body + MAIN)
            subprocess.run(["cc", "-std=gnu11", "-Wall", "-Wextra", "-Werror",
                            "-pthread", str(p / "test.c"), "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
