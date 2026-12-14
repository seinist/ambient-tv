/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Included at the end of the pinned MPV Vulkan hwdec implementation.
 * Explicit interop "mediacodec-svp-vulkan" supplies the actual decoder
 * Surface and translates decoded AVMediaCodecBuffer frames to AVVkFrame
 * before the video-filter graph. The existing Vulkan mapper presents
 * those output frames using FFmpeg timeline semaphores.
 */
#ifndef SVP_MPV_MEDIACODEC_H
#define SVP_MPV_MEDIACODEC_H
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <math.h>
#include <libavcodec/avcodec.h>
#include <libavcodec/mediacodec.h>
#include <libavutil/hwcontext_mediacodec.h>
#include <libavutil/pixdesc.h>
#include <libavutil/hdr_dynamic_metadata.h>
#include <libavutil/dovi_meta.h>
#include <libavutil/opt.h>
#include <libavutil/mathematics.h>
#include <libavutil/time.h>
#include "misc/jni.h"
#include "ambientsvp_android_vulkan.h"
#include "svp_mpv_hdr_metadata.h"
#include "svp_ahb_field_reference.h"
#include "svp_avframe_reuse.h"
#include "svp_mc_frame_storage.h"
#include "svp_vk_job_views.h"
#include "svp_vk_pool_views.h"
#include "svp_mc_acquire_match.h"
#include "svp_mc_submit_retry.h"
#include "svp_mc_weave_key.h"
#include <libavutil/sha.h>
#include <libavfilter/avfilter.h>
#include <libavfilter/buffersrc.h>
#include <libavfilter/buffersink.h>
#include <errno.h>

#define MC_SLOTS 4
struct svp_mc_job {
    AmbientSvpAhbJob *job;
    SvpMcFrameStorage storage;
    SvpVkViewLease view,uv_view;
};
struct svp_mc_state {
    void *lib;
    AmbientSvpMediaReader *reader;
    AmbientSvpAhbImporter *importer;
    AVBufferRef *vkref,*frames;
    AVHWDeviceContext *avdev;
    AVVulkanDeviceContext *vkdev;
    VkQueue queue;
    uint32_t family;
    unsigned width,height;
    bool high_depth,allow_uhd,raw_planes,require_hdr10plus,require_dovi,enhancement,split_track;
    /* "mediacodec-svp-half-vulkan": RGB pictures at half width/height (2x2 averaged in the
     * conversion), for SVP on GPUs too slow for full-size motion search and synthesis. */
    bool half_output;
    bool transport_reported,certified_fields,half_field_audit;
    const char *last_reject; // diagnostics: last logged import rejection reason
    // Diagnostics: per-stage wall time of successful imports, logged every 240 frames.
    struct { unsigned frames; int64_t slot_us,acquire_us,submit_us,total_us,max_total_us,max_acquire_us;
        int64_t frame_lock_us,queue_lock_us,max_queue_lock_us,locked_work_us; unsigned empty; } timing;
    /* The importer takes the queue lock only around vkQueueSubmit (newer native library).
     * Otherwise the whole import runs under it and stalls libplacebo's submit/present. */
    bool importer_locks_queue;
    int64_t queue_locked_at;
    struct svp_field_reference *field_reference;
    AVFilterGraph *weave_graph;
    AVFilterContext *weave_src,*weave_sink;
    bool weave_pending;
    int64_t weave_pts;
    SvpMcWeaveKey weave_key;
    jobject surface;
    JavaVM *vm;
    AmbientSvpMediaReader *(*reader_create)(uint32_t,uint32_t);
    void (*reader_destroy)(AmbientSvpMediaReader *);
    jobject (*reader_surface)(const AmbientSvpMediaReader *,JNIEnv *);
    int (*acquire)(const AmbientSvpMediaReader *,AmbientSvpMediaFrame **);
    int (*frame_info)(const AmbientSvpMediaFrame *,AmbientSvpMediaInfo *);
    void (*discard)(AmbientSvpMediaFrame *);
    AmbientSvpAhbImporter *(*importer_create)(VkInstance,VkPhysicalDevice,VkDevice,
        PFN_vkGetInstanceProcAddr,VkQueue,uint32_t,const char *const *,uint32_t,uint32_t);
    void (*importer_destroy)(AmbientSvpAhbImporter *);
    int (*submit)(const AmbientSvpAhbImporter *,AmbientSvpMediaFrame **,uint32_t,
        const AmbientSvpAhbDestination *,AmbientSvpAhbJob **);
    int (*release)(AmbientSvpAhbJob *,VkFence);
    int (*submit_format)(const AmbientSvpAhbImporter *,AmbientSvpMediaFrame **,uint32_t,
        const AmbientSvpAhbDestination *,AmbientSvpAhbJob **);
    // Optional: SDR import with the stream's matrix/range/siting instead of the driver's suggestion.
    int (*submit_colour)(const AmbientSvpAhbImporter *,AmbientSvpMediaFrame **,uint32_t,uint32_t,uint32_t,uint32_t,
        const AmbientSvpAhbDestination *,AmbientSvpAhbJob **);
    int (*submit_planes)(const AmbientSvpAhbImporter *,AmbientSvpMediaFrame **,uint32_t,uint32_t,
        const AmbientSvpAhbDestination *,const AmbientSvpAhbDestination *,AmbientSvpAhbJob **);
    PFN_vkCreateImageView create_view;
    PFN_vkDestroyImageView destroy_view;
    // Reusable output header, not an extra GPU frame or decoder picture.
    AVFrame *out_scratch;
    SvpVkPoolView pool_view_storage[SVP_VK_POOL_VIEWS];
    SvpVkPoolViews pool_views;
    struct svp_mc_job jobs[MC_SLOTS];
};
struct svp_mc_driver {
    // Must stay first: reuse the existing MPV Vulkan device/mapper.
    struct vulkan_hw_priv vk;
    struct mp_hwdec_ctx mc;
};

static unsigned svp_mc_reap(struct svp_mc_state *s,unsigned *retired)
{
    unsigned n=0,done=0;
    for (unsigned i=0;i<MC_SLOTS;i++) {
        struct svp_mc_job *j=&s->jobs[i];
        if (!j->job) continue;
        if (s->release(j->job,VK_NULL_HANDLE)==1) {
            svp_vk_pool_view_release(s->vkdev->act_dev,s->destroy_view,&j->view);
            svp_vk_pool_view_release(s->vkdev->act_dev,s->destroy_view,&j->uv_view);
            // Only confirmed retirement allows dropping the retained image reference.
            svp_mc_frame_storage_release(&j->storage);
            j->job=NULL;
            done++;
        } else n++;
    }
    if(retired) *retired=done;
    return n;
}
static bool svp_mc_backpressure(void *context)
{
    unsigned retired=0;
    svp_mc_reap(context,&retired);
    return retired!=0;
}
static void svp_mc_sleep(void)
{
    struct timespec delay={.tv_nsec=1000000};
    nanosleep(&delay,NULL);
}
/* Keep the exact decoder image lease through transient importer admission
 * failures. Each attempt snapshots and publishes FFmpeg state under its
 * frame lock; no retirement poll or sleep runs under either Vulkan lock. */
