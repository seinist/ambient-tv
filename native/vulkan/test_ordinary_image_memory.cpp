#include "ordinary_image_memory.h"
#include <cassert>
#include <cstdio>
#include <random>
#include <initializer_list>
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
// Independent reference: collect candidate masks before ranking them.
static uint32_t reference_required(const VkPhysicalDeviceMemoryProperties &m,
    uint32_t bits, MemoryPreference preference, VkMemoryPropertyFlags required) {
    uint32_t ordinary = 0, local = 0;
    for (uint32_t i = 0; i < m.memoryTypeCount && i < VK_MAX_MEMORY_TYPES; ++i) {
        const auto flags = m.memoryTypes[i].propertyFlags;
        if ((flags & required) != required ||
            (flags & (VK_MEMORY_PROPERTY_PROTECTED_BIT | VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT))) continue;
        ordinary |= uint32_t{1} << i;
        if (flags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) local |= uint32_t{1} << i;
    }
    uint32_t candidates = ordinary & bits;
    if (preference == MemoryPreference::RequireDeviceLocal ||
        (preference == MemoryPreference::PreferDeviceLocal && (local & bits)))
        candidates = local & bits;
    for (uint32_t i = 0; i < VK_MAX_MEMORY_TYPES; ++i)
        if (candidates & (uint32_t{1} << i)) return i;
    return VK_MAX_MEMORY_TYPES;
}
static void test_required_flags() {
    std::mt19937 rng(614);
    for (unsigned t = 0; t < 200000; ++t) {
        VkPhysicalDeviceMemoryProperties m{};
        m.memoryTypeCount = rng() % 40;
        for (auto &ty : m.memoryTypes) ty.propertyFlags = rng() & 0xff;
        const uint32_t bits = rng();
        const VkMemoryPropertyFlags required = rng() & 0x3f;
        for (auto preference : {MemoryPreference::FirstCompatible,
                MemoryPreference::PreferDeviceLocal, MemoryPreference::RequireDeviceLocal}) {
            assert(ordinary_image_memory_type(m, bits, preference, required) ==
                reference_required(m, bits, preference, required));
        }
    }
    VkPhysicalDeviceMemoryProperties m{};
    m.memoryTypeCount = 32;
    m.memoryTypes[0].propertyFlags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
    m.memoryTypes[30].propertyFlags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_PROTECTED_BIT;
    m.memoryTypes[31].propertyFlags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    constexpr uint32_t bits = 0xc0000001u;
    const auto host = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
    assert(ordinary_image_memory_type(m, bits, MemoryPreference::FirstCompatible, host) == 0);
    assert(ordinary_image_memory_type(m, bits, MemoryPreference::PreferDeviceLocal, host) == 31);
    assert(ordinary_image_memory_type(m, bits, MemoryPreference::RequireDeviceLocal, host) == 31);
    assert(ordinary_image_memory_type(m, 0x40000000u, MemoryPreference::FirstCompatible, host) == VK_MAX_MEMORY_TYPES);
    assert(ordinary_image_memory_type(m, bits, MemoryPreference::FirstCompatible, VK_MEMORY_PROPERTY_PROTECTED_BIT) == VK_MAX_MEMORY_TYPES);
    assert(ordinary_image_memory_type(m, bits, MemoryPreference::FirstCompatible, VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) == VK_MAX_MEMORY_TYPES);
    std::puts("600000 required-flag comparisons + 6 boundary cases passed");
}

static unsigned property_queries;
static bool empty_properties;
static VKAPI_ATTR void VKAPI_CALL query_properties(VkPhysicalDevice physical,
        VkPhysicalDeviceMemoryProperties *properties) {
    ++property_queries;
    *properties = {};
    if (empty_properties) return;
    properties->memoryTypeCount = 2;
    properties->memoryTypes[0].propertyFlags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
    properties->memoryTypes[1].propertyFlags = physical == reinterpret_cast<VkPhysicalDevice>(uintptr_t{1})
        ? VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT : VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
}

