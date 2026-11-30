// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_clear_bitmap.h"
#include <array>
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;

static uint32_t reference(unsigned word,bool depth){
    if(depth)return (word*512u)|511u;
    auto c=[](unsigned n){return n?n*2+1:0;};
    return c(word&31u)|(c((word>>5)&31u)<<8)|(c((word>>10)&31u)<<16)|
        ((word&32768u)?31u<<24:0u);
}

int main(){
    std::array<uint8_t,65536*2+4> src{};
    std::array<uint32_t,65536+2> dst{};
    unsigned cases=0;
    for(bool depth:{false,true})for(unsigned align=0;align<4;++align){
        for(unsigned word=0;word<65536;++word){
            src[align+word*2]=uint8_t(word);
            src[align+word*2+1]=uint8_t(word>>8);
        }
        dst.fill(0x55555555u);
        convertClearBitmap(src.data()+align,dst.data()+1,65536,depth);
        assert(dst.front()==0x55555555u&&dst.back()==0x55555555u);
        for(unsigned word=0;word<65536;++word){
            assert(dst[word+1]==reference(word,depth));
            ++cases;
        }
    }
    unsigned tails=0;
    for(bool depth:{false,true})for(unsigned align=0;align<4;++align)
      for(unsigned count=0;count<=65;++count)for(unsigned start=0;start<256;++start){
        for(unsigned i=0;i<count;++i){
            const unsigned word=(start*257u+i*7919u)&65535u;
            src[align+i*2]=uint8_t(word);
            src[align+i*2+1]=uint8_t(word>>8);
        }
        std::array<uint32_t,67> small;
        small.fill(0x55555555u);
        convertClearBitmap(src.data()+align,small.data()+1,count,depth);
        for(unsigned i=0;i<small.size();++i){
            const auto expected=i==0||i>count?0x55555555u:
                reference((start*257u+(i-1)*7919u)&65535u,depth);
            assert(small[i]==expected);
        }
        ++tails;
      }
    std::printf("PASS %u complete clear bitmap values and %u alignment/tail configurations\n",cases,tails);
}
