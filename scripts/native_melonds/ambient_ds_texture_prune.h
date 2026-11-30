// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <algorithm>
#include <cstddef>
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

} // namespace ambient::melonds
