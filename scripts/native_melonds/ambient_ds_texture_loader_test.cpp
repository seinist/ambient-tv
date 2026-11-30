// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_texture_loader.h"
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
int main(){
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
