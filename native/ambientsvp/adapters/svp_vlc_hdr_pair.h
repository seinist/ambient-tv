/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Private picture ancillary shared by the pre-clock filter and the
 * metadata-aware libplacebo display. Sources retain their original PTS.
 */
#ifndef AMBIENTSVP_VLC_HDR_PAIR_H
#define AMBIENTSVP_VLC_HDR_PAIR_H
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <stdatomic.h>
#include <stdio.h>
#include <vlc_common.h>
#include <vlc_picture.h>
#include <vlc_ancillary.h>
#include "ambientsvp_quality.h"
#define AMBIENT_SVP_PAIR_ID VLC_FOURCC('S','V','P','2')
/* Immutable pass configuration shared by the scheduler and every queued
 * picture. Only the display owns the native mutable pass handle. */
struct ambient_svp_scene_config {
    atomic_uint refs;
    atomic_bool aborted,ended;
    unsigned mode;
    double source,target;
    char *plan,*cache,*key;
};
static inline struct ambient_svp_scene_config *ambient_svp_scene_config_new(unsigned mode,double source,double target,
    const char *plan,const char *cache,const char *key)
{
    if(!mode||mode>2||!plan||!*plan||!cache||!*cache||!key||strlen(key)!=64)return NULL;
    struct ambient_svp_scene_config *c=calloc(1,sizeof(*c));
    if(!c)return NULL;
    c->plan=strdup(plan);c->cache=strdup(cache);c->key=strdup(key);
    if(!c->plan||!c->cache||!c->key){free(c->plan);free(c->cache);free(c->key);free(c);return NULL;}
    atomic_init(&c->refs,1);atomic_init(&c->aborted,false);atomic_init(&c->ended,false);
    c->mode=mode;c->source=source;c->target=target;return c;
}
static inline void ambient_svp_scene_config_hold(struct ambient_svp_scene_config *c){if(c)atomic_fetch_add(&c->refs,1);}
static inline void ambient_svp_scene_config_release(struct ambient_svp_scene_config *c){
    if(c&&atomic_fetch_sub(&c->refs,1)==1){free(c->plan);free(c->cache);free(c->key);free(c);}
}
static inline void ambient_svp_scene_config_abort(struct ambient_svp_scene_config *c){
    if(!c||atomic_exchange(&c->aborted,true))return;
    // Signal the owning Kotlin session without passing pointers across JNI.
    // The cache path belongs to an app-private unique run directory.
    size_t n=strlen(c->cache);
    if(n>4096)return;
    char path[4103];
    int written=snprintf(path,sizeof(path),"%s.abort",c->cache);
    if(written<=0||(size_t)written>=sizeof(path))return;
    FILE *f=fopen(path,"wb");
    if(f)fclose(f);
}
struct ambient_svp_pair_batch;
struct ambient_svp_pair {
    picture_t *a,*b,*past,*future;
    uint64_t a_id,b_id,past_id,future_id;
    float phase;
    uint64_t group_first;
    unsigned phase_slot,phase_count;
    float group_phases[8];
    AmbientSvpQuality quality;
    struct ambient_svp_scene_config *scene;
    uint64_t scene_index,scene_pair_end;
    bool scene_final;
    struct ambient_svp_pair_batch *batch;
};
// One backing allocation owns all source leases and immutable phase records.
// Each ancillary keeps an independent reference, including after seek/flush.
struct ambient_svp_pair_batch {
    atomic_uint refs;
    unsigned count;
    struct ambient_svp_pair phases[];
};
static inline void ambient_svp_pair_batch_release(struct ambient_svp_pair_batch *batch)
{
    if(!batch||atomic_fetch_sub_explicit(&batch->refs,1,memory_order_acq_rel)!=1)return;
    const struct ambient_svp_pair *p=&batch->phases[0];
    picture_Release(p->a);picture_Release(p->b);
    if(p->past)picture_Release(p->past);
    if(p->future)picture_Release(p->future);
    ambient_svp_scene_config_release(p->scene);
    free(batch);
}
static inline void ambient_svp_pair_free(void *opaque)
{
    struct ambient_svp_pair *p=opaque;
    ambient_svp_pair_batch_release(p->batch);
}
static inline struct ambient_svp_pair_batch *ambient_svp_pair_batch_new(
    picture_t *a,picture_t *b,uint64_t ai,uint64_t bi,const AmbientSvpQuality *quality,
    picture_t *past,uint64_t past_id,picture_t *future,uint64_t future_id,
    struct ambient_svp_scene_config *scene,uint64_t first,const float phases[8],unsigned count,bool final)
{
    if(!a||!b||!quality||!ai||!bi||!phases||!count||count>8||first>UINT64_MAX-count)return NULL;
    for(unsigned i=0;i<count;i++)if(!isfinite(phases[i])||phases[i]<0.f||phases[i]>1.f)return NULL;
    struct ambient_svp_pair_batch *batch=malloc(sizeof(*batch)+count*sizeof(batch->phases[0]));
    if(!batch)return NULL;
    atomic_init(&batch->refs,1);batch->count=count;
    struct ambient_svp_pair p={.a=picture_Hold(a),.b=picture_Hold(b),.a_id=ai,.b_id=bi,
        .quality=*quality,.scene=scene,.group_first=first,.phase_count=count,.batch=batch};
    if(past&&future&&past_id&&future_id){
        p.past=picture_Hold(past);p.future=picture_Hold(future);
        p.past_id=past_id;p.future_id=future_id;
    }
    ambient_svp_scene_config_hold(scene);
    memcpy(p.group_phases,phases,count*sizeof(*phases));
    for(unsigned i=0;i<count;i++){
        p.phase=phases[i];p.phase_slot=i;
        if(scene){p.scene_index=first+i;p.scene_pair_end=first+count;p.scene_final=final&&i+1==count;}
        batch->phases[i]=p;
    }
    return batch;
}
static inline bool ambient_svp_attach_batch_phase(picture_t *out,struct ambient_svp_pair_batch *batch,unsigned slot)
{
    if(!out||!batch||slot>=batch->count)return false;
    struct ambient_svp_pair *p=&batch->phases[slot];
    atomic_fetch_add_explicit(&batch->refs,1,memory_order_relaxed);
    struct vlc_ancillary *anc=vlc_ancillary_CreateWithFreeCb(p,AMBIENT_SVP_PAIR_ID,ambient_svp_pair_free);
    if(!anc){ambient_svp_pair_free(p);return false;}
    int rc=picture_AttachAncillary(out,anc);
    vlc_ancillary_Release(anc);
    return rc==VLC_SUCCESS;
}
#endif