struct svp_mc_submit_context {
    struct svp_mc_state *s;
    AVHWFramesContext *fc;
    AVVulkanFramesContext *v;
    AVVkFrame *vkf;
    VkImageView view,uv_view;
    AmbientSvpMediaFrame **frame;
    AmbientSvpAhbJob **job;
    unsigned depth,siting;
    bool high,full_range;
    // Stream colour for submit_colour (0 = driver's suggestion).
    uint32_t matrix,range,chroma;
};
/* Registered with the importer: same FFmpeg queue lock, same timing fields. */
static void svp_mc_queue_lock(void *opaque)
{
    struct svp_mc_state *s=opaque;
    const int64_t t0=av_gettime_relative();
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
    s->vkdev->lock_queue(s->avdev,s->family,0);
#pragma GCC diagnostic pop
    s->queue_locked_at=av_gettime_relative();
    const int64_t wait=s->queue_locked_at-t0;
    s->timing.queue_lock_us+=wait;
    if(wait>s->timing.max_queue_lock_us)s->timing.max_queue_lock_us=wait;
}
static void svp_mc_queue_unlock(void *opaque)
{
    struct svp_mc_state *s=opaque;
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
    s->vkdev->unlock_queue(s->avdev,s->family,0);
#pragma GCC diagnostic pop
    s->timing.locked_work_us+=av_gettime_relative()-s->queue_locked_at;
}
static int svp_mc_submit_attempt(void *opaque)
{
    struct svp_mc_submit_context *c=opaque;
    struct svp_mc_state *s=c->s;
    AVVkFrame *vkf=c->vkf;
    const int64_t t_lock0=av_gettime_relative();
    c->v->lock_frame(c->fc,vkf);
    const int64_t t_frame_locked=av_gettime_relative();
    AmbientSvpAhbDestination dest={vkf->img[0],c->view,vkf->sem[0],vkf->sem_value[0],vkf->layout[0],
        vkf->queue_family[0],s->width,s->height};
    s->timing.frame_lock_us+=t_frame_locked-t_lock0;
    const bool whole=!s->importer_locks_queue;
    int64_t t_queue_locked=0;
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
    if (whole) {
        s->vkdev->lock_queue(s->avdev,s->family,0);
        t_queue_locked=av_gettime_relative();
        s->timing.queue_lock_us+=t_queue_locked-t_frame_locked;
        if(t_queue_locked-t_frame_locked>s->timing.max_queue_lock_us)s->timing.max_queue_lock_us=t_queue_locked-t_frame_locked;
    }
    int rc;
    if (s->raw_planes) {
        AmbientSvpAhbDestination uv={vkf->img[1],c->uv_view,vkf->sem[1],vkf->sem_value[1],vkf->layout[1],
            vkf->queue_family[1],s->width/2,s->height/2};
        rc=s->submit_planes(s->importer,c->frame,c->depth,c->siting,&dest,&uv,c->job);
    } else if (c->high) rc=s->submit_format(s->importer,c->frame,c->full_range?6:4,&dest,c->job);
    else if (s->submit_colour) rc=s->submit_colour(s->importer,c->frame,1,c->matrix,c->range,c->chroma,&dest,c->job);
    else rc=s->submit(s->importer,c->frame,1,&dest,c->job);
    if (whole) {
        s->vkdev->unlock_queue(s->avdev,s->family,0);
        s->timing.locked_work_us+=av_gettime_relative()-t_queue_locked;
    }
#pragma GCC diagnostic pop
    if (!rc) {
        vkf->layout[0]=VK_IMAGE_LAYOUT_GENERAL;
        vkf->access[0]=VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT;
        vkf->sem_value[0]++;
        if (s->raw_planes) {
            vkf->layout[1]=VK_IMAGE_LAYOUT_GENERAL;
            vkf->access[1]=VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT;
            vkf->sem_value[1]++;
        }
    }
    c->v->unlock_frame(c->fc,vkf);
    return rc;
}
static bool svp_mc_submit_reap(void *opaque)
{
    struct svp_mc_submit_context *c=opaque;
    return svp_mc_backpressure(c->s);
}
static void svp_mc_submit_wait(void *opaque)
{
    (void)opaque;
    svp_mc_sleep();
}
static void svp_mc_device_free(AVHWDeviceContext *ctx);
static void svp_mc_weave_reset(struct svp_mc_state *s)
{
    avfilter_graph_free(&s->weave_graph);
    s->weave_src=s->weave_sink=NULL;s->weave_pending=false;
    s->weave_pts=AV_NOPTS_VALUE;s->weave_key=(SvpMcWeaveKey){0};
}
void mp_svp_mediacodec_weave_reset(AVBufferRef *device);
void mp_svp_mediacodec_weave_reset(AVBufferRef *device)
{
    if(!device || !device->data)return;
    AVHWDeviceContext *mc=(void*)device->data;
    if(mc->type==AV_HWDEVICE_TYPE_MEDIACODEC && mc->free==svp_mc_device_free)
        svp_mc_weave_reset(mc->user_opaque);
}
// EOF must not silently discard a pending separately coded field. Flush
// retains its existing intentional seek/discontinuity semantics.
bool mp_svp_mediacodec_weave_incomplete(AVBufferRef *device);
bool mp_svp_mediacodec_weave_incomplete(AVBufferRef *device)
{
    if(!device || !device->data)return false;
    AVHWDeviceContext *mc=(void*)device->data;
    if(mc->type!=AV_HWDEVICE_TYPE_MEDIACODEC || mc->free!=svp_mc_device_free)return false;
    struct svp_mc_state *s=mc->user_opaque;
    if(!s || !s->weave_pending)return false;
    svp_mc_weave_reset(s);
    return true;
}
static void svp_mc_drop_pool(struct svp_mc_state *s)
{
    if(!s->frames) return;
    // The pinned FFmpeg internal AVBufferPool owns every allocated image
    // until its destruction. Busy entries survive only with job frame refs;
    // destroy idle views BEFORE releasing the pool, even on failed reconfigure.
    svp_vk_pool_views_invalidate(&s->pool_views,s->vkdev->act_dev,s->destroy_view);
    av_buffer_unref(&s->frames);
}
static void svp_mc_free_state(struct svp_mc_state *s)
{
    if (!s) return;
    svp_mc_weave_reset(s);
    if (s->importer) {
        for (int i=0;i<3000 && svp_mc_reap(s,NULL);i++) svp_mc_sleep();
        if (svp_mc_reap(s,NULL)) {
            // Keep the entire device/frame/reader/library graph alive on a
            // stuck driver; never free native resources still in flight.
            return;
        }
        s->importer_destroy(s->importer);
    }
    // The stuck-job early return above deliberately keeps all frame refs alive.
    for (unsigned i=0;i<MC_SLOTS;i++) svp_mc_frame_storage_release(&s->jobs[i].storage);
    av_frame_free(&s->out_scratch);
    svp_mc_drop_pool(s);
    if (s->surface && s->vm) {
        JNIEnv *env=NULL;
        bool detach=false;
        if ((*s->vm)->GetEnv(s->vm,(void **)&env,JNI_VERSION_1_6)==JNI_EDETACHED) {
            if ((*s->vm)->AttachCurrentThread(s->vm,&env,NULL)==JNI_OK) detach=true;
        }
        if (env) (*env)->DeleteGlobalRef(env,s->surface);
        if (detach) (*s->vm)->DetachCurrentThread(s->vm);
    }
    if (s->reader) s->reader_destroy(s->reader);
    av_buffer_unref(&s->vkref);
    if (s->lib) dlclose(s->lib);
    free(s->field_reference);
    free(s);
}
static void svp_mc_device_free(AVHWDeviceContext *ctx)
{
    svp_mc_free_state(ctx->user_opaque);
}

/* MPV may retry the same AVOptions with a different hwdec after a failed
 * import. Never enable bitstream stripping on an unrelated decoder. */
int mp_svp_mediacodec_guard_options(AVBufferRef *device,AVCodecContext *avctx);
int mp_svp_mediacodec_guard_options(AVBufferRef *device,AVCodecContext *avctx)
{
    struct svp_mc_state *s=NULL;
    if(device && device->data){
        AVHWDeviceContext *mc=(AVHWDeviceContext *)device->data;
        if(mc->type==AV_HWDEVICE_TYPE_MEDIACODEC && mc->free==svp_mc_device_free)
            s=mc->user_opaque;
    }
    const char *names[]={"ambient_raw_dovi","ambient_raw_hdrplus"};
    bool required[]={s && s->require_dovi,s && s->require_hdr10plus};
    for(unsigned i=0;i<2;i++){
        int64_t value=0;
        if(!avctx->priv_data || av_opt_get_int(avctx->priv_data,names[i],0,&value)<0){
            if(required[i])return -1;
            continue;
        }
        if(required[i]){
            if(value!=1 || (avctx->codec_id!=AV_CODEC_ID_HEVC && !(i==0 && avctx->codec_id==AV_CODEC_ID_AV1)))return -1;
        }else if(value && av_opt_set_int(avctx->priv_data,names[i],0,0)<0){
            return -1;
        }
    }
    // EL never consumes the BL's RPU options. A separate raw-EL mode
    // provides the coded format from its own SPS, not the BL metadata.
    int64_t el=0;
    if(avctx->priv_data && av_opt_get_int(avctx->priv_data,"ambient_raw_el",0,&el)>=0){
        int desired=s && s->enhancement;
        if(desired && avctx->codec_id!=AV_CODEC_ID_HEVC)return -1;
        if(el!=desired && av_opt_set_int(avctx->priv_data,"ambient_raw_el",desired,0)<0)return -1;
    }else if(s && s->enhancement)return -1;
    int64_t split=0;
    if(avctx->priv_data && av_opt_get_int(avctx->priv_data,"ambient_raw_split",0,&split)>=0){
        int desired=s && s->split_track;
        if(desired && avctx->codec_id!=AV_CODEC_ID_HEVC)return -1;
        if(split!=desired && av_opt_set_int(avctx->priv_data,"ambient_raw_split",desired,0)<0)return -1;
    }else if(s && s->split_track)return -1;
    // The guard runs before opening/reopening the decoder. A filter graph
    // must not retain surfaces from a previous decoder configuration.
    if(s){svp_mc_weave_reset(s);s->certified_fields=false;s->half_field_audit=false;}
    int64_t woven=0;
    if(avctx->priv_data && av_opt_get_int(avctx->priv_data,"ambient_woven_fields",0,&woven)>=0 && woven){
        if(!s || (avctx->codec_id!=AV_CODEC_ID_MPEG2VIDEO && avctx->codec_id!=AV_CODEC_ID_H264 && avctx->codec_id!=AV_CODEC_ID_HEVC)){
            if(av_opt_set_int(avctx->priv_data,"ambient_woven_fields",0,0)<0)return -1;
        }else{
            if(!s->raw_planes || s->require_dovi || s->require_hdr10plus || s->enhancement)return -1;
            s->certified_fields=true; // FFmpeg verifies actual codec and firmware at init/output.
            s->half_field_audit=woven==2;
        }
    }
    uint8_t *path=NULL;
    if(s && s->field_reference){free(s->field_reference);s->field_reference=NULL;svp_mc_drop_pool(s);}
    if(avctx->priv_data && av_opt_get(avctx->priv_data,"ambient_field_reference",0,&path)>=0){
        if(path && *path){
            if(!s){
                // The normal decoder fallback must not retain an audit-only option.
                int rc=av_opt_set(avctx->priv_data,"ambient_field_reference",NULL,0);
                av_free(path);return rc<0?-1:0;
            }
            if(!s->raw_planes || s->require_dovi || s->require_hdr10plus || s->enhancement || (s->certified_fields && !s->half_field_audit)){
                av_free(path);return -1;
            }
            svp_mc_drop_pool(s);
            FILE *f=fopen((const char*)path,"rb");
            s->field_reference=svp_field_reference_read(f);
            if(f)fclose(f);
            if(!s->field_reference){av_free(path);return -1;}
            if(s->half_field_audit && av_opt_set_int(avctx->priv_data,"ambient_woven_audit_height",s->field_reference->height,0)<0){av_free(path);return -1;}
        }
        av_free(path);
    }
    if(s && s->half_field_audit && !s->field_reference)return -1;
    return 0;
}

