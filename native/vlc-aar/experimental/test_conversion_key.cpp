#include "conversion_key.h"
#include "rgb_target.h"
#include <cassert>
#include <initializer_list>
using namespace ambient::vlc_ahb;

namespace {
int image_creates;
int memory_queries;
int memory_allocations;
int format_queries, image_format_queries;
bool create_success;
uint32_t image_memory_bits = 8;
VkImageFormatProperties image_limits{};
VkResult format_result = VK_SUCCESS;
VKAPI_ATTR void VKAPI_CALL format_properties(VkPhysicalDevice, VkFormat, VkFormatProperties *out) {
    ++format_queries;
    out->optimalTilingFeatures = VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
}
VKAPI_ATTR VkResult VKAPI_CALL image_format_properties(VkPhysicalDevice, VkFormat, VkImageType type,
    VkImageTiling tiling, VkImageUsageFlags usage, VkImageCreateFlags flags, VkImageFormatProperties *out) {
    assert(type == VK_IMAGE_TYPE_2D && tiling == VK_IMAGE_TILING_OPTIMAL && usage == RgbTarget::usage && flags == 0);
    ++image_format_queries;
    *out = image_limits;
    return format_result;
}
VKAPI_ATTR void VKAPI_CALL memory_properties(VkPhysicalDevice, VkPhysicalDeviceMemoryProperties *out) {
    ++memory_queries;
    out->memoryTypeCount = 4;
    out->memoryTypes[0].propertyFlags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
    out->memoryTypes[1].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_PROTECTED_BIT;
    out->memoryTypes[2].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT;
    out->memoryTypes[3].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
}
VKAPI_ATTR VkResult VKAPI_CALL create_image(VkDevice, const VkImageCreateInfo *, const VkAllocationCallbacks *, VkImage *out) {
    ++image_creates;
    if (!create_success) return VK_ERROR_OUT_OF_DEVICE_MEMORY;
    *out = (VkImage)uintptr_t(image_creates);
    return VK_SUCCESS;
}
VKAPI_ATTR void VKAPI_CALL destroy_image(VkDevice, VkImage, const VkAllocationCallbacks *) {}
VKAPI_ATTR void VKAPI_CALL memory_requirements(VkDevice, VkImage, VkMemoryRequirements *out) {
    out->size = 4096;
    out->alignment = 256;
    out->memoryTypeBits = image_memory_bits;
}
VKAPI_ATTR VkResult VKAPI_CALL allocate_memory(VkDevice, const VkMemoryAllocateInfo *info, const VkAllocationCallbacks *, VkDeviceMemory *out) {
    assert(create_success && info->memoryTypeIndex == 3 && info->allocationSize == 4096);
    *out = (VkDeviceMemory)uintptr_t(++memory_allocations);
    return VK_SUCCESS;
}
VKAPI_ATTR void VKAPI_CALL free_memory(VkDevice, VkDeviceMemory, const VkAllocationCallbacks *) {}
VKAPI_ATTR VkResult VKAPI_CALL bind_image(VkDevice, VkImage, VkDeviceMemory, VkDeviceSize) {
    assert(create_success); return VK_SUCCESS;
}
VKAPI_ATTR VkResult VKAPI_CALL create_view(VkDevice, const VkImageViewCreateInfo *, const VkAllocationCallbacks *, VkImageView *out) {
    assert(create_success); *out = (VkImageView)uintptr_t(memory_allocations); return VK_SUCCESS;
}
VKAPI_ATTR void VKAPI_CALL destroy_view(VkDevice, VkImageView, const VkAllocationCallbacks *) {}
int p010_format_queries, p010_image_queries;
VkFormatFeatureFlags p010_features;
VkResult p010_result;
uint32_t p010_descriptors;
VKAPI_ATTR void VKAPI_CALL p010_format_properties(VkPhysicalDevice, VkFormat format, VkFormatProperties *out) {
    assert(raw_p010_format(format));
    ++p010_format_queries;
    out->optimalTilingFeatures = p010_features;
}
VKAPI_ATTR VkResult VKAPI_CALL p010_image_properties(VkPhysicalDevice,
    const VkPhysicalDeviceImageFormatInfo2 *info, VkImageFormatProperties2 *out) {
    ++p010_image_queries;
    assert(raw_p010_format(info->format) && info->type == VK_IMAGE_TYPE_2D &&
        info->tiling == VK_IMAGE_TILING_OPTIMAL && info->usage == VK_IMAGE_USAGE_SAMPLED_BIT && !info->flags);
    auto *in = static_cast<const VkPhysicalDeviceExternalImageFormatInfo *>(info->pNext);
    assert(in && in->handleType == VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID);
    auto *external = static_cast<VkExternalImageFormatProperties *>(out->pNext);
    auto *conversion = static_cast<VkSamplerYcbcrConversionImageFormatProperties *>(external->pNext);
    external->externalMemoryProperties.externalMemoryFeatures = VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT;
    external->externalMemoryProperties.compatibleHandleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;
    conversion->combinedImageSamplerDescriptorCount = p010_descriptors;
    out->imageFormatProperties.maxExtent = {3840,2160,1};
    out->imageFormatProperties.maxMipLevels = out->imageFormatProperties.maxArrayLayers = 1;
    out->imageFormatProperties.sampleCounts = VK_SAMPLE_COUNT_1_BIT;
    return p010_result;
}
void test_shared_raw_p010_capabilities() {
    RawP010Capabilities cache;
    auto physical = reinterpret_cast<VkPhysicalDevice>(1);
    VkAndroidHardwareBufferFormatPropertiesANDROID format{};
    format.format = VK_FORMAT_G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16;
    format.suggestedXChromaOffset = format.suggestedYChromaOffset = VK_CHROMA_LOCATION_MIDPOINT;
    p010_features = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_MIDPOINT_CHROMA_SAMPLES_BIT;
    p010_result = VK_ERROR_OUT_OF_HOST_MEMORY;
    p010_descriptors = 2;
    p010_format_queries = p010_image_queries = 0;
    uint32_t count = 0;
    auto check = [&](uint32_t w, uint32_t h) {
        return cache.check(physical, p010_format_properties, p010_image_properties, format, w, h, count);
    };
    assert(!check(1920,1080));
    p010_result = VK_SUCCESS;
    assert(check(1920,1080) && count == 2);
    assert(check(3840,2160) && !check(3842,2160) && !check(1919,1080));
    format.suggestedXChromaOffset = VK_CHROMA_LOCATION_COSITED_EVEN;
    assert(!check(1920,1080));
    assert(p010_format_queries == 2 && p010_image_queries == 2);
    physical = reinterpret_cast<VkPhysicalDevice>(2);
    p010_features |= VK_FORMAT_FEATURE_COSITED_CHROMA_SAMPLES_BIT;
    p010_descriptors = 0;
    assert(!check(1920,1080));
    p010_descriptors = 1;
    assert(check(1920,1080) && count == 1);
    assert(check(1280,720) && p010_format_queries == 4 && p010_image_queries == 4);
}
void test_retired_allocation_replacement() {
    struct Allocation { int handle{}; };
    for (bool overlap : {false, true}) {
        for (int failure_stage = 0; failure_stage < 3; ++failure_stage) {
            Allocation current{1};
            int live = 1, old_destroyed = 0, candidate_destroyed = 0;
            auto destroy = [&](Allocation &a) {
                if (a.handle == 1) ++old_destroyed;
                if (a.handle == 2) ++candidate_destroyed;
                if (a.handle) --live;
                a = {};
            };
            auto allocate = [&](Allocation &a) -> VkResult {
                assert(live == (overlap ? 1 : 0));
                if (failure_stage == 1) return VK_ERROR_OUT_OF_DEVICE_MEMORY;
                a.handle = 2;
                ++live;
                if (failure_stage == 2) return VK_ERROR_OUT_OF_DEVICE_MEMORY;
                return VK_SUCCESS;
            };
            const auto result = replace_retired_allocation(current, overlap, allocate, destroy);
            if (failure_stage == 0) {
                assert(result == VK_SUCCESS && current.handle == 2 && live == 1);
                assert(old_destroyed == 1 && candidate_destroyed == 0);
            } else {
                assert(result == VK_ERROR_OUT_OF_DEVICE_MEMORY);
                assert(current.handle == (overlap ? 1 : 0) && live == (overlap ? 1 : 0));
                assert(old_destroyed == (overlap ? 0 : 1));
                assert(candidate_destroyed == (failure_stage == 2 ? 1 : 0));
            }
            destroy(current);
            assert(live == 0 && old_destroyed == 1);
        }
    }
}
void test_target_extent() {
    TargetDispatch d{format_properties,memory_properties,create_image,destroy_image,memory_requirements,
        allocate_memory,free_memory,bind_image,create_view,destroy_view,image_format_properties};
    RgbTarget target(reinterpret_cast<VkPhysicalDevice>(1),reinterpret_cast<VkDevice>(1),d);
    image_limits.maxExtent = {3840,2160,1};
    image_limits.maxMipLevels = image_limits.maxArrayLayers = 1;
    image_limits.sampleCounts = VK_SAMPLE_COUNT_1_BIT;
    assert(target.ensure(3841,2160,VK_FORMAT_R16G16B16A16_UNORM) == VK_ERROR_FORMAT_NOT_SUPPORTED);
    assert(target.ensure(3840,2161,VK_FORMAT_R16G16B16A16_UNORM) == VK_ERROR_FORMAT_NOT_SUPPORTED);
    image_limits.sampleCounts = VK_SAMPLE_COUNT_4_BIT;
    assert(target.ensure(3840,2160,VK_FORMAT_R16G16B16A16_UNORM) == VK_ERROR_FORMAT_NOT_SUPPORTED);
    format_result = VK_ERROR_FORMAT_NOT_SUPPORTED;
    assert(target.ensure(1920,1080,VK_FORMAT_R16G16B16A16_UNORM) == VK_ERROR_FORMAT_NOT_SUPPORTED);
    assert(image_creates == 0);
    format_result = VK_SUCCESS;
    image_limits.sampleCounts = VK_SAMPLE_COUNT_1_BIT;
    assert(target.ensure(3840,2160,VK_FORMAT_R16G16B16A16_UNORM) == VK_ERROR_OUT_OF_DEVICE_MEMORY);
    assert(image_creates == 1);
}
void test_target_memory_reuse() {
    TargetDispatch d{format_properties,memory_properties,create_image,destroy_image,memory_requirements,
        allocate_memory,free_memory,bind_image,create_view,destroy_view,image_format_properties};
    create_success = true;
    memory_queries = memory_allocations = 0;
    image_limits.maxExtent = {3840,2160,1};
    image_limits.maxMipLevels = image_limits.maxArrayLayers = 1;
    image_limits.sampleCounts = VK_SAMPLE_COUNT_1_BIT;
    format_result = VK_SUCCESS;
    RgbTarget target(reinterpret_cast<VkPhysicalDevice>(1),reinterpret_cast<VkDevice>(1),d);
    image_memory_bits = 15;
    assert(target.ensure(1920,1080,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(target.image() && target.view() && memory_queries == 1 && memory_allocations == 1);
    // Identical extent/format needs neither allocation nor a device query.
    assert(target.ensure(1920,1080,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(memory_queries == 1 && memory_allocations == 1);
    // Requirements belong to each image, never to the cached device properties.
    image_memory_bits = 7;
    assert(target.ensure(1280,720,VK_FORMAT_R16G16B16A16_UNORM) == VK_ERROR_FEATURE_NOT_PRESENT);
    assert(!target.image() && !target.view() && memory_queries == 1 && memory_allocations == 1);
    image_memory_bits = 8;
    assert(target.ensure(1280,720,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(memory_queries == 1 && memory_allocations == 2);
    // A different physical/device pair must establish its own cache.
    RgbTarget other(reinterpret_cast<VkPhysicalDevice>(2),reinterpret_cast<VkDevice>(2),d);
    assert(other.ensure(1280,720,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(memory_queries == 2 && memory_allocations == 3);
}
void test_shared_target_formats() {
    TargetFormatCache shared;
    TargetDispatch d{format_properties,memory_properties,create_image,destroy_image,memory_requirements,
        allocate_memory,free_memory,bind_image,create_view,destroy_view,image_format_properties};
    d.shared_formats = &shared;
    auto physical = reinterpret_cast<VkPhysicalDevice>(1);
    auto device = reinterpret_cast<VkDevice>(1);
    create_success = true;
    image_memory_bits = 8;
    image_limits.maxExtent = {3840,2160,1};
    image_limits.maxMipLevels = image_limits.maxArrayLayers = 1;
    image_limits.sampleCounts = VK_SAMPLE_COUNT_1_BIT;
    format_result = VK_SUCCESS;
    format_queries = image_format_queries = 0;
    RgbTarget first(physical, device, d), second(physical, device, d), third(physical, device, d);
    assert(first.ensure(1920,1080,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(second.ensure(1280,720,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(third.ensure(3841,2160,VK_FORMAT_R16G16B16A16_UNORM) == VK_ERROR_FORMAT_NOT_SUPPORTED);
    assert(third.ensure(3840,2160,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(format_queries == 1 && image_format_queries == 1);
    assert(first.ensure(1280,720,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(format_queries == 1 && image_format_queries == 1);
    format_result = VK_ERROR_OUT_OF_HOST_MEMORY;
    assert(first.ensure(1280,720,VK_FORMAT_R16G16B16A16_SFLOAT) == VK_ERROR_OUT_OF_HOST_MEMORY);
    assert(first.format() == VK_FORMAT_R16G16B16A16_UNORM);
    format_result = VK_SUCCESS;
    assert(first.ensure(1280,720,VK_FORMAT_R16G16B16A16_SFLOAT) == VK_SUCCESS);
    assert(format_queries == 3 && image_format_queries == 3);
    RgbTarget other(reinterpret_cast<VkPhysicalDevice>(2),reinterpret_cast<VkDevice>(2),d);
    assert(other.ensure(1280,720,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(format_queries == 4 && image_format_queries == 4);
    assert(second.ensure(640,480,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(format_queries == 5 && image_format_queries == 5);
}
void test_shared_device_memory_cache() {
    DeviceMemoryPropertiesCache shared;
    TargetDispatch d{format_properties,memory_properties,create_image,destroy_image,memory_requirements,
        allocate_memory,free_memory,bind_image,create_view,destroy_view,image_format_properties};
    d.shared_memory = &shared;
    memory_queries = memory_allocations = 0;
    auto physical = reinterpret_cast<VkPhysicalDevice>(1);
    auto device = reinterpret_cast<VkDevice>(1);
    // The AHB import path uses the same cache, but its own compatibility mask.
    assert(ahb_memory_type(15, shared.get(physical, memory_properties)) == 0);
    RgbTarget first(physical, device, d), second(physical, device, d), third(physical, device, d);
    image_memory_bits = 8;
    assert(first.ensure(1920,1080,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(second.ensure(1280,720,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    image_memory_bits = 7;
    assert(third.ensure(1920,1080,VK_FORMAT_R16G16B16A16_UNORM) == VK_ERROR_FEATURE_NOT_PRESENT);
    image_memory_bits = 8;
    assert(third.ensure(1920,1080,VK_FORMAT_R16G16B16A16_UNORM) == VK_SUCCESS);
    assert(memory_queries == 1 && memory_allocations == 3);
    // A changed physical-device identity must refresh even an explicit cache.
    assert(ahb_memory_type(8, shared.get(reinterpret_cast<VkPhysicalDevice>(2), memory_properties)) == 3);
    assert(memory_queries == 2);
    assert(ahb_memory_type(1, shared.get(physical, memory_properties)) == 0);
    assert(memory_queries == 3);
}
}
int main() {
    test_retired_allocation_replacement();
    test_shared_raw_p010_capabilities();
    test_target_extent();
    test_target_memory_reuse();
    test_shared_device_memory_cache();
    test_shared_target_formats();
    VkPhysicalDeviceMemoryProperties memory{};
    memory.memoryTypeCount = 4;
    memory.memoryTypes[0].propertyFlags = VK_MEMORY_PROPERTY_PROTECTED_BIT | VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    memory.memoryTypes[1].propertyFlags = VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT | VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    memory.memoryTypes[2].propertyFlags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
    memory.memoryTypes[3].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    assert(ahb_memory_type(15, memory) == 2);
    assert(ahb_memory_type(11, memory) == 3);
    assert(ahb_memory_type(3, memory) == VK_MAX_MEMORY_TYPES);
    using ambient::vulkan::MemoryPreference;
    using ambient::vulkan::ordinary_image_memory_type;
    assert(ordinary_image_memory_type(memory, 15, MemoryPreference::PreferDeviceLocal) == 3);
    assert(ordinary_image_memory_type(memory, 7, MemoryPreference::PreferDeviceLocal) == 2);
    assert(ordinary_image_memory_type(memory, 7, MemoryPreference::RequireDeviceLocal) == VK_MAX_MEMORY_TYPES);
    assert(ordinary_image_memory_type(memory, 15, MemoryPreference::RequireDeviceLocal) == 3);
    assert(ahb_memory_type(1u << 31, memory) == VK_MAX_MEMORY_TYPES);
    assert(ahb_memory_type(0, memory) == VK_MAX_MEMORY_TYPES);
    assert(non_transient_memory_type(15, memory, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) == 3);
    assert(non_transient_memory_type(7, memory, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) == VK_MAX_MEMORY_TYPES);
    assert(non_transient_memory_type(15, memory, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) == 2);
    assert(non_transient_memory_type(15, memory, VK_MEMORY_PROPERTY_PROTECTED_BIT) == VK_MAX_MEMORY_TYPES);
    memory.memoryTypeCount = VK_MAX_MEMORY_TYPES;
    assert(ahb_memory_type(1u << 31, memory) == 31);
    memory.memoryTypes[31].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    assert(non_transient_memory_type(1u << 31, memory, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) == 31);
    memory.memoryTypes[31].propertyFlags |= VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT;
    assert(non_transient_memory_type(1u << 31, memory, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) == VK_MAX_MEMORY_TYPES);
    VkAndroidHardwareBufferFormatPropertiesANDROID a{};
    a.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID;
    a.format = VK_FORMAT_UNDEFINED;
    a.externalFormat = 1234;
    a.formatFeatures = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
    a.samplerYcbcrConversionComponents = { VK_COMPONENT_SWIZZLE_IDENTITY,
        VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY };
    a.suggestedYcbcrModel = VK_SAMPLER_YCBCR_MODEL_CONVERSION_YCBCR_709;
    a.suggestedYcbcrRange = VK_SAMPLER_YCBCR_RANGE_ITU_NARROW;
    a.suggestedXChromaOffset = VK_CHROMA_LOCATION_MIDPOINT;
    a.suggestedYChromaOffset = VK_CHROMA_LOCATION_MIDPOINT;
    auto b = a;
    assert(same_conversion_format(a, b));
    b.externalFormat++;
    assert(!same_conversion_format(a, b));
    b = a; b.suggestedYcbcrRange = VK_SAMPLER_YCBCR_RANGE_ITU_FULL;
    assert(!same_conversion_format(a, b));
    b = a; b.suggestedYcbcrModel = VK_SAMPLER_YCBCR_MODEL_CONVERSION_YCBCR_601;
    assert(!same_conversion_format(a, b));
    b = a; b.samplerYcbcrConversionComponents.b = VK_COMPONENT_SWIZZLE_R;
    assert(!same_conversion_format(a, b));
    b = a; b.suggestedXChromaOffset = VK_CHROMA_LOCATION_COSITED_EVEN;
    assert(!same_conversion_format(a, b));
    b = a; b.formatFeatures |= VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
    assert(!same_conversion_format(a, b));
    b = a; b.format = VK_FORMAT_R8G8B8A8_UNORM;
    assert(!same_conversion_format(a, b));
    b = a; a.externalFormat = b.externalFormat = 0;
    assert(!same_conversion_format(a, b));
    a.externalFormat = b.externalFormat = 1234;
    a.format = b.format = VK_FORMAT_G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16;
    assert(same_conversion_format(a, b));
    assert(supported_decoder_format(a.format, true));
    assert(same_native_p010_conversion(a, b));
    b.externalFormat = 0;
    b.suggestedYcbcrModel = VK_SAMPLER_YCBCR_MODEL_CONVERSION_YCBCR_601;
    b.suggestedYcbcrRange = VK_SAMPLER_YCBCR_RANGE_ITU_FULL;
    b.samplerYcbcrConversionComponents.b = VK_COMPONENT_SWIZZLE_R;
    assert(same_native_p010_conversion(a, b));
    assert(!same_conversion_format(a, b));
    b.suggestedYChromaOffset = VK_CHROMA_LOCATION_COSITED_EVEN;
    assert(!same_native_p010_conversion(a, b));
    b = a;
    assert(!native_p010_descriptor_count_valid(0));
    assert(native_p010_descriptor_count_valid(1));
    assert(native_p010_descriptor_count_valid(2));
    assert(!native_p010_descriptor_count_valid(3));
    assert(!native_p010_descriptor_count_valid(UINT32_MAX));
    b.format = VK_FORMAT_G8_B8R8_2PLANE_420_UNORM;
    assert(!same_conversion_format(a, b));
    assert(supported_decoder_format(b.format, false));
    assert(!supported_decoder_format(b.format, true));
    assert(!supported_decoder_format(VK_FORMAT_R8G8B8A8_UNORM, false));
    assert(supported_decoder_format(VK_FORMAT_UNDEFINED, true));
    assert(raw_p010_format(VK_FORMAT_G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16));
    assert(!raw_p010_format(VK_FORMAT_UNDEFINED));
    assert(!raw_p010_format(VK_FORMAT_G8_B8R8_2PLANE_420_UNORM));
    assert(raw_p010_extent_valid(1920, 1088));
    assert(raw_p010_extent_valid(3840, 2160));
    assert(!raw_p010_extent_valid(0, 1080));
    assert(!raw_p010_extent_valid(1920, 0));
    assert(!raw_p010_extent_valid(1919, 1080));
    assert(!raw_p010_extent_valid(1920, 1079));
    const auto features = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_MIDPOINT_CHROMA_SAMPLES_BIT;
    assert(raw_p010_features(features, VK_CHROMA_LOCATION_MIDPOINT, VK_CHROMA_LOCATION_MIDPOINT));
    assert(!raw_p010_features(features, VK_CHROMA_LOCATION_MIDPOINT, VK_CHROMA_LOCATION_COSITED_EVEN));
}
