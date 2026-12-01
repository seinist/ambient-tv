// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>

namespace ambient::melonds::vk {

// Check alignment, allocation bounds and space reserved for work that
// must remain in the final submission. No arithmetic may wrap.
constexpr bool uploadPlacement(uint64_t used,uint64_t capacity,uint64_t bytes,
                               uint64_t alignment,uint64_t reserve,uint64_t& offset) noexcept {
    if(!bytes||!alignment||(alignment&(alignment-1))||used>capacity)return false;
    const auto padding=(alignment-(used&(alignment-1)))&(alignment-1);
    auto remaining=capacity-used;
    if(padding>remaining)return false;
    remaining-=padding;
    if(bytes>remaining||reserve>remaining-bytes)return false;
    offset=used+padding;return true;
}

} // namespace ambient::melonds::vk
