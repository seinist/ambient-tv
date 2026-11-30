// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <vulkan/vulkan.h>
#include <array>
#include <cstdint>
#include "ambient_queue_retirement.h"

namespace ambient::melonds::vk {

using VulkanQueueHealth=QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;

// Vulkan output parameters are not generally defined on failure. Publish
// ownership only after a successful creation, allocation or mapping call.
// This also keeps reset() safe after a partially initialized object.
template<class Handle,class Create>
inline VkResult acquireHandle(Handle& owned,Create&& create) noexcept {
    Handle candidate{};
    const auto r=create(&candidate);
    if(r==VK_SUCCESS)owned=candidate;
    return r;
}

inline bool memoryType(VkPhysicalDevice physical, uint32_t allowed,
                       VkMemoryPropertyFlags required, uint32_t& result) noexcept {
    VkPhysicalDeviceMemoryProperties props{};
    vkGetPhysicalDeviceMemoryProperties(physical, &props);
    for (uint32_t i = 0; i < props.memoryTypeCount; ++i) {
        if ((allowed & (1u << i)) &&
            (props.memoryTypes[i].propertyFlags & required) == required) {
            result = i;
            return true;
        }
    }
    return false;
}

// Exact-size single-mip DS texture, including array textures used for
// captures, sprite flags and the two DS screens. The renderer owns the
// layout ledger and must retire all queue users and layer views before reset.
class RasterImage {
public:
    RasterImage() = default;
    RasterImage(const RasterImage&) = delete;
    RasterImage& operator=(const RasterImage&) = delete;
    ~RasterImage() { reset(); }
    // Query the exact driver allocation requirements without allocating
    // device memory. Used only for budget-constrained texture slabs.
    static VkResult probeAllocation(VkPhysicalDevice physical,VkDevice device,VkFormat format,
                                    VkExtent2D extent,uint32_t layers,VkImageUsageFlags usage,
                                    VkDeviceSize& bytes,VkImageCreateFlags flags=0,VulkanQueueHealth* health=nullptr) noexcept {
        bytes=0;
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if(!physical||!device||format==VK_FORMAT_UNDEFINED||!extent.width||!extent.height||!layers||!usage)
            return VK_ERROR_INITIALIZATION_FAILED;
        VkImageFormatProperties caps{};
        auto r=run([&]{return vkGetPhysicalDeviceImageFormatProperties(physical,format,VK_IMAGE_TYPE_2D,
            VK_IMAGE_TILING_OPTIMAL,usage,flags,&caps);});
        if(r!=VK_SUCCESS)return r;
        if(extent.width>caps.maxExtent.width||extent.height>caps.maxExtent.height||layers>caps.maxArrayLayers)
            return VK_ERROR_FORMAT_NOT_SUPPORTED;
        const auto ci=imageInfo(format,extent,layers,usage,flags);
        VkImage image{};
        r=run([&]{return acquireHandle(image,[&](auto* out){return vkCreateImage(device,&ci,nullptr,out);});});
        VkMemoryRequirements req{};
        if(r==VK_SUCCESS)r=run([&]{vkGetImageMemoryRequirements(device,image,&req);return VK_SUCCESS;});
        if(image)vkDestroyImage(device,image,nullptr);
        if(r!=VK_SUCCESS)return r;
        uint32_t type{};
        r=run([&]{return memoryType(physical,req.memoryTypeBits,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,type)?
            VK_SUCCESS:VK_ERROR_FEATURE_NOT_PRESENT;});
        if(r!=VK_SUCCESS)return r;
        bytes=req.size;return bytes?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
    }
    VkResult initialize(VkPhysicalDevice physical, VkDevice device, VkFormat format,
                        VkExtent2D extent, uint32_t layers, VkImageUsageFlags usage,
                        VkImageAspectFlags sampledAspect, bool arrayView = false,
                        VkImageCreateFlags flags = 0,
                        VkDeviceSize allocationLimit = UINT64_MAX,
                        VkDeviceSize* budgetRequired = nullptr,VulkanQueueHealth* health=nullptr) noexcept {
        if(budgetRequired)*budgetRequired=0;
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if (device_ || !physical || !device || format == VK_FORMAT_UNDEFINED ||
            !extent.width || !extent.height || !layers || !usage || !sampledAspect)
            return VK_ERROR_INITIALIZATION_FAILED;
        VkImageFormatProperties caps{};
        auto result = run([&]{return vkGetPhysicalDeviceImageFormatProperties(physical, format, VK_IMAGE_TYPE_2D,
            VK_IMAGE_TILING_OPTIMAL, usage, flags, &caps);});
        if (result != VK_SUCCESS) return result;
        if (extent.width > caps.maxExtent.width || extent.height > caps.maxExtent.height ||
            layers > caps.maxArrayLayers) return VK_ERROR_FORMAT_NOT_SUPPORTED;
        device_ = device;
        format_ = format;
        layers_ = layers;
        extent_ = extent;
        const auto ci=imageInfo(format,extent,layers,usage,flags);
        result = run([&]{return acquireHandle(image_,[&](auto* out){return vkCreateImage(device_, &ci, nullptr, out);});});
        if (result != VK_SUCCESS) return fail(result);
        VkMemoryRequirements requirements{};
        result=run([&]{vkGetImageMemoryRequirements(device_, image_, &requirements);return VK_SUCCESS;});
        if(result!=VK_SUCCESS)return fail(result);
        if(!requirements.size)return fail(VK_ERROR_INITIALIZATION_FAILED);
        if(requirements.size>allocationLimit){
            if(budgetRequired)*budgetRequired=requirements.size;
            return fail(VK_ERROR_OUT_OF_DEVICE_MEMORY);
        }
        VkMemoryAllocateInfo ai{};
        ai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
        ai.allocationSize = requirements.size;
        allocationBytes_ = requirements.size;
        result=run([&]{return memoryType(physical, requirements.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                        ai.memoryTypeIndex)?VK_SUCCESS:VK_ERROR_FEATURE_NOT_PRESENT;});
        if(result!=VK_SUCCESS)return fail(result);
        result = run([&]{return acquireHandle(memory_,[&](auto* out){return vkAllocateMemory(device_, &ai, nullptr, out);});});
        if (result != VK_SUCCESS) return fail(result);
        result = run([&]{return vkBindImageMemory(device_, image_, memory_, 0);});
        if (result != VK_SUCCESS) return fail(result);
        result = run([&]{return makeView(sampledAspect, 0, layers, layers == 1 && !arrayView ? VK_IMAGE_VIEW_TYPE_2D :
                          VK_IMAGE_VIEW_TYPE_2D_ARRAY, view_);});
        if (result != VK_SUCCESS) return fail(result);
        viewInfo_ = viewInfo(sampledAspect,0,layers,layers==1&&!arrayView?
            VK_IMAGE_VIEW_TYPE_2D:VK_IMAGE_VIEW_TYPE_2D_ARRAY);
        return VK_SUCCESS;
    }
    const VkImageViewCreateInfo& createInfo() const noexcept { return viewInfo_; }
    VkResult layerView(uint32_t layer, VkImageAspectFlags aspect, VkImageView& output) const noexcept {
        if (!image_ || output || layer >= layers_ || !aspect) return VK_ERROR_INITIALIZATION_FAILED;
        return makeView(aspect, layer, 1, VK_IMAGE_VIEW_TYPE_2D, output);
    }
    VkDeviceSize allocationBytes() const noexcept { return allocationBytes_; }
    VkImage image() const noexcept { return image_; }
    VkImageView view() const noexcept { return view_; }
    VkExtent2D extent() const noexcept { return extent_; }
    void reset() noexcept {
        if (!device_) return;
        if (view_) vkDestroyImageView(device_, view_, nullptr);
        if (image_) vkDestroyImage(device_, image_, nullptr);
        if (memory_) vkFreeMemory(device_, memory_, nullptr);
        device_ = VK_NULL_HANDLE;
        view_ = VK_NULL_HANDLE;
        image_ = VK_NULL_HANDLE;
        memory_ = VK_NULL_HANDLE;
        format_ = VK_FORMAT_UNDEFINED;
        layers_ = 0;
        allocationBytes_ = 0;
        extent_ = {};
        viewInfo_ = {};
    }
private:
    static VkImageCreateInfo imageInfo(VkFormat format,VkExtent2D extent,uint32_t layers,
                                      VkImageUsageFlags usage,VkImageCreateFlags flags) noexcept {
        VkImageCreateInfo ci{};
        ci.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
        ci.flags = flags;
        ci.imageType = VK_IMAGE_TYPE_2D;
        ci.format = format;
        ci.extent = {extent.width, extent.height, 1};
        ci.mipLevels = 1;
        ci.arrayLayers = layers;
        ci.samples = VK_SAMPLE_COUNT_1_BIT;
        ci.tiling = VK_IMAGE_TILING_OPTIMAL;
        ci.usage = usage;
        ci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        ci.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        return ci;
    }
    VkResult fail(VkResult r) noexcept { reset(); return r; }
    VkImageViewCreateInfo viewInfo(VkImageAspectFlags aspect, uint32_t base, uint32_t count,
                      VkImageViewType type) const noexcept {
        VkImageViewCreateInfo ci{};
        ci.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;
        ci.image = image_;
        ci.viewType = type;
        ci.format = format_;
        ci.subresourceRange = {aspect, 0, 1, base, count};
        return ci;
    }
    VkResult makeView(VkImageAspectFlags aspect,uint32_t base,uint32_t count,
                      VkImageViewType type,VkImageView& result) const noexcept {
        const auto ci=viewInfo(aspect,base,count,type);
        return acquireHandle(result,[&](auto* out){return vkCreateImageView(device_,&ci,nullptr,out);});
    }
    VkDevice device_ = VK_NULL_HANDLE;
    VkImage image_ = VK_NULL_HANDLE;
    VkDeviceMemory memory_ = VK_NULL_HANDLE;
    VkImageView view_ = VK_NULL_HANDLE;
    VkImageViewCreateInfo viewInfo_{};
    VkFormat format_ = VK_FORMAT_UNDEFINED;
    uint32_t layers_ = 0;
    VkDeviceSize allocationBytes_ = 0;
    VkExtent2D extent_{};
};

struct TargetAttachment {
    VkImageView view = VK_NULL_HANDLE;
    VkFormat format = VK_FORMAT_UNDEFINED;
    VkAttachmentLoadOp load = VK_ATTACHMENT_LOAD_OP_LOAD;
    VkAttachmentLoadOp stencilLoad = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
    VkAttachmentStoreOp stencilStore = VK_ATTACHMENT_STORE_OP_DONT_CARE;
    VkImageLayout initial = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    VkImageLayout final = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
};

// Borrowed attachments; supports color/attribute MRT, sprite depth, capture
// layers and the dual-screen output. Caller controls load/store semantics
// and records explicit inter-pass visibility/layout barriers.
class RasterTarget {
public:
    RasterTarget() = default;
    RasterTarget(const RasterTarget&) = delete;
    RasterTarget& operator=(const RasterTarget&) = delete;
    ~RasterTarget() { reset(); }
    VkResult initialize(VkDevice device, VkExtent2D extent,
                        const TargetAttachment* colors, uint32_t count,
                        const TargetAttachment* depth = nullptr,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if (device_ || !device || !extent.width || !extent.height || !colors || !count || count > 2)
            return VK_ERROR_INITIALIZATION_FAILED;
        std::array<VkAttachmentDescription,3> descriptions{};
        std::array<VkImageView,3> views{};
        std::array<VkAttachmentReference,2> refs{};
        VkAttachmentReference depthRef{count, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL};
        const uint32_t total = count + uint32_t(depth != nullptr);
        for (uint32_t i = 0; i < total; ++i) {
            const auto& a = i < count ? colors[i] : *depth;
            if (!a.view || a.format == VK_FORMAT_UNDEFINED ||
                (a.initial == VK_IMAGE_LAYOUT_UNDEFINED &&
                 (a.load == VK_ATTACHMENT_LOAD_OP_LOAD || a.stencilLoad == VK_ATTACHMENT_LOAD_OP_LOAD)) ||
                a.final == VK_IMAGE_LAYOUT_UNDEFINED) return VK_ERROR_INITIALIZATION_FAILED;
            auto& desc = descriptions[i];
            desc.format = a.format;
            desc.samples = VK_SAMPLE_COUNT_1_BIT;
            desc.loadOp = a.load;
            desc.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
            desc.stencilLoadOp = a.stencilLoad;
            desc.stencilStoreOp = a.stencilStore;
            desc.initialLayout = a.initial;
            desc.finalLayout = a.final;
            views[i] = a.view;
            if (i < count) refs[i] = {i, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        }
        device_ = device;
        health_ = health;
        extent_ = extent;
        attachmentCount_ = total;
        VkSubpassDescription sub{};
        sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
        sub.colorAttachmentCount = count;
        sub.pColorAttachments = refs.data();
        sub.pDepthStencilAttachment = depth ? &depthRef : nullptr;
        VkRenderPassCreateInfo rp{};
        rp.sType = VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO;
        rp.attachmentCount = total;
        rp.pAttachments = descriptions.data();
        rp.subpassCount = 1;
        rp.pSubpasses = &sub;
        auto r = run([&]{return acquireHandle(pass_,[&](auto* out){return vkCreateRenderPass(device_, &rp, nullptr, out);});});
        if (r != VK_SUCCESS) return fail(r);
        VkFramebufferCreateInfo fb{};
        fb.sType = VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO;
        fb.renderPass = pass_;
        fb.attachmentCount = total;
        fb.pAttachments = views.data();
        fb.width = extent.width;
        fb.height = extent.height;
        fb.layers = 1;
        r = run([&]{return acquireHandle(framebuffer_,[&](auto* out){return vkCreateFramebuffer(device_, &fb, nullptr, out);});});
        if (r != VK_SUCCESS) return fail(r);
        return VK_SUCCESS;
    }
    VkRenderPass pass() const noexcept { return pass_; }
    bool begin(VkCommandBuffer cmd, const VkClearValue* clear, uint32_t count) const noexcept {
        if ((health_&&health_->lost()) || !cmd || !framebuffer_ || count != attachmentCount_ || !clear) return false;
        VkRenderPassBeginInfo begin{};
        begin.sType = VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO;
        begin.renderPass = pass_;
        begin.framebuffer = framebuffer_;
        begin.renderArea = {{0,0},extent_};
        begin.clearValueCount = count;
        begin.pClearValues = clear;
        vkCmdBeginRenderPass(cmd, &begin, VK_SUBPASS_CONTENTS_INLINE);
        return !health_||!health_->lost();
    }
    void reset() noexcept {
        if (!device_) return;
        if (framebuffer_) vkDestroyFramebuffer(device_, framebuffer_, nullptr);
        if (pass_) vkDestroyRenderPass(device_, pass_, nullptr);
        framebuffer_ = VK_NULL_HANDLE;
        pass_ = VK_NULL_HANDLE;
        device_ = VK_NULL_HANDLE;
        attachmentCount_ = 0;
        extent_ = {};
        health_ = nullptr;
    }
private:
    VkResult fail(VkResult r) noexcept { reset(); return r; }
    VkDevice device_ = VK_NULL_HANDLE;
    VulkanQueueHealth* health_=nullptr;
    VkRenderPass pass_ = VK_NULL_HANDLE;
    VkFramebuffer framebuffer_ = VK_NULL_HANDLE;
    VkExtent2D extent_{};
    uint32_t attachmentCount_ = 0;
};

} // namespace ambient::melonds::vk
