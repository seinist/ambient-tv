#pragma once
#include <vulkan/vulkan.h>
#include "conversion_key.h"
#include <array>

namespace ambient::vlc_ahb {

// Fixed conversion target contract. Capability data belongs to the physical
// device generation, not an individual VkImage. Actual requirements, memory
// masks and allocation-size accounting still belong to each newly created image.
class TargetFormatCache {
public:
    static constexpr VkImageUsageFlags usage =
        VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;

    VkResult check(VkPhysicalDevice physical, VkFormat format, uint32_t width, uint32_t height,
                   PFN_vkGetPhysicalDeviceFormatProperties query_format,
                   PFN_vkGetPhysicalDeviceImageFormatProperties query_image) {
        if (!physical || !query_format || !query_image || !width || !height)
            return VK_ERROR_INITIALIZATION_FAILED;
        if (physical_ != physical) {
            entries_ = {};
            physical_ = physical;
        }
        auto *entry = find(format);
        if (!entry) return VK_ERROR_FORMAT_NOT_SUPPORTED;
        if (!entry->valid) {
            VkFormatProperties props{};
            query_format(physical, format, &props);
            constexpr VkFormatFeatureFlags needed = VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT |
                VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
            if ((props.optimalTilingFeatures & needed) != needed)
                return VK_ERROR_FORMAT_NOT_SUPPORTED;
            VkImageFormatProperties limits{};
            const VkResult result = query_image(physical, format, VK_IMAGE_TYPE_2D,
                VK_IMAGE_TILING_OPTIMAL, usage, 0, &limits);
            if (result != VK_SUCCESS) return result;
            if (!limits.maxExtent.width || !limits.maxExtent.height ||
                limits.maxExtent.depth < 1 || limits.maxMipLevels < 1 || limits.maxArrayLayers < 1 ||
                !(limits.sampleCounts & VK_SAMPLE_COUNT_1_BIT))
                return VK_ERROR_FORMAT_NOT_SUPPORTED;
            entry->limits = limits;
            entry->valid = true;
        }
        // Never cache a decision for a particular extent.
        if (width > entry->limits.maxExtent.width || height > entry->limits.maxExtent.height)
            return VK_ERROR_FORMAT_NOT_SUPPORTED;
        return VK_SUCCESS;
    }
private:
    struct Entry {
        VkImageFormatProperties limits{};
        bool valid{};
    };
    Entry *find(VkFormat format) {
        switch (format) {
            case VK_FORMAT_R8G8B8A8_UNORM: return &entries_[0];
            case VK_FORMAT_B8G8R8A8_UNORM: return &entries_[1];
            case VK_FORMAT_R16G16B16A16_UNORM: return &entries_[2];
            case VK_FORMAT_R16G16B16A16_SFLOAT: return &entries_[3];
            default: return nullptr;
        }
    }
    VkPhysicalDevice physical_{};
    std::array<Entry, 4> entries_{};
};

struct TargetDispatch {
    PFN_vkGetPhysicalDeviceFormatProperties format_properties{};
    PFN_vkGetPhysicalDeviceMemoryProperties memory_properties{};
    PFN_vkCreateImage create_image{};
    PFN_vkDestroyImage destroy_image{};
    PFN_vkGetImageMemoryRequirements memory_requirements{};
    PFN_vkAllocateMemory allocate_memory{};
    PFN_vkFreeMemory free_memory{};
    PFN_vkBindImageMemory bind_image{};
    PFN_vkCreateImageView create_view{};
    PFN_vkDestroyImageView destroy_view{};
    PFN_vkGetPhysicalDeviceImageFormatProperties image_format_properties{};
    DeviceMemoryPropertiesCache *shared_memory{};
    ambient::vulkan::VideoImageAllocationLedger *shared_budget{};
    TargetFormatCache *shared_formats{};
    bool valid() const {
        return format_properties && memory_properties && create_image && destroy_image &&
            memory_requirements && allocate_memory && free_memory && bind_image &&
            create_view && destroy_view && image_format_properties;
    }
};

// One reusable device-local conversion output. No host mapping or staging.
// Owner must retire both the external submission AND libplacebo's use before
// recreating/destroying this target. It is not safe to destroy a held wrapper's image.
class RgbTarget {
public:
    static constexpr VkImageUsageFlags usage = TargetFormatCache::usage;

