/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifndef SVP_VK_POOL_VIEWS_H
#define SVP_VK_POOL_VIEWS_H
#include "svp_vk_job_views.h"
#include <stdbool.h>
#include <stdint.h>
#include <string.h>

#define SVP_VK_POOL_VIEWS 16
#define SVP_VK_POOL_HINTS 256
/* Only for an owned FFmpeg internal frame pool: its images remain alive until
 * pool destruction. Invalidate BEFORE dropping the owner's pool reference;
 * outstanding jobs retain their frames until their view leases are released. */
typedef struct {
    SvpVkJobView key;
    unsigned users;
    bool current;
} SvpVkPoolView;
/* Storage belongs to the owner and must remain at a stable address until
 * every lease is retired. A zero-capacity cache safely bypasses reuse. */
typedef struct {
    SvpVkPoolView *entries;
    unsigned capacity,next;
    // Slot+1, never authoritative: collisions and stale entries fall back.
    uint8_t hints[SVP_VK_POOL_HINTS];
} SvpVkPoolViews;
typedef struct { VkImageView view; SvpVkPoolView *entry; } SvpVkViewLease;

static inline void svp_vk_pool_view_drop(VkDevice device,PFN_vkDestroyImageView destroy,SvpVkPoolView *e)
{
    if(e->key.view) destroy(device,e->key.view,NULL);
    *e=(SvpVkPoolView){0};
}
static inline unsigned svp_vk_pool_view_bucket(VkImage image,VkFormat format,VkImageAspectFlags aspect)
{
    // Vulkan non-dispatchable handles are either pointers or uint64_t.
    // Copy their representation without truncating handles on ARMv7.
    uint64_t bits=0;
    memcpy(&bits,&image,sizeof(image));
    uint32_t mix=(uint32_t)bits^(uint32_t)(bits>>32)^
        (uint32_t)format*0x9e3779b9u^(uint32_t)aspect*0x85ebca6bu;
    mix^=mix>>16;mix*=0x7feb352du;mix^=mix>>15;
    return mix&(SVP_VK_POOL_HINTS-1);
}
static inline bool svp_vk_pool_view_matches(const SvpVkPoolView *e,VkImage image,VkFormat format,VkImageAspectFlags aspect)
{
    return e->current && e->key.image==image && e->key.format==format && e->key.aspect==aspect;
}
static inline void svp_vk_pool_view_hint(SvpVkPoolViews *cache,unsigned bucket,const SvpVkPoolView *e)
{
    unsigned pos=(unsigned)(e-cache->entries);
    cache->hints[bucket]=pos<UINT8_MAX?(uint8_t)(pos+1):0;
}
static inline SvpVkViewLease svp_vk_pool_view_get(SvpVkPoolViews *cache,VkDevice device,
    PFN_vkCreateImageView create,PFN_vkDestroyImageView destroy,VkImage image,VkFormat format,VkImageAspectFlags aspect)
{
    unsigned bucket=svp_vk_pool_view_bucket(image,format,aspect);
    unsigned hint=cache->hints[bucket];
    if(hint && hint<=cache->capacity) {
        SvpVkPoolView *e=&cache->entries[hint-1];
        if(svp_vk_pool_view_matches(e,image,format,aspect)) {
            e->users++;
            return (SvpVkViewLease){e->key.view,e};
        }
    }
    SvpVkPoolView *empty=NULL,*idle=NULL;
    unsigned pos=cache->next;
    for(unsigned i=0;i<cache->capacity;i++) {
        SvpVkPoolView *e=&cache->entries[pos];
        if(++pos==cache->capacity) pos=0;
        if(svp_vk_pool_view_matches(e,image,format,aspect)) {
            svp_vk_pool_view_hint(cache,bucket,e);
            e->users++;
            return (SvpVkViewLease){e->key.view,e};
        }
        if(!e->key.view && !empty) empty=e;
        else if(e->key.view && !e->users && !idle) idle=e;
    }
    VkImageView view=svp_vk_create_2d_view(device,create,image,format,aspect);
    if(!view) return (SvpVkViewLease){0};
    SvpVkPoolView *e=empty?empty:idle;
    if(e) {
        svp_vk_pool_view_drop(device,destroy,e);
        *e=(SvpVkPoolView){.key={image,format,aspect,view},.users=1,.current=true};
        svp_vk_pool_view_hint(cache,bucket,e);
        cache->next=(unsigned)(e-cache->entries)+1;
        if(cache->next==cache->capacity) cache->next=0;
    }
    // Saturation is not an import failure: the lease owns an uncached view.
    return (SvpVkViewLease){view,e};
}
static inline void svp_vk_pool_view_release(VkDevice device,PFN_vkDestroyImageView destroy,SvpVkViewLease *lease)
{
    if(!lease->view) return;
    SvpVkPoolView *e=lease->entry;
    if(!e) destroy(device,lease->view,NULL);
    else if(!--e->users && !e->current) svp_vk_pool_view_drop(device,destroy,e);
    *lease=(SvpVkViewLease){0};
}
static inline void svp_vk_pool_views_invalidate(SvpVkPoolViews *cache,VkDevice device,PFN_vkDestroyImageView destroy)
{
    cache->next=0;
    memset(cache->hints,0,sizeof(cache->hints));
    for(unsigned i=0;i<cache->capacity;i++) {
        SvpVkPoolView *e=&cache->entries[i];
        e->current=false;
        if(!e->users) svp_vk_pool_view_drop(device,destroy,e);
    }
}
#endif
