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
    assert(selectCaptureRange(nullptr,15,15,0,32768,128)==-1);
    std::printf("PASS %u capture range/width cases and mixed-owner controls\n",count);
}