static bool svp_mc_features(const AVVulkanDeviceContext *v)
{
    bool ycbcr=false,timeline=false;
    for (const VkBaseInStructure *p=v->device_features.pNext;p;p=p->pNext) {
        switch (p->sType) {
        case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES:
            ycbcr|=((const VkPhysicalDeviceVulkan11Features *)p)->samplerYcbcrConversion;break;
        case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SAMPLER_YCBCR_CONVERSION_FEATURES:
            ycbcr|=((const VkPhysicalDeviceSamplerYcbcrConversionFeatures *)p)->samplerYcbcrConversion;break;
        case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES:
            timeline|=((const VkPhysicalDeviceVulkan12Features *)p)->timelineSemaphore;break;
        case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_TIMELINE_SEMAPHORE_FEATURES:
            timeline|=((const VkPhysicalDeviceTimelineSemaphoreFeatures *)p)->timelineSemaphore;break;
        default: break;
        }
    }
    return ycbcr&&timeline;
}

static AVBufferRef *svp_mc_create_device(AVBufferRef *vkref,JNIEnv *env,bool planes,bool dovi,bool hdrplus,bool enhancement)
{
    struct svp_mc_state *s=calloc(1,sizeof(*s));
    if (!s) return NULL;
    s->pool_views=(SvpVkPoolViews){.entries=s->pool_view_storage,.capacity=SVP_VK_POOL_VIEWS};
    s->require_hdr10plus=hdrplus;s->require_dovi=dovi;s->raw_planes=planes;s->enhancement=enhancement;
    s->lib=dlopen("libambientsvp.so",RTLD_NOW|RTLD_LOCAL);
    if (!s->lib) goto fail;
#define LOAD(member,symbol) s->member=dlsym(s->lib,"ambient_svp_" #symbol); if(!s->member) goto fail
    LOAD(reader_create,mediacodec_reader_create); LOAD(reader_destroy,mediacodec_reader_destroy);
    LOAD(reader_surface,mediacodec_reader_surface); LOAD(acquire,mediacodec_acquire);
    LOAD(frame_info,mediacodec_frame_info); LOAD(discard,mediacodec_frame_discard);
    LOAD(importer_create,ahb_importer_create); LOAD(importer_destroy,ahb_importer_destroy);
    LOAD(submit,ahb_submit_into); LOAD(release,ahb_release);
#undef LOAD
    s->vkref=av_buffer_ref(vkref);
    if (!s->vkref) goto fail;
    s->avdev=(AVHWDeviceContext *)s->vkref->data;
    s->vkdev=s->avdev->hwctx;
    if (!s->vkdev || !svp_mc_features(s->vkdev) ||
        (s->raw_planes && !s->vkdev->device_features.features.shaderStorageImageExtendedFormats) ||
        (s->vkdev->queue_flags&VK_DEVICE_QUEUE_CREATE_PROTECTED_BIT)) goto fail;
    bool found=false;
    for (int i=0;i<s->vkdev->nb_qf && i<64;i++) {
        AVVulkanDeviceQueueFamily q=s->vkdev->qf[i];
        if (q.idx>=0 && q.num>0 && (q.flags&VK_QUEUE_COMPUTE_BIT)) {
            s->family=q.idx;found=true;break;
        }
    }
    if (!found) goto fail;
    PFN_vkGetDeviceProcAddr get=(PFN_vkGetDeviceProcAddr)s->vkdev->get_proc_addr(s->vkdev->inst,"vkGetDeviceProcAddr");
    if (!get) goto fail;
    PFN_vkGetDeviceQueue2 get_queue=(PFN_vkGetDeviceQueue2)get(s->vkdev->act_dev,"vkGetDeviceQueue2");
    s->create_view=(PFN_vkCreateImageView)get(s->vkdev->act_dev,"vkCreateImageView");
    s->destroy_view=(PFN_vkDestroyImageView)get(s->vkdev->act_dev,"vkDestroyImageView");
    if (!get_queue || !s->create_view || !s->destroy_view) goto fail;
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
    if (!s->vkdev->lock_queue || !s->vkdev->unlock_queue) goto fail;
#pragma GCC diagnostic pop
    VkDeviceQueueInfo2 qi={.sType=VK_STRUCTURE_TYPE_DEVICE_QUEUE_INFO_2,.flags=s->vkdev->queue_flags,
        .queueFamilyIndex=s->family,.queueIndex=0};
    get_queue(s->vkdev->act_dev,&qi,&s->queue);
    s->importer=s->importer_create(s->vkdev->inst,s->vkdev->phys_dev,s->vkdev->act_dev,
        s->vkdev->get_proc_addr,s->queue,s->family,s->vkdev->enabled_dev_extensions,
        s->vkdev->nb_enabled_dev_extensions,1);
    if (!s->importer) goto fail;
    {
        int (*set_queue_lock)(AmbientSvpAhbImporter *,void *,void (*)(void *),void (*)(void *))=
            dlsym(s->lib,"ambient_svp_ahb_importer_set_queue_lock");
        s->importer_locks_queue=set_queue_lock &&
            set_queue_lock(s->importer,s,svp_mc_queue_lock,svp_mc_queue_unlock)==0;
    }
    // PRIVATE reader dimensions are placeholders until MediaCodec connects.
    AmbientSvpMediaReader *(*create_format)(uint32_t,uint32_t,uint32_t)=
        dlsym(s->lib,"ambient_svp_mediacodec_reader_create_format");
    s->submit_colour=dlsym(s->lib,"ambient_svp_ahb_submit_into_colour");
    s->submit_format=dlsym(s->lib,"ambient_svp_ahb_submit_into_format");
    if (!create_format || !s->submit_format) s->submit_format=NULL;
    if (s->submit_format) {
        // Mode 2 is the general UHD import route; older native libraries
        // reject it and retain their original HD-only transport.
        s->reader=create_format(64,64,2);
        s->allow_uhd=s->reader!=NULL;
        if (!s->reader) s->reader=create_format(64,64,1);
    }
    if (!s->reader) {
        s->submit_format=NULL;
        s->reader=s->reader_create(64,64);
    }
    if (!s->reader) goto fail;
    if (s->raw_planes) {
        s->submit_planes=dlsym(s->lib,"ambient_svp_ahb_submit_planes");
        if (!s->submit_planes || !s->allow_uhd) goto fail;
    }
    if (!env || (*env)->GetJavaVM(env,&s->vm)!=JNI_OK) goto fail;
    jobject local=s->reader_surface(s->reader,env);
    if (!local) goto fail;
    s->surface=(*env)->NewGlobalRef(env,local);
    (*env)->DeleteLocalRef(env,local);
    if (!s->surface) goto fail;
    AVBufferRef *ref=av_hwdevice_ctx_alloc(AV_HWDEVICE_TYPE_MEDIACODEC);
    if (!ref) goto fail;
    AVHWDeviceContext *mc=(AVHWDeviceContext *)ref->data;
    ((AVMediaCodecDeviceContext *)mc->hwctx)->surface=s->surface;
    mc->user_opaque=s;mc->free=svp_mc_device_free;
    if (av_hwdevice_ctx_init(ref)<0) {
        av_buffer_unref(&ref);return NULL; // free callback owns s
    }
    return ref;
fail:
    svp_mc_free_state(s);return NULL;
}

/* The VO registers a template device. Each Dolby decoder gets its own
 * MediaCodec surface and importer, including the dependent EL decoder.
 * The Vulkan device and its queue lock remain shared, not the AImageReader.
 */
