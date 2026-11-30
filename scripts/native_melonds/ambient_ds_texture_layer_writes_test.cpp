// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_texture_layer_writes.h"
#include <cassert>
#include <cstdio>
#include <initializer_list>
using namespace ambient::melonds::vk;

static void check(uint64_t mask){
    TextureLayerWrites writes;
    assert(writes.empty()&&!writes.mark(64)&&!writes.contains(64));
    for(unsigned i=0;i<64;++i)if((mask>>i)&1){
        assert(writes.mark(i)&&writes.mark(i));
    }
    for(unsigned i=0;i<64;++i)assert(writes.contains(i)==bool((mask>>i)&1));
    uint64_t actual=0;
    unsigned previousEnd=0,runs=0;
    writes.drain([&](unsigned first,unsigned count){
        assert(count&&first<64&&count<=64-first);
        if(runs)assert(first>previousEnd);
        previousEnd=first+count;++runs;
        for(unsigned j=first;j<previousEnd;++j){
            assert(!(actual&(uint64_t(1)<<j)));
            actual|=uint64_t(1)<<j;
        }
    });
    assert(actual==mask&&writes.empty());
    writes.drain([](unsigned,unsigned){assert(false);});
    assert(writes.mark(63)&&writes.contains(63));
    writes.drain([](unsigned first,unsigned count){assert(first==63&&count==1);});
    assert(writes.empty());
}
int main(){
    unsigned count=0;
    for(unsigned pattern=0;pattern<65536;++pattern){
        for(unsigned shift:{0u,16u,32u,48u}){
            check(uint64_t(pattern)<<shift);++count;
        }
    }
    uint64_t state=0x9e3779b97f4a7c15ull;
    for(unsigned i=0;i<65536;++i){
        state^=state<<13;state^=state>>7;state^=state<<17;
        check(state);++count;
    }
    check(0);check(UINT64_MAX);check(0xaaaaaaaaaaaaaaaaull);
    for(unsigned layers=1;layers<=64;++layers){
        TextureLayerWrites fresh;
        assert(!fresh.markAll(0)&&!fresh.markAll(65)&&fresh.empty());
        assert(fresh.markAll(layers)&&fresh.markAll(layers));
        for(unsigned i=0;i<64;++i)assert(fresh.contains(i)==(i<layers));
        unsigned runs=0;
        fresh.drain([&](unsigned first,unsigned count){assert(first==0&&count==layers);++runs;});
        assert(runs==1&&fresh.empty());
    }
    // Every overwritten layer cancels only its own pending clear.
    // Repeated uploads must not cancel another layer or recreate a bit.
    unsigned clearCases=0;
    for(unsigned layers=1;layers<=64;++layers){
        for(unsigned pattern=0;pattern<256;++pattern){
            TextureLayerWrites pending;
            assert(pending.markAll(layers));
            uint64_t expected=layers==64?UINT64_MAX:(uint64_t(1)<<layers)-1;
            for(unsigned layer=0;layer<64;++layer)if(pattern&(1u<<(layer%8))){
                const auto bit=uint64_t(1)<<layer;
                assert(pending.remove(layer)==bool(expected&bit));
                expected&=~bit;
                assert(!pending.remove(layer));
            }
            assert(!pending.remove(64));
            uint64_t cleared=0;
            pending.drain([&](unsigned first,unsigned n){
                for(unsigned j=first;j<first+n;++j){
                    assert(!(cleared&(uint64_t(1)<<j)));
                    cleared|=uint64_t(1)<<j;
                }
            });
            assert(cleared==expected&&pending.empty());
            ++clearCases;
        }
    }
    std::printf("PASS %u texture layer write-mask cases, %u deferred-clear cases and boundary controls\n",count,clearCases);
}
