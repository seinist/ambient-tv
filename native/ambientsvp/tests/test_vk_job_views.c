#include <assert.h>
#include <stdint.h>
#include "../include/svp_vk_job_views.h"

static unsigned created,destroyed;
static int fail_create;
static VKAPI_ATTR VkResult VKAPI_CALL create(VkDevice device,const VkImageViewCreateInfo *info,
    const VkAllocationCallbacks *allocator,VkImageView *out)
{
    (void)device;assert(!allocator);
    assert(info->viewType==VK_IMAGE_VIEW_TYPE_2D && info->subresourceRange.levelCount==1 && info->subresourceRange.layerCount==1);
    if(fail_create) return VK_ERROR_OUT_OF_HOST_MEMORY;
    *out=(VkImageView)(uintptr_t)++created;return VK_SUCCESS;
}
static VKAPI_ATTR void VKAPI_CALL destroy(VkDevice device,VkImageView view,const VkAllocationCallbacks *allocator)
{
    (void)device;assert(view && !allocator);destroyed++;
}
int main(void)
{
    SvpVkJobView entries[3]={0};unsigned count=0;
    VkImage image=(VkImage)(uintptr_t)1;
    for(unsigned job=0;job<1000;job++){
        VkImageView a=svp_vk_job_view(VK_NULL_HANDLE,create,entries,&count,3,image,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT);
        assert(a && count==1);
        for(unsigned i=0;i<100;i++) assert(a==svp_vk_job_view(VK_NULL_HANDLE,create,entries,&count,3,image,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT));
        VkImageView b=svp_vk_job_view(VK_NULL_HANDLE,create,entries,&count,3,image,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_1_BIT);
        assert(b && b!=a && count==2);
        fail_create=1;
        assert(!svp_vk_job_view(VK_NULL_HANDLE,create,entries,&count,3,image,VK_FORMAT_R16_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT) && count==2);
        fail_create=0;
        assert(svp_vk_job_view(VK_NULL_HANDLE,create,entries,&count,3,image,VK_FORMAT_R16_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT) && count==3);
        assert(!svp_vk_job_view(VK_NULL_HANDLE,create,entries,&count,3,(VkImage)(uintptr_t)2,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT));
        assert(a==svp_vk_job_view(VK_NULL_HANDLE,create,entries,&count,3,image,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_PLANE_0_BIT));
        svp_vk_job_views_clear(VK_NULL_HANDLE,destroy,entries,&count);
        assert(!count && created==destroyed && !entries[0].view);
        svp_vk_job_views_clear(VK_NULL_HANDLE,destroy,entries,&count);
    }
    assert(created==3000 && destroyed==3000);
    return 0;
}
