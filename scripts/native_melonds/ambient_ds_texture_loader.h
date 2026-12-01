// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>
#include <new>

namespace ambient::melonds {

template<class Loader,class Handle>
auto allocateTextureHandle(Loader& loader,uint32_t w,uint32_t h,uint32_t& layers,Handle& handle,int)
    -> decltype(loader.TryAllocateTexture(w,h,layers,handle)) {
    return loader.TryAllocateTexture(w,h,layers,handle);
}
template<class Loader,class Handle>
bool allocateTextureHandle(Loader& loader,uint32_t w,uint32_t h,uint32_t& layers,Handle& handle,long) {
    handle=loader.GenerateTexture(w,h,layers);
    return true; // Preserve the legacy loader contract.
}

// Reserve before the GPU allocation, but keep amortized vector growth.
// Exact reserve(size()+1) otherwise reallocates on every new slab.
template<class Vector>
bool reserveTextureEntries(Vector& entries,typename Vector::size_type additional) {
    const auto limit=entries.max_size();
    if(additional>limit-entries.size())return false;
    const auto needed=entries.size()+additional;
    const auto capacity=entries.capacity();
    if(needed<=capacity)return true;
    const auto grown=capacity>limit-capacity?limit:capacity*2;
    const auto target=grown>needed?grown:needed;
    try {entries.reserve(target);}
    catch(const std::bad_alloc&){
        // Extra capacity is optional. Under host memory pressure try the
        // exact requirement once before reporting allocation failure.
        if(target==needed)throw;
        entries.reserve(needed);
    }
    return true;
}

template<class Loader,class Arrays,class Free>
bool allocateTextureArray(Loader& loader,uint32_t w,uint32_t h,uint32_t layers,Arrays& arrays,Free& free) {
    if(!layers||layers>64)return false;
    // Reserve all host storage before acquiring the GPU resource.
    if(!reserveTextureEntries(arrays,1)||!reserveTextureEntries(free,layers))return false;
    typename Arrays::value_type handle{};
    const auto requested=layers;
    if(!allocateTextureHandle(loader,w,h,layers,handle,0))return false;
    if(!layers||layers>requested){
        loader.DeleteTexture(handle);
        return false;
    }
    arrays.push_back(handle);
    for(uint32_t i=0;i<layers;++i)free.push_back(typename Free::value_type{handle,i});
    return true;
}

template<class Loader,class Handle>
auto uploadTextureChecked(Loader& loader,Handle handle,uint32_t w,uint32_t h,uint32_t layer,void* data,int)
    -> decltype(loader.TryUploadTexture(handle,w,h,layer,data)) {
    return loader.TryUploadTexture(handle,w,h,layer,data);
}
template<class Loader,class Handle>
bool uploadTextureChecked(Loader& loader,Handle handle,uint32_t w,uint32_t h,uint32_t layer,void* data,long) {
    loader.UploadTexture(handle,w,h,layer,data);
    return true;
}

} // namespace ambient::melonds
