// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <algorithm>
#include <array>
#include <bitset>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <type_traits>
#include <unordered_set>

namespace ambient::melonds {

// Keep native pool handles (1..256) in an inline bitmap, avoiding
// per-handle allocation under texture pressure. Other loaders may
// use arbitrary handles; retain exact membership for those too.
template<class Handle>
class TextureArrayMembership {
public:
    void insert(Handle handle) {
        if constexpr(std::is_integral_v<Handle>){
            const auto index=static_cast<uint64_t>(handle);
            if(index<small_.size()){small_.set(size_t(index));return;}
        }
        if(!overflow_)overflow_.emplace();
        overflow_->insert(handle);
    }
    bool empty() const noexcept {return small_.none()&&(!overflow_||overflow_->empty());}
    bool count(Handle handle) const {
        if constexpr(std::is_integral_v<Handle>){
            const auto index=static_cast<uint64_t>(handle);
            if(index<small_.size())return small_.test(size_t(index));
        }
        return overflow_&&overflow_->count(handle)!=0;
    }
private:
    std::bitset<257> small_;
    std::optional<std::unordered_set<Handle>> overflow_;
};

// Upstream Cache entries own individual texture layers. FreeTextures
// contains the remaining layers. Remove only arrays with no cached layer;
// the loader retains their images until its queue owner retires all work.
template<class Arrays,class Free,class Live,class Retire>
size_t pruneTextureArrays(Arrays& arrays,Free& free,const Live& live,Retire&& retire) {
    using Handle=std::decay_t<decltype(arrays[0][0][0])>;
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

// Shared census for the three texture-pressure consumers. Most frames
// probe only requested keys. When a large scene has very few resident
// keys, count dimensions in a linear pass and subtract the resident
// matches instead of performing a hash lookup for every missing texture.
// Scene keys are normally sorted and unique; fall back to the original
// lookup path for arbitrary caller ordering or duplicate keys.
using TextureLayerCensus=std::array<std::array<size_t,8>,8>;
template<class Cache>
TextureLayerCensus missingTextureLayers(const Cache& cache,const uint64_t* keys,size_t count) {
    TextureLayerCensus missing{};
    if(!count)return missing;
    const auto residents=cache.size();
    if(residents<=count/16){
        bool ordered=true;
        for(size_t i=0;i<count;++i){
            const auto key=keys[i];
            ++missing[(key>>20)&7u][(key>>23)&7u];
            if(i&&keys[i-1]>=key)ordered=false;
        }
        if(!residents)return missing;
        if(ordered){
            for(const auto& item:cache){
                const auto key=item.first;
                if(std::binary_search(keys,keys+count,key))
                    --missing[(key>>20)&7u][(key>>23)&7u];
            }
            return missing;
        }
        missing={};
    }
    for(size_t i=0;i<count;++i){
        const auto key=keys[i];
        if(cache.find(key)==cache.end())++missing[(key>>20)&7u][(key>>23)&7u];
    }
    return missing;
}

// Native pool handles fit the fixed arrays; insertion order is already
// the reverse free-list order. Common single-slab and exhausted-capacity
// cases need no sort. Only a genuine multi-slab choice uses the existing
// largest-first / smallest-sufficient-final policy.
template<class Handle,class Membership>
void protectNativeTextureSlabs(const std::array<size_t,257>& capacity,
                               std::array<unsigned,257>& order,
                               const std::array<unsigned,257>& priority,
                               unsigned candidates,size_t remaining,Membership& live) {
    if(!remaining)return;
    unsigned best=unsigned(capacity.size());
    size_t total=0;
    for(unsigned i=0;i<candidates;++i){
        const auto handle=order[i];
        total+=capacity[handle];
        if(capacity[handle]>=remaining&&
           (best==capacity.size()||capacity[handle]<capacity[best]))best=handle;
    }
    if(best!=capacity.size()){
        live.insert(static_cast<Handle>(best));
        return;
    }
    if(total<=remaining){
        for(unsigned i=0;i<candidates;++i)live.insert(static_cast<Handle>(order[i]));
        return;
    }
    std::sort(order.begin(),order.begin()+candidates,[&](unsigned a,unsigned b){
        return capacity[a]!=capacity[b]?capacity[a]>capacity[b]:priority[a]<priority[b];
    });
    for(unsigned i=0;remaining&&i<candidates;++i){
        auto handle=order[i];
        if(capacity[handle]>=remaining){
            // Preserve the reverse-list tie break for the smallest
            // sufficient final slab after the largest-first prefix.
            for(unsigned j=i+1;j<candidates&&capacity[order[j]]>=remaining;++j)
                if(capacity[order[j]]<capacity[handle])handle=order[j];
        }
        live.insert(static_cast<Handle>(handle));
        remaining-=std::min(remaining,capacity[handle]);
    }
}

// Preserve free layers that the upcoming scene will consume. Without
// this, pruning a fully free array can discard the very capacity used
// by the demand estimate. Protect existing live arrays first, then
// choose additional native arrays by free capacity, with LIFO tie breaks.
template<class Cache,class Free,class Membership>
void protectSceneFreeLayers(const Cache& cache,const Free& free,const uint64_t* keys,
                            size_t count,Membership& live) {
    if(!count)return;
    const auto missing=missingTextureLayers(cache,keys,count);
    const auto initiallyProtected=live;
    const bool hasProtected=!initiallyProtected.empty();
    for(unsigned x=0;x<8;++x)for(unsigned y=0;y<8;++y){
        auto remaining=missing[x][y];
        if(!remaining)continue;
        const auto& slots=free[x][y];
        if(hasProtected)for(const auto& slot:slots){
            if(initiallyProtected.count(slot.TextureID)&&!--remaining)break;
        }
        if(!remaining)continue;
        // Count complete free slabs before choosing native pool handles.
        // Interleaved lists otherwise retain multiple arrays for a demand
        // which fits in just one. Largest capacity first minimizes the
        // number of retained arrays; reverse free-list order breaks ties.
        using Handle=std::decay_t<decltype(slots.front().TextureID)>;
        if constexpr(std::is_integral_v<Handle>){
            std::array<size_t,257> capacity{};
            std::array<unsigned,257> order{},priority{};
            unsigned candidates=0;
            bool bounded=true;
            for(auto it=slots.rbegin();it!=slots.rend();++it){
                if(hasProtected&&initiallyProtected.count(it->TextureID))continue;
                const auto handle=static_cast<uint64_t>(it->TextureID);
                if(handle>=capacity.size()){bounded=false;break;}
                if(!capacity[handle]){
                    priority[handle]=candidates;
                    order[candidates++]=unsigned(handle);
                }
                ++capacity[handle];
            }
            if(bounded){
                protectNativeTextureSlabs<Handle>(capacity,order,priority,candidates,remaining,live);
                continue;
            }
        }
        // Arbitrary loader handles retain the former LIFO policy.
        for(auto it=slots.rbegin();remaining&&it!=slots.rend();++it){
            if(hasProtected&&initiallyProtected.count(it->TextureID))continue;
            live.insert(it->TextureID);--remaining;
        }
    }
}

// Build the live set before changing any cache or free-list state.
template<class Cache,class Arrays,class Free,class Retire>
size_t pruneUnusedTextureArrays(const Cache& cache,Arrays& arrays,Free& free,Retire&& retire,
                                const uint64_t* keys=nullptr,size_t count=0) {
    using Handle=std::decay_t<decltype(arrays[0][0][0])>;
    TextureArrayMembership<Handle> live;
    for(const auto& item:cache)live.insert(item.second.Texture.TextureID);
    protectSceneFreeLayers(cache,free,keys,count,live);
    return pruneTextureArrays(arrays,free,live,retire);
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
template<class Cache,class Arrays,class Free,class Retire>
size_t pruneUnneededTextureArrays(Cache& cache,Arrays& arrays,Free& free,
                                 const uint64_t* keys,size_t count,Retire&& retire,
                                 bool preserveFree=false) {
    using Handle=std::decay_t<decltype(arrays[0][0][0])>;
    TextureArrayMembership<Handle> protectedArrays;
    // Scene keys are sorted and unique. Probe only the smaller set:
    // sparse scenes avoid searching every cached key; dense scenes avoid
    // looking up all the missing keys. No key access for an empty scene.
    if(count<=cache.size()){
        for(size_t i=0;i<count;++i){
            const auto it=cache.find(keys[i]);
            if(it!=cache.end())protectedArrays.insert(it->second.Texture.TextureID);
        }
    }else{
        for(const auto& item:cache)
            if(std::binary_search(keys,keys+count,item.first))
                protectedArrays.insert(item.second.Texture.TextureID);
    }
    if(preserveFree)protectSceneFreeLayers(cache,free,keys,count,protectedArrays);
    for(auto it=cache.begin();it!=cache.end();){
        if(!protectedArrays.count(it->second.Texture.TextureID))it=cache.erase(it);
        else ++it;
    }
    // Every surviving entry belongs to protectedArrays. Reuse that proof
    // instead of allocating a second hash set after mutating the cache.
    return pruneTextureArrays(arrays,free,protectedArrays,retire);
}

// Lower bounds of new decoded allocation and array handles, excluding
// driver alignment and adaptive slab growth. Each key occurs once, as
// collected by the scene. The pinned upstream slab ceiling is 8 MiB /
// layer size, capped at 64; the native allocator may choose fewer layers.
struct TextureDemand {uint64_t bytes=0,arrays=0;};
template<class Cache,class Free>
TextureDemand requiredTextureDemand(const Cache& cache,const Free& free,const uint64_t* keys,size_t count) {
    if(!count)return {};
    const auto missing=missingTextureLayers(cache,keys,count);
    TextureDemand demand{};
    for(unsigned x=0;x<8;++x)for(unsigned y=0;y<8;++y){
        const auto available=free[x][y].size();
        if(missing[x][y]<=available)continue;
        const uint64_t deficit=missing[x][y]-available;
        const uint64_t layerBytes=256ull<<(x+y);
        const uint64_t ceiling=std::min<uint64_t>(64,8ull*1024*1024/layerBytes);
        demand.bytes+=deficit*layerBytes;
        demand.arrays+=deficit/ceiling+(deficit%ceiling!=0);
    }
    return demand;
}

template<class Cache,class Free>
uint64_t requiredTextureBytes(const Cache& cache,const Free& free,const uint64_t* keys,size_t count) {
    return requiredTextureDemand(cache,free,keys,count).bytes;
}

// Avoid collecting/sorting scene keys when even the worst legal texture
// per polygon cannot cross either proactive pressure threshold. Each key
// can require at most one new array and a 1024x1024 RGBA layer here;
// this bounds the demand estimate, not the driver's real allocation.
constexpr bool needsTexturePressurePlan(uint64_t possibleKeys,uint64_t remainingBytes,
                                        uint64_t remainingArrays,bool pressured,bool critical) noexcept {
    constexpr uint64_t largestLayer=1024ull*1024*4;
    return pressured||critical||possibleKeys>(remainingBytes/2)/largestLayer||
        possibleKeys>remainingArrays/2;
}

enum class TexturePressureAction {None,Unused,Scene};
constexpr TexturePressureAction texturePressureAction(TextureDemand demand,uint64_t remainingBytes,
                                                     uint64_t remainingArrays,bool pressured,bool critical) noexcept {
    // Reclaim proactively even below the usual occupancy watermark.
    // Leave headroom for driver alignment and smaller native slabs.
    if(demand.bytes>remainingBytes/2||demand.arrays>remainingArrays/2||
       (critical&&(demand.bytes||demand.arrays)))return TexturePressureAction::Scene;
    // No new allocation is needed in this scene: do not evict still
    // resident layers simply because the budget is nearly full.
    return pressured||critical?TexturePressureAction::Unused:TexturePressureAction::None;
}

// Prefer reusing an existing layer over destroying its entire image.
// Reclamation needs queue retirement, but ordered layer overwrites do not.
// If recycling alone removes the allocation pressure, keep those arrays
// (including newly freed layers) available for the imminent decoder.
template<class Cache>
size_t relieveTexturePressure(Cache& cache,const uint64_t* keys,size_t count,
                             uint64_t remainingBytes,uint64_t remainingArrays,
                             bool pressured,bool critical) {
    auto demand=cache.RequiredTextureDemand(keys,count);
    auto action=texturePressureAction(demand,remainingBytes,remainingArrays,pressured,critical);
    if(action==TexturePressureAction::None)return 0;
    if(action==TexturePressureAction::Unused)return cache.PruneUnusedArrays(keys,count);
    if(cache.RecycleColdLayers(keys,count)){
        demand=cache.RequiredTextureDemand(keys,count);
        action=texturePressureAction(demand,remainingBytes,remainingArrays,pressured,critical);
        if(action!=TexturePressureAction::Scene)return 0;
    }
    const auto retired=cache.PruneUnneededArrays(keys,count);
    // Removing entire arrays may also remove free layers. Recompute the
    // shortfall inside the surviving arrays before decoder allocation.
    if(retired)cache.RecycleColdLayers(keys,count);
    return retired;
}

// Reuse cold layers in arrays which must stay alive. Calculate the
// exact per-dimension shortfall for the upcoming scene before evicting.
// The ordered queue and existing upload barriers protect prior readers;
// no resource destruction or queue wait is needed for these layers.
template<class Cache,class Free>
size_t recycleColdTextureLayers(Cache& cache,Free& free,const uint64_t* keys,size_t count) {
    if(!count)return 0;
    auto needed=missingTextureLayers(cache,keys,count);
    size_t remaining=0;
    for(unsigned x=0;x<8;++x)for(unsigned y=0;y<8;++y){
        const auto available=free[x][y].size();
        needed[x][y]=needed[x][y]>available?needed[x][y]-available:0;
        remaining+=needed[x][y];
    }
    // Total shortfall cannot exceed count. Avoid scanning the cache when
    // free layers already cover demand, and stop once every deficit is met.
    if(!remaining)return 0;
    size_t recycled=0;
    for(auto it=cache.begin();remaining&&it!=cache.end();){
        const uint64_t key=it->first;
        const unsigned x=(key>>20)&7u,y=(key>>23)&7u;
        if(!needed[x][y]||std::binary_search(keys,keys+count,key)){++it;continue;}
        // Preserve the entry if vector growth fails.
        free[x][y].push_back(it->second.Texture);
        it=cache.erase(it);
        --needed[x][y];--remaining;++recycled;
    }
    return recycled;
}

} // namespace ambient::melonds
