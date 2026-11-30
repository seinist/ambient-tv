// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_texture_descriptor_cache.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;
int main(){
    DsTextureDescriptorCache<uint32_t,2048> cache;
    unsigned builds=0,hits=0;
    for(unsigned frame=0;frame<32;++frame){
        assert(cache.size()==0);
        // Strided handles, special capture/dummy handles, and all sampler
        // variants: intentionally generate many hash collisions.
        for(unsigned i=0;i<2048;++i){
            const uint32_t texture=(i/16)*0x10000u+frame*17u;
            const auto wrap=i&15;
            const auto expected=1u+i+frame*2048;
            assert(cache.getOrCreate(texture,wrap,[&]{++builds;return expected;})==expected);
        }
        assert(cache.size()==2048);
        for(unsigned i=2048;i>0;--i){
            const unsigned j=i-1;
            const uint32_t texture=(j/16)*0x10000u+frame*17u;
            assert(cache.getOrCreate(texture,j&15,[&]()->uint32_t{assert(false);return 0;})==1+j+frame*2048);
            ++hits;
        }
        assert(!cache.getOrCreate(0xffffffffu,0,[&]()->uint32_t{assert(false);return 0;}));
        cache.clear();
        assert(!cache.getOrCreate(0xffffffffu,0,[]{return 0u;})&&cache.size()==0);
        assert(cache.getOrCreate(0xffffffffu,0,[]{return 7u;})==7);
        assert(cache.getOrCreate(0xfffffffeu,0,[]{return 8u;})==8);
        assert(cache.getOrCreate(0,0,[]{return 9u;})==9);
        assert(cache.getOrCreate(0,15,[]{return 10u;})==10);
        assert(!cache.getOrCreate(0,16,[&]()->uint32_t{assert(false);return 0;}));
        cache.clear();cache.clear();
    }
    assert(builds==65536&&hits==65536);
    std::printf("PASS %u descriptor allocations, %u cache hits, full/reset/failure/capture controls\n",builds,hits);
}
