/* SPDX-License-Identifier: LGPL-2.1-or-later
 * GPU-next local HDR10+ evaluation for marked SVP intermediate frames
 * and original native Vulkan P010 frames carrying full decoded metadata.
 * Source mapping and synchronization use the original MPV frame callbacks.
 */
#ifndef SVP_MPV_HDR_SPATIAL_H
#define SVP_MPV_HDR_SPATIAL_H
#include <libavutil/hdr_dynamic_metadata.h>
#include "hdr10plus/hdr10plus_spatial.h"
struct svp_hdr_spatial_frame {
    struct ambient_hdrplus_spatial spatial;
    struct pl_color_space target,color;
    bool valid;
    uint64_t signature;
};
static inline void svp_hdr_spatial_destroy(pl_gpu gpu,struct svp_hdr_spatial_frame **p)
{
    if(!*p)return;
    ambient_hdrplus_spatial_destroy(gpu,&(*p)->spatial);
    free(*p);*p=NULL;
}
#include "svp_mpv_hdr_metadata.h"
static inline bool svp_hdr_spatial_metadata(const struct mp_image *mpi,struct ambient_hdrplus *out)
{
    for(int i=0;i<mpi->num_ff_side_data;i++){
        if(mpi->ff_side_data[i].type!=AV_FRAME_DATA_DYNAMIC_HDR_PLUS)continue;
        const AVBufferRef *b=mpi->ff_side_data[i].buf;
        if(!b||!b->data||b->size!=sizeof(AVDynamicHDRPlus))return false;
        return svp_hdrplus_from_av((const AVDynamicHDRPlus *)b->data,mpi->w,mpi->h,out);
    }
    return false;
}
static inline bool svp_hdr_spatial_route(struct priv *p,const struct mp_image *mpi,const char *route,bool applied)
{
    bool tagged=false;
    for(int i=0;i<mpi->num_ff_side_data;i++)
        if(mpi->ff_side_data[i].type==AV_FRAME_DATA_DYNAMIC_HDR_PLUS)tagged=true;
    if(tagged && (!p->ambient_hdr_route || strcmp(p->ambient_hdr_route,route))){
        struct frame_priv *fp=mpi->priv;
        MP_INFO(fp->vo,"Ambient HDR10+ route: %s\n",route);
        p->ambient_hdr_route=route;
    }
    return applied;
}
static inline bool svp_hdr_spatial_map(struct priv *p,const struct pl_frame *image,
    const struct pl_frame *target,float explicit_peak,struct pl_frame *out,uint64_t *revision)
{
    struct mp_image *mpi=image->user_data;
    if(!mpi)return false;
    bool native_planes=mpi->imgfmt==IMGFMT_VULKAN && (image->num_planes==2 || image->num_planes==3) &&
        image->repr.sys==PL_COLOR_SYSTEM_BT_2020_NC;
    bool generated=mpi->ambient_svp_hdr_generated && image->num_planes==1 &&
        image->repr.sys==PL_COLOR_SYSTEM_RGB;
    if((!native_planes&&!generated)||
        image->color.transfer!=PL_COLOR_TRC_PQ||image->color.primaries!=PL_COLOR_PRIM_BT_2020||
        image->repr.dovi||image->enhancement_layer||
        image->profile.len||target->profile.len||image->icc||target->icc||image->lut||target->lut)
        return svp_hdr_spatial_route(p,mpi,"ordinary renderer (source layout or color configuration)",false);
    // HDR local mapping requires a characterized target, not a source hint.
    if(pl_color_space_is_hdr(&target->color)&&
        (!(explicit_peak>0)||fabsf(target->color.hdr.max_luma-explicit_peak)>.01f||
         target->repr.bits.color_depth<10||target->color.primaries!=PL_COLOR_PRIM_BT_2020||
         (target->color.transfer!=PL_COLOR_TRC_PQ&&target->color.transfer!=PL_COLOR_TRC_HLG)))
        return svp_hdr_spatial_route(p,mpi,"ordinary renderer (uncharacterized target)",false);
    struct frame_priv *fp=mpi->priv;
    if(!fp->svp_hdr)fp->svp_hdr=calloc(1,sizeof(*fp->svp_hdr));
    struct svp_hdr_spatial_frame *s=fp->svp_hdr;
    if(!s)return false;
    if(!s->valid||!pl_color_space_equal(&s->target,&target->color)){
        struct ambient_hdrplus metadata;
        if(!svp_hdr_spatial_metadata(mpi,&metadata))
            return svp_hdr_spatial_route(p,mpi,"ordinary renderer (unsupported spatial metadata)",false);
        // Keep ordinary single-window source frames on the established renderer.
        if(native_planes && metadata.window_count==1 && !metadata.targeted_grid.rows &&
            !metadata.mastering_grid.rows && !metadata.windows[0].saturation_mapping)
            return svp_hdr_spatial_route(p,mpi,"ordinary renderer (single window)",false);
        struct pl_frame input=*image;
        if(input.acquire&&!input.acquire(p->gpu,&input))return false;
        struct pl_frame mapped=input;
        pl_tex t=input.planes[0].texture;
        bool ok=t&&t->params.w==mpi->w&&t->params.h==mpi->h;
        if(ok){
            if(mapped.planes[0].components==4&&mapped.repr.alpha==PL_ALPHA_NONE){
                mapped.planes[0].components=3;mapped.planes[0].component_mapping[3]=-1;
            }
            mapped.crop=(struct pl_rect2df){0,0,mpi->w,mpi->h};
            ok=ambient_hdrplus_spatial_render(p->gpu,p->pllog,&s->spatial,&mapped,target,&metadata);
        }
        if(input.release)input.release(p->gpu,&input);
        if(!ok){s->valid=false;return svp_hdr_spatial_route(p,mpi,"ordinary renderer (spatial rendering failed)",false);}
        s->color=mapped.color;s->target=target->color;s->valid=true;
        s->signature=++p->svp_hdr_serial;
    }
    *out=*image;
    out->num_planes=1;
    out->planes[0]=(struct pl_plane){.texture=s->spatial.output,.components=3,.component_mapping={0,1,2,-1}};
    out->repr=pl_color_repr_rgb;out->color=s->color;
    out->acquire=NULL;out->release=NULL;
    *revision=s->signature;
    return svp_hdr_spatial_route(p,mpi,"spatial GPU mapping",true);
}
#endif
