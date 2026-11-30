// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <type_traits>
#include <unordered_set>

namespace ambient::melonds {

// Upstream Cache entries own individual texture layers. FreeTextures
// contains the remaining layers. Remove only arrays with no cached layer;
// the loader retains their images until its queue owner retires all work.
template<class Cache,class Arrays,class Free,class Retire>
size_t pruneUnusedTextureArrays(const Cache& cache,Arrays& arrays,Free& free,Retire&& retire) {
    using Handle=std::decay_t<decltype(arrays[0][0][0])>;
    std::unordered_set<Handle> live;
    for(const auto& item:cache)live.insert(item.second.Texture.TextureID);
    size_t count=0;
    for(unsigned x=0;x<8;++x)for(unsigned y=0;y<8;++y){
        auto& handles=arrays[x][y];
        auto& slots=free[x][y];
        const auto first=std::remove_if(handles.begin(),handles.end(),[&](Handle handle){
            if(live.count(handle))return false;
            retire(handle);++count;return true;
        });
        if(first==handles.end())continue;
        handles.erase(first,handles.end());
        slots.erase(std::remove_if(slots.begin(),slots.end(),[&](const auto& slot){
            return !live.count(slot.TextureID);
        }),slots.end());
    }
    return count;
}

// Match upstream GetTexture's key exactly. In particular direct color
// ignores palette; compressed textures ignore color-zero transparency.
constexpr uint64_t textureCacheKey(uint32_t param,uint32_t palette) noexcept {
    uint64_t key=param&~0xc00f0000u;
    const unsigned format=(param>>26)&7u;
    if(format!=7){
        key|=uint64_t(palette)<<32;
        if(format==5)key&=~(uint64_t(1)<<29);
    }
    return key;
}

// Under severe pressure retain every array referenced by the upcoming
// scene. Other arrays can be regenerated from emulated VRAM on demand.
// Do not erase individual layers of a protected array: that would add
// churn without reclaiming its device allocation.
template<class Cache,class Arrays,class Free,class Required,class Retire>
size_t pruneUnneededTextureArrays(Cache& cache,Arrays& arrays,Free& free,
                                 Required&& required,Retire&& retire) {
    using Handle=std::decay_t<decltype(arrays[0][0][0])>;
    std::unordered_set<Handle> protectedArrays;
    for(const auto& item:cache)
        if(required(item.first))protectedArrays.insert(item.second.Texture.TextureID);
    for(auto it=cache.begin();it!=cache.end();){
        if(!protectedArrays.count(it->second.Texture.TextureID))it=cache.erase(it);
        else ++it;
    }
    return pruneUnusedTextureArrays(cache,arrays,free,retire);
}

} // namespace ambient::melonds
