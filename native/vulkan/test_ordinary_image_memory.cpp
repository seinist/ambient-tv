#include "ordinary_image_memory.h"
#include <cassert>
#include <cstdio>
#include <random>
using ambient::vulkan::MemoryPreference;
using ambient::vulkan::ordinary_image_memory_type;

static uint32_t reference_first(const VkPhysicalDeviceMemoryProperties &m, uint32_t bits) {
    for (uint32_t i=0;i<m.memoryTypeCount && i<VK_MAX_MEMORY_TYPES;++i)
        if ((bits & (uint32_t{1} << i)) && !(m.memoryTypes[i].propertyFlags &
            (VK_MEMORY_PROPERTY_PROTECTED_BIT|VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT))) return i;
    return VK_MAX_MEMORY_TYPES;
}
static uint32_t reference_local(const VkPhysicalDeviceMemoryProperties &m, uint32_t bits, bool require) {
    uint32_t fallback=VK_MAX_MEMORY_TYPES;
    for(uint32_t i=0;i<m.memoryTypeCount && i<VK_MAX_MEMORY_TYPES;++i) {
        if (!(bits & (uint32_t{1}<<i))) continue;
        const auto flags=m.memoryTypes[i].propertyFlags;
        if(flags & (VK_MEMORY_PROPERTY_PROTECTED_BIT | VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT)) continue;
        if(flags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) return i;
        if(fallback==VK_MAX_MEMORY_TYPES) fallback=i;
    }
    return require?VK_MAX_MEMORY_TYPES:fallback;
}
int main() {
    std::mt19937 rng(613);
    for(unsigned t=0;t<200000;++t) {
        VkPhysicalDeviceMemoryProperties m{};
        m.memoryTypeCount=rng()%40;
        for(auto &ty:m.memoryTypes) ty.propertyFlags=rng()&0xff;
        uint32_t bits=rng();
        assert(ordinary_image_memory_type(m,bits,MemoryPreference::FirstCompatible)==reference_first(m,bits));
        assert(ordinary_image_memory_type(m,bits,MemoryPreference::PreferDeviceLocal)==reference_local(m,bits,false));
        assert(ordinary_image_memory_type(m,bits,MemoryPreference::RequireDeviceLocal)==reference_local(m,bits,true));
    }
    VkPhysicalDeviceMemoryProperties m{};
    m.memoryTypeCount=32;
    m.memoryTypes[0].propertyFlags=VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
    m.memoryTypes[31].propertyFlags=VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    assert(ordinary_image_memory_type(m,0x80000001u,MemoryPreference::FirstCompatible)==0);
    assert(ordinary_image_memory_type(m,0x80000001u,MemoryPreference::PreferDeviceLocal)==31);
    assert(ordinary_image_memory_type(m,0x80000001u,MemoryPreference::RequireDeviceLocal)==31);
    assert(ordinary_image_memory_type(m,1,MemoryPreference::RequireDeviceLocal)==VK_MAX_MEMORY_TYPES);
    assert(ordinary_image_memory_type(m,0,MemoryPreference::FirstCompatible)==VK_MAX_MEMORY_TYPES);
    std::puts("600000 randomized policy comparisons + 5 boundary cases passed");
}
