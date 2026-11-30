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
    std::printf("PASS %u mapped prefix bounds/alignment cases plus overflow controls\n",count);
}
