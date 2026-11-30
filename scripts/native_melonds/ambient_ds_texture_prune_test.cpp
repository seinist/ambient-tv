// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_texture_prune.h"
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <unordered_map>
#include <vector>
using namespace ambient::melonds;
struct Slot {uint32_t TextureID,Layer;};
struct Entry {Slot Texture;};
int main(){
    unsigned count=0;
    for(unsigned pattern=0;pattern<4096;++pattern){
        std::unordered_map<uint64_t,Entry> cache;
        std::vector<uint32_t> arrays[8][8];
        std::vector<Slot> free[8][8];
        std::vector<uint32_t> retired;
        for(unsigned i=0;i<12;++i){
            const auto handle=i+1,x=i%8,y=i/8;
            arrays[x][y].push_back(handle);
            if(pattern&(1u<<i)){
                cache.emplace(i,Entry{{handle,0}});
                cache.emplace(i+12,Entry{{handle,1}});
            }else{
                free[x][y].push_back({handle,0});
                free[x][y].push_back({handle,1});
            }
            free[x][y].push_back({handle,2});
        }
        const auto n=pruneUnusedTextureArrays(cache,arrays,free,[&](uint32_t handle){retired.push_back(handle);});
        unsigned expected=0;
        for(unsigned i=0;i<12;++i){
            const auto handle=i+1,x=i%8,y=i/8;
            const bool live=(pattern&(1u<<i))!=0;
            assert(arrays[x][y].size()==unsigned(live));
            assert(free[x][y].size()==unsigned(live));
            if(live)assert(arrays[x][y][0]==handle&&free[x][y][0].TextureID==handle);
            else{assert(std::count(retired.begin(),retired.end(),handle)==1);++expected;}
        }
        assert(n==expected&&retired.size()==expected);
        assert(pruneUnusedTextureArrays(cache,arrays,free,[](uint32_t){assert(false);})==0);
        ++count;
    }
    // Mixed arrays sharing a dimension must preserve each live free layer.
    std::unordered_map<uint64_t,Entry> cache{{1,{{2,0}}},{2,{{4,1}}}};
    std::vector<uint32_t> arrays[8][8];
    std::vector<Slot> free[8][8];
    arrays[7][7]={1,2,3,4,5};
    free[7][7]={{1,0},{2,1},{3,0},{4,0},{5,0}};
    std::vector<uint32_t> retired;
    assert(pruneUnusedTextureArrays(cache,arrays,free,[&](uint32_t h){retired.push_back(h);})==3);
    assert((arrays[7][7]==std::vector<uint32_t>{2,4}));
    assert((retired==std::vector<uint32_t>{1,3,5}));
    assert(free[7][7].size()==2&&free[7][7][0].TextureID==2&&free[7][7][1].TextureID==4);
    // Every possible subset of required textures in four 3-layer
    // arrays. Protect the whole array whenever any layer is required.
    unsigned pressureCases=0;
    for(unsigned pattern=0;pattern<4096;++pattern){
        std::unordered_map<uint64_t,Entry> c;
        std::vector<uint32_t> a[8][8];
        std::vector<Slot> f[8][8];
        std::vector<uint32_t> retired;
        for(unsigned handle=1;handle<=4;++handle){
            a[0][0].push_back(handle);
            for(unsigned layer=0;layer<3;++layer)
                c.emplace((handle-1)*3+layer,Entry{{handle,layer}});
            f[0][0].push_back({handle,3});
        }
        const auto n=pruneUnneededTextureArrays(c,a,f,[&](uint64_t key){
            return (pattern&(1u<<key))!=0;
        },[&](uint32_t handle){retired.push_back(handle);});
        unsigned keep=0;
        for(unsigned handle=1;handle<=4;++handle){
            const bool live=(pattern&(7u<<((handle-1)*3)))!=0;
            for(unsigned layer=0;layer<3;++layer)
                assert(c.count((handle-1)*3+layer)==unsigned(live));
            assert(std::count(retired.begin(),retired.end(),handle)==unsigned(!live));
            keep+=live;
        }
        assert(n==4-keep&&a[0][0].size()==keep&&f[0][0].size()==keep&&c.size()==keep*3);
        ++pressureCases;
    }
    unsigned keyCases=0;
    for(unsigned fmt=0;fmt<8;++fmt)for(unsigned bits=0;bits<256;++bits)
      for(unsigned pal=0;pal<32;++pal){
        const uint32_t param=(fmt<<26)|((bits&15u)<<16)|((bits&16u)<<25)|
            ((bits&32u)<<25)|((bits&64u)<<23)|((bits&128u)<<13)|0xabcd;
        uint64_t reference=param&~0xC00F0000u;
        if(fmt!=7){
            reference|=uint64_t(pal)<<32;
            if(fmt==5)reference&=~(uint64_t(1)<<29);
        }
        assert(textureCacheKey(param,pal)==reference);
        ++keyCases;
    }
    std::printf("PASS %u array reclamation, %u protected scene configurations, %u key cases\n",count,pressureCases,keyCases);
}