static void test_generation_cache() {
    ambient::vulkan::DeviceMemoryPropertiesCache cache;
    const auto a = reinterpret_cast<VkPhysicalDevice>(uintptr_t{1});
    const auto b = reinterpret_cast<VkPhysicalDevice>(uintptr_t{2});
    property_queries = 0;
    empty_properties = false;
    assert(cache.get(nullptr, query_properties).memoryTypeCount == 0);
    assert(cache.get(a, nullptr).memoryTypeCount == 0);
    assert(property_queries == 0);
    for (unsigned i = 0; i < 10000; ++i) {
        const auto& properties = cache.get(a, query_properties);
        assert(ordinary_image_memory_type(properties, 3, MemoryPreference::PreferDeviceLocal) == 1);
        assert(ordinary_image_memory_type(properties, 1, MemoryPreference::PreferDeviceLocal) == 0);
    }
    assert(property_queries == 1);
    assert(ordinary_image_memory_type(cache.get(b, query_properties), 3,
        MemoryPreference::RequireDeviceLocal) == VK_MAX_MEMORY_TYPES);
    assert(property_queries == 2);
    cache.reset();
    empty_properties = true;
    assert(cache.get(b, query_properties).memoryTypeCount == 0);
    assert(cache.get(b, query_properties).memoryTypeCount == 0);
    assert(property_queries == 4);
    empty_properties = false;
    assert(cache.get(b, query_properties).memoryTypeCount == 2);
    assert(property_queries == 5);
    cache.reset();
    assert(cache.get(b, query_properties).memoryTypeCount == 2);
    assert(property_queries == 6);
    std::puts("10000 generation cache requests + reset/failure cases passed");
}

static void test_shared_image_budget() {
    using Budget = ambient::vulkan::ImageByteBudget<128>;
    for (unsigned i = 1; i < 128; ++i) {
        Budget budget;
        assert(budget.reserve(i));
        assert(!budget.reserve(129 - i));
        assert(budget.reserve(128 - i));
        assert(!budget.available());
        assert(!budget.release(129));
        assert(budget.release(i));
        assert(budget.reserve(i));
        assert(budget.release(i));
        assert(budget.release(128 - i));
        assert(budget.used() == 0 && budget.available() == 128);
        assert(!budget.reserve(0) && !budget.reserve(UINT64_MAX));
        assert(!budget.release(1));
    }
    Budget capped(UINT64_MAX);
    assert(capped.available() == 128);
    Budget zero(0);
    assert(!zero.reserve(1));
    std::puts("127 shared byte-ledger cycles passed");
}

static void test_video_allocation_ledger() {
    using Ledger = ambient::vulkan::VideoImageAllocationLedger;
    // Representative allocation sizes, not an actual device memory query.
    // Even one 4K FP16 target exceeds the former 64 MiB fraction once its
    // input is charged. Keep three slots plus one temporary distinct import.
    constexpr uint64_t widths[] = {1280, 1920, 3840};
    constexpr uint64_t heights[] = {720, 1080, 2160};
    unsigned cases = 0;
    for (unsigned g = 0; g < 3; ++g) {
        const uint64_t pixels = widths[g] * heights[g];
        for (uint64_t input_bytes : {pixels * 3 / 2, pixels * 3}) {
            for (uint64_t output_bytes : {pixels * 4, pixels * 8}) {
                for (unsigned slots = 1; slots <= 3; ++slots) {
                    Ledger ledger;
                    for (unsigned i = 0; i < slots; ++i) {
                        assert(ledger.reserve(input_bytes));
                        assert(ledger.reserve(output_bytes));
                    }
                    const auto active = slots * (input_bytes + output_bytes);
                    assert(ledger.used() == active);
                    // A distinct replacement can coexist with the old import.
                    assert(ledger.reserve(input_bytes));
                    assert(ledger.used() == active + input_bytes);
                    assert(ledger.release(input_bytes)); // rollback or retire old
                    assert(ledger.used() == active);
                    for (unsigned i = 0; i < slots; ++i) {
                        assert(ledger.release(output_bytes));
                        assert(ledger.release(input_bytes));
                    }
                    assert(ledger.used() == 0);
                    ++cases;
                }
            }
        }
    }
    Ledger ledger;
    assert(!ledger.reserve(0));
    assert(ledger.reserve(UINT64_MAX - 1));
    assert(!ledger.reserve(2));
    assert(ledger.reserve(1));
    assert(!ledger.reserve(1));
    assert(ledger.used() == UINT64_MAX);
    assert(ledger.release(UINT64_MAX));
    assert(!ledger.release(1));
    assert(ledger.used() == 0);
    std::printf("%u video slot/overlap ledger cases + overflow/rollback boundaries passed\n", cases);
}

int main() {
    test_shared_image_budget();
    test_video_allocation_ledger();
    test_generation_cache();
    test_required_flags();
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
