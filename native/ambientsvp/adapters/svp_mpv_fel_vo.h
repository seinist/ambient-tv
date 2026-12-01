/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Included at the pinned vo_gpu_next map/unmap boundary. Uses MPV's
 * actual BL/EL mappers and the renderer's own GPU and synchronization.
 */
#ifndef AMBIENTSVP_MPV_FEL_VO_H
#define AMBIENTSVP_MPV_FEL_VO_H
#include "svp_mpv_fel_pair.h"
#include <libplacebo/shaders/custom.h>
#include <libplacebo/shaders/colorspace.h>
#include <libplacebo/tone_mapping.h>
#include <libplacebo/gamut_mapping.h>
#if defined(PL_HAVE_VULKAN)
#include <libplacebo/vulkan.h>
#include <pthread.h>
#include "svp_placebo_quality.h"
#endif
static bool map_frame(pl_gpu gpu,pl_tex *tex,const struct pl_source_frame *src,struct pl_frame *frame);
static void unmap_frame(pl_gpu gpu,struct pl_frame *frame,const struct pl_source_frame *src);
struct svp_fel_vo_cache {
    pl_renderer reconstruct;
    pl_tex sources[4];
    uint64_t ids[4];
#if defined(PL_HAVE_VULKAN)
    struct svp_placebo_quality quality;
    pl_tex deferred[SVP_PLACEBO_PENDING];
    pl_tex uploads[4],el_uploads[4];
#endif
};
// A failed GPU ownership proof must never return into upstream VO teardown.
// Park without a Vulkan queue lock or retrying a driver call; Android's owner
// deadline quarantines the handle and reports the terminal error to the UI.
#if defined(PL_HAVE_VULKAN)
static inline void svp_fel_vo_quarantine(void)
{
    static pthread_mutex_t lock=PTHREAD_MUTEX_INITIALIZER;
    static pthread_cond_t cv=PTHREAD_COND_INITIALIZER;
    pthread_mutex_lock(&lock);
    for(;;)pthread_cond_wait(&cv,&lock);
}
#endif
#if defined(PL_HAVE_VULKAN)
static inline void svp_fel_vo_trim_uploads(pl_gpu gpu,struct svp_fel_vo_cache *s,unsigned bl,unsigned el)
{
    // Only private software-upload textures belong to this cache. Hardware
    // mapper planes are borrowed and are never stored here.
    for(unsigned i=bl;i<4;i++)pl_tex_destroy(gpu,&s->uploads[i]);
    for(unsigned i=el;i<4;i++)pl_tex_destroy(gpu,&s->el_uploads[i]);
}
static inline void svp_fel_vo_reap_outputs(struct priv *p,pl_tex *reuse,int w,int h)
{
    struct svp_fel_vo_cache *s=p->svp_fel;
    if(!s)return;
    for(unsigned i=0;i<SVP_PLACEBO_PENDING;i++){
        pl_tex t=s->deferred[i];
        if(!t||!svp_placebo_quality_poll_texture(p->gpu,&s->quality,t))continue;
        // Transfer one already retired output directly to an active queue
        // frame. Do not retain an additional idle texture or resize a spare.
        if(reuse&&!*reuse&&!s->quality.device_lost&&!s->quality.terminal_uncertain&&
            s->quality.owner.gpu==p->gpu&&s->quality.owner.formats[1]&&
            t->params.format==s->quality.owner.formats[1]&&t->params.w==w&&t->params.h==h&&
            t->params.sampleable&&t->params.renderable&&t->params.storable){
            *reuse=t;s->deferred[i]=NULL;
        }else pl_tex_destroy(p->gpu,&s->deferred[i]);
    }
}
#endif
static inline void svp_fel_vo_preflight_retirement(struct priv *p)
{
#if defined(PL_HAVE_VULKAN)
    if(p->svp_fel){
        if(!svp_placebo_quality_try_retire_texture(p->gpu,&p->svp_fel->quality,NULL))
            svp_fel_vo_quarantine();
        svp_fel_vo_reap_outputs(p,NULL,0,0);
    }
#else
    (void)p;
#endif
}
static inline void svp_fel_vo_destroy(struct priv *p)
{
    struct svp_fel_vo_cache *s=p->svp_fel;
    if(!s)return;
#if defined(PL_HAVE_VULKAN)
    if(!svp_placebo_quality_try_retire_texture(p->gpu,&s->quality,NULL))svp_fel_vo_quarantine();
    // Queue teardown may defer additional output textures after preflight.
    // All native tickets have now retired, so release every remaining owner.
    for(unsigned i=0;i<SVP_PLACEBO_PENDING;i++)pl_tex_destroy(p->gpu,&s->deferred[i]);
    svp_fel_vo_trim_uploads(p->gpu,s,0,0);
#endif
    for(unsigned i=0;i<4;i++){
        pl_tex_destroy(p->gpu,&s->sources[i]);
    }
#if defined(PL_HAVE_VULKAN)
    if(!svp_placebo_quality_destroy(p->gpu,&s->quality))svp_fel_vo_quarantine();
#endif
    pl_renderer_destroy(&s->reconstruct);
    free(s);p->svp_fel=NULL;
}
static inline void svp_fel_vo_retire_output(struct priv *p,pl_tex *output)
{
#if defined(PL_HAVE_VULKAN)
    struct svp_fel_vo_cache *s=p->svp_fel;
    if(!s||!output||!*output)return;
    if(svp_placebo_quality_poll_texture(p->gpu,&s->quality,*output))return;
    if(s->quality.terminal_uncertain)svp_fel_vo_quarantine();
    svp_fel_vo_reap_outputs(p,NULL,0,0);
    // Keep evicted textures alive without delaying a live queue unmap.
    for(unsigned i=0;i<SVP_PLACEBO_PENDING;i++){
        if(s->deferred[i])continue;
        s->deferred[i]=*output;*output=NULL;
        return;
    }
    // A full bounded deferred set is backpressure, not permission to
    // destroy an in-flight image. Try the bounded fence path once.
    if(!svp_placebo_quality_try_retire_texture(p->gpu,&s->quality,*output))
        svp_fel_vo_quarantine();
#else
    (void)p;(void)output;
#endif
}
#if PL_API_VER >= 367 && defined(PL_HAVE_DOVI) && defined(PL_HAVE_VULKAN)
static inline bool svp_fel_target(pl_gpu gpu,struct svp_placebo_quality *s,pl_tex *tex,int w,int h)
{
    return svp_placebo_quality_target(gpu,s,tex,w,h,false);
}
static inline struct pl_frame svp_fel_rgb(pl_tex tex)
{
    struct pl_frame frame={
        .num_planes=1,
        .planes={{.texture=tex,.components=4,.component_mapping={0,1,2,-1}}},
        .repr={.sys=PL_COLOR_SYSTEM_RGB,.levels=PL_COLOR_LEVELS_FULL,.alpha=PL_ALPHA_NONE},
        .color=pl_color_space_hdr10,
        .crop={0,0,tex->params.w,tex->params.h},
    };
    // Use the entire PQ container at the reconstruction boundary.
    // The final renderer, not this intermediate pass, maps to the display.
    frame.color.hdr.max_luma=10000.0f;frame.color.hdr.min_luma=0.0001f;
    return frame;
}
static inline bool svp_fel_vo_source(struct priv *p,struct vo *vo,struct svp_fel_vo_cache *s,
    struct mp_image *source,uint64_t id,unsigned slot)
{
    if(s->quality.terminal_uncertain)svp_fel_vo_quarantine();
    if(s->quality.device_lost)return false;
    if(s->ids[slot]==id&&s->sources[slot])return true;
    s->ids[slot]=0;
    svp_placebo_quality_source_changed(p->gpu,&s->quality,s->sources[slot]);
    if(!svp_fel_eligible(source)||!svp_fel_target(p->gpu,&s->quality,&s->sources[slot],source->w,source->h))return false;
    struct mp_image *mpi=mp_image_new_ref(source);
    if(!mpi)return false;
    struct frame_priv *fp=ta_znew(mpi,struct frame_priv);
    if(!fp){mp_image_unrefp(&mpi);return false;}
    mpi->priv=fp;fp->vo=vo;
    fp->svp_fel_el_uploads=s->el_uploads;
    struct pl_source_frame src={.frame_data=mpi,.pts=mpi->pts};
    struct pl_frame image={0};
    // The pinned mapper uses pl_upload_plane, which recreates incompatible
    // textures and synchronizes libplacebo accesses internally. These arrays
    // are private to synchronous reconstruction, not queue-frame ownership.
    bool mapped=map_frame(p->gpu,s->uploads,&src,&image);
    bool ok=false;
    unsigned bl=0,el=0;
    if(mapped){
        if(!fp->hwdec&&image.num_planes>0)bl=image.num_planes;
        if(!fp->el_hwdec&&image.enhancement_layer&&image.enhancement_layer->num_planes>0)
            el=image.enhancement_layer->num_planes;
        // No base-layer-only success: the pinned renderer sets a sampling
        // error if FEL reconstruction cannot be performed.
        if(image.enhancement_layer&&image.repr.sys==PL_COLOR_SYSTEM_DOLBYVISION&&
            image.repr.dovi&&image.repr.dovi->nlq_active){
            image.profile=(struct pl_icc_profile){0};image.icc=NULL;
            image.lut=NULL;image.num_overlays=0;
            struct pl_frame target=svp_fel_rgb(s->sources[slot]);
            struct pl_color_map_params color=pl_color_map_default_params;
            color.tone_mapping_function=&pl_tone_map_clip;
            color.gamut_mapping=&pl_gamut_map_clip;
            struct pl_render_params params=pl_render_fast_params;
            params.color_map_params=&color;params.peak_detect_params=NULL;
            params.dither_params=NULL;params.frame_mixer=NULL;
            pl_renderer_reset_errors(s->reconstruct,NULL);
            ok=pl_render_image(s->reconstruct,&image,&target,&params)&&
                !(pl_renderer_get_errors(s->reconstruct).errors&(PL_RENDER_ERR_SAMPLING|PL_RENDER_ERR_FBO));
        }
        unmap_frame(p->gpu,&image,&src);
    }
    // map_frame consumes mpi on failure; never inspect fp in that case.
    // Drop partial uploads on failure, and unused planes on format changes.
    svp_fel_vo_trim_uploads(p->gpu,s,ok?bl:0,ok?el:0);
    if(ok)s->ids[slot]=id;
    return ok;
}
#endif
static inline bool svp_fel_vo_map(struct priv *p,struct vo *vo,struct mp_image *mpi,struct pl_frame *out)
{
#if PL_API_VER >= 367 && defined(PL_HAVE_DOVI) && defined(PL_HAVE_VULKAN)
    if(p->svp_fel){
        if(p->svp_fel->quality.terminal_uncertain)svp_fel_vo_quarantine();
        if(p->svp_fel->quality.device_lost)return false;
    }
    const struct svp_fel_pair *pair=svp_fel_get(mpi);
    const struct svp_fel_sources *sources=svp_fel_sources_get(pair);
    if(!sources||!pl_vulkan_get(p->gpu)||!sources->source[0]||!sources->source[1]||
        !isfinite(pair->phase)||pair->phase<0||pair->phase>1||
        mpi->w!=sources->source[0]->w||mpi->h!=sources->source[0]->h||
        mpi->w!=sources->source[1]->w||mpi->h!=sources->source[1]->h||mpi->params.rotate||mpi->params.vflip||
        mpi->params.crop.x0||mpi->params.crop.y0||
        (mpi->params.crop.x1&&mpi->params.crop.x1!=mpi->w)||
        (mpi->params.crop.y1&&mpi->params.crop.y1!=mpi->h))return false;
    if(!p->svp_fel)p->svp_fel=calloc(1,sizeof(*p->svp_fel));
    struct svp_fel_vo_cache *s=p->svp_fel;
    if(!s)return false;
    struct frame_priv *fp=mpi->priv;
    bool interpolate=pair->phase>0&&pair->phase<1;
    // Keep provisional output ownership local: map_frame may consume mpi
    // on fallback failure without calling the queue's unmap callback.
    pl_tex output=fp->svp_fel_output;fp->svp_fel_output=NULL;
    svp_fel_vo_reap_outputs(p,interpolate?&output:NULL,mpi->w,mpi->h);
    if(s->quality.device_lost)goto fail;
    if(!s->reconstruct)s->reconstruct=pl_renderer_create(p->pllog,p->gpu);
    if(!s->reconstruct)goto fail;
    bool extended=ambient_svp_quality_extended(&sources->quality)&&sources->source[2]&&sources->source[3]&&
        sources->source[2]->w==mpi->w&&sources->source[2]->h==mpi->h&&
        sources->source[3]->w==mpi->w&&sources->source[3]->h==mpi->h;
    unsigned count=extended?4:2;
    // Reserve all existing source IDs before replacing cache misses.
    uint64_t cached[4];unsigned swaps[4];
    for(unsigned i=0;i<4;i++)cached[i]=s->sources[i]?s->ids[i]:0;
    svp_placebo_source_swaps(cached,sources->ids,count,swaps);
    for(unsigned i=0;i<count;i++){
        unsigned j=swaps[i];
        if(i==j)continue;
        pl_tex t=s->sources[i];s->sources[i]=s->sources[j];s->sources[j]=t;
        uint64_t id=s->ids[i];s->ids[i]=s->ids[j];s->ids[j]=id;
    }
    for(unsigned i=0;i<count;i++){
        if(svp_fel_vo_source(p,vo,s,sources->source[i],sources->ids[i],i))continue;
        if(i<2)goto fail;
        extended=false;break;
    }
    memcpy(s->quality.source_ids,sources->ids,sizeof(s->quality.source_ids));
    // Each queue frame must own its output. For source/failure frames
    // use normal MPV mapping instead of exposing a mutable cache slot.
    if(!interpolate||!svp_placebo_quality_render(p->gpu,&s->quality,
        s->sources[0],s->sources[1],extended?s->sources[2]:NULL,extended?s->sources[3]:NULL,
        &output,pair->phase,&sources->quality))goto fail;
    if(s->quality.terminal_uncertain)svp_fel_vo_quarantine();
    if(!output||s->quality.device_lost)goto fail;
    fp->svp_fel_output=output;
    *out=svp_fel_rgb(output);out->user_data=mpi;
    // No RPU or enhancement_layer attached to reconstructed RGB.
    return true;
fail:
    if(s->quality.terminal_uncertain)svp_fel_vo_quarantine();
    svp_fel_vo_retire_output(p,&output);
    pl_tex_destroy(p->gpu,&output);
    return false;
#else
    (void)p;(void)vo;(void)mpi;(void)out;return false;
#endif
}
#endif
