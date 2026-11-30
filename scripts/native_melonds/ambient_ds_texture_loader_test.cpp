// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_texture_loader.h"
#include <algorithm>
#include <cassert>
#include <cstdio>
#include <vector>
#include <new>
using namespace ambient::melonds;
struct Slot {unsigned handle,layer;};
struct Native {
    unsigned limit,deleted=0,uploads=0;
    bool failUpload=false;
    bool TryAllocateTexture(unsigned,unsigned,unsigned& layers,unsigned& handle){
        if(!limit)return false;
        while(layers>limit)layers=(layers+1)/2;
        handle=7;return true;
    }
    bool TryUploadTexture(unsigned handle,unsigned,unsigned,unsigned layer,void*){
        assert(handle==7&&layer<limit);++uploads;return !failUpload;
    }
    void DeleteTexture(unsigned){++deleted;}
};
struct Legacy {
    unsigned uploads=0;
    unsigned GenerateTexture(unsigned,unsigned,unsigned){return 9;}
    void UploadTexture(unsigned handle,unsigned,unsigned,unsigned,void*){assert(handle==9);++uploads;}
    void DeleteTexture(unsigned){assert(false);}
};
struct InvalidLayerCount {
    unsigned reported,deleted=0;
    bool TryAllocateTexture(unsigned,unsigned,unsigned& layers,unsigned& handle){
        layers=reported;handle=7;return true;
    }
    void DeleteTexture(unsigned handle){assert(handle==7);++deleted;}
};
// Model capacity limits without attempting enormous allocations.
struct LimitedEntries {
    using size_type=uint64_t;
    uint64_t sizeValue,capacityValue,limit;
    unsigned reservations=0;
    uint64_t size() const{return sizeValue;}
    uint64_t capacity() const{return capacityValue;}
    uint64_t max_size() const{return limit;}
    uint64_t allocationLimit=UINT64_MAX;
    unsigned attempts=0;
    void reserve(uint64_t value){
        assert(value<=limit&&value>capacityValue);++attempts;
        if(value>allocationLimit)throw std::bad_alloc{};
        capacityValue=value;++reservations;
    }
};
static void testGrowth(){
    unsigned count=0;
    for(uint64_t limit=0;limit<=32;++limit)
      for(uint64_t capacity=0;capacity<=limit;++capacity)
      for(uint64_t size=0;size<=capacity;++size)
      for(uint64_t added=0;added<=33;++added){
        LimitedEntries entries{size,capacity,limit};
        const bool ok=added<=limit-size;
        assert(reserveTextureEntries(entries,added)==ok);
        const bool grows=ok&&size+added>capacity;
        assert(entries.reservations==unsigned(grows));
        assert(entries.capacityValue==(grows?std::max(size+added,std::min(limit,capacity*2)):capacity));
        ++count;
      }
    LimitedEntries huge{UINT64_MAX-2,UINT64_MAX-1,UINT64_MAX};
    assert(!reserveTextureEntries(huge,3)&&huge.reservations==0);
    assert(reserveTextureEntries(huge,2)&&huge.capacityValue==UINT64_MAX&&huge.reservations==1);
    // Allocation pressure can reject spare capacity but accept the exact size.
    for(uint64_t allowed=4;allowed<=8;++allowed){
        LimitedEntries pressure{4,4,8};
        pressure.allocationLimit=allowed;
        bool success=false;
        try {success=reserveTextureEntries(pressure,1);}
        catch(const std::bad_alloc&){assert(allowed==4);}
        assert(success==(allowed>=5));
        assert(pressure.attempts==(allowed==8?1u:2u));
        assert(pressure.capacityValue==(allowed==8?8u:allowed>=5?5u:4u));
        assert(pressure.reservations==unsigned(success));
    }
    LimitedEntries exact{0,0,8};
    exact.allocationLimit=0;
    try {reserveTextureEntries(exact,1);assert(false);}
    catch(const std::bad_alloc&){assert(exact.attempts==1&&exact.capacityValue==0);}
    Legacy loader;
    std::vector<unsigned> arrays;
    std::vector<Slot> slots;
    unsigned arrayGrowth=0,slotGrowth=0;
    for(unsigned i=0;i<4096;++i){
        auto a=arrays.capacity(),s=slots.capacity();
        assert(allocateTextureArray(loader,8,8,64,arrays,slots));
        arrayGrowth+=arrays.capacity()!=a;
        slotGrowth+=slots.capacity()!=s;
        assert(arrays.back()==9&&slots.back().handle==9&&slots.back().layer==63);
    }
    assert(arrays.size()==4096&&slots.size()==4096*64);
    assert(arrayGrowth<=13&&slotGrowth<=13);
    for(unsigned i=0;i<slots.size();++i)assert(slots[i].handle==9&&slots[i].layer==i%64);
    std::printf("PASS %u reserve boundary cases; %u/%u growth operations for 4096 slabs\n",count,arrayGrowth,slotGrowth);
}
// Exercise both preallocation failure points with already published entries.
// A failed host reservation must never acquire or retire a GPU texture.
template<class T>
struct FailingEntries : std::vector<T> {
    size_t limit=1024;
    bool fail=false;
    size_t max_size() const noexcept{return limit;}
    void reserve(size_t value){
        assert(value<=limit);
        if(fail)throw std::bad_alloc();
        std::vector<T>::reserve(value);
    }
};
struct AllocationObserver {
    unsigned acquired=0,deleted=0;
    bool TryAllocateTexture(unsigned,unsigned,unsigned&,unsigned& handle){
        handle=7;++acquired;return true;
    }
    void DeleteTexture(unsigned){++deleted;}
};
static void testReservationFailure(){
    unsigned cases=0;
    for(unsigned layers=1;layers<=64;++layers)
      for(unsigned target=0;target<2;++target)
      for(unsigned mode=0;mode<2;++mode){
        AllocationObserver loader;
        FailingEntries<unsigned> arrays;
        FailingEntries<Slot> slots;
        arrays.reserve(1);arrays.push_back(4);
        slots.reserve(1);slots.push_back({4,3});
        if(target==0){if(mode==0)arrays.limit=1;else arrays.fail=true;}
        else{if(mode==0)slots.limit=1;else slots.fail=true;}
        bool threw=false,ok=false;
        try{ok=allocateTextureArray(loader,8,8,layers,arrays,slots);}
        catch(const std::bad_alloc&){threw=true;}
        assert(!ok&&threw==bool(mode));
        assert(loader.acquired==0&&loader.deleted==0);
        assert(arrays.size()==1&&arrays[0]==4);
        assert(slots.size()==1&&slots[0].handle==4&&slots[0].layer==3);
        arrays.limit=slots.limit=1024;arrays.fail=slots.fail=false;
        assert(allocateTextureArray(loader,8,8,layers,arrays,slots));
        assert(loader.acquired==1&&loader.deleted==0&&arrays.size()==2&&arrays[1]==7);
        assert(slots.size()==1+layers&&slots[0].handle==4&&slots[0].layer==3);
        for(unsigned i=0;i<layers;++i)assert(slots[i+1].handle==7&&slots[i+1].layer==i);
        ++cases;
      }
    std::printf("PASS %u host reservation failure and retry cases\n",cases);
}
int main(){
    testReservationFailure();
    testGrowth();
    unsigned count=0;
    for(unsigned requested=1;requested<=64;++requested)for(unsigned limit=0;limit<=64;++limit){
        Native loader{limit};
        std::vector<unsigned> arrays{4};
        std::vector<Slot> slots{{4,0}};
        const bool ok=allocateTextureArray(loader,8,8,requested,arrays,slots);
        assert(ok==bool(limit));
        unsigned actual=requested;
        if(limit)while(actual>limit)actual=(actual+1)/2;
        else actual=0;
        assert(arrays.size()==1+unsigned(ok)&&slots.size()==1+actual&&loader.deleted==0);
        for(unsigned i=0;i<actual;++i){
            assert(slots[i+1].handle==7&&slots[i+1].layer==i);
            assert(uploadTextureChecked(loader,7,8,8,i,nullptr,0));
            loader.failUpload=true;
            assert(!uploadTextureChecked(loader,7,8,8,i,nullptr,0));
            loader.failUpload=false;
        }
        assert(loader.uploads==actual*2);
        ++count;
    }
    // A loader that reports an impossible result must retire its handle
    // without publishing an array or disturbing existing free slots.
    unsigned invalidCases=0;
    for(unsigned requested=1;requested<=64;++requested)
        for(unsigned reported=0;reported<=65;++reported){
            if(reported && reported<=requested)continue;
            InvalidLayerCount loader{reported};
            std::vector<unsigned> arrays{4};
            std::vector<Slot> slots{{4,3}};
            assert(!allocateTextureArray(loader,8,8,requested,arrays,slots));
            assert(loader.deleted==1&&arrays.size()==1&&arrays[0]==4);
            assert(slots.size()==1&&slots[0].handle==4&&slots[0].layer==3);
            ++invalidCases;
        }
    std::printf("PASS %u invalid loader results retired without publication\n",invalidCases);
    Legacy legacy;std::vector<unsigned> arrays;std::vector<Slot> slots;
    assert(allocateTextureArray(legacy,8,8,64,arrays,slots)&&arrays.size()==1&&slots.size()==64);
    assert(uploadTextureChecked(legacy,9,8,8,63,nullptr,0)&&legacy.uploads==1);
    assert(!allocateTextureArray(legacy,8,8,0,arrays,slots));
    assert(!allocateTextureArray(legacy,8,8,65,arrays,slots));
    std::printf("PASS %u adaptive texture allocation cases plus legacy and upload controls\n",count);
}
