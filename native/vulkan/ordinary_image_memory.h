// SPDX-License-Identifier: CC0-1.0
#pragma once
#include <cstdint>
#include <vulkan/vulkan.h>

namespace ambient::vulkan {

// The preference is a caller policy, not a compatibility rule. Preserve
// first-compatible selection for existing decoder imports, prefer locality
// for gaming imports, and require locality only for GPU-only allocations.
enum class MemoryPreference { FirstCompatible, PreferDeviceLocal, RequireDeviceLocal };

inline uint32_t ordinary_image_memory_type(
    const VkPhysicalDeviceMemoryProperties &memory, uint32_t compatible_bits,
    MemoryPreference preference, VkMemoryPropertyFlags required = 0) noexcept {
    uint32_t fallback = VK_MAX_MEMORY_TYPES;
    for (uint32_t i = 0; i < memory.memoryTypeCount && i < VK_MAX_MEMORY_TYPES; ++i) {
        if (!(compatible_bits & (uint32_t{1} << i))) continue;
        const auto flags = memory.memoryTypes[i].propertyFlags;
        if ((flags & required) != required ||
            (flags & (VK_MEMORY_PROPERTY_PROTECTED_BIT | VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT)))
            continue;
        if (preference == MemoryPreference::FirstCompatible ||
            (flags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)) return i;
        if (preference == MemoryPreference::PreferDeviceLocal && fallback == VK_MAX_MEMORY_TYPES)
            fallback = i;
    }
    return fallback;
}

} // namespace ambient::vulkan