    RgbTarget(VkPhysicalDevice physical, VkDevice device, TargetDispatch dispatch)
        : physical_(physical), device_(device), d_(dispatch) {}
    RgbTarget(const RgbTarget &) = delete;
    RgbTarget &operator=(const RgbTarget &) = delete;
    ~RgbTarget() { reset(); }

    // Only call on a fully retired slot. Identical dimensions reuse the image.
    VkResult ensure(uint32_t width, uint32_t height, VkFormat format) {
        if (!physical_ || !device_ || !d_.valid() || !width || !height)
            return VK_ERROR_INITIALIZATION_FAILED;
        if (image_ && width_ == width && height_ == height && format_ == format)
            return VK_SUCCESS;
        // Standalone callers without a generation owner retain fresh queries.
        TargetFormatCache temporary;
        auto &formats = d_.shared_formats ? *d_.shared_formats : temporary;
        VkResult result = formats.check(physical_, format, width, height,
            d_.format_properties, d_.image_format_properties);
        if (result != VK_SUCCESS) return result;

        reset();
        VkImageCreateInfo ci{};
        ci.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
        ci.imageType = VK_IMAGE_TYPE_2D;
        ci.format = format;
        ci.extent = {width, height, 1};
        ci.mipLevels = ci.arrayLayers = 1;
        ci.samples = VK_SAMPLE_COUNT_1_BIT;
        ci.tiling = VK_IMAGE_TILING_OPTIMAL;
        ci.usage = usage;
        ci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        ci.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        result = d_.create_image(device_, &ci, nullptr, &image_);
        if (result != VK_SUCCESS) return fail(result);
        VkMemoryRequirements req{};
        d_.memory_requirements(device_, image_, &req);
        auto &cache = d_.shared_memory ? *d_.shared_memory : local_memory_;
        const uint32_t index = non_transient_memory_type(req.memoryTypeBits,
            cache.get(physical_, d_.memory_properties), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        if (index == VK_MAX_MEMORY_TYPES)
            return fail(VK_ERROR_FEATURE_NOT_PRESENT);
        if (d_.shared_budget) {
            if (!d_.shared_budget->reserve(req.size)) return fail(VK_ERROR_OUT_OF_DEVICE_MEMORY);
            charged_bytes_ = req.size;
        }
        VkMemoryDedicatedAllocateInfo dedicated{};
        dedicated.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO;
        dedicated.image = image_;
        VkMemoryAllocateInfo ai{};
        ai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
        ai.pNext = &dedicated;
        ai.allocationSize = req.size;
        ai.memoryTypeIndex = index;
        result = d_.allocate_memory(device_, &ai, nullptr, &memory_);
        if (result != VK_SUCCESS) return fail(result);
        result = d_.bind_image(device_, image_, memory_, 0);
        if (result != VK_SUCCESS) return fail(result);
        VkImageViewCreateInfo vi{};
        vi.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;
        vi.image = image_;
        vi.viewType = VK_IMAGE_VIEW_TYPE_2D;
        vi.format = format;
        vi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        result = d_.create_view(device_, &vi, nullptr, &view_);
        if (result != VK_SUCCESS) return fail(result);
        width_ = width;
        height_ = height;
        format_ = format;
        return VK_SUCCESS;
    }
    VkImage image() const { return image_; }
    VkImageView view() const { return view_; }
    VkFormat format() const { return format_; }
private:
    VkResult fail(VkResult result) { reset(); return result; }
    void reset() {
        if (view_) d_.destroy_view(device_, view_, nullptr);
        if (image_) d_.destroy_image(device_, image_, nullptr);
        if (memory_) d_.free_memory(device_, memory_, nullptr);
        if (d_.shared_budget && charged_bytes_) d_.shared_budget->release(charged_bytes_);
        charged_bytes_ = 0;
        view_ = VK_NULL_HANDLE;
        image_ = VK_NULL_HANDLE;
        memory_ = VK_NULL_HANDLE;
        width_ = height_ = 0;
        format_ = VK_FORMAT_UNDEFINED;
    }
    VkPhysicalDevice physical_{};
    VkDevice device_{};
    TargetDispatch d_{};
    DeviceMemoryPropertiesCache local_memory_{};
    VkImage image_{};
    VkDeviceMemory memory_{};
    VkDeviceSize charged_bytes_{};
    VkImageView view_{};
    uint32_t width_{}, height_{};
    VkFormat format_ = VK_FORMAT_UNDEFINED;
};
} // namespace ambient::vlc_ahb
