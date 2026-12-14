/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifndef SVP_MC_ACQUIRE_MATCH_H
#define SVP_MC_ACQUIRE_MATCH_H
#include "ambientsvp_android_vulkan.h"
#include <stddef.h>
#include <stdbool.h>

/* Diagnostics of one acquire: why it ended without a frame, and what the
 * reader last delivered (timestamp in ns, size). Filled only when non-NULL. */
struct svp_mc_acquire_diag {
    const char *outcome;      /* "matched","empty","future","size","stale-exhausted","acquire-error","info-error" */
    int64_t last_timestamp_ns;
    uint32_t last_width,last_height;
    unsigned stale,empty;
};

/* The reader returns ordered leases. Retry only empty/backpressured reads;
 * stale frames are discarded, a future/malformed frame fails closed. Each
 * attempt counts toward the bound, including stale frames and backpressure. */
static inline AmbientSvpMediaFrame *svp_mc_acquire_match_diag(
    const AmbientSvpMediaReader *reader,
    int (*acquire)(const AmbientSvpMediaReader *,AmbientSvpMediaFrame **),
    int (*info)(const AmbientSvpMediaFrame *,AmbientSvpMediaInfo *),
    void (*discard)(AmbientSvpMediaFrame *),
    bool (*retire_progress)(void *),void *context,void (*wait)(void),
    unsigned attempts,int64_t expected,int64_t tolerance,
    uint32_t width,uint32_t height,bool certified_fields,struct svp_mc_acquire_diag *diag)
{
    struct svp_mc_acquire_diag local={0};
    if(!diag)diag=&local;
    *diag=(struct svp_mc_acquire_diag){.outcome="empty",.last_timestamp_ns=-1};
    if(expected<0 || tolerance<0) {diag->outcome="info-error";return NULL;}
    for(unsigned i=0;i<attempts;i++) {
        AmbientSvpMediaFrame *frame=NULL;
        int got=acquire(reader,&frame);
        if(got==0 || got==-2) {
            if(frame) {discard(frame);diag->outcome="acquire-error";return NULL;}
            diag->empty++;
            if(i+1==attempts) break;
            // An empty reader can also be waiting for a retired producer lease.
            // Retry immediately only when retirement actually made progress.
            if(!retire_progress(context)) wait();
            continue;
        }
        if(got!=1 || !frame) {if(frame) discard(frame);diag->outcome="acquire-error";return NULL;}
        AmbientSvpMediaInfo data;
        if(info(frame,&data)<0 || data.timestamp_ns<0) {discard(frame);diag->outcome="info-error";return NULL;}
        diag->last_timestamp_ns=data.timestamp_ns;diag->last_width=data.width;diag->last_height=data.height;
        // Both timestamps are nonnegative, so signed subtraction cannot overflow.
        int64_t delta=data.timestamp_ns-expected;
        if(delta < -tolerance) {discard(frame);diag->stale++;diag->outcome="stale-exhausted";continue;}
        if(delta>tolerance) {discard(frame);diag->outcome="future";return NULL;}
        if(data.width!=width || data.height!=height ||
            (certified_fields && (data.crop_top&3))) {discard(frame);diag->outcome="size";return NULL;}
        diag->outcome="matched";
        return frame;
    }
    return NULL;
}

static inline AmbientSvpMediaFrame *svp_mc_acquire_match(
    const AmbientSvpMediaReader *reader,
    int (*acquire)(const AmbientSvpMediaReader *,AmbientSvpMediaFrame **),
    int (*info)(const AmbientSvpMediaFrame *,AmbientSvpMediaInfo *),
    void (*discard)(AmbientSvpMediaFrame *),
    bool (*retire_progress)(void *),void *context,void (*wait)(void),
    unsigned attempts,int64_t expected,int64_t tolerance,
    uint32_t width,uint32_t height,bool certified_fields)
{
    return svp_mc_acquire_match_diag(reader,acquire,info,discard,retire_progress,context,wait,
        attempts,expected,tolerance,width,height,certified_fields,NULL);
}
#endif
