/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifndef SVP_MC_ACQUIRE_MATCH_H
#define SVP_MC_ACQUIRE_MATCH_H
#include "ambientsvp_android_vulkan.h"
#include <stddef.h>
#include <stdbool.h>

/* The reader returns ordered leases. Retry only empty/backpressured reads;
 * stale frames are discarded, a future/malformed frame fails closed. Each
 * attempt counts toward the bound, including stale frames and backpressure. */
static inline AmbientSvpMediaFrame *svp_mc_acquire_match(
    const AmbientSvpMediaReader *reader,
    int (*acquire)(const AmbientSvpMediaReader *,AmbientSvpMediaFrame **),
    int (*info)(const AmbientSvpMediaFrame *,AmbientSvpMediaInfo *),
    void (*discard)(AmbientSvpMediaFrame *),
    bool (*retire_progress)(void *),void *context,void (*wait)(void),
    unsigned attempts,int64_t expected,int64_t tolerance,
    uint32_t width,uint32_t height,bool certified_fields)
{
    if(expected<0 || tolerance<0) return NULL;
    for(unsigned i=0;i<attempts;i++) {
        AmbientSvpMediaFrame *frame=NULL;
        int got=acquire(reader,&frame);
        if(got==0 || got==-2) {
            if(frame) {discard(frame);return NULL;}
            if(i+1==attempts) break;
            // An empty reader can also be waiting for a retired producer lease.
            // Retry immediately only when retirement actually made progress.
            if(!retire_progress(context)) wait();
            continue;
        }
        if(got!=1 || !frame) {if(frame) discard(frame);return NULL;}
        AmbientSvpMediaInfo data;
        if(info(frame,&data)<0 || data.timestamp_ns<0) {discard(frame);return NULL;}
        // Both timestamps are nonnegative, so signed subtraction cannot overflow.
        int64_t delta=data.timestamp_ns-expected;
        if(delta < -tolerance) {discard(frame);continue;}
        if(delta>tolerance || data.width!=width || data.height!=height ||
            (certified_fields && (data.crop_top&3))) {discard(frame);return NULL;}
        return frame;
    }
    return NULL;
}
#endif