AVBufferRef *mp_svp_mediacodec_decoder_device(AVBufferRef *device,bool enhancement,bool split);
AVBufferRef *mp_svp_mediacodec_decoder_device(AVBufferRef *device,bool enhancement,bool split)
{
    if(!device || !device->data)return NULL;
    AVHWDeviceContext *mc=(AVHWDeviceContext *)device->data;
    if(mc->type!=AV_HWDEVICE_TYPE_MEDIACODEC || mc->free!=svp_mc_device_free)
        return av_buffer_ref(device);
    struct svp_mc_state *s=mc->user_opaque;
    if(!s->require_dovi)return av_buffer_ref(device);
    JNIEnv *env=NULL;bool detach=false;
    if(!s->vm)return NULL;
    jint rc=(*s->vm)->GetEnv(s->vm,(void **)&env,JNI_VERSION_1_6);
    if(rc==JNI_EDETACHED){
        if((*s->vm)->AttachCurrentThread(s->vm,&env,NULL)!=JNI_OK)return NULL;
        detach=true;
    }else if(rc!=JNI_OK)return NULL;
    AVBufferRef *ref=svp_mc_create_device(s->vkref,env,true,!enhancement,false,enhancement);
    if(ref){
        AVHWDeviceContext *created=(AVHWDeviceContext *)ref->data;
        ((struct svp_mc_state *)created->user_opaque)->split_track=split;
    }
    if(detach)(*s->vm)->DetachCurrentThread(s->vm);
    return ref;
}

static int svp_mc_init(struct ra_hwdec *hw)
{
    struct svp_mc_driver *p=hw->priv;
    if (!ra_vk_ctx_get(hw->ra_ctx) || vulkan_init(hw)<0 || !p->vk.hwctx.av_device_ref)
        return -1;
    bool hdrplus=strcmp(hw->driver->name,"mediacodec-hdr10plus-vulkan")==0;
    bool dovi=strcmp(hw->driver->name,"mediacodec-dovi-vulkan")==0;
    bool planes=dovi || hdrplus || strcmp(hw->driver->name,"mediacodec-planes-vulkan")==0;
    AVBufferRef *ref=svp_mc_create_device(p->vk.hwctx.av_device_ref,MP_JNI_GET_ENV(hw),planes,dovi,hdrplus,false);
    if(!ref)return -1;
    if(strcmp(hw->driver->name,"mediacodec-svp-half-vulkan")==0)
        ((struct svp_mc_state *)((AVHWDeviceContext *)ref->data)->user_opaque)->half_output=true;
    p->mc=(struct mp_hwdec_ctx){.driver_name=hw->driver->name,.av_device_ref=ref,
        .hw_imgfmt=IMGFMT_MEDIACODEC};
    hwdec_devices_add(hw->devs,&p->mc);
    MP_INFO(hw,"SVP Vulkan MediaCodec Surface selected\n");
    return 0;
}
static void svp_mc_uninit(struct ra_hwdec *hw)
{
    struct svp_mc_driver *p=hw->priv;
    hwdec_devices_remove(hw->devs,&p->mc);
    av_buffer_unref(&p->mc.av_device_ref);
    vulkan_uninit(hw);
}
static bool svp_mc_pool(struct svp_mc_state *s,unsigned w,unsigned h,bool high)
{
    if (s->frames && s->width==w && s->height==h && s->high_depth==high) return true;
    // The buffersrc pins the previous frame pool. Recreate it before
    // accepting a new pool; a change inside a pair is invalid.
    bool incomplete=s->weave_pending;
    svp_mc_weave_reset(s);
    if(incomplete)return false;
    AVBufferRef *ref=av_hwframe_ctx_alloc(s->vkref);
    if (!ref) return false;
    AVHWFramesContext *fc=(AVHWFramesContext *)ref->data;
    fc->format=AV_PIX_FMT_VULKAN;
    fc->sw_format=s->raw_planes?(high?AV_PIX_FMT_P010:AV_PIX_FMT_NV12):(high?AV_PIX_FMT_RGBAF16:AV_PIX_FMT_RGBA);
    fc->width=w;fc->height=h;
    AVVulkanFramesContext *v=fc->hwctx;
    v->usage=VK_IMAGE_USAGE_STORAGE_BIT|VK_IMAGE_USAGE_SAMPLED_BIT;
    if(s->field_reference)v->usage|=VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    v->flags=AV_VK_FRAME_FLAG_DISABLE_MULTIPLANE;v->nb_layers=1;
    if (av_hwframe_ctx_init(ref)<0 || !v->lock_frame || !v->unlock_frame) {
        av_buffer_unref(&ref);return false;
    }
    svp_mc_drop_pool(s);
    s->frames=ref;s->width=w;s->height=h;s->high_depth=high;s->transport_reported=false;
    return true;
}

/* Only a validated HDR10+ payload may enter the native
 * renderer metadata path. No guessing missing metadata or applying an
 * RGB conversion before libplacebo consumes the original codewords. */
static bool svp_mc_hdr10plus_valid(const AVFrameSideData *side,int width,int height)
{
    struct ambient_hdrplus metadata;
    return side && side->data && side->size==sizeof(AVDynamicHDRPlus) &&
        svp_hdrplus_from_av((const AVDynamicHDRPlus *)side->data,width,height,&metadata);
}

/* Called from vd_lavc BEFORE wrapping the decoded frame as mp_image.
 * Return 0 if this decoder device is unrelated, 1 on replacement, -1
 * to let normal MPV hwdec fallback restart from queued packets. Once
 * released to the new Surface, the AVMediaCodecBuffer is never reused. */
/* The decoder bridge already parsed and matched the RPU. Verify its
 * declared base-layer signal again at the actual hardware output. */
/* This diagnostic readback never supplies the filter input. It checks the
 * actual imported Vulkan planes against the independent coded-field
 * reference, then leaves the original GPU frame for BWDIF. No reference
 * means no woven-layout claim. This is intentionally not a production path. */
static bool svp_mc_check_fields(AVFrame *out,const struct svp_field_entry *e)
{
    AVFrame *raw=av_frame_alloc();
    struct AVSHA *sha=av_sha_alloc();
    bool ok=false;
    if(!raw || !sha)goto done;
    raw->format=AV_PIX_FMT_NV12;
    if(av_hwframe_transfer_data(raw,out,0)<0 || raw->format!=AV_PIX_FMT_NV12 ||
        raw->width!=out->width || raw->height!=out->height ||
        !raw->data[0] || !raw->data[1] ||
        raw->linesize[0]<raw->width || raw->linesize[1]<raw->width ||
        av_sha_init(sha,256)<0)goto done;
    for(unsigned p=0;p<2;p++)
        for(int y=0;y<raw->height/(p?2:1);y++)
            av_sha_update(sha,raw->data[p]+(ptrdiff_t)y*raw->linesize[p],raw->width);
    uint8_t digest[32];
    av_sha_final(sha,digest);
    ok=!memcmp(digest,e->digest,sizeof(digest));
    if(ok){
        out->flags|=AV_FRAME_FLAG_INTERLACED;
        if(e->top_first)out->flags|=AV_FRAME_FLAG_TOP_FIELD_FIRST;
        else out->flags&=~AV_FRAME_FLAG_TOP_FIELD_FIRST;
    }
done:
    av_free(sha);av_frame_free(&raw);return ok;
}
static bool svp_mc_dovi_signal(const AVCodecContext *avctx,const AVFrame *src,const AVFrameSideData *side,bool split)
{
    const AVPacketSideData *config=av_packet_side_data_get(avctx->coded_side_data,
        avctx->nb_coded_side_data,AV_PKT_DATA_DOVI_CONF);
    if(!config || config->size<sizeof(AVDOVIDecoderConfigurationRecord) ||
        !side || !side->data || side->size<sizeof(AVDOVIMetadata))return false;
    const AVDOVIDecoderConfigurationRecord *cfg=(const void *)config->data;
    const AVDOVIMetadata *m=(const void *)side->data;
    if(m->header_offset>side->size || side->size-m->header_offset<sizeof(AVDOVIRpuDataHeader))return false;
    const AVDOVIRpuDataHeader *h=av_dovi_get_header(m);
    if((!h->disable_residual_flag && cfg->dv_profile!=7) || h->bl_bit_depth!=10 ||
        !!h->bl_video_full_range_flag!=(src->color_range==AVCOL_RANGE_JPEG))return false;
    bool pq2020=src->color_trc==AVCOL_TRC_SMPTE2084 &&
        src->color_primaries==AVCOL_PRI_BT2020 && src->colorspace==AVCOL_SPC_BT2020_NCL &&
        src->color_range==AVCOL_RANGE_MPEG;
    switch(cfg->dv_profile){
    case 5:
        // P5 uses Dolby IPT codewords, not BT.2020 NCL. Only accept full
        // range from the ordinary HEVC decoder; the RPU supplies the
        // actual color transform, and the raw importer performs no matrix.
        return !cfg->el_present_flag && cfg->dv_bl_signal_compatibility_id==0 &&
            h->bl_video_full_range_flag && src->color_range==AVCOL_RANGE_JPEG;
    case 7: return (cfg->el_present_flag || (split && cfg->bl_present_flag)) && cfg->dv_bl_signal_compatibility_id==6 && pq2020;
    case 10:
        if(avctx->codec_id!=AV_CODEC_ID_AV1 || cfg->el_present_flag)return false;
        if(cfg->dv_bl_signal_compatibility_id==0)return h->bl_video_full_range_flag && src->color_range==AVCOL_RANGE_JPEG;
        /* P10 uses the same compatible BL signals as P8. */
        /* fall through */
    case 8:
        if(cfg->el_present_flag || src->color_range!=AVCOL_RANGE_MPEG)return false;
        switch(cfg->dv_bl_signal_compatibility_id){
        case 1:return pq2020;
        case 2:return (src->color_trc==AVCOL_TRC_BT709 || src->color_trc==AVCOL_TRC_SMPTE170M) &&
            src->color_primaries==AVCOL_PRI_BT709 && src->colorspace==AVCOL_SPC_BT709;
        case 4:return src->color_trc==AVCOL_TRC_ARIB_STD_B67 &&
            src->color_primaries==AVCOL_PRI_BT2020 && src->colorspace==AVCOL_SPC_BT2020_NCL;
        }
    }
    return false;
}
/* A single graph owns both imported GPU fields and their timeline refs.
 * Only decoder-authored phase/pair metadata can enter this route. */
