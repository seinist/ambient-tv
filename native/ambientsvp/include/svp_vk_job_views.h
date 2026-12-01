/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifndef SVP_VK_JOB_VIEWS_H
#define SVP_VK_JOB_VIEWS_H
#include <vulkan/vulkan.h>
#include <stddef.h>

typedef struct {
    VkImage image;
    VkFormat format;
    VkImageAspectFlags aspect;
    VkImageView view;
} SvpVkJobView;

static inline VkImageView svp_vk_create_2d_view(VkDevice device, PFN_vkCreateImageView create,
    VkImage image, VkFormat format, VkImageAspectFlags aspect)
{
    VkImageView view=VK_NULL_HANDLE;
    const VkImageViewCreateInfo info={.sType=VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,.image=image,
        .viewType=VK_IMAGE_VIEW_TYPE_2D,.format=format,
        .subresourceRange={.aspectMask=aspect,.levelCount=1,.layerCount=1}};
    return create(device,&info,NULL,&view)==VK_SUCCESS?view:VK_NULL_HANDLE;
}

/* The job holds frame references for ALL entries until retirement. No cache
 * entry survives that lifetime, so recycled Vulkan handles cannot alias. */
static inline VkImageView svp_vk_job_view(VkDevice device, PFN_vkCreateImageView create,
    SvpVkJobView *entries, unsigned *count, unsigned capacity,
    VkImage image, VkFormat format, VkImageAspectFlags aspect)
{
    for (unsigned i=0;i<*count;i++) {
        const SvpVkJobView *entry=&entries[i];
        if (entry->image==image && entry->format==format && entry->aspect==aspect) return entry->view;
    }
    if (*count>=capacity) return VK_NULL_HANDLE;
    VkImageView view=svp_vk_create_2d_view(device,create,image,format,aspect);
    if (view) entries[(*count)++]=(SvpVkJobView){image,format,aspect,view};
    return view;
}

static inline void svp_vk_job_views_clear(VkDevice device, PFN_vkDestroyImageView destroy,
    SvpVkJobView *entries, unsigned *count)
{
    while (*count) {
        SvpVkJobView *entry=&entries[--*count];
        destroy(device,entry->view,NULL);
        *entry=(SvpVkJobView){0};
    }
}
#endif
