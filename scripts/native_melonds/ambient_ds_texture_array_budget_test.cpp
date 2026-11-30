// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_texture_array_budget.h"
#include <cassert>
#include <cstdio>
#include <initializer_list>
using namespace ambient::melonds::vk;
int main(){
    unsigned count=0;
    for(unsigned w=8;w<=1024;w*=2)for(unsigned h=8;h<=1024;h*=2){
        const uint64_t bytes=uint64_t(w)*h*4;
        const unsigned upstream=unsigned(8*1024*1024/bytes<64?8*1024*1024/bytes:64);
        for(unsigned ordinal=0;ordinal<8;++ordinal)
          for(unsigned available=0;available<=64;++available)
            for(unsigned tail:{0u,1u}){
                const auto remaining=available*bytes+tail;
                const auto actual=preferredTextureLayers(w,h,ordinal,upstream,remaining);
                unsigned expected=1;
                for(unsigned n=1;n<=upstream;++n){
                    const uint64_t target=1024ull*1024*(1u<<(ordinal<3?ordinal:3));
                    if(n*bytes<=target&&n*bytes<=remaining)expected=n;
                }
                assert(actual==expected&&actual<=upstream);
                if(remaining>=bytes)assert(actual*bytes<=remaining);
                ++count;
            }
    }
    assert(preferredTextureLayers(256,256,0,32,128ull*1024*1024)==4);
    assert(preferredTextureLayers(256,256,3,32,128ull*1024*1024)==32);
    assert(preferredTextureLayers(1024,1024,0,2,128ull*1024*1024)==1);
    assert(preferredTextureLayers(0,8,0,64,1024)==0);
    assert(preferredTextureLayers(12,8,0,64,1024)==0);
    assert(preferredTextureLayers(8,8,0,65,1024)==0);
    assert(preferredTextureLayers(8,8,0,0,1024)==0);
    std::printf("PASS %u texture slab budget cases plus dimension and growth controls\n",count);
}
