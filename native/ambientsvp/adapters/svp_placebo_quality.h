/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Common zero-pixel-copy libplacebo -> native SVP bridge for MPV FEL
 * and VLC HDR reconstruction. The renderer owns every pl_tex.
 */
#ifndef AMBIENTSVP_PLACEBO_QUALITY_H
#define AMBIENTSVP_PLACEBO_QUALITY_H
#include <dlfcn.h>
#include <string.h>
#include <stdlib.h>
#include <math.h>
#include <libplacebo/vulkan.h>
#include "ambientsvp_vulkan.h"
#ifdef __ANDROID__
#include <pthread.h>
#include <stdatomic.h>
#include <sys/resource.h>
#endif
struct svp_placebo_hdr {
    uint32_t count;
    AmbientSvpHdrWindow windows[3];
    AmbientSvpHdrTrack tracks[3];
    uint32_t axes[3][3],rects[3][4],ellipses[3][3];
    int32_t shifts[3][2];
    AmbientSvpHdrResult results[3];
};
#define SVP_PLACEBO_PENDING 4
struct svp_placebo_pending {
    AmbientSvpVkHeld *job;
    AmbientSvpHdrPass *capture;
    uint64_t index,stats_token,capture_end;
    unsigned count;
    pl_tex textures[5];
    VkSemaphore holds[5];
};
// Reserve every reusable source before assigning misses. A forward greedy
// swap alone loses a cached ID when its earlier destination is a cache miss.
// Return swaps of whole owner slots (including textures and metadata), never
// duplicate ownership. Zero is an invalid/non-resident cache ID.
static inline void svp_placebo_source_swaps(const uint64_t cached[4],const uint64_t wanted[4],
    unsigned count,unsigned swaps[4])
{
    unsigned target[4]={4,4,4,4},order[4]={0,1,2,3},used=0;
    if(count>4)count=4;
    for(unsigned i=0;i<4;i++)swaps[i]=i;
    // Keep existing exact positions first, including repeated wanted IDs.
    for(unsigned i=0;i<count;i++)if(wanted[i]&&wanted[i]==cached[i]){
        target[i]=i;used|=1u<<i;
    }
    if(used==(1u<<count)-1)return; // steady-state phases need no permutation
    for(unsigned i=0;i<count;i++)if(target[i]==4&&wanted[i]){
        for(unsigned j=0;j<4;j++)if(!(used&(1u<<j))&&cached[j]==wanted[i]){
            target[i]=j;used|=1u<<j;break;
        }
    }
    // Preserve remaining positions where possible before filling misses.
    for(unsigned i=0;i<count;i++)if(target[i]==4&&!(used&(1u<<i))){
        target[i]=i;used|=1u<<i;
    }
    for(unsigned i=0;i<count;i++)if(target[i]==4){
        for(unsigned j=0;j<4;j++)if(!(used&(1u<<j))){
            target[i]=j;used|=1u<<j;break;
        }
    }
    for(unsigned i=0;i<count;i++){
        for(unsigned j=i;j<4;j++)if(order[j]==target[i]){
            swaps[i]=j;order[j]=order[i];order[i]=target[i];break;
        }
    }
}
#define SVP_PLACEBO_IDLE_HOLDS 5
struct svp_placebo_hold_pool {
    VkSemaphore idle[SVP_PLACEBO_IDLE_HOLDS];
    unsigned count;
};
static inline VkSemaphore svp_placebo_hold_acquire(pl_gpu gpu,struct svp_placebo_hold_pool *p)
{
    if(p->count){
        VkSemaphore sem=p->idle[--p->count];
        p->idle[p->count]=VK_NULL_HANDLE;
        return sem;
    }
    return pl_vulkan_sem_create(gpu,pl_vulkan_sem_params(.type=VK_SEMAPHORE_TYPE_BINARY));
}
// Only native fence retirement proves that the binary wait was consumed.
// A failed submission or lost device never returns a semaphore to this pool.
static inline void svp_placebo_hold_release(pl_gpu gpu,struct svp_placebo_hold_pool *p,VkSemaphore *sem,bool consumed)
{
    if(!*sem)return;
    if(consumed&&p->count<SVP_PLACEBO_IDLE_HOLDS){
        p->idle[p->count++]=*sem;
        *sem=VK_NULL_HANDLE;
    }else pl_vulkan_sem_destroy(gpu,sem);
}
static inline void svp_placebo_hold_clear(pl_gpu gpu,struct svp_placebo_hold_pool *p)
{
    while(p->count)pl_vulkan_sem_destroy(gpu,&p->idle[--p->count]);
}
// Acquire the entire batch before signaling any producer semaphore. On
// allocation failure no GPU hold exists and no queue drain is necessary.
static inline bool svp_placebo_hold_batch(pl_gpu gpu,struct svp_placebo_hold_pool *p,
    VkSemaphore holds[5],unsigned count)
{
    if(!count||count>5)return false;
    for(unsigned i=0;i<count;i++){
        holds[i]=svp_placebo_hold_acquire(gpu,p);
        if(!holds[i]){
            while(i)pl_vulkan_sem_destroy(gpu,&holds[--i]);
            return false;
        }
    }
    return true;
}
struct svp_placebo_owner_cache {
    pl_gpu gpu;
    pl_fmt formats[2];
    VkDevice device;
    uint32_t family;
    VkQueue queue;
};
// A quality owner is tied to one live renderer GPU. Destroy/reset it before
// changing GPUs; neither format pointers nor queues may cross that boundary.
static inline bool svp_placebo_owner_bind(struct svp_placebo_owner_cache *c,pl_gpu gpu)
{
    if(!gpu || (c->gpu && c->gpu!=gpu))return false;
    c->gpu=gpu;
    return true;
}
static inline pl_fmt svp_placebo_owner_format(struct svp_placebo_owner_cache *c,pl_gpu gpu,bool storage)
{
    if(!svp_placebo_owner_bind(c,gpu))return NULL;
    unsigned slot=storage?1:0;
    if(!c->formats[slot])c->formats[slot]=pl_find_fmt(gpu,PL_FMT_FLOAT,4,16,0,
        PL_FMT_CAP_SAMPLEABLE|PL_FMT_CAP_RENDERABLE|(storage?PL_FMT_CAP_STORABLE:0));
    return c->formats[slot];
}
static inline VkQueue svp_placebo_owner_queue(struct svp_placebo_owner_cache *c,pl_gpu gpu,pl_vulkan vk)
{
    if(!vk || !vk->device || !vk->get_proc_addr || !svp_placebo_owner_bind(c,gpu))return VK_NULL_HANDLE;
    uint32_t family=vk->queue_compute.index;
    if(c->queue)return c->device==vk->device && c->family==family?c->queue:VK_NULL_HANDLE;
    PFN_vkGetDeviceProcAddr gdpa=(PFN_vkGetDeviceProcAddr)vk->get_proc_addr(vk->instance,"vkGetDeviceProcAddr");
    PFN_vkGetDeviceQueue get_queue=gdpa?(PFN_vkGetDeviceQueue)gdpa(vk->device,"vkGetDeviceQueue"):NULL;
    VkQueue queue=VK_NULL_HANDLE;
    if(get_queue)get_queue(vk->device,family,0,&queue);
    if(queue){c->device=vk->device;c->family=family;c->queue=queue;}
    return queue;
}
struct svp_placebo_quality {
    struct svp_placebo_owner_cache owner;
    struct svp_placebo_hold_pool hold_pool;
    void *lib;
    AmbientSvpVk *engine;
#ifdef __ANDROID__
    struct svp_placebo_prepare *preparation;
    bool prepare_failed;
#endif
    bool exact_scene;
    int (*prewarm)(const AmbientSvpVk *,uint32_t,uint32_t);
    void (*destroy)(AmbientSvpVk *);
    AmbientSvpVk *(*create)(VkInstance,VkPhysicalDevice,VkDevice,PFN_vkGetInstanceProcAddr,
        uint32_t,uint32_t,uint32_t,const AmbientSvpQuality *);
    int (*render)(const AmbientSvpVk *,VkQueue,uint32_t,const VkImage *,uint32_t,
        const VkSemaphore *,VkSemaphore,uint64_t,float);
    int (*render_hdr)(const AmbientSvpVk *,VkQueue,uint32_t,const VkImage *,uint32_t,
        const VkSemaphore *,VkSemaphore,uint64_t,float,const AmbientSvpHdrWindow *,
        const AmbientSvpHdrTrack *,const uint32_t (*)[3],AmbientSvpHdrResult *,
        uint32_t (*)[4],uint32_t (*)[3],int32_t (*)[2],uint32_t);
    int (*render_pass)(const AmbientSvpVk *,VkQueue,uint32_t,const VkImage *,uint32_t,
        const VkSemaphore *,VkSemaphore,uint64_t,float,const AmbientSvpHdrWindow *,
        const AmbientSvpHdrTrack *,const uint32_t (*)[3],AmbientSvpHdrResult *,
        uint32_t (*)[4],uint32_t (*)[3],int32_t (*)[2],uint32_t,AmbientSvpHdrPass *,uint64_t);
    int (*submit)(const AmbientSvpVk *,VkQueue,uint32_t,const VkImage *,uint32_t,
        const VkSemaphore *,VkSemaphore,uint64_t,float,AmbientSvpVkHeld **);
    int (*retire)(AmbientSvpVkHeld *,uint32_t);
    int (*retire_status)(AmbientSvpVkHeld *,uint32_t);
    int (*submit_cached)(const AmbientSvpVk *,VkQueue,uint32_t,const VkImage *,uint32_t,
        const VkSemaphore *,VkSemaphore,uint64_t,float,AmbientSvpVkHeld **,uint64_t);
    uint64_t generation;
    uint64_t source_ids[4];
    int (*set_source_ids)(const AmbientSvpVk *,const uint64_t (*)[4]);
    bool generation_exhausted;
    int (*submit_capture)(const AmbientSvpVk *,VkQueue,uint32_t,const VkImage *,uint32_t,
        const VkSemaphore *,VkSemaphore,uint64_t,float,const AmbientSvpHdrWindow *,const AmbientSvpHdrTrack *,
        const uint32_t (*)[3],uint32_t,AmbientSvpHdrPass *,uint64_t,AmbientSvpVkHeld **,uint64_t);
    int (*retire_capture)(AmbientSvpVkHeld *,uint32_t,AmbientSvpHdrPass *,uint64_t);
    int (*retire_capture_group)(AmbientSvpVkHeld *,uint32_t,AmbientSvpHdrPass *,uint64_t,uint64_t);
    uint64_t capture_end;
    bool capture_failed,device_lost,stalled;
    bool terminal_uncertain;
    int (*submit_stats)(const AmbientSvpVk *,VkQueue,uint32_t,const VkImage *,uint32_t,
        const VkSemaphore *,VkSemaphore,uint64_t,float,const AmbientSvpHdrWindow *,const AmbientSvpHdrTrack *,
        const uint32_t (*)[3],uint32_t,AmbientSvpHdrPass *,uint64_t,AmbientSvpVkHeld **,uint64_t);
    int (*collect_stats)(AmbientSvpVkHeld *,uint32_t,AmbientSvpHdrResult *,uint32_t (*)[4],
        uint32_t (*)[3],int32_t (*)[2],uint32_t,AmbientSvpHdrPass *,uint64_t);
    struct svp_placebo_pending pending[SVP_PLACEBO_PENDING];
    unsigned pending_count;
    VkSemaphore done;
    uint64_t value;
    int w,h;
    AmbientSvpQuality options;
};
#ifdef __ANDROID__
// One preparation per renderer module, never a texture/queue submission.
// Renderer teardown joins before destroying its borrowed Vulkan device.
struct svp_placebo_prepare {
    pthread_t thread;
    atomic_bool done,cancelled;
    VkInstance instance;
    VkPhysicalDevice physical;
    VkDevice device;
    PFN_vkGetInstanceProcAddr get_proc;
    int w,h;
    uint32_t family,flags;
    AmbientSvpQuality options;
    int (*prewarm)(const AmbientSvpVk *,uint32_t,uint32_t);
    AmbientSvpVk *result;
    AmbientSvpVk *(*create)(VkInstance,VkPhysicalDevice,VkDevice,PFN_vkGetInstanceProcAddr,
        uint32_t,uint32_t,uint32_t,const AmbientSvpQuality *);
    void (*destroy)(AmbientSvpVk *);
};
static atomic_bool svp_placebo_prepare_busy=ATOMIC_VAR_INIT(false);
static void *svp_placebo_prepare_worker(void *arg)
{
    struct svp_placebo_prepare *j=arg;
    // Best effort: compile below playback's normal scheduling priority.
    (void)setpriority(PRIO_PROCESS,0,5);
    // Do not start new driver work after the owner has discarded this key.
    // In-flight calls still finish normally before the borrowed device retires.
    if(!atomic_load_explicit(&j->cancelled,memory_order_acquire))
        j->result=j->create(j->instance,j->physical,j->device,j->get_proc,j->w,j->h,3,&j->options);
    if(j->result&&j->prewarm&&!atomic_load_explicit(&j->cancelled,memory_order_acquire))
        (void)j->prewarm(j->result,j->family,j->flags);
    // No images were submitted and no owner can claim before done. Retire
    // cancelled resources on this worker, not on the next playback frame.
    if(j->result&&atomic_load_explicit(&j->cancelled,memory_order_acquire)){
        j->destroy(j->result);j->result=NULL;
    }
    // Finished jobs may remain cached until the next eligible frame. Do
    // not let an idle renderer monopolize preparation for another player.
    atomic_store_explicit(&svp_placebo_prepare_busy,false,memory_order_release);
    atomic_store_explicit(&j->done,true,memory_order_release);
    return NULL;
}
static inline bool svp_placebo_prepare_finish(struct svp_placebo_quality *s,bool claim)
{
    struct svp_placebo_prepare *j=s->preparation;
    if(!j)return true;
    if(!claim)atomic_store_explicit(&j->cancelled,true,memory_order_release);
    // Do not free a job or its borrowed device if thread retirement failed.
    if(pthread_join(j->thread,NULL))return false;
    if(claim&&!atomic_load_explicit(&j->cancelled,memory_order_acquire))s->engine=j->result;
    else if(j->result)s->destroy(j->result);
    s->preparation=NULL;free(j);
    return true;
}
// 1 ready, 0 keep rendering originals, -1 failed for this key.
static inline int svp_placebo_prepare_engine(struct svp_placebo_quality *s,pl_vulkan vk,
    int w,int h,const AmbientSvpQuality *options,bool exact,bool metadata)
{
    bool same=s->w==w&&s->h==h&&!memcmp(&s->options,options,sizeof(*options));
    if(s->preparation){
        struct svp_placebo_prepare *j=s->preparation;
        bool claim=same&&j->instance==vk->instance&&j->physical==vk->phys_device&&
            j->device==vk->device&&j->family==vk->queue_compute.index&&
            !atomic_load_explicit(&j->cancelled,memory_order_acquire);
        if(!claim)atomic_store_explicit(&j->cancelled,true,memory_order_release);
        if(!exact&&!atomic_load_explicit(&j->done,memory_order_acquire))return 0;
        if(!svp_placebo_prepare_finish(s,claim))return -1;
        if(claim){
            s->prepare_failed=!s->engine;
            return s->engine?1:-1;
        }
        // A cancelled A→B→A preparation is not a failure of A. Start fresh.
        same=false;
    }
    if(same&&s->prepare_failed&&!exact)return -1;
    s->w=w;s->h=h;s->options=*options;s->prepare_failed=false;
    if(exact){
        s->engine=s->create(vk->instance,vk->phys_device,vk->device,vk->get_proc_addr,w,h,3,options);
        return s->engine?1:-1;
    }
    if(atomic_exchange_explicit(&svp_placebo_prepare_busy,true,memory_order_acq_rel))return 0;
    struct svp_placebo_prepare *j=calloc(1,sizeof(*j));
    if(!j)goto fail;
    j->instance=vk->instance;j->physical=vk->phys_device;j->device=vk->device;j->get_proc=vk->get_proc_addr;
    j->w=w;j->h=h;j->options=*options;j->create=s->create;j->destroy=s->destroy;
    j->prewarm=s->prewarm;j->family=vk->queue_compute.index;j->flags=2u|(metadata?1u:0u);
    atomic_init(&j->done,false);
    atomic_init(&j->cancelled,false);
    if(pthread_create(&j->thread,NULL,svp_placebo_prepare_worker,j)){free(j);goto fail;}
    s->preparation=j;return 0;
fail:
    atomic_store_explicit(&svp_placebo_prepare_busy,false,memory_order_release);
    s->prepare_failed=true;return -1;
}
#endif
// Retire native image views before a renderer-owned texture can be
// destroyed or recreated. No queue mutex is held during fence waits.
static inline void svp_placebo_remove_pending(pl_gpu gpu,struct svp_placebo_quality *s,unsigned i,bool consumed)
{
    struct svp_placebo_pending *p=&s->pending[i];
    for(unsigned j=0;j<p->count;j++)
        svp_placebo_hold_release(gpu,&s->hold_pool,&p->holds[j],consumed&&!s->device_lost);
    --s->pending_count;
    memmove(p,p+1,(s->pending_count-i)*sizeof(*p));
    s->pending[s->pending_count]=(struct svp_placebo_pending){0};
}
// The scene accumulator is CPU-only. Native GPU tickets never retain
// it; remove every borrowed pointer before closing an aborted scene.
static inline void svp_placebo_cancel_capture(struct svp_placebo_quality *s,AmbientSvpHdrPass *pass)
{
    for(unsigned i=0;i<s->pending_count;i++)if(s->pending[i].capture==pass){
        s->pending[i].capture=NULL;s->pending[i].capture_end=0;
    }
}
static inline void svp_placebo_discard_stats(struct svp_placebo_quality *s,uint64_t token)
{
    for(unsigned i=0;i<s->pending_count;i++)if(s->pending[i].stats_token==token)s->pending[i].stats_token=0;
}
static inline bool svp_placebo_collect_stats(pl_gpu gpu,struct svp_placebo_quality *s,uint64_t token,
    struct svp_placebo_hdr *hdr,AmbientSvpHdrPass *pass,uint64_t index)
{
    if(!token||!hdr||!s->collect_stats||s->device_lost||s->terminal_uncertain)return false;
    for(unsigned i=0;i<s->pending_count;i++){
        struct svp_placebo_pending *p=&s->pending[i];
        if(p->stats_token!=token)continue;
        if(p->index!=index)return false;
        int rc=s->collect_stats(p->job,s->retire_status?2:1,hdr->results,hdr->rects,hdr->ellipses,hdr->shifts,hdr->count,pass,index);
        if(rc==3)s->device_lost=true;
        if(rc==1||rc==2||rc==3)svp_placebo_remove_pending(gpu,s,i,rc!=3);
        else {p->stats_token=0;s->stalled=true;} // keep GPU ownership, abandon metadata
        return rc==1;
    }
    return false;
}
static inline bool svp_placebo_retire_one(pl_gpu gpu,struct svp_placebo_quality *s,unsigned i,unsigned wait)
{
    if(s->terminal_uncertain)return false;
    struct svp_placebo_pending *p=&s->pending[i];
    // A renderer-owned statistics result must survive automatic polling.
    // Destruction may explicitly discard it, but backpressure cannot.
    if(p->stats_token){if(wait!=1)return false;p->stats_token=0;}
    unsigned mode=wait==2&&!s->retire_status?0:wait;
    int rc=p->capture&&!s->capture_failed?(p->capture_end&&s->retire_capture_group?
        s->retire_capture_group(p->job,mode,p->capture,p->index,p->capture_end):s->retire_capture(p->job,mode,p->capture,p->index)):
        s->retire_status?s->retire_status(p->job,mode):s->retire(p->job,mode);
    if(rc!=1&&rc!=2&&rc!=3){if(wait==2)s->stalled=true;return false;}
    if(rc==3)s->device_lost=true;
    if(rc!=1&&p->capture)s->capture_failed=true;
    svp_placebo_remove_pending(gpu,s,i,rc!=3);
    return true;
}
// A texture can only be retired after the FIFO prefix ending at its last
// referencing ticket. Compute that prefix once; successful retirement removes
// exactly its first entry and never appends work. NULL means retire all.
static inline unsigned svp_placebo_retirement_prefix(const struct svp_placebo_quality *s,pl_tex texture)
{
    if(!texture)return s->pending_count;
    for(unsigned i=s->pending_count;i>0;i--)
        for(unsigned j=0;j<s->pending[i-1].count;j++)
            if(s->pending[i-1].textures[j]==texture)return i;
    return 0;
}
static inline bool svp_placebo_retire_prefix(pl_gpu gpu,struct svp_placebo_quality *s,pl_tex texture,unsigned wait)
{
    if(s->terminal_uncertain)return false;
    unsigned remaining=svp_placebo_retirement_prefix(s,texture);
    while(remaining){
        if(!svp_placebo_retire_one(gpu,s,0,wait))return false;
        --remaining;
    }
    return true;
}
// Live replacement and terminal retirement use a bounded fence wait.
static inline bool svp_placebo_quality_try_retire_texture(pl_gpu gpu,struct svp_placebo_quality *s,pl_tex texture)
{
    return svp_placebo_retire_prefix(gpu,s,texture,2);
}
// Queue eviction polls without waiting, preserving the same FIFO boundary.
static inline bool svp_placebo_quality_poll_texture(pl_gpu gpu,struct svp_placebo_quality *s,pl_tex texture)
{
    return svp_placebo_retire_prefix(gpu,s,texture,0);
}
static inline void svp_placebo_quality_source_changed(pl_gpu gpu,struct svp_placebo_quality *s,pl_tex texture)
{
    (void)gpu;(void)texture;
    // Content writes are ordered by the libplacebo timeline; only actual
    // allocation replacement must retire native image views.
    // Zero disables cache after theoretical generation wrap.
    if(s->generation_exhausted)return;
    if(s->generation!=UINT64_MAX)++s->generation;
    else{s->generation=0;s->generation_exhausted=true;}
}
static inline bool svp_placebo_quality_destroy(pl_gpu gpu,struct svp_placebo_quality *s)
{
    #ifdef __ANDROID__
    if(!svp_placebo_prepare_finish(s,false))return false;
    #endif
    for(unsigned i=0;i<s->pending_count;i++)s->pending[i].stats_token=0;
    if(!svp_placebo_quality_try_retire_texture(gpu,s,NULL))return false;
    // Renderer dependencies on the shared timeline may outlive native jobs.
    if(s->done){pl_gpu_finish(gpu);pl_vulkan_sem_destroy(gpu,&s->done);}
    svp_placebo_hold_clear(gpu,&s->hold_pool);
    if(s->engine)s->destroy(s->engine);
    if(s->lib)dlclose(s->lib);
    *s=(struct svp_placebo_quality){0};
    return true;
}
static inline bool svp_placebo_quality_target(pl_gpu gpu,struct svp_placebo_quality *s,pl_tex *tex,int w,int h,bool storage)
{
    if(!tex||w<=0||h<=0||s->device_lost||s->terminal_uncertain)return false;
    pl_fmt fmt=svp_placebo_owner_format(&s->owner,gpu,storage);
    if(!fmt)return false;
    if(*tex&&(*tex)->params.w==w&&(*tex)->params.h==h&&(*tex)->params.format==fmt&&
        (*tex)->params.sampleable&&(*tex)->params.renderable&&(!storage||(*tex)->params.storable))return true;
    if(*tex&&!svp_placebo_quality_try_retire_texture(gpu,s,*tex))return false;
    if(s->device_lost||s->terminal_uncertain)return false;
    return pl_tex_recreate(gpu,tex,pl_tex_params(.w=w,.h=h,.format=fmt,.sampleable=true,.renderable=true,.storable=storage));
}
static inline bool svp_placebo_quality_render_pass_ex(pl_gpu gpu,struct svp_placebo_quality *s,
    pl_tex a,pl_tex b,pl_tex previous,pl_tex next,pl_tex *out,float phase,const AmbientSvpQuality *options,struct svp_placebo_hdr *hdr,AmbientSvpHdrPass *pass,uint64_t index,bool capture,uint64_t *deferred_token)
{
    if(deferred_token)*deferred_token=0;
    if(s->terminal_uncertain||!svp_placebo_owner_bind(&s->owner,gpu))return false;
    // Do not pay a fresh blocking timeout for every output on a stuck
    // driver. Recover only after nonblocking polling proves retirement.
    if(s->stalled){
        while(s->pending_count&&svp_placebo_retire_one(gpu,s,0,0)){}
        if(s->pending_count)return false;
        s->stalled=false;
    }
    if(s->device_lost||!a||!b||!options||!out||(!pass&&a==b)||!isfinite(phase)||phase<0||phase>=1||(!pass&&phase==0)|| (a==b&&phase!=0)||
        a->params.w!=b->params.w||a->params.h!=b->params.h)return false;
    pl_vulkan vk=pl_vulkan_get(gpu);
    // hold_ex submits on GRAPHICS. Restrict to a common compute-capable
    // family to avoid relying on undocumented external ownership barriers.
    if(!vk||!vk->get_proc_addr||!vk->lock_queue||!vk->unlock_queue||!vk->queue_compute.count||
        !vk->queue_graphics.count||
#if defined(AMBIENT_SVP_VLC_OWNED_PL264)
#if PL_API_VER != 264
#error Revalidate the VLC owned queue contract before upgrading libplacebo
#endif
        // VLC creates its own device via pl_vulkan_create; v5.264.1
        // add_qinfo initializes VkDeviceQueueCreateInfo.flags to zero.
#else
        vk->queue_compute.flags||vk->queue_graphics.flags||
#endif
        vk->queue_compute.index!=vk->queue_graphics.index)return false;
    // Queue lookup is immutable within this renderer owner. Fail before
    // acquiring texture holds if the queue cannot be resolved.
    VkQueue queue=svp_placebo_owner_queue(&s->owner,gpu,vk);
    if(!queue)return false;
    uint32_t family=vk->queue_compute.index;
    if(!s->lib){
        s->lib=dlopen("libambientsvp.so",RTLD_NOW|RTLD_LOCAL);
        if(!s->lib)return false;
        s->create=dlsym(s->lib,"ambient_svp_vk_create_quality");
        s->destroy=dlsym(s->lib,"ambient_svp_vk_destroy");
        s->prewarm=dlsym(s->lib,"ambient_svp_vk_prewarm");
        s->render=dlsym(s->lib,"ambient_svp_vk_render_held");
        s->render_hdr=dlsym(s->lib,"ambient_svp_vk_render_held_hdr");
        s->render_pass=dlsym(s->lib,"ambient_svp_vk_render_held_pass");
        s->submit=dlsym(s->lib,"ambient_svp_vk_submit_held");
        s->retire=dlsym(s->lib,"ambient_svp_vk_retire_held");
        s->retire_status=dlsym(s->lib,"ambient_svp_vk_retire_held_status");
        s->submit_cached=dlsym(s->lib,"ambient_svp_vk_submit_held_cached");
        s->set_source_ids=dlsym(s->lib,"ambient_svp_vk_set_held_source_ids");
        s->submit_capture=dlsym(s->lib,"ambient_svp_vk_submit_held_capture");
        s->retire_capture=dlsym(s->lib,"ambient_svp_vk_retire_held_capture");
        s->retire_capture_group=dlsym(s->lib,"ambient_svp_vk_retire_held_capture_group");
        if(!s->retire_capture)s->submit_capture=NULL;
        s->submit_stats=dlsym(s->lib,"ambient_svp_vk_submit_held_stats");
        s->collect_stats=dlsym(s->lib,"ambient_svp_vk_collect_held_stats");
        if(!s->collect_stats||!s->retire)s->submit_stats=NULL;
        if(!s->retire){s->submit=NULL;s->submit_cached=NULL;s->submit_capture=NULL;}
        if(!s->create||!s->destroy||!s->render){dlclose(s->lib);s->lib=NULL;return false;}
    }
    // No synchronous renderer ABI fallback: native queue waits must not run
    // under libplacebo's live queue lock.
    if(!s->retire_status||!s->submit_cached)return false;
    if(hdr&&(!hdr->count||hdr->count>3))return false;
    if(pass&&!hdr)return false;
    if(capture&&(!pass||!s->submit_capture||!s->retire_capture||
        (s->capture_end&&!s->retire_capture_group)))return false;
    if(!capture&&hdr&&(!s->submit_stats||!s->collect_stats))return false;
    const int w=a->params.w,h=a->params.h;
    if(!s->engine||w!=s->w||h!=s->h||memcmp(&s->options,options,sizeof(*options))){
        // Incompatible quality/geometry must not consume old stats as
        // new output. Abandon them, then retire only with bounded waits.
        for(unsigned i=0;i<s->pending_count;i++)s->pending[i].stats_token=0;
        if(!svp_placebo_quality_try_retire_texture(gpu,s,NULL)||s->device_lost)return false;
        if(s->engine)s->destroy(s->engine);
        s->engine=NULL;
#ifdef __ANDROID__
        if(svp_placebo_prepare_engine(s,vk,w,h,options,s->exact_scene||pass||capture,hdr!=NULL)!=1)return false;
#else
        s->engine=s->create(vk->instance,vk->phys_device,vk->device,vk->get_proc_addr,w,h,3,options);
        if(!s->engine)return false;
        s->w=w;s->h=h;s->options=*options;
#endif
    }
    // Poll all existing jobs, then apply bounded backpressure outside
    // the queue lock. The legacy and metadata paths also share the budget.
    while(s->pending_count&&svp_placebo_retire_one(gpu,s,0,false)){}
    if(s->device_lost||(capture&&s->capture_failed))return false;
    if(s->pending_count==SVP_PLACEBO_PENDING&&!svp_placebo_retire_one(gpu,s,0,2))return false;
    if(s->device_lost||(capture&&s->capture_failed))return false;
    if(!s->done)s->done=pl_vulkan_sem_create(gpu,pl_vulkan_sem_params(.type=VK_SEMAPHORE_TYPE_TIMELINE));
    if(!s->done||s->value==UINT64_MAX||*out==a||*out==b||
        (previous&&*out==previous)||(next&&*out==next)||
        !svp_placebo_quality_target(gpu,s,out,w,h,true))return false;
    pl_tex tex[5]={a,b,*out,NULL,NULL};
    unsigned count=3;
    if(a==b){tex[1]=*out;count=2;}
    if(count==3&&previous&&next&&previous!=a&&previous!=b&&next!=a&&next!=b&&previous!=next&&
        previous->params.w==w&&previous->params.h==h&&next->params.w==w&&next->params.h==h){
        tex[2]=previous;tex[3]=next;tex[4]=*out;count=5;
    }
    VkImage images[5]={0};VkSemaphore holds[5]={0};
    for(unsigned i=0;i<count;i++){
        VkFormat format;VkImageUsageFlags usage;
        images[i]=pl_vulkan_unwrap(gpu,tex[i],&format,&usage);
        if(!images[i]||format!=VK_FORMAT_R16G16B16A16_SFLOAT||
            !(usage&(i==count-1?VK_IMAGE_USAGE_STORAGE_BIT:VK_IMAGE_USAGE_SAMPLED_BIT)))return false;
        for(unsigned j=0;j<i;j++)if(images[i]==images[j])return false;
    }
    unsigned held=0;bool ok=false,retired=false,waits_consumed=false;
    AmbientSvpVkHeld *job=NULL;
    bool split_stats=!capture&&hdr&&s->submit_stats;
    if(!svp_placebo_hold_batch(gpu,&s->hold_pool,holds,count))return false;
    for(unsigned i=0;i<count;i++){
        if(!pl_vulkan_hold_ex(gpu,pl_vulkan_hold_params(.tex=tex[i],
            .layout=VK_IMAGE_LAYOUT_GENERAL,.qf=VK_QUEUE_FAMILY_IGNORED,.semaphore={holds[i],0})))goto cleanup;
        held++;
    }
    vk->lock_queue(vk,family,0);
    if(s->set_source_ids)s->set_source_ids(s->engine,count==5?&s->source_ids:NULL);
    int rc=split_stats?s->submit_stats(s->engine,queue,family,images,count,holds,s->done,s->value+1,phase,
        hdr->windows,hdr->tracks,hdr->axes,hdr->count,pass,index,&job,s->generation):
        capture&&pass&&s->submit_capture?s->submit_capture(s->engine,queue,family,images,count,holds,s->done,s->value+1,phase,
        hdr->windows,hdr->tracks,hdr->axes,hdr->count,pass,index,&job,s->generation):
        s->submit_cached(s->engine,queue,family,images,count,holds,s->done,s->value+1,phase,&job,s->generation);
    // The ABI cannot prove whether submission happened. Retain all images,
    // semaphores and the device; neither player may attempt another GPU call.
    if(rc==-2){
        s->terminal_uncertain=true;
        struct svp_placebo_pending *p=&s->pending[s->pending_count++];
        p->job=job;p->count=held;
        memcpy(p->textures,tex,held*sizeof(*tex));
        memcpy(p->holds,holds,held*sizeof(*holds));
        vk->unlock_queue(vk,family,0);
        return false;
    }
    vk->unlock_queue(vk,family,0);
    if(rc==0||rc==1){s->value++;retired=true;ok=rc==0;}
    // Metadata belongs to this exact output, but collection no longer
    // holds the external Vulkan queue lock while waiting for the fence.
    if(split_stats&&job&&deferred_token&&ok){
        *deferred_token=s->value;
    }else if(split_stats&&job&&ok){
        int result=s->collect_stats(job,s->retire_status?2:1,hdr->results,hdr->rects,hdr->ellipses,hdr->shifts,hdr->count,pass,index);
        waits_consumed=result==1||result==2;
        if(result==1||result==2||result==3)job=NULL;
        // On timeout keep the ticket and its textures alive, and fall back
        // to the original source instead of presenting unmeasured HDR.
        if(result==3)s->device_lost=true;
        if(result<=0)s->stalled=true;
        ok=ok&&result==1;
    }
cleanup:
    // A queued timeline signal protects async jobs. On pre-submit
    // failure retire libplacebo's hold signals before releasing textures.
    if(!retired)pl_gpu_finish(gpu);
    for(unsigned i=0;i<held;i++)
        pl_vulkan_release_ex(gpu,pl_vulkan_release_params(.tex=tex[i],.layout=VK_IMAGE_LAYOUT_GENERAL,
            .qf=VK_QUEUE_FAMILY_IGNORED,.semaphore={retired?s->done:VK_NULL_HANDLE,retired?s->value:0}));
    if(job){
        struct svp_placebo_pending *p=&s->pending[s->pending_count++];
        p->job=job;p->count=count;p->capture=capture&&ok?pass:NULL;p->index=index;
        if(capture&&!ok)s->capture_failed=true;
        p->capture_end=capture?s->capture_end:0;
        p->stats_token=deferred_token?*deferred_token:0;
        memcpy(p->textures,tex,count*sizeof(*tex));
        memcpy(p->holds,holds,count*sizeof(*holds));
    }else{
        for(unsigned i=0;i<count;i++)
            svp_placebo_hold_release(gpu,&s->hold_pool,&holds[i],waits_consumed&&!s->device_lost);
    }
    return ok;
}
static inline bool svp_placebo_quality_render_pass(pl_gpu gpu,struct svp_placebo_quality *s,
    pl_tex a,pl_tex b,pl_tex previous,pl_tex next,pl_tex *out,float phase,const AmbientSvpQuality *options,struct svp_placebo_hdr *hdr,AmbientSvpHdrPass *pass,uint64_t index,bool capture)
{
    return svp_placebo_quality_render_pass_ex(gpu,s,a,b,previous,next,out,phase,options,hdr,pass,index,capture,NULL);
}
static inline bool svp_placebo_quality_render_hdr(pl_gpu gpu,struct svp_placebo_quality *s,
    pl_tex a,pl_tex b,pl_tex previous,pl_tex next,pl_tex *out,float phase,const AmbientSvpQuality *options,struct svp_placebo_hdr *hdr)
{
    return svp_placebo_quality_render_pass(gpu,s,a,b,previous,next,out,phase,options,hdr,NULL,0,false);
}
static inline bool svp_placebo_quality_render(pl_gpu gpu,struct svp_placebo_quality *s,
    pl_tex a,pl_tex b,pl_tex previous,pl_tex next,pl_tex *out,float phase,const AmbientSvpQuality *options)
{
    return svp_placebo_quality_render_hdr(gpu,s,a,b,previous,next,out,phase,options,NULL);
}
#endif
