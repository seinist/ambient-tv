// SPDX-License-Identifier: GPL-3.0-or-later
#include "smoke_pixel_evidence.h"
#include <cassert>
#include <vector>

using namespace ambient::melonds::smoke;
int main(){
    for(unsigned scale=1;scale<=4;++scale)
        for(size_t padding: {size_t(0),size_t(1),size_t(64)})
            for(size_t alignment: {size_t(0),size_t(1)}){
                const unsigned w=256*scale,h=384*scale,m=8*scale;
                const size_t pitch=size_t(w)*4+padding;
                std::vector<uint8_t> bytes(pitch*h+alignment,0xff);
                auto* data=bytes.data()+alignment;
                auto put=[&](unsigned x,unsigned y,uint32_t color){
                    std::memcpy(data+size_t(y)*pitch+size_t(x)*4,&color,4);
                };
                for(unsigned y=0;y<h;++y)
                    for(unsigned x=0;x<w;++x)
                        put(x,y,y<h/2||x<m||x>=w-m||y>=h-m||y<h/2+m
                            ?0x123456u:((x+y)&1?0xff010203u:0x010203u));
                assert(validGeometry(w,h,pitch));
                assert(!bottomScreenContent(data,w,h,pitch));
                const size_t threshold=size_t(128)*scale*scale;
                for(size_t i=0;i<threshold-1;++i)
                    put(m+unsigned(i%(w-2*m)),h/2+m+1+unsigned(i/(w-2*m)),0x112233u);
                assert(!bottomScreenContent(data,w,h,pitch));
                const size_t last=threshold-1;
                put(m+unsigned(last%(w-2*m)),h/2+m+1+unsigned(last/(w-2*m)),0x112233u);
                assert(bottomScreenContent(data,w,h,pitch));
                // A corrupted reference pixel alone is not substantial content.
                for(unsigned y=h/2+m;y<h-m;++y)
                    for(unsigned x=m;x<w-m;++x)put(x,y,0x112233u);
                put(m,h/2+m,0x654321u);
                assert(!bottomScreenContent(data,w,h,pitch));
                // A rare first pixel must not hide an otherwise valid image.
                // Pairing two different minority colors can undercount the
                // evidence: verify the exact threshold against the majority.
                auto putInterior=[&](size_t i,uint32_t color){
                    put(m+unsigned(i%(w-2*m)),h/2+m+unsigned(i/(w-2*m)),color);
                };
                for(size_t i=0;i<threshold-1;++i)
                    putInterior(i,i%2?0x765432u:0x654321u);
                assert(!bottomScreenContent(data,w,h,pitch));
                putInterior(threshold-1,0x765432u);
                assert(bottomScreenContent(data,w,h,pitch));
                // The same evidence at the end of the interior is equivalent.
                for(size_t i=0;i<threshold;++i)putInterior(i,0x112233u);
                const size_t interior=size_t(w-2*m)*(h/2-2*m);
                for(size_t i=0;i<threshold-1;++i)
                    putInterior(interior-1-i,0x654321u+uint32_t(i));
                assert(!bottomScreenContent(data,w,h,pitch));
                putInterior(interior-threshold,0x765432u);
                assert(bottomScreenContent(data,w,h,pitch));
                assert(!bottomScreenContent(nullptr,w,h,pitch));
                assert(!bottomScreenContent(data,w,h,pitch- padding-1));
                assert(!bottomScreenContent(data,w,h-1,pitch));
                assert(!bottomScreenContent(data,w,h,std::numeric_limits<size_t>::max()));
            }
    assert(!validGeometry(0,0,0));
    assert(!validGeometry(8193,384,65536));
    assert(!validGeometry(256,0,1024));
}