static SvpMcWeaveKey svp_mc_weave_frame_key(const AVFrame *f,AVRational tb,const void *pool)
{
    return (SvpMcWeaveKey){.pool=pool,.width=f->width,.height=f->height,
        .format=AV_PIX_FMT_VULKAN,.space=f->colorspace,.range=f->color_range,
        .sar_num=f->sample_aspect_ratio.num,.sar_den=f->sample_aspect_ratio.den,
        .tb_num=tb.num,.tb_den=tb.den,.primaries=f->color_primaries,
        .transfer=f->color_trc,.chroma=f->chroma_location,
        .top=!!(f->flags&AV_FRAME_FLAG_TOP_FIELD_FIRST)};
}
static int svp_mc_weave(struct svp_mc_state *s,AVFrame *f,AVRational tb,int phase,int64_t pts)
{
    if(!phase){
        if(s->weave_pending || s->half_field_audit)goto fail;
        if(s->weave_graph)svp_mc_weave_reset(s);
        return 1;
    }
    if(!s->certified_fields || !f->hw_frames_ctx || f->format!=AV_PIX_FMT_VULKAN)goto fail;
    bool first=phase==1,second=phase==2;
    SvpMcWeaveKey key=svp_mc_weave_frame_key(f,tb,f->hw_frames_ctx->data);
    bool top=key.top;
    if((!first&&!second) || (first && (s->weave_pending || pts!=f->pts)) ||
        (second && (!s->weave_pending || pts!=s->weave_pts || pts>=f->pts ||
                    !svp_mc_weave_key_equal(&key,&s->weave_key))))goto fail;
    if(av_dict_set(&f->metadata,"ambient.weave.phase",NULL,0)<0 ||
        av_dict_set(&f->metadata,"ambient.weave.pair",NULL,0)<0)goto fail;
    if(first){
        // Reuse only the graph configured for this exact input contract.
        if(s->weave_graph && !svp_mc_weave_key_equal(&key,&s->weave_key))
            svp_mc_weave_reset(s);
        if(!s->weave_graph){
            AVFilterGraph *g=s->weave_graph=avfilter_graph_alloc();
            if(!g)goto fail;
            const AVFilter *buffer=avfilter_get_by_name("buffer"),*weave=avfilter_get_by_name("interlace_vulkan"),
                *sink=avfilter_get_by_name("buffersink");
            if(!buffer || !weave || !sink)goto fail;
            s->weave_src=avfilter_graph_alloc_filter(g,buffer,"field");
            AVFilterContext *middle=NULL;
            AVBufferSrcParameters *par=av_buffersrc_parameters_alloc();
            if(!s->weave_src || !par){av_free(par);goto fail;}
            par->format=f->format;par->width=f->width;par->height=f->height;
            par->time_base=tb;par->hw_frames_ctx=f->hw_frames_ctx;
            par->sample_aspect_ratio=f->sample_aspect_ratio;
            par->color_space=f->colorspace;par->color_range=f->color_range;
            int rc=av_buffersrc_parameters_set(s->weave_src,par);av_free(par);
            if(rc<0 || avfilter_init_str(s->weave_src,NULL)<0 ||
                avfilter_graph_create_filter(&middle,weave,"weave",
                  top?"ambient_half_fields=1:scan=tff:lowpass=off":"ambient_half_fields=1:scan=bff:lowpass=off",NULL,g)<0 ||
                avfilter_graph_create_filter(&s->weave_sink,sink,"woven",NULL,NULL,g)<0 ||
                avfilter_link(s->weave_src,0,middle,0)<0 ||
                avfilter_link(middle,0,s->weave_sink,0)<0 || avfilter_graph_config(g,NULL)<0)goto fail;
        }
        s->weave_pts=pts;s->weave_key=key;s->weave_pending=true;
    }
    int width=f->width,height=f->height;
    if(av_buffersrc_add_frame_flags(s->weave_src,f,0)<0)goto fail;
    int rc=av_buffersink_get_frame(s->weave_sink,f);
    if(first && rc==AVERROR(EAGAIN))return 4; // consumed, request next decoded field
    if(!second || rc<0 || f->width!=width || f->height!=height*2 ||
        f->format!=AV_PIX_FMT_VULKAN || f->pts!=pts)goto fail;
    s->weave_pending=false;
    return 1;
fail:
    svp_mc_weave_reset(s);return -1;
}

/* Diagnostics: name the first eligibility check that rejected a frame, with
 * the decoder's signal description, so device logs show why the GPU import
 * fell back to copy-back. Logged once per state and reason. */
static void svp_mc_log_reject(AVCodecContext *avctx,struct svp_mc_state *s,const AVFrame *src,const char *why)
{
    if(s && s->last_reject==why)return;
    if(s)s->last_reject=why;
    const AVPixFmtDescriptor *d=av_pix_fmt_desc_get(avctx->sw_pix_fmt);
    av_log(avctx,AV_LOG_WARNING,"Ambient AHB import rejected: %s (sw=%s %dx%d trc=%s prim=%s spc=%s range=%s chroma=%d "
        "pts=%"PRId64" flags=0x%x repeat=%d field_order=%d planes=%d uhd=%d)\n",why,d?d->name:"?",src->width,src->height,
        av_color_transfer_name(src->color_trc),av_color_primaries_name(src->color_primaries),
        av_color_space_name(src->colorspace),av_color_range_name(src->color_range),(int)src->chroma_location,
        src->pts,(unsigned)src->flags,src->repeat_pict,(int)avctx->field_order,s?s->raw_planes:-1,s?s->allow_uhd:-1);
}
#define SVP_MC_REJECT(why) do { svp_mc_log_reject(avctx,s,src,(why)); return -1; } while(0)

