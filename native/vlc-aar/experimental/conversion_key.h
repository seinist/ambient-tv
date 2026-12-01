#pragma once
#include <vulkan/vulkan.h>
#include <vulkan/vulkan_android.h>
#if __has_include("ordinary_image_memory.h")
#include "ordinary_image_memory.h"
#else
#include "../../vulkan/ordinary_image_memory.h"
#endif

namespace ambient::vlc_ahb {

// Alias the common renderer-generation cache; callers retain their existing
// owner/thread and device lifetime contracts.
using DeviceMemoryPropertiesCache = ambient::vulkan::DeviceMemoryPropertiesCache;

// Replacement of a fully retired import. Only a proven distinct allocation
// may coexist temporarily with the old import. For unknown AHB identity,
// retire the old import first while the caller still owns the new picture.
// destroy() must clear its argument, including any partially built candidate.
template<class Allocation, class Allocate, class Destroy>
VkResult replace_retired_allocation(Allocation &current, bool allow_overlap,
                                    Allocate allocate, Destroy destroy) {
    Allocation candidate{};
    if (!allow_overlap) destroy(current);
    const VkResult result = allocate(candidate);
    if (result != VK_SUCCESS) {
        destroy(candidate);
        return result;
    }
    if (allow_overlap) destroy(current);
    current = candidate;
    return VK_SUCCESS;
}

// Common policy for ordinary (not protected, not transient) GPU images.
// Required flags are explicit: imported AHBs may be host-visible, while a
// renderer-owned conversion target requires device-local backing.
inline uint32_t non_transient_memory_type(uint32_t bits,
    const VkPhysicalDeviceMemoryProperties &memory, VkMemoryPropertyFlags required = 0) {
    return ambient::vulkan::ordinary_image_memory_type(memory, bits,
        ambient::vulkan::MemoryPreference::FirstCompatible, required);
}

inline uint32_t ahb_memory_type(uint32_t bits, const VkPhysicalDeviceMemoryProperties &memory) {
    return non_transient_memory_type(bits, memory);
}

// Known Vulkan formats also have a nonzero Android external format identifier.
 // Use the external-format import consistently (including P010); never assume
 // that an RGB/depth format contains decoder YCbCr samples.
inline unsigned known_yuv_depth(VkFormat format) {
    switch (format) {
        case VK_FORMAT_G8_B8_R8_3PLANE_420_UNORM:
        case VK_FORMAT_G8_B8R8_2PLANE_420_UNORM:
        case VK_FORMAT_G8_B8_R8_3PLANE_422_UNORM:
        case VK_FORMAT_G8_B8R8_2PLANE_422_UNORM:
        case VK_FORMAT_G8_B8_R8_3PLANE_444_UNORM:
            return 8;
        case VK_FORMAT_G10X6_B10X6_R10X6_3PLANE_420_UNORM_3PACK16:
        case VK_FORMAT_G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16:
        case VK_FORMAT_G10X6_B10X6_R10X6_3PLANE_422_UNORM_3PACK16:
        case VK_FORMAT_G10X6_B10X6R10X6_2PLANE_422_UNORM_3PACK16:
        case VK_FORMAT_G10X6_B10X6_R10X6_3PLANE_444_UNORM_3PACK16:
            return 10;
        case VK_FORMAT_G12X4_B12X4_R12X4_3PLANE_420_UNORM_3PACK16:
        case VK_FORMAT_G12X4_B12X4R12X4_2PLANE_420_UNORM_3PACK16:
        case VK_FORMAT_G12X4_B12X4_R12X4_3PLANE_422_UNORM_3PACK16:
        case VK_FORMAT_G12X4_B12X4R12X4_2PLANE_422_UNORM_3PACK16:
        case VK_FORMAT_G12X4_B12X4_R12X4_3PLANE_444_UNORM_3PACK16:
            return 12;
        case VK_FORMAT_G16_B16_R16_3PLANE_420_UNORM:
        case VK_FORMAT_G16_B16R16_2PLANE_420_UNORM:
        case VK_FORMAT_G16_B16_R16_3PLANE_422_UNORM:
        case VK_FORMAT_G16_B16R16_2PLANE_422_UNORM:
        case VK_FORMAT_G16_B16_R16_3PLANE_444_UNORM:
            return 16;
        default: return 0;
    }
}
inline bool supported_decoder_format(VkFormat format, bool high_precision) {
    if (format == VK_FORMAT_UNDEFINED) return true; // opaque depth not observable
    const unsigned depth = known_yuv_depth(format);
    return depth != 0 && (!high_precision || depth >= 10);
}

// The pre-reshape path deliberately accepts only a known P010 native format.
// Opaque external formats cannot establish component ordering or bit depth.
inline bool raw_p010_format(VkFormat format) {
    return format == VK_FORMAT_G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16;
}
// Native 4:2:0 VkImage extents must be multiples of the chroma subsampling
// factors. This applies to the actual allocation, not the visible crop.
inline bool raw_p010_extent_valid(uint32_t width, uint32_t height) {
    return width != 0 && height != 0 && !(width & 1u) && !(height & 1u);
}
inline bool raw_p010_features(VkFormatFeatureFlags features, VkChromaLocation x, VkChromaLocation y) {
    if (!(features & VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT)) return false;
    auto supported = [features](VkChromaLocation location) {
        return location == VK_CHROMA_LOCATION_MIDPOINT ?
            (features & VK_FORMAT_FEATURE_MIDPOINT_CHROMA_SAMPLES_BIT) != 0 :
            location == VK_CHROMA_LOCATION_COSITED_EVEN &&
            (features & VK_FORMAT_FEATURE_COSITED_CHROMA_SAMPLES_BIT) != 0;
    };
    return supported(x) && supported(y);
}

// The native P010 route uses a fixed RGB_IDENTITY/full-range sampler,
// identity swizzles and nearest filtering. Only native format and chroma
// location vary; external-format identifiers are not part of this contract.
inline bool same_native_p010_conversion(const VkAndroidHardwareBufferFormatPropertiesANDROID &a,
                                        const VkAndroidHardwareBufferFormatPropertiesANDROID &b) {
    return raw_p010_format(a.format) && a.format == b.format &&
        a.suggestedXChromaOffset == b.suggestedXChromaOffset &&
        a.suggestedYChromaOffset == b.suggestedYChromaOffset;
}
inline bool native_p010_descriptor_count_valid(uint32_t count) {
    // Vulkan specifies 1..number of planes for a known native format.
    return count >= 1 && count <= 2;
}

// Native P010 import has one fixed image type, usage, tiling and external
// handle contract. Cache only successful physical-device capabilities.
// Each AHB still supplies its own format, extent and chroma locations.
class RawP010Capabilities {
public:
    bool check(VkPhysicalDevice physical,
               PFN_vkGetPhysicalDeviceFormatProperties query_format,
               PFN_vkGetPhysicalDeviceImageFormatProperties2 query_image,
               const VkAndroidHardwareBufferFormatPropertiesANDROID &format,
               uint32_t width, uint32_t height, uint32_t &descriptors) {
        if (!physical || !query_format || !query_image ||
            !raw_p010_format(format.format) || !raw_p010_extent_valid(width, height))
            return false;
        if (physical_ != physical) {
            physical_ = physical;
            valid_ = false;
        }
        if (!valid_) {
            VkFormatProperties format_props{};
            query_format(physical, format.format, &format_props);
            if (!raw_p010_features(format_props.optimalTilingFeatures,
                    format.suggestedXChromaOffset, format.suggestedYChromaOffset))
                return false;
            VkPhysicalDeviceExternalImageFormatInfo external{};
            external.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_IMAGE_FORMAT_INFO;
            external.handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;
            VkPhysicalDeviceImageFormatInfo2 query_info{};
            query_info.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_FORMAT_INFO_2;
            query_info.pNext = &external;
            query_info.format = format.format;
            query_info.type = VK_IMAGE_TYPE_2D;
            query_info.tiling = VK_IMAGE_TILING_OPTIMAL;
            query_info.usage = VK_IMAGE_USAGE_SAMPLED_BIT;
            VkExternalImageFormatProperties external_props{};
            external_props.sType = VK_STRUCTURE_TYPE_EXTERNAL_IMAGE_FORMAT_PROPERTIES;
            VkSamplerYcbcrConversionImageFormatProperties conversion_props{};
            conversion_props.sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_IMAGE_FORMAT_PROPERTIES;
            VkImageFormatProperties2 props{};
            props.sType = VK_STRUCTURE_TYPE_IMAGE_FORMAT_PROPERTIES_2;
            props.pNext = &external_props;
            external_props.pNext = &conversion_props;
            if (query_image(physical, &query_info, &props) != VK_SUCCESS) return false;
            const auto &limits = props.imageFormatProperties;
            if (!native_p010_descriptor_count_valid(conversion_props.combinedImageSamplerDescriptorCount) ||
                !(external_props.externalMemoryProperties.externalMemoryFeatures & VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT) ||
                !(external_props.externalMemoryProperties.compatibleHandleTypes & VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID) ||
                !limits.maxExtent.width || !limits.maxExtent.height || limits.maxExtent.depth < 1 ||
                limits.maxMipLevels < 1 || limits.maxArrayLayers < 1 ||
                !(limits.sampleCounts & VK_SAMPLE_COUNT_1_BIT))
                return false;
            features_ = format_props.optimalTilingFeatures;
            extent_ = limits.maxExtent;
            descriptors_ = conversion_props.combinedImageSamplerDescriptorCount;
            valid_ = true;
        }
        if (!raw_p010_features(features_, format.suggestedXChromaOffset, format.suggestedYChromaOffset) ||
            width > extent_.width || height > extent_.height)
            return false;
        descriptors = descriptors_;
        return true;
    }
private:
    VkPhysicalDevice physical_{};
    VkFormatFeatureFlags features_{};
    VkExtent3D extent_{};
    uint32_t descriptors_{};
    bool valid_{};
};

// Identically defined external YCbCr conversion, independent of AHB identity
// and dimensions. Deliberately include all reported feature flags and component
// swizzles; only reuse when the driver-reported conversion contract is exact.
inline bool same_conversion_format(const VkAndroidHardwareBufferFormatPropertiesANDROID &a,
                                   const VkAndroidHardwareBufferFormatPropertiesANDROID &b) {
    return a.format == b.format && supported_decoder_format(a.format, false) &&
        a.externalFormat != 0 && a.externalFormat == b.externalFormat &&
        a.formatFeatures == b.formatFeatures &&
        a.samplerYcbcrConversionComponents.r == b.samplerYcbcrConversionComponents.r &&
        a.samplerYcbcrConversionComponents.g == b.samplerYcbcrConversionComponents.g &&
        a.samplerYcbcrConversionComponents.b == b.samplerYcbcrConversionComponents.b &&
        a.samplerYcbcrConversionComponents.a == b.samplerYcbcrConversionComponents.a &&
        a.suggestedYcbcrModel == b.suggestedYcbcrModel &&
        a.suggestedYcbcrRange == b.suggestedYcbcrRange &&
        a.suggestedXChromaOffset == b.suggestedXChromaOffset &&
        a.suggestedYChromaOffset == b.suggestedYChromaOffset;
}

} // namespace ambient::vlc_ahb
