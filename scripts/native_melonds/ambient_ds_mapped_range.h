// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>

namespace ambient::melonds::vk {

// For a fully mapped allocation at offset zero, Vulkan permits the
// final range to end at allocationSize even if that end is not atom
// aligned. Never round past the allocation or overflow VkDeviceSize.
// Zero denotes an empty/invalid range and must not reach the driver.
constexpr uint64_t mappedPrefixSize(uint64_t used,uint64_t allocation,uint64_t atom) noexcept {
    if(!used||used>allocation||!atom||(atom&(atom-1)))return 0;
    const auto padding=(atom-(used&(atom-1)))&(atom-1);
    return padding>allocation-used?allocation:used+padding;
}

} // namespace ambient::melonds::vk