int mp_svp_mediacodec_convert(AVBufferRef *device,AVCodecContext *avctx,AVFrame *src,AVRational tb);
int mp_svp_mediacodec_convert(AVBufferRef *device,AVCodecContext *avctx,AVFrame *src,AVRational tb)
{
    if (!device || src->format!=AV_PIX_FMT_MEDIACODEC) return 0;
    AVHWDeviceContext *mc=(AVHWDeviceContext *)device->data;
    if (mc->type!=AV_HWDEVICE_TYPE_MEDIACODEC || mc->free!=svp_mc_device_free) return 0;
    struct svp_mc_state *s=mc->user_opaque;
    const AVPixFmtDescriptor *desc=av_pix_fmt_desc_get(avctx->sw_pix_fmt);
    if(!desc && !s->require_dovi && !s->require_hdr10plus && !s->enhancement &&
       (avctx->codec_id==AV_CODEC_ID_H264 || avctx->codec_id==AV_CODEC_ID_HEVC)){
        // Opaque MediaCodec output without a coded format (no SPS seen in
        // extradata): ordinary H.264/H.265 is 4:2:0; the profile gives the depth.
        bool ten=avctx->codec_id==AV_CODEC_ID_HEVC?avctx->profile==AV_PROFILE_HEVC_MAIN_10:
            avctx->profile==AV_PROFILE_H264_HIGH_10 || avctx->profile==AV_PROFILE_H264_HIGH_10_INTRA;
        desc=av_pix_fmt_desc_get(ten?AV_PIX_FMT_YUV420P10:AV_PIX_FMT_YUV420P);
        if(!s->last_reject){
            av_log(avctx,AV_LOG_INFO,"Ambient AHB import: no coded format from decoder, assuming %s from profile %d\n",
                ten?"yuv420p10":"yuv420p",avctx->profile);
            s->last_reject="";
        }
    }
    if(!desc && !s->require_dovi && !s->require_hdr10plus && !s->enhancement &&
       avctx->codec_id==AV_CODEC_ID_VP9 &&
       (avctx->profile==AV_PROFILE_VP9_0 || avctx->profile==AV_PROFILE_VP9_2 ||
        avctx->profile==AV_PROFILE_UNKNOWN)){
        // Some MediaTek VP9 decoders report neither a coded format nor the profile.
        // Profiles 0 and 2 are 4:2:0 (1 and 3 stay rejected). Without a profile, a
        // PQ/HLG source is profile 2 (10-bit); everything else YouTube serves is profile 0.
        bool ten=avctx->profile==AV_PROFILE_VP9_2 ||
            (avctx->profile==AV_PROFILE_UNKNOWN &&
             (src->color_trc==AVCOL_TRC_SMPTE2084 || src->color_trc==AVCOL_TRC_ARIB_STD_B67));
        desc=av_pix_fmt_desc_get(ten?AV_PIX_FMT_YUV420P10:AV_PIX_FMT_YUV420P);
        if(!s->last_reject){
            av_log(avctx,AV_LOG_INFO,"Ambient AHB import: VP9 without coded format, assuming %s (profile %d)\n",
                ten?"yuv420p10":"yuv420p",avctx->profile);
            s->last_reject="";
        }
    }
    bool high=desc && desc->comp[0].depth==10;
    bool hdr=src->color_trc==AVCOL_TRC_SMPTE2084 || src->color_trc==AVCOL_TRC_ARIB_STD_B67;
    bool sdr=(src->color_trc==AVCOL_TRC_BT709 || src->color_trc==AVCOL_TRC_SMPTE170M ||
              src->color_trc==AVCOL_TRC_IEC61966_2_1);
    bool standard_sdr=(src->color_primaries==AVCOL_PRI_BT709 || src->color_primaries==AVCOL_PRI_BT470BG ||
                       src->color_primaries==AVCOL_PRI_SMPTE170M) &&
                      (src->colorspace==AVCOL_SPC_BT709 || src->colorspace==AVCOL_SPC_BT470BG ||
                       src->colorspace==AVCOL_SPC_SMPTE170M);
    if(s->enhancement){
        int64_t raw_el=0;
        if(!high || (src->flags&AV_FRAME_FLAG_INTERLACED) || !avctx->priv_data ||
            av_opt_get_int(avctx->priv_data,"ambient_raw_el",0,&raw_el)<0 || raw_el!=1)SVP_MC_REJECT("enhancement layer");
    }
    // Field flags alone can be missing on MediaCodec surface output.
    // Known interlaced stream order or repeated fields also disqualify an
    // unverified AHB layout; a progressive-looking frame is not proof of
    // an already deinterlaced or correctly woven field pair.
    bool known_interlaced=avctx->field_order==AV_FIELD_TT || avctx->field_order==AV_FIELD_BB ||
        avctx->field_order==AV_FIELD_TB || avctx->field_order==AV_FIELD_BT;
    bool field_picture=known_interlaced || src->repeat_pict ||
        (src->flags&(AV_FRAME_FLAG_INTERLACED|AV_FRAME_FLAG_TOP_FIELD_FIRST));
    int depth=high?10:8;
    // H.264/H.265 define an absent chroma_loc_info as left siting (type 0);
    // treating "unspecified" as unknown rejected nearly every ordinary file.
    unsigned siting=(src->chroma_location==AVCHROMA_LOC_LEFT || src->chroma_location==AVCHROMA_LOC_UNSPECIFIED)?0:
        src->chroma_location==AVCHROMA_LOC_CENTER?1:src->chroma_location==AVCHROMA_LOC_TOPLEFT?2:3;
    if (s->raw_planes && siting>2) SVP_MC_REJECT("chroma siting for raw planes");
    const AVFrameSideData *hdrplus=av_frame_get_side_data(src,AV_FRAME_DATA_DYNAMIC_HDR_PLUS);
    const AVFrameSideData *dovi=av_frame_get_side_data(src,AV_FRAME_DATA_DOVI_METADATA);
    if (s->require_dovi) {
        int64_t raw=0;
        // A separate-track BL may receive its RPU from its exact EL partner.
        // Before pairing, still validate the actual base signal independently.
        bool valid_signal=dovi?svp_mc_dovi_signal(avctx,src,dovi,s->split_track):
            s->split_track && src->color_trc==AVCOL_TRC_SMPTE2084 &&
            src->color_primaries==AVCOL_PRI_BT2020 && src->colorspace==AVCOL_SPC_BT2020_NCL &&
            src->color_range==AVCOL_RANGE_MPEG;
        if (!high || hdrplus || !valid_signal ||
            !avctx->priv_data || av_opt_get_int(avctx->priv_data,"ambient_raw_dovi",0,&raw)<0 || raw!=1) SVP_MC_REJECT("dolby vision signal");
    }
    if (s->require_hdr10plus) {
        int64_t raw=0;
        if (!high || src->color_trc!=AVCOL_TRC_SMPTE2084 || !avctx->priv_data ||
            av_opt_get_int(avctx->priv_data,"ambient_raw_hdrplus",0,&raw)<0 || raw!=1 ||
            !svp_mc_hdr10plus_valid(hdrplus,src->width,src->height)) SVP_MC_REJECT("hdr10+ signal");
    }
    {
        const char *why=NULL;
        if (!desc || desc->nb_components!=3 || (desc->flags&AV_PIX_FMT_FLAG_RGB) ||
            desc->comp[0].depth!=depth || desc->comp[1].depth!=depth || desc->comp[2].depth!=depth ||
            desc->log2_chroma_w!=1 || desc->log2_chroma_h!=1) why="sw pixel format not 4:2:0 yuv";
        else if (!s->require_dovi && !s->enhancement && high && !s->submit_format) why="10-bit without submit format";
        else if (!s->require_dovi && !s->enhancement && high && (!hdr || src->color_primaries!=AVCOL_PRI_BT2020 ||
               src->colorspace!=AVCOL_SPC_BT2020_NCL)) why="10-bit not tagged pq/hlg bt2020";
        else if (!s->require_dovi && !s->enhancement && !high && !sdr) why="8-bit transfer not tagged bt709/601/srgb";
        else if (!s->require_dovi && !s->enhancement && !high && !standard_sdr) why="8-bit primaries/matrix not tagged bt709/601";
        else if (src->color_range!=AVCOL_RANGE_MPEG && src->color_range!=AVCOL_RANGE_JPEG) why="range unspecified";
        else if (src->pts==AV_NOPTS_VALUE || src->pts<0) why="missing or negative pts";
        else if (!src->data[3]) why="no mediacodec buffer";
        else if (src->width<32 || src->height<32 || (src->width|src->height)&1 || src->width>3840 || src->height>2160) why="frame size";
        else if (!s->allow_uhd && (uint64_t)src->width*src->height>1920u*1080u) why="uhd not allowed";
        else if (field_picture && !s->field_reference && !s->certified_fields) why="field/interlaced/repeat picture";
        else if (dovi || av_frame_get_side_data(src,AV_FRAME_DATA_DOVI_RPU_BUFFER) || (hdrplus && !s->require_hdr10plus)) why="unexpected dynamic hdr side data";
        if (why) svp_mc_log_reject(avctx,s,src,why);
    }
    if (!desc || desc->nb_components!=3|| (desc->flags&AV_PIX_FMT_FLAG_RGB) ||
        desc->comp[0].depth!=depth || desc->comp[1].depth!=depth || desc->comp[2].depth!=depth ||
        desc->log2_chroma_w!=1 || desc->log2_chroma_h!=1 ||
        (!s->require_dovi && !s->enhancement && (high?(!s->submit_format || !hdr || src->color_primaries!=AVCOL_PRI_BT2020 ||
               src->colorspace!=AVCOL_SPC_BT2020_NCL):(!sdr || !standard_sdr))) ||
        (src->color_range!=AVCOL_RANGE_MPEG && src->color_range!=AVCOL_RANGE_JPEG) ||
        src->pts==AV_NOPTS_VALUE ||
        src->pts<0 || !src->data[3] || src->width<32 || src->height<32 ||
        (src->width|src->height)&1 || src->width>3840 || src->height>2160 ||
        (!s->allow_uhd && (uint64_t)src->width*src->height>1920u*1080u) ||
        // Only a complete, woven 4:2:0 frame with retained field flags is
        // eligible. Never interpolate single fields or dynamic HDR here.
        // MediaCodec does not currently prove woven layout/field order.
        (field_picture && !s->field_reference && !s->certified_fields) ||
        (s->certified_fields && (high || hdr || !s->raw_planes || src->repeat_pict ||
            !(src->flags&AV_FRAME_FLAG_INTERLACED) || (src->height&3))) ||
        (s->field_reference && (high || hdr || !s->raw_planes || src->repeat_pict)) ||
        (dovi && !s->require_dovi && !(s->enhancement && s->split_track)) ||
        av_frame_get_side_data(src,AV_FRAME_DATA_DOVI_RPU_BUFFER) ||
        (hdrplus && !s->require_hdr10plus)) return -1;
    // Reject malformed separate-field output before consuming the AImage.
    // In audit mode every field must have a decoder-authored phase and pair
    // and be exactly half the independently established full height.
    int weave_phase=0;
    int64_t weave_pair_pts=AV_NOPTS_VALUE;
    if(s->certified_fields){
        const AVDictionaryEntry *phase=av_dict_get(src->metadata,"ambient.weave.phase",NULL,0);
        const AVDictionaryEntry *pair=av_dict_get(src->metadata,"ambient.weave.pair",NULL,0);
        weave_phase=svp_mc_weave_phase(phase?phase->value:NULL,pair?pair->value:NULL,src->pts,
            s->weave_pending,s->weave_pts,s->half_field_audit,&weave_pair_pts);
        SvpMcWeaveKey key=svp_mc_weave_frame_key(src,tb,s->frames?s->frames->data:NULL);
        if(weave_phase<0 || (weave_phase==2 && !svp_mc_weave_key_equal(&key,&s->weave_key)) ||
           (s->half_field_audit && (!s->field_reference ||
             src->width!=s->field_reference->width || src->height!=s->field_reference->height/2))){
            svp_mc_weave_reset(s);
            return -1;
        }
    }
    // MediaCodec submits presentation time in integer microseconds.
    // The dynamic-HDR and independent EL paths require that timestamp to
    // round-trip without loss, and the AImage timestamp to match exactly.
    // Compute before releasing the decoder output; avoid signed overflow
    // when converting an invalid or very large timebase value.
    if(tb.num<=0 || tb.den<=0) SVP_MC_REJECT("invalid timebase");
    const bool strict_pts=s->require_dovi || s->require_hdr10plus || s->enhancement || s->field_reference || s->certified_fields;
    int64_t pts_us=av_rescale_q(src->pts,tb,AV_TIME_BASE_Q);
    if(pts_us<0 || pts_us>(INT64_MAX-1000)/1000 ||
        (strict_pts && av_rescale_q(pts_us,AV_TIME_BASE_Q,tb)!=src->pts)) SVP_MC_REJECT("pts round trip");
    const struct svp_field_entry *field=NULL;
    if(s->field_reference && !s->half_field_audit){
        field=svp_field_reference_find(s->field_reference,pts_us,src->width,src->height);
        if(!field || ((src->flags&AV_FRAME_FLAG_INTERLACED) &&
            !!(src->flags&AV_FRAME_FLAG_TOP_FIELD_FIRST)!=field->top_first))return -1;
    }
    const int64_t expected=pts_us*1000;
    const int64_t tolerance=strict_pts?0:1000;
    // Reserve a slot and prepare the output pool before consuming decoder
    // output. A bounded wait is only for backpressure, not a per-frame wait.
    unsigned slot=MC_SLOTS;
    const int64_t t_start=av_gettime_relative();
    // Limit UHD conversion jobs independently of the SVP working set.
    unsigned max_pending=(uint64_t)src->width*src->height>1920u*1080u?2:MC_SLOTS;
    for (int i=0;i<100 && slot==MC_SLOTS;i++) {
        unsigned retired=0;
        if (svp_mc_reap(s,&retired)<max_pending)
            for (unsigned k=0;k<MC_SLOTS;k++) if (!s->jobs[k].job) {slot=k;break;}
        if (slot==MC_SLOTS && !retired && i+1<100) svp_mc_sleep();
    }
    if (slot==MC_SLOTS) SVP_MC_REJECT("no free job slot");
    const int64_t t_slot=av_gettime_relative();
    const bool half=s->half_output && !s->raw_planes && !(src->width&3) && !(src->height&3) && src->width>=1280;
    if (!svp_mc_pool(s,half?src->width/2:src->width,half?src->height/2:src->height,high))
        SVP_MC_REJECT("vulkan frame pool init");
    // Only the output scratch header is needed. A pending job pins the
    // underlying Vulkan buffer and frame pool, never the decoder metadata.
    struct svp_mc_job *pending=&s->jobs[slot];
    AVFrame *out=svp_avframe_empty(&s->out_scratch);
    SvpVkViewLease view={0},uv_view={0};
    AmbientSvpMediaFrame *frame=NULL;
    AmbientSvpAhbJob *job=NULL;
    const char *stage="vulkan output frame";
    if (!out || av_hwframe_get_buffer(s->frames,out,0)<0) goto fail;
    stage="vulkan frame layout";
    AVHWFramesContext *fc=(AVHWFramesContext *)out->hw_frames_ctx->data;
    AVVulkanFramesContext *v=fc->hwctx;
    AVVkFrame *vkf=(AVVkFrame *)out->data[0];
    VkFormat format=s->raw_planes?(high?VK_FORMAT_R16_UNORM:VK_FORMAT_R8_UNORM):
        (high?VK_FORMAT_R16G16B16A16_SFLOAT:VK_FORMAT_R8G8B8A8_UNORM);
    VkFormat uv_format=high?VK_FORMAT_R16G16_UNORM:VK_FORMAT_R8G8_UNORM;
    if (!vkf || !vkf->img[0] || v->format[0]!=format ||
        (s->raw_planes?(!vkf->img[1] || vkf->img[2] || v->format[1]!=uv_format):vkf->img[1]!=VK_NULL_HANDLE)) goto fail;
    view=svp_vk_pool_view_get(&s->pool_views,s->vkdev->act_dev,s->create_view,s->destroy_view,
        vkf->img[0],format,VK_IMAGE_ASPECT_COLOR_BIT);
    stage="image view";
    if (!view.view) goto fail;
    if (s->raw_planes) {
        uv_view=svp_vk_pool_view_get(&s->pool_views,s->vkdev->act_dev,s->create_view,s->destroy_view,
            vkf->img[1],uv_format,VK_IMAGE_ASPECT_COLOR_BIT);
        if (!uv_view.view) goto fail;
    }
    // The job only pins hardware storage and views until GPU retirement.
    // Attach decoder metadata to the published output, not the retained frame.
    // Both operations must succeed before releasing the decoder picture.
    stage="frame storage";
    if (!svp_mc_frame_storage_acquire(&pending->storage,out,s->frames) || av_frame_copy_props(out,src)<0) goto fail;
    stage="mediacodec release to surface";
    if (av_mediacodec_release_buffer((AVMediaCodecBuffer *)src->data[3],1)<0) goto fail;
    stage="aimage acquire (no matching timestamp)";
    const int64_t t_released=av_gettime_relative();
    // Empty and max-acquired reads may both be waiting for producer leases.
    // Retry immediately on retirement progress; otherwise sleep outside locks.
    struct svp_mc_acquire_diag acquire_diag;
    frame=svp_mc_acquire_match_diag(s->reader,s->acquire,s->frame_info,s->discard,
        svp_mc_backpressure,s,svp_mc_sleep,200,expected,tolerance,src->width,src->height,s->certified_fields,&acquire_diag);
    if (!frame) {
        // Diagnostics: the reader's actual timestamp against MediaCodec's presentation time.
        av_log(avctx,AV_LOG_WARNING,"Ambient AHB acquire failed: %s expected_ns=%"PRId64" last_ns=%"PRId64
            " delta_ns=%"PRId64" last_size=%ux%u want=%ux%u stale=%u empty=%u tolerance_ns=%"PRId64"\n",
            acquire_diag.outcome,expected,acquire_diag.last_timestamp_ns,
            acquire_diag.last_timestamp_ns>=0?acquire_diag.last_timestamp_ns-expected:0,
            acquire_diag.last_width,acquire_diag.last_height,src->width,src->height,
            acquire_diag.stale,acquire_diag.empty,tolerance);
        goto fail;
    }
    struct svp_mc_submit_context submission={
        .s=s,.fc=fc,.v=v,.vkf=vkf,.view=view.view,.uv_view=uv_view.view,
        .frame=&frame,.job=&job,.depth=depth,.siting=siting,.high=high,
        .full_range=src->color_range==AVCOL_RANGE_JPEG,
        // Same interpretation as mpv's own conversion on the copy-back route;
        // an unspecified 4:2:0 siting is left (MPEG-2/H.264 default).
        .matrix=src->colorspace==AVCOL_SPC_BT709?1:
            (src->colorspace==AVCOL_SPC_BT470BG || src->colorspace==AVCOL_SPC_SMPTE170M)?2:0,
        .range=src->color_range==AVCOL_RANGE_MPEG?1:src->color_range==AVCOL_RANGE_JPEG?2:0,
        .chroma=(src->chroma_location==AVCHROMA_LOC_LEFT || src->chroma_location==AVCHROMA_LOC_UNSPECIFIED)?1:
            src->chroma_location==AVCHROMA_LOC_CENTER?2:src->chroma_location==AVCHROMA_LOC_TOPLEFT?3:0,
    };
    // Only -2 preserves ownership of the same unsubmitted AImage and permits
    // retry. Bound extra backpressure to 16 attempts (at most 15 one-ms sleeps).
    stage="gpu submit";
    const int64_t t_acquired=av_gettime_relative();
    int rc=svp_mc_submit_retry(&submission,svp_mc_submit_attempt,svp_mc_submit_reap,svp_mc_submit_wait,16);
    if (rc) goto fail;
    pending->job=job;pending->view=view;pending->uv_view=uv_view;
    {
        const int64_t t_end=av_gettime_relative();
        s->timing.frames++;
        s->timing.slot_us+=t_slot-t_start;
        s->timing.acquire_us+=t_acquired-t_released;
        s->timing.submit_us+=t_end-t_acquired;
        s->timing.total_us+=t_end-t_start;
        s->timing.empty+=acquire_diag.empty;
        if(t_end-t_start>s->timing.max_total_us)s->timing.max_total_us=t_end-t_start;
        if(t_acquired-t_released>s->timing.max_acquire_us)s->timing.max_acquire_us=t_acquired-t_released;
        if(s->timing.frames>=240){
            const double n=s->timing.frames;
            av_log(avctx,AV_LOG_WARNING,"Ambient AHB timing over %u frames: avg total=%.2f ms (max %.2f) slot=%.2f ms "
                "acquire=%.2f ms (max %.2f, empty reads/frame %.2f) submit=%.2f ms [frame-lock=%.2f "
                "queue-lock wait=%.2f (max %.2f) work under queue lock=%.2f scope=%s]\n",s->timing.frames,
                s->timing.total_us/n/1000.0,s->timing.max_total_us/1000.0,s->timing.slot_us/n/1000.0,
                s->timing.acquire_us/n/1000.0,s->timing.max_acquire_us/1000.0,s->timing.empty/n,
                s->timing.submit_us/n/1000.0,s->timing.frame_lock_us/n/1000.0,s->timing.queue_lock_us/n/1000.0,
                s->timing.max_queue_lock_us/1000.0,s->timing.locked_work_us/n/1000.0,
                s->importer_locks_queue?"submit":"import");
            memset(&s->timing,0,sizeof(s->timing));
        }
    }
    if(field && !svp_mc_check_fields(out,field)){
        av_log(avctx,AV_LOG_ERROR,"Ambient AHB woven field reference mismatch at %"PRId64" us\n",pts_us);
        // Submitted job owns retained/views, so do not go to pre-submit fail.
        svp_avframe_reset(out);return -1;
    }
    if(field)av_log(avctx,AV_LOG_INFO,"Ambient AHB woven field verified at %"PRId64" us (%c)\n",pts_us,field->top_first?'T':'B');
    if (!s->raw_planes) {
        out->colorspace=AVCOL_SPC_RGB;out->color_range=AVCOL_RANGE_JPEG;
        out->chroma_location=AVCHROMA_LOC_UNSPECIFIED;
    }
    out->crop_left=out->crop_top=out->crop_right=out->crop_bottom=0;
    int role=s->enhancement?2:1;
    if(s->require_dovi && (s->split_track || (dovi &&
        !av_dovi_get_header((const AVDOVIMetadata *)dovi->data)->disable_residual_flag)))role=3;
    if (!s->transport_reported) {
        av_log(avctx, AV_LOG_INFO, "Ambient AHB GPU import submitted: %s %ux%u (%s)\n",
            s->raw_planes ? (high ? "p010" : "nv12") : (high ? "rgba16f" : "rgba8"), s->width, s->height,
            field ? "audit GPU readback" : "no CPU pixel copy");
        // Stream-signalled colour, to compare with the driver's suggested conversion
        // (AmbientSvpAhb "AHB converter" line): a mismatch would shift colours.
        av_log(avctx, AV_LOG_INFO, "Ambient AHB stream colour: matrix=%s range=%s chroma=%s\n",
            av_color_space_name(src->colorspace) ? av_color_space_name(src->colorspace) : "?",
            av_color_range_name(src->color_range) ? av_color_range_name(src->color_range) : "?",
            av_chroma_location_name(src->chroma_location) ? av_chroma_location_name(src->chroma_location) : "?");
        if(s->certified_fields)av_log(avctx, AV_LOG_INFO,"Ambient qualified woven AHB GPU import (no CPU pixel copy)\n");
        s->transport_reported=true;
    }
    av_frame_unref(src);
    av_frame_move_ref(src,out); // out is now empty, ready for the next conversion.
    if(s->certified_fields){
        int result=svp_mc_weave(s,src,tb,weave_phase,weave_pair_pts);
        if(result!=1)return result;
        if(s->half_field_audit){
            int64_t woven_us=av_rescale_q(src->pts,tb,AV_TIME_BASE_Q);
            const struct svp_field_entry *e=svp_field_reference_find(s->field_reference,woven_us,src->width,src->height);
            if(!e || !!(src->flags&AV_FRAME_FLAG_TOP_FIELD_FIRST)!=e->top_first || !svp_mc_check_fields(src,e)){
                av_log(avctx,AV_LOG_ERROR,"Ambient AHB separate field reference mismatch at %"PRId64" us\n",woven_us);
                return -1;
            }
            av_log(avctx,AV_LOG_INFO,"Ambient AHB separate field weave verified at %"PRId64" us (%c)\n",woven_us,e->top_first?'T':'B');
        }
    }
    return role;
fail:
    svp_mc_log_reject(avctx,s,src,stage);
    if (frame) s->discard(frame);
    svp_vk_pool_view_release(s->vkdev->act_dev,s->destroy_view,&view);
    svp_vk_pool_view_release(s->vkdev->act_dev,s->destroy_view,&uv_view);
    // This label is reachable only before successful submission. Do not retain
    // failed acquisitions, metadata or GPU frame references in reusable headers.
    svp_mc_frame_storage_release(&pending->storage);svp_avframe_reset(out);
    return -1;
}

