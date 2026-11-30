// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <array>
#include <cstddef>
#include <cstdint>

namespace ambient::melonds {

// Frame-local immutable descriptor lookup. Capacity is twice the maximum
// number of DS polygons, so the load factor never exceeds 50%. Only
// occupied entries need resetting between 3D frames.
template<class Value,size_t MaxEntries>
class DsTextureDescriptorCache {
    static_assert(MaxEntries&&!(MaxEntries&(MaxEntries-1))&&MaxEntries<=0x40000000u);
    static constexpr size_t TableSize=MaxEntries*2;
    struct Entry {uint32_t texture=0,repeat=0;Value value{};};
public:
    size_t size() const noexcept{return used_;}
    void clear() noexcept {
        for(size_t i=0;i<used_;++i)entries_[touched_[i]].value={};
        used_=0;
    }
    template<class Factory>
    Value getOrCreate(uint32_t texture,uint32_t repeat,Factory&& factory) {
        if(repeat>=16)return {};
        size_t slot=hash(texture,repeat)&(TableSize-1);
        for(size_t probe=0;probe<TableSize;++probe){
            auto& e=entries_[slot];
            if(!e.value){
                if(used_==MaxEntries)return {};
                const Value value=factory();
                // Allocation or descriptor-write failure is never cached.
                if(!value)return {};
                e={texture,repeat,value};touched_[used_++]=uint32_t(slot);
                return value;
            }
            if(e.texture==texture&&e.repeat==repeat)return e.value;
            slot=(slot+1)&(TableSize-1);
        }
        return {};
    }
private:
    static constexpr uint32_t hash(uint32_t texture,uint32_t repeat) noexcept {
        uint32_t x=texture^(repeat*0x9e3779b9u);
        x^=x>>16;x*=0x7feb352du;x^=x>>15;x*=0x846ca68bu;x^=x>>16;
        return x;
    }
    std::array<Entry,TableSize> entries_{};
    std::array<uint32_t,MaxEntries> touched_{};
    size_t used_=0;
};

} // namespace ambient::melonds
