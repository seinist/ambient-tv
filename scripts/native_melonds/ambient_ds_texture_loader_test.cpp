// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_texture_loader.h"
#include <algorithm>
#include <cassert>
#include <cstdio>
#include <vector>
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
    void reserve(uint64_t value){assert(value<=limit&&value>capacityValue);capacityValue=value;++reservations;}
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
int main(){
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
