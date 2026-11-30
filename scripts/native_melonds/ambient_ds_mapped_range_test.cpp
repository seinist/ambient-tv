// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_mapped_range.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds::vk;

int main(){
    unsigned count=0;
    for(uint64_t atom=1;atom<=1024;atom*=2)
      for(uint64_t allocation=1;allocation<=1024;++allocation)
        for(uint64_t used=0;used<=allocation+1;++used){
            const auto result=mappedPrefixSize(used,allocation,atom);
            if(!used||used>allocation)assert(!result);
            else{
                const auto aligned=((used+atom-1)/atom)*atom;
                assert(result==(aligned>allocation?allocation:aligned));
                assert(result>=used&&result<=allocation&&(result%atom==0||result==allocation));
            }
            ++count;
        }
    assert(mappedPrefixSize(1,UINT64_MAX,0)==0);
    assert(mappedPrefixSize(1,UINT64_MAX,3)==0);
    assert(mappedPrefixSize(UINT64_MAX,UINT64_MAX,256)==UINT64_MAX);
    assert(mappedPrefixSize(UINT64_MAX-8,UINT64_MAX,256)==UINT64_MAX);
    assert(mappedPrefixSize(1,32*1024*1024,256)==256);
    assert(mappedPrefixSize(1025,32*1024*1024,256)==1280);
    // Exercise every possible power-of-two atom, including the upper
    // half of VkDeviceSize. The quotient oracle avoids addition overflow
    // without sharing the implementation's bit-mask rounding.
    unsigned extremeCount=0;
    for(unsigned bit=0;bit<64;++bit){
        const uint64_t atom=uint64_t{1}<<bit;
        const uint64_t values[]={0,1,atom-1,atom,atom+1,
            UINT64_MAX-atom,UINT64_MAX-atom+1,UINT64_MAX-1,UINT64_MAX};
        for(const auto allocation:values)
          for(const auto used:values){
            uint64_t expected=0;
            if(used&&used<=allocation){
                const uint64_t blocks=used/atom+(used%atom!=0);
                expected=blocks>allocation/atom?allocation:blocks*atom;
            }
            assert(mappedPrefixSize(used,allocation,atom)==expected);
            if(atom>1)assert(mappedPrefixSize(used,allocation,atom+1)==0);
            ++extremeCount;
          }
    }
    std::printf("PASS %u extreme mapped prefix cases\n",extremeCount);
    std::printf("PASS %u mapped prefix bounds/alignment cases plus overflow controls\n",count);
}
