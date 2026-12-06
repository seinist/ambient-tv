"""Host regression for MPV SVP preparation ownership (no Vulkan device needed)."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_mpv_vulkan.h"

STUB = r"""
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdatomic.h>
#include <pthread.h>
#include <stdlib.h>
#include <sys/resource.h>
typedef uintptr_t VkDevice;
#define VK_NULL_HANDLE 0
typedef struct { int unused; } AVHWDeviceContext;
typedef struct { int unused; } AVBufferRef;
typedef struct { int unused; } AmbientSvpQuality;
struct svp_vk_mpv { int unused; };
static pthread_mutex_t test_lock=PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t test_changed=PTHREAD_COND_INITIALIZER;
static bool allow_build;
static atomic_int builds, prewarms, destroyed, refs_released, retired;
static void av_buffer_unref(AVBufferRef **p) {
    if (*p) {free(*p);*p=NULL;atomic_fetch_add(&refs_released,1);}
}
static int dlclose(void *p){(void)p;return 0;}
static bool svp_vk_destroy_state(struct svp_vk_mpv *s);
static struct svp_vk_mpv *svp_vk_new_context(void *lib,AVBufferRef *ref,int w,int h,int mode,
    double source,double target,const AmbientSvpQuality *q,bool metadata,bool background,
    bool (*cancelled)(void *),void *cancel_data)
{
    (void)lib;(void)w;(void)h;(void)mode;(void)source;(void)target;(void)q;(void)metadata;(void)background;
    assert(ref);
    if(cancelled&&cancelled(cancel_data))return NULL;
    pthread_mutex_lock(&test_lock);
    atomic_fetch_add(&builds,1);
    pthread_cond_broadcast(&test_changed);
    while(!allow_build)pthread_cond_wait(&test_changed,&test_lock);
    pthread_mutex_unlock(&test_lock);
    struct svp_vk_mpv *s=calloc(1,sizeof(*s));
    assert(s);
    // Simulate cancellation immediately after a noninterruptible driver build.
    if(cancelled&&cancelled(cancel_data)){
        svp_vk_destroy_state(s);return NULL;
    }
    atomic_fetch_add(&prewarms,1);
    return s;
}
static bool svp_vk_destroy_state(struct svp_vk_mpv *s){
    assert(s);atomic_fetch_add(&destroyed,1);free(s);return true;
}
"""

MAIN = r"""
static struct svp_vk_prepare *make_job(VkDevice device, pthread_t *worker,bool cancelled_before_start)
{
    struct svp_vk_prepare *j=calloc(1,sizeof(*j));
    assert(j);
    assert(!pthread_mutex_init(&j->lock,NULL));
    assert(!pthread_cond_init(&j->changed,NULL));
    atomic_init(&j->refs,2);
    j->hwctx=calloc(1,sizeof(*j->hwctx));assert(j->hwctx);
    j->device=device;
    j->cancelled=cancelled_before_start;
    pthread_mutex_lock(&svp_vk_owner_lock);
    assert(!svp_vk_active);
    svp_vk_active=j;
    assert(!pthread_create(worker,NULL,svp_vk_prepare_worker,j));
    pthread_mutex_unlock(&svp_vk_owner_lock);
    return j;
}
static void *retire(void *unused){
    (void)unused;mp_ambient_svp_vk_owner_retire(17);
    atomic_store(&retired,1);return NULL;
}
static void release_build(void){
    pthread_mutex_lock(&test_lock);
    allow_build=true;pthread_cond_broadcast(&test_changed);
    pthread_mutex_unlock(&test_lock);
}
int main(void)
{
    mp_ambient_svp_vk_owner_register(17);
    pthread_t worker,owner;
    struct svp_vk_prepare *job=make_job(17,&worker,false);
    pthread_mutex_lock(&test_lock);
    while(!atomic_load(&builds))pthread_cond_wait(&test_changed,&test_lock);
    pthread_mutex_unlock(&test_lock);
    struct svp_vk_mpv *out=NULL;
    assert(svp_vk_poll_prepare(&job,&out)==0&&!out);
    assert(!pthread_create(&owner,NULL,retire,NULL));
    // Synchronize with cancellation, not a wall-clock sleep.
    for(;;){
        pthread_mutex_lock(&job->lock);
        bool cancelled=job->cancelled;
        pthread_mutex_unlock(&job->lock);
        if(cancelled)break;
    }
    assert(!atomic_load(&retired)&&!atomic_load(&refs_released));
    release_build();
    assert(!pthread_join(worker,NULL));
    assert(!pthread_join(owner,NULL));
    assert(atomic_load(&retired)&&atomic_load(&destroyed)==1&&atomic_load(&refs_released)==1);
    assert(atomic_load(&prewarms)==0);
    assert(svp_vk_poll_prepare(&job,&out)==-1&&!job&&!out);
    // A replacement renderer may reuse the same numeric VkDevice.
    mp_ambient_svp_vk_owner_register(17);
    job=make_job(17,&worker,false);
    int rc;
    do {rc=svp_vk_poll_prepare(&job,&out);} while(!rc);
    assert(rc==1&&!job&&out);
    assert(!pthread_join(worker,NULL));
    assert(atomic_load(&destroyed)==1&&atomic_load(&refs_released)==2);
    svp_vk_destroy_state(out);
    mp_ambient_svp_vk_owner_retire(17);
    assert(atomic_load(&destroyed)==2&&atomic_load(&prewarms)==1);
    // If retirement wins before the worker starts, not even a driver build is attempted.
    mp_ambient_svp_vk_owner_register(17);
    job=make_job(17,&worker,true);
    assert(!pthread_join(worker,NULL));
    assert(atomic_load(&builds)==2&&atomic_load(&prewarms)==1);
    assert(atomic_load(&refs_released)==3&&atomic_load(&destroyed)==2);
    out=NULL;
    assert(svp_vk_poll_prepare(&job,&out)==-1&&!job&&!out);
    mp_ambient_svp_vk_owner_retire(17);
    return 0;
}
"""


class SvpPrepareOwnerTest(unittest.TestCase):
    def test_owner_retirement_and_claim(self):
        src = SOURCE.read_text()
        body = src[src.index("struct svp_vk_prepare {"):src.index("static int svp_vk_prepare_admitted(")]
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(STUB + body + MAIN)
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-pthread",
                            str(p / "test.c"), "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
