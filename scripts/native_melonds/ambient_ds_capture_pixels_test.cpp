// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_capture_pixels.h"
#include <array>
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;

int main(){
    unsigned cases=0;
    for(unsigned channel=0;channel<256;++channel){
        const unsigned n=channel*31+127;
        assert(((n+1+(n>>8))>>8)==n/255);
    }
    // Every byte/alpha value, mixed independent RGB values, scalar tails,
    // arbitrary byte alignment, and unchanged guard bytes.
    for(bool raw:{false,true})for(unsigned start=0;start<256;++start)
      for(unsigned count=0;count<=65;++count)for(unsigned align=0;align<4;++align){
        std::array<uint8_t,65*4+8> src{};
        std::array<uint8_t,65*2+8> dst;dst.fill(0x55);
        for(unsigned i=0;i<count;++i){
            auto* p=src.data()+align+i*4;
            p[0]=uint8_t(start+i*13);p[1]=uint8_t(start*3+i*37);
            p[2]=uint8_t(start*5+i*79);p[3]=uint8_t(start+i);
        }
        packCapturePixels(src.data()+align,dst.data()+align,count,raw);
        for(unsigned i=0;i<dst.size();++i){
            if(i<align||i>=align+count*2){assert(dst[i]==0x55);continue;}
            const auto* p=src.data()+align+((i-align)/2)*4;
            auto quant=[&](unsigned v){return raw?v/8:(v*31+127)/255;};
            const unsigned expected=quant(p[0])|(quant(p[1])<<5)|(quant(p[2])<<10)|
                ((raw?p[3]!=0:p[3]>=128)?32768u:0);
            assert(dst[i]==uint8_t(expected>>(((i-align)&1)*8)));
        }
        ++cases;
      }
    std::printf("PASS %u capture pixel packing cases and all 256 division values\n",cases);
}
