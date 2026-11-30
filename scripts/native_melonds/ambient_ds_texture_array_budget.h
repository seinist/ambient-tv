// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>

namespace ambient::melonds::vk {

// Grow per-dimension slabs only as the cache actually fills them. The
// upstream ceiling stays authoritative; every individual layer remains
// representable even when it exceeds the initial slab byte target.
constexpr uint32_t preferredTextureLayers(uint32_t width,uint32_t height,uint32_t ordinal,
                                         uint32_t upstream,uint64_t remaining) noexcept {
    if(width<8||height<8||width>1024||height>1024||
       (width&(width-1))||(height&(height-1))||!upstream||upstream>64)return 0;
    const uint64_t layerBytes=uint64_t(width)*height*4;
    const uint64_t target=(1024ull*1024)<<(ordinal<3?ordinal:3);
    const uint64_t growth=target/layerBytes?target/layerBytes:1;
    const uint64_t budget=remaining/layerBytes;
    const uint64_t capped=growth<upstream?growth:upstream;
    // At least one layer: let GenerateTexture report real allocation
    // failure instead of leaving upstream with an empty free-layer list.
    return uint32_t(budget<capped?(budget?budget:1):capped);
}

// Near the budget limit, use real driver requirements instead of
// assuming tightly packed texels. Halving bounds the number of probes
// and remains safe even when the driver's sizes are not monotonic.
template<class Measure>
uint32_t fitTextureLayers(uint32_t preferred,uint64_t remaining,Measure&& measure) noexcept {
    if(!preferred||preferred>64)return 0;
    for(uint32_t layers=preferred;;layers=(layers+1)/2){
        const auto bytes=measure(layers);
        if(bytes&&bytes<=remaining)return layers;
        if(layers==1)return 1; // GenerateTexture reports the actual error.
    }
}

} // namespace ambient::melonds::vk
