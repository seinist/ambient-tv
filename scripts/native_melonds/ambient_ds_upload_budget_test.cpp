// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_upload_budget.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds::vk;
int main(){
    unsigned count=0;
    for(uint64_t cap=0;cap<64;++cap)for(uint64_t used=0;used<=cap+1;++used)
      for(uint64_t bytes=0;bytes<=16;++bytes)for(uint64_t align=1;align<=16;align*=2)
      for(uint64_t reserve=0;reserve<=16;reserve+=4){
        uint64_t offset=UINT64_MAX;
        const uint64_t expected=((used+align-1)/align)*align;
        const bool fits=bytes&&used<=cap&&expected+bytes+reserve<=cap;
        assert(uploadPlacement(used,cap,bytes,align,reserve,offset)==fits);
        assert(offset==(fits?expected:UINT64_MAX));
        ++count;
      }
    uint64_t offset=0;
    assert(!uploadPlacement(UINT64_MAX,UINT64_MAX,1,8,0,offset));
    assert(!uploadPlacement(0,UINT64_MAX,UINT64_MAX,1,1,offset));
    assert(!uploadPlacement(0,16,1,3,0,offset));
    assert(!uploadPlacement(0,16,1,0,0,offset));
    assert(uploadPlacement(UINT64_MAX-8,UINT64_MAX,8,1,0,offset)&&offset==UINT64_MAX-8);
    std::printf("PASS %u upload placement/alignment/reserve configurations plus overflow controls\n",count);
}