__attribute__((visibility("default"))) const int ambient_mpv_woven_resident = 1;

const struct ra_hwdec_driver ra_hwdec_mediacodec_svp_vulkan={
    .name="mediacodec-svp-vulkan",
    .priv_size=sizeof(struct svp_mc_driver),
    .imgfmts={IMGFMT_MEDIACODEC,IMGFMT_VULKAN,0},
    .device_type=AV_HWDEVICE_TYPE_MEDIACODEC,
    .explicit_only=true,
    .init=svp_mc_init,.uninit=svp_mc_uninit,
    .mapper=&(const struct ra_hwdec_mapper_driver){
        .priv_size=sizeof(struct vulkan_mapper_priv),
        .init=mapper_init,.uninit=mapper_uninit,.map=mapper_map,.unmap=mapper_unmap,
        .begin_access=mapper_begin_access,.end_access=mapper_end_access,
    },
};

const struct ra_hwdec_driver ra_hwdec_mediacodec_svp_half_vulkan={
    .name="mediacodec-svp-half-vulkan",
    .priv_size=sizeof(struct svp_mc_driver),
    .imgfmts={IMGFMT_MEDIACODEC,IMGFMT_VULKAN,0},
    .device_type=AV_HWDEVICE_TYPE_MEDIACODEC,
    .explicit_only=true,
    .init=svp_mc_init,.uninit=svp_mc_uninit,
    .mapper=&(const struct ra_hwdec_mapper_driver){
        .priv_size=sizeof(struct vulkan_mapper_priv),
        .init=mapper_init,.uninit=mapper_uninit,.map=mapper_map,.unmap=mapper_unmap,
        .begin_access=mapper_begin_access,.end_access=mapper_end_access,
    },
};
__attribute__((visibility("default"))) const int ambient_mpv_svp_half_resident = 1;

