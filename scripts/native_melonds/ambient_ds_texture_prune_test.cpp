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
    std::printf("PASS %u texture array reclamation configurations plus mixed dimension controls\n",count);
}
