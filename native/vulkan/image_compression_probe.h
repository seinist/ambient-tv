#pragma once
// Lossless framebuffer compression (Arm AFBC and similar) of the image kinds video renderers use as
// intermediates. Arm: VK_IMAGE_USAGE_STORAGE_BIT stops AFBC, and Valhall compresses formats up to
// 32 bits, so the probe reports a few colour formats with and without STORAGE usage. Diagnostic only:
// it needs VK_EXT_image_compression_control and returns "null" (JSON) whenever anything is missing.
// The caller provides vkGetInstanceProcAddr-resolved functions for its instance.
#include <vulkan/vulkan.h>
#include <string>
#include <vector>
#include <cstring>

namespace ambient_vulkan {

template<class Resolve>
std::string imageCompressionReport(Resolve fn, VkPhysicalDevice physical, uint32_t queueFamily,
                                   const std::vector<VkExtensionProperties> &extensions) {
    bool available = false;
    for (const auto &e : extensions)
        available |= !std::strcmp(e.extensionName, VK_EXT_IMAGE_COMPRESSION_CONTROL_EXTENSION_NAME);
    if (!available) return "null";
    auto features2 = fn.template get<PFN_vkGetPhysicalDeviceFeatures2>("vkGetPhysicalDeviceFeatures2");
    auto memoryProperties = fn.template get<PFN_vkGetPhysicalDeviceMemoryProperties>("vkGetPhysicalDeviceMemoryProperties");
    auto createDevice = fn.template get<PFN_vkCreateDevice>("vkCreateDevice");
    auto destroyDevice = fn.template get<PFN_vkDestroyDevice>("vkDestroyDevice");
    auto createImage = fn.template get<PFN_vkCreateImage>("vkCreateImage");
    auto destroyImage = fn.template get<PFN_vkDestroyImage>("vkDestroyImage");
    auto requirements = fn.template get<PFN_vkGetImageMemoryRequirements>("vkGetImageMemoryRequirements");
    auto allocate = fn.template get<PFN_vkAllocateMemory>("vkAllocateMemory");
    auto release = fn.template get<PFN_vkFreeMemory>("vkFreeMemory");
    auto bind = fn.template get<PFN_vkBindImageMemory>("vkBindImageMemory");
    auto layout2 = fn.template get<PFN_vkGetImageSubresourceLayout2EXT>("vkGetImageSubresourceLayout2EXT");
    if (!features2 || !memoryProperties || !createDevice || !destroyDevice || !createImage || !destroyImage ||
        !requirements || !allocate || !release || !bind || !layout2)
        return "null";
    VkPhysicalDeviceImageCompressionControlFeaturesEXT control{
        VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_COMPRESSION_CONTROL_FEATURES_EXT};
    VkPhysicalDeviceFeatures2 features{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};
    features.pNext = &control;
    features2(physical, &features);
    if (!control.imageCompressionControl) return "null";

    const float priority = 1.0f;
    VkDeviceQueueCreateInfo queue{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
    queue.queueFamilyIndex = queueFamily; queue.queueCount = 1; queue.pQueuePriorities = &priority;
    VkPhysicalDeviceImageCompressionControlFeaturesEXT enable{
        VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_COMPRESSION_CONTROL_FEATURES_EXT};
    enable.imageCompressionControl = VK_TRUE;
    const char *names[] = {VK_EXT_IMAGE_COMPRESSION_CONTROL_EXTENSION_NAME};
    VkDeviceCreateInfo info{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
    info.pNext = &enable; info.queueCreateInfoCount = 1; info.pQueueCreateInfos = &queue;
    info.enabledExtensionCount = 1; info.ppEnabledExtensionNames = names;
    VkDevice device = VK_NULL_HANDLE;
    if (createDevice(physical, &info, nullptr, &device) != VK_SUCCESS) return "null";
    VkPhysicalDeviceMemoryProperties memory{};
    memoryProperties(physical, &memory);

    struct Case { const char *name; VkFormat format; VkImageUsageFlags usage; };
    const VkImageUsageFlags rendered = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    const Case cases[] = {
        {"rgba8", VK_FORMAT_R8G8B8A8_UNORM, rendered},
        {"rgba8Storage", VK_FORMAT_R8G8B8A8_UNORM, rendered | VK_IMAGE_USAGE_STORAGE_BIT},
        {"rgb10a2", VK_FORMAT_A2B10G10R10_UNORM_PACK32, rendered},
        {"rgb10a2Storage", VK_FORMAT_A2B10G10R10_UNORM_PACK32, rendered | VK_IMAGE_USAGE_STORAGE_BIT},
        {"rgba16f", VK_FORMAT_R16G16B16A16_SFLOAT, rendered},
        {"rgba16fStorage", VK_FORMAT_R16G16B16A16_SFLOAT, rendered | VK_IMAGE_USAGE_STORAGE_BIT},
    };
    std::string out = "{";
    bool first = true;
    for (const auto &c : cases) {
        const char *verdict = "unsupported";
        VkImageCreateInfo image{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        image.imageType = VK_IMAGE_TYPE_2D; image.format = c.format; image.extent = {256, 256, 1};
        image.mipLevels = 1; image.arrayLayers = 1; image.samples = VK_SAMPLE_COUNT_1_BIT;
        image.tiling = VK_IMAGE_TILING_OPTIMAL; image.usage = c.usage;
        image.sharingMode = VK_SHARING_MODE_EXCLUSIVE; image.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        VkImage handle = VK_NULL_HANDLE;
        VkDeviceMemory bound = VK_NULL_HANDLE;
        if (createImage(device, &image, nullptr, &handle) == VK_SUCCESS) {
            verdict = "unknown";
            VkMemoryRequirements need{};
            requirements(device, handle, &need);
            uint32_t type = UINT32_MAX;
            for (uint32_t i = 0; i < memory.memoryTypeCount && type == UINT32_MAX; ++i)
                if ((need.memoryTypeBits & (1u << i)) &&
                    (memory.memoryTypes[i].propertyFlags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)) type = i;
            for (uint32_t i = 0; i < memory.memoryTypeCount && type == UINT32_MAX; ++i)
                if (need.memoryTypeBits & (1u << i)) type = i;
            VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
            alloc.allocationSize = need.size; alloc.memoryTypeIndex = type;
            if (type != UINT32_MAX && allocate(device, &alloc, nullptr, &bound) == VK_SUCCESS &&
                bind(device, handle, bound, 0) == VK_SUCCESS) {
                VkImageCompressionPropertiesEXT compression{VK_STRUCTURE_TYPE_IMAGE_COMPRESSION_PROPERTIES_EXT};
                VkSubresourceLayout2EXT layout{VK_STRUCTURE_TYPE_SUBRESOURCE_LAYOUT_2_EXT};
                layout.pNext = &compression;
                VkImageSubresource2EXT subresource{VK_STRUCTURE_TYPE_IMAGE_SUBRESOURCE_2_EXT};
                subresource.imageSubresource.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT;
                layout2(device, handle, &subresource, &layout);
                // "none": the driver stores this image uncompressed. "default": its own lossless
                // compression may apply (on Arm Mali: AFBC). "fixed_rate": lossy fixed-rate (AFRC).
                if (compression.imageCompressionFlags & VK_IMAGE_COMPRESSION_DISABLED_EXT) verdict = "none";
                else if (compression.imageCompressionFlags & (VK_IMAGE_COMPRESSION_FIXED_RATE_EXPLICIT_EXT |
                         VK_IMAGE_COMPRESSION_FIXED_RATE_DEFAULT_EXT)) verdict = "fixed_rate";
                else verdict = "default";
            }
            destroyImage(device, handle, nullptr);
            if (bound) release(device, bound, nullptr);
        }
        if (!first) out += ',';
        first = false;
        out += std::string("\"") + c.name + "\":\"" + verdict + "\"";
    }
    destroyDevice(device, nullptr);
    return out + "}";
}

} // namespace ambient_vulkan