const struct ra_hwdec_driver ra_hwdec_mediacodec_planes_vulkan={
    .name="mediacodec-planes-vulkan",
    .priv_size=sizeof(struct svp_mc_driver),
    .imgfmts={IMGFMT_MEDIACODEC,IMGFMT_VULKAN,0},
    .device_type=AV_HWDEVICE_TYPE_MEDIACODEC,
    .explicit_only=true,
    .init=svp_mc_init,.uninit=svp_mc_uninit,
    .mapper=&(const struct ra_hwdec_mapper_driver){
        .priv_size=sizeof(struct vulkan_mapper_priv),
        .init=mapper_init,.uninit=mapper_uninit,.map=mapper_map,.unmap=mapper_unmap,
        .begin_access=mapper_begin_access,.end_access=mapper_end_access,
    },
};

const struct ra_hwdec_driver ra_hwdec_mediacodec_hdr10plus_vulkan={
    .name="mediacodec-hdr10plus-vulkan",
    .priv_size=sizeof(struct svp_mc_driver),
    .imgfmts={IMGFMT_MEDIACODEC,IMGFMT_VULKAN,0},
    .device_type=AV_HWDEVICE_TYPE_MEDIACODEC,
    .explicit_only=true,
    .init=svp_mc_init,.uninit=svp_mc_uninit,
    .mapper=&(const struct ra_hwdec_mapper_driver){
        .priv_size=sizeof(struct vulkan_mapper_priv),
        .init=mapper_init,.uninit=mapper_uninit,.map=mapper_map,.unmap=mapper_unmap,
        .begin_access=mapper_begin_access,.end_access=mapper_end_access,
    },
};

const struct ra_hwdec_driver ra_hwdec_mediacodec_dovi_vulkan={
    .name="mediacodec-dovi-vulkan",
    .priv_size=sizeof(struct svp_mc_driver),
    .imgfmts={IMGFMT_MEDIACODEC,IMGFMT_VULKAN,0},
    .device_type=AV_HWDEVICE_TYPE_MEDIACODEC,
    .explicit_only=true,
    .init=svp_mc_init,.uninit=svp_mc_uninit,
    .mapper=&(const struct ra_hwdec_mapper_driver){
        .priv_size=sizeof(struct vulkan_mapper_priv),
        .init=mapper_init,.uninit=mapper_uninit,.map=mapper_map,.unmap=mapper_unmap,
        .begin_access=mapper_begin_access,.end_access=mapper_end_access,
    },
};
#endif
