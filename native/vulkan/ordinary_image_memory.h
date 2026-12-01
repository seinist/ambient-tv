// SPDX-License-Identifier: CC0-1.0
#pragma once
#include <cstdint>
#include <vulkan/vulkan.h>

namespace ambient::vulkan {

// The preference is a caller policy, not a compatibility rule. Preserve
// first-compatible selection for existing decoder imports, prefer locality
// for gaming imports, and require locality only for GPU-only allocations.
enum class MemoryPreference { FirstCompatible, PreferDeviceLocal, RequireDeviceLocal };

// Owner-thread-only cache, scoped to a renderer's physical-device generation.
// Per-resource memoryTypeBits and allocation sizes must still be queried.
// An empty driver result is not cached; a new generation must reset even
// when the driver has reused the numerical physical-device handle.
class DeviceMemoryPropertiesCache {
public:
    const VkPhysicalDeviceMemoryProperties &get(VkPhysicalDevice physical,
            PFN_vkGetPhysicalDeviceMemoryProperties query) noexcept {
        if (physical_ != physical || !properties_.memoryTypeCount) {
            reset();
            if (physical && query) {
                physical_ = physical;
                query(physical, &properties_);
            }
        }
        return properties_;
    }
    void reset() noexcept {
        physical_ = {};
        properties_ = {};
    }
private:
    VkPhysicalDevice physical_{};
    VkPhysicalDeviceMemoryProperties properties_{};
};

// Owner-thread-only byte ledger. Charge driver allocation sizes before
// allocation and release only after destruction or rolled-back creation.
// The cap is a renderer policy, not total GPU usage or memory-budget telemetry.
template<std::uint64_t Maximum> class ImageByteBudget {
public:
    static constexpr std::uint64_t maximum = Maximum;
    explicit ImageByteBudget(std::uint64_t bytes = maximum) noexcept
        : capacity(bytes <= maximum ? bytes : maximum) {}
    ImageByteBudget(const ImageByteBudget&) = delete;
    ImageByteBudget& operator=(const ImageByteBudget&) = delete;

    std::uint64_t used() const noexcept { return reserved; }
    std::uint64_t available() const noexcept { return capacity - reserved; }
    bool reserve(std::uint64_t bytes) noexcept {
        if (!bytes || bytes > available()) return false;
        reserved += bytes;
        return true;
    }
    bool release(std::uint64_t bytes) noexcept {
        if (bytes > reserved) return false;
        reserved -= bytes;
        return true;
    }
private:
    const std::uint64_t capacity;
    std::uint64_t reserved = 0;
};

using VideoImageBudget = ImageByteBudget<512ull * 1024ull * 1024ull>;

// Match AmbientSVP's importer-local policy. Never sum heaps (which may
// represent different memory domains), or infer actual free memory.
inline std::uint64_t video_image_budget(const VkPhysicalDeviceMemoryProperties& memory) noexcept {
    std::uint64_t bytes = 0;
    for (uint32_t i = 0; i < memory.memoryHeapCount && i < VK_MAX_MEMORY_HEAPS; ++i) {
        const auto& heap = memory.memoryHeaps[i];
        if ((heap.flags & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) && heap.size / 8 > bytes)
            bytes = heap.size / 8;
    }
    return bytes < VideoImageBudget::maximum ? bytes : VideoImageBudget::maximum;
}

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
