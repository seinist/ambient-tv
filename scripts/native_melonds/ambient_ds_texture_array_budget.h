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

// Attempt a real allocation once per candidate. Only an explicitly
// retryable failure permits reducing the array size; a device loss or
// invalid descriptor must stop immediately. No successful allocation
// is repeated just to obtain its driver memory requirements.
enum class TextureLayerAttempt {Success,Retry,Stop};
template<class Attempt>
uint32_t allocateTextureLayers(uint32_t preferred,bool adaptive,Attempt&& attempt) noexcept {
    if(!preferred||preferred>64)return 0;
    for(uint32_t layers=preferred;;layers=(layers+1)/2){
        const auto result=attempt(layers);
        if(result==TextureLayerAttempt::Success)return layers;
        if(!adaptive||layers==1||result!=TextureLayerAttempt::Retry)return 0;
    }
}

} // namespace ambient::melonds::vk
