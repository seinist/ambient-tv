// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_capture.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;
int main(){
    DsCapturePlan p;
    uint32_t cap=(3u<<20)|(3u<<18)|(2u<<16)|(3u<<29)|(3u<<26)|(12u<<8)|31u;
    assert(planCapture(2u<<18,cap,32,100,true,p));
    assert(p.width==256&&p.height==192&&p.eva==16&&p.useB&&p.highresB&&p.scratchB);
    assert(p.destination.count==2&&p.destination.spans[0].first==224&&p.destination.spans[0].last==256);
    assert(p.destination.spans[1].first==0&&p.destination.spans[1].source==64&&p.vertexCount==12);
    assert(p.scratch.count==2&&p.scratch.spans[1].source==64);
    assert(planCapture(2u<<18,cap,80,100,true,p));
    assert(p.destination.count==1&&p.destination.spans[0].first==16&&p.vertexCount==6);
    DsCaptureConfig cfg{};cfg.uSrcAOffset[10]=0.5f;p.configure(cfg);
    assert(cfg.uSrcBOffset==192&&cfg.uSrcBLayer==0&&cfg.uSrcBColorFactor==255.f&&cfg.uSrcAOffset[10]==0.5f);
    assert(planCapture(2u<<18,cap|(1u<<25),80,100,true,p));
    assert(!p.highresB&&!p.scratchB&&p.sourceLayer==1);
    assert(planCapture(0,3u<<18,100,192,false,p));
    assert(p.width==128&&p.last==128&&p.destinationLayer==3&&p.vertexCount==6);
    assert(!planCapture(0,0,130,192,false,p));
    // Every capture height clips its last valid chunk and rejects all
    // subsequent display-only scanlines, regardless of bank or source.
    unsigned intervalCases=0;
    for(unsigned size=0;size<4;++size)
      for(unsigned dst=0;dst<16;++dst)
        for(bool highres:{false,true})
          for(int first=0;first<=192;++first)
            for(int last=first;last<=192;++last){
                const int height=size?int(size)*64:128;
                const uint32_t control=(size<<20)|(dst<<16)|(3u<<29)|(8u<<8);
                const bool valid=first<last&&first<height;
                assert(planCapture(0,control,first,last,highres,p)==valid);
                if(valid){
                    assert(p.first==first&&p.last==std::min(last,height));
                    assert(p.vertexCount==6*p.destination.count);
                }
                ++intervalCases;
            }
    std::printf("PASS %u capture-height interval cases\n",intervalCases);
    // Exhaustively check each valid interval and bank offset against
    // the logical-to-physical row mapping, including exact wrap boundaries.
    for(int height:{128,256})for(int offset=0;offset<height;offset+=64)
        for(int first=0;first<192;++first)for(int last=first+1;last<=192;++last){
            const auto spans=captureSpans(first,last,offset,height);
            if(last-first>height){assert(!spans.count);continue;}
            assert(spans.count>=1&&spans.count<=2);
            int logical=first;
            for(unsigned i=0;i<spans.count;++i){
                const auto s=spans.spans[i];
                assert(s.source==logical&&s.first>=0&&s.last<=height&&s.first<s.last);
                for(int row=s.first;row<s.last;++row,++logical)
                    assert(row==(offset+logical)%height);
            }
            assert(logical==last);
        }
    std::puts("PASS DS capture modes, ring wrapping, source overlap and FIFO isolation");
}
