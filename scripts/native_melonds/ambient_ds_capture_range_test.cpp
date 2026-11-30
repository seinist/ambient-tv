// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_capture_range.h"
#include <array>
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;
int main(){
    unsigned count=0;
    for(unsigned shift:{14u,15u})for(unsigned owner=0;owner<16;++owner)
      for(unsigned size=0;size<4;++size){
        const unsigned width=size?256:128,stride=width*2;
        const unsigned blockBytes=1u<<shift,mask=(131072u>>shift)-1;
        const unsigned capacity=(size?size:1u)*32768u,start=(owner&3u)*32768u;
        const int flags=0x8000|((size?size:1u)<<4)|(size<<6)|owner;
        std::array<int,32> map;map.fill(-1);
        for(unsigned i=0;i<capacity/blockBytes;++i)map[((start>>shift)+i)&mask]=flags;
        for(unsigned address=0;address<131072;address+=stride)
          for(unsigned bytes:{stride,2*stride,32768u,65536u,131072u}){
            const unsigned relative=(address+131072-start)&131071;
            const bool valid=relative<capacity&&bytes<=capacity-relative;
            assert(selectCaptureRange(map.data(),mask,shift,address,bytes,width)==(valid?int(owner):-1));
            assert(selectCaptureRange(map.data(),mask,shift,address,bytes,width==128?256:128)==-1);
            ++count;
          }
        assert(selectCaptureRange(map.data(),mask,shift,start+2,stride,width)==-1);
        auto mixed=map;
        mixed[((start>>shift)+1)&mask]=flags^4;
        if(capacity>blockBytes)
            assert(selectCaptureRange(mixed.data(),mask,shift,start,blockBytes+stride,width)==-1);
        auto partial=map;partial[start>>shift]=-1;
        assert(selectCaptureRange(partial.data(),mask,shift,start,stride,width)==-1);
        auto bad=map;bad[start>>shift]^=0x10;
        assert(selectCaptureRange(bad.data(),mask,shift,start,stride,width)==-1);
      }
    // Every 8-pixel X/Y origin and supported sprite dimension against
    // an independent rectangle-in-capture test (including ring wrap).
    unsigned sprites=0;
    for(unsigned size=0;size<4;++size)for(unsigned start=0;start<4;++start){
        const unsigned pitch=size?256:128,rows=size?size*64:128;
        std::array<int,8> map;map.fill(-1);
        const int flags=0x8000|((size?size:1u)<<4)|(size<<6)|start;
        for(unsigned b=0;b<(size?size:1u)*2;++b)map[(start*2+b)&7]=flags;
        for(unsigned y=0;y<131072/(pitch*2);y+=8)
          for(unsigned x=0;x<pitch;x+=8)
            for(unsigned width:{8u,16u,32u,64u})for(unsigned height:{8u,16u,32u,64u}){
                const unsigned address=(y*pitch+x)*2;
                const unsigned firstRow=((address+131072-start*32768)&131071)/(pitch*2);
                const bool valid=x+width<=pitch&&firstRow+height<=rows;
                assert(selectCaptureSprite(map.data(),7,address,pitch,width,height)==(valid?int(start):-1));
                ++sprites;
            }
    }
    assert(selectCaptureSprite(nullptr,7,0,128,8,8)==-1);
    assert(selectCaptureSprite(nullptr,7,0,128,0,8)==-1);
    // Legacy GLES metadata is intentionally owner-only. Native Vulkan
    // must not mistake it for complete coverage; GLES preserves its ABI.
    std::array<int,16> legacy;legacy.fill(-1);legacy[15]=3;legacy[0]=5;
    assert(selectLegacyCaptureRange(legacy.data(),15,15,0x7fff8,32768)==5);
    assert(selectCaptureRange(legacy.data(),15,15,0,32768,128)==-1);
    assert(selectLegacyCaptureRange(legacy.data(),15,15,32768,32768)==-1);
    assert(selectCaptureRange(nullptr,15,15,0,32768,128)==-1);
    std::printf("PASS %u bitmap sprite rectangle cases\n",sprites);
    std::printf("PASS %u capture range/width cases and mixed-owner controls\n",count);
}
