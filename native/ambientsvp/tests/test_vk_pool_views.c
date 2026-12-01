/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include <assert.h>
#include <stdint.h>
#include "svp_vk_pool_views.h"

static unsigned created,destroyed;
static bool live[250000],fail;
static VKAPI_ATTR VkResult VKAPI_CALL create(VkDevice device,const VkImageViewCreateInfo *info,
    const VkAllocationCallbacks *allocator,VkImageView *out)
{
    (void)device;assert(!allocator && info->image);
    if(fail)return VK_ERROR_OUT_OF_HOST_MEMORY;
    assert(++created<sizeof(live)/sizeof(*live));
    live[created]=true;*out=(VkImageView)(uintptr_t)created;return VK_SUCCESS;
}
static VKAPI_ATTR void VKAPI_CALL destroy(VkDevice device,VkImageView view,const VkAllocationCallbacks *allocator)
{
    (void)device;assert(!allocator && live[(uintptr_t)view]);
    live[(uintptr_t)view]=false;destroyed++;
}
static SvpVkViewLease get(SvpVkPoolViews *cache,unsigned image,VkFormat format,VkImageAspectFlags aspect)
{ return svp_vk_pool_view_get(cache,VK_NULL_HANDLE,create,destroy,(VkImage)(uintptr_t)image,format,aspect); }
static void release(SvpVkViewLease *lease)
{ svp_vk_pool_view_release(VK_NULL_HANDLE,destroy,lease);assert(!lease->view && !lease->entry); }
static void invalidate(SvpVkPoolViews *cache)
{ svp_vk_pool_views_invalidate(cache,VK_NULL_HANDLE,destroy); }
int main(void)
{
    for(unsigned round=0;round<1000;round++) {
        SvpVkPoolView storage[SVP_VK_POOL_VIEWS]={0};
        SvpVkPoolViews cache={.entries=storage,.capacity=SVP_VK_POOL_VIEWS};
        SvpVkViewLease old=get(&cache,1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT);
        VkImageView old_view=old.view;
        for(unsigned i=0;i<100;i++) {
            SvpVkViewLease hit=get(&cache,1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT);
            assert(hit.view==old_view);release(&hit);
        }
        SvpVkViewLease plane=get(&cache,1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_1_BIT);
        assert(plane.view!=old_view);release(&plane);
        SvpVkViewLease depth=get(&cache,1,VK_FORMAT_R16_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT);
        assert(depth.view!=old_view);release(&depth);
        invalidate(&cache);assert(live[(uintptr_t)old_view]);
        SvpVkViewLease fresh=get(&cache,1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT);
        assert(fresh.view!=old_view);release(&old);assert(!live[(uintptr_t)old_view]);
        release(&fresh);
        unsigned before=created;
        fresh=get(&cache,1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT);
        assert(created==before);release(&fresh);
        SvpVkViewLease leases[SVP_VK_POOL_VIEWS+1];
        for(unsigned i=0;i<SVP_VK_POOL_VIEWS+1;i++) {
            leases[i]=get(&cache,i+2,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT);
            assert(leases[i].view && (!!leases[i].entry==(i<SVP_VK_POOL_VIEWS)));
        }
        fail=true;assert(!get(&cache,100,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT).view);fail=false;
        invalidate(&cache);
        for(unsigned i=0;i<SVP_VK_POOL_VIEWS+1;i++) {
            assert(live[(uintptr_t)leases[i].view]);release(&leases[i]);release(&leases[i]);
        }
        invalidate(&cache);assert(created==destroyed);
    }
    // With no busy entries, sequential misses must replace every slot,
    // not repeatedly evict the same slot and leave old images stranded.
    for(unsigned round=0;round<1000;round++) {
        SvpVkPoolView storage[SVP_VK_POOL_VIEWS]={0};
        SvpVkPoolViews cache={.entries=storage,.capacity=SVP_VK_POOL_VIEWS};
        VkImageView first[SVP_VK_POOL_VIEWS];
        for(unsigned i=0;i<SVP_VK_POOL_VIEWS;i++) {
            SvpVkViewLease lease=get(&cache,i+1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
            first[i]=lease.view;release(&lease);
        }
        for(unsigned i=0;i<SVP_VK_POOL_VIEWS;i++) {
            SvpVkViewLease lease=get(&cache,i+1+SVP_VK_POOL_VIEWS,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
            assert(!live[(uintptr_t)first[i]]);release(&lease);
        }
        unsigned before=created;
        for(unsigned i=0;i<SVP_VK_POOL_VIEWS;i++) {
            SvpVkViewLease lease=get(&cache,i+1+SVP_VK_POOL_VIEWS,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
            release(&lease);
        }
        assert(created==before);
        invalidate(&cache);assert(created==destroyed);
    }
    // Four outstanding jobs, eight output phases each, one to three planes.
    for(unsigned planes=1;planes<=3;planes++) {
        unsigned capacity=4*8*planes;
        SvpVkPoolView storage[4*8*3]={0};
        SvpVkPoolViews cache={.entries=storage,.capacity=capacity};
        SvpVkViewLease leases[4*8*3];
        unsigned before=created;
        for(unsigned round=0;round<1000;round++) {
            for(unsigned i=0;i<capacity;i++) {
                leases[i]=get(&cache,i+1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
                assert(leases[i].view && leases[i].entry);
            }
            for(unsigned i=0;i<capacity;i++) release(&leases[i]);
            assert(created==before+capacity);
        }
        invalidate(&cache);assert(created==destroyed);
    }
    // Force direct-index collisions, stale eviction hints and generation changes.
    for(unsigned round=0;round<1000;round++) {
        SvpVkPoolView storage[2]={0};
        SvpVkPoolViews cache={.entries=storage,.capacity=2};
        unsigned bucket=svp_vk_pool_view_bucket((VkImage)(uintptr_t)1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
        unsigned other=2;
        while(svp_vk_pool_view_bucket((VkImage)(uintptr_t)other,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT)!=bucket) other++;
        SvpVkViewLease a=get(&cache,1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
        VkImageView av=a.view;release(&a);
        SvpVkViewLease b=get(&cache,other,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
        VkImageView bv=b.view;release(&b);
        unsigned before=created;
        for(unsigned i=0;i<32;i++) {
            a=get(&cache,1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
            assert(a.view==av);release(&a);
            b=get(&cache,other,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
            assert(b.view==bv);release(&b);
        }
        assert(created==before);
        // Force a stale hint after slot 0 was replaced, and verify exact match.
        SvpVkViewLease c=get(&cache,other+1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
        assert(!live[(uintptr_t)av]);release(&c);
        cache.hints[bucket]=1;
        b=get(&cache,other,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
        assert(b.view==bv);release(&b);
        invalidate(&cache);
        assert(!cache.hints[bucket]);
        assert(created==destroyed);
    }
    SvpVkPoolViews disabled={0};
    SvpVkViewLease uncached=get(&disabled,1,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
    assert(uncached.view && !uncached.entry);release(&uncached);
    invalidate(&disabled);assert(created==destroyed);
    return 0;
}
