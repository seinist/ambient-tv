#include "ambient_ds_display.h"
#include <cassert>
#include <cstdio>
#include <initializer_list>
using namespace ambient::melonds;
int main(){
    DisplayRegisters old{},next{};
    assert(!displayBoundary(old,next,true).render);
    next.a=1u<<18;assert(displayBoundary(old,next,false).render);
    next.capture=old.capture=1u<<29;
    assert(displayBoundary(old,next,true).capture);
    assert(!displayBoundary(old,next,false).capture);
    next.capture=old.capture=(1u<<29)|(1u<<25);
    assert(!displayBoundary(old,next,true).capture); // FIFO is not bank dependent
    old={};
    next=old;next.b=1u<<17;assert(!displayBoundary(old,next,true).render);
    next.b=1u<<16;assert(displayBoundary(old,next,true).render);
    next=old;next.capture=1u<<31;assert(!displayBoundary(old,next,true).render);
    next.capture=1;assert(displayBoundary(old,next,true).capture&&!displayBoundary(old,next,false).render);
    next=old;next.brightA=1;assert(displayBoundary(old,next,false).render);
    // Master power is a display boundary, independent of capture enable
    // and source selection. A previous chunk retains its original state.
    for(bool oldPower:{false,true})for(bool newPower:{false,true})
      for(bool capturing:{false,true})for(unsigned mode=0;mode<4;++mode){
        DisplayRegisters previous{mode<<16,0,1u<<29,0,0,oldPower};
        auto current=previous;current.screensEnabled=newPower;
        const auto boundary=displayBoundary(previous,current,capturing);
        assert(boundary.render==(oldPower!=newPower)&&!boundary.capture);
        assert(previous.screensEnabled==oldPower);
        current.capture^=1;
        const auto captureBoundary=displayBoundary(previous,current,capturing);
        assert(captureBoundary.render==(capturing||oldPower!=newPower));
        assert(captureBoundary.capture==capturing);
      }
    // Existing five-field GLES aggregate initializers remain valid.
    const DisplayRegisters legacy{0,0,0,0,0};
    assert(legacy.screensEnabled);
    // Frame-start allocation, dynamic destination changes and LCDC bank
    // mapping changes. Source/blend changes alone do not retire a capture.
    for(unsigned key=0;key<64;++key)for(unsigned nextKey=0;nextKey<64;++nextKey){
        const uint32_t capture=(nextKey<<16)|0xa4001f1fu;
        assert(captureDestinationKey(capture)==nextKey);
        for(unsigned mask=0;mask<16;++mask){
            assert(captureDestinationMapped(capture,true,mask)==bool(mask&(1u<<(nextKey&3))));
            assert(!captureDestinationMapped(capture,false,mask));
        }
        auto p=captureMappingTransition(0,false,key,true,capture);
        assert(!p.flush&&p.refresh==(key!=nextKey));
        p=captureMappingTransition(17,true,key,true,capture);
        assert(p.flush==(key!=nextKey)&&p.refresh==(key!=nextKey));
        p=captureMappingTransition(17,true,key,false,capture);
        assert(p.flush&&!p.refresh);
        p=captureMappingTransition(17,false,key,true,capture);
        assert(p.flush&&p.refresh);
        p=captureMappingTransition(17,false,key,false,capture);
        assert(!p.flush&&!p.refresh);
    }
    DsDisplayConfig config{};config.uScreenSwap[7]=1;
    for(unsigned mode=0;mode<4;++mode)for(int block=-1;block<16;++block){
        configureDisplay(config,{mode<<16,3u<<16,0,0x401f,0x8010},2,block);
        assert(config.uDispModeA==mode&&config.uDispModeB==1&&config.uScaleFactor==2);
        assert(config.uBrightModeA==1&&config.uBrightModeB==2&&config.uBrightFactorA==16&&config.uBrightFactorB==16);
        assert(config.uScreenSwap[7]==1);
        assert(config.uAuxLayer==(mode==2&&block>=0?unsigned(block)/4:mode>=2?mode-2:0));
        assert(config.uAuxColorFactor==(mode==2&&block>=0?63.75f:62.f));
    }
    unsigned inputCases=0;
    for(unsigned mode=0;mode<4;++mode)for(unsigned cap=0;cap<4;++cap)
      for(unsigned sel=0;sel<4;++sel)for(unsigned size=0;size<4;++size)
      for(unsigned evb:{0u,1u,16u,31u})for(bool enabled:{false,true})
      for(unsigned line=0;line<192;++line){
        DisplayRegisters r{(mode<<16)|(2u<<18),0,
            (cap<<29)|(sel<<24)|(3u<<26)|(size<<20)|(evb<<8),0,0};
        const auto p=displayLineInputs(r,line,enabled,0x1ff);
        constexpr unsigned heights[]{128,64,128,192};
        const bool active=enabled&&line<heights[size];
        const bool useB=active&&(cap==1||(cap>1&&evb!=0));
        assert(p.bank==2&&p.wordOffset==((line*256+(mode==2?0:49152))&65535));
        assert(p.vram==(mode==2||(useB&&!(sel&2))));
        assert(p.fifo==(mode==3||(useB&&(sel&2))));
        assert(p.captureA==(active&&cap!=1)&&p.captureX==((sel&1)?-1.f/256:0));
        ++inputCases;
      }
    std::printf("PASS %u display/capture auxiliary input admission cases\n",inputCases);
    // Compare the circular interval dependency test against explicit
    // source/destination word membership, including 128px packing,
    // wrapped captures and display reads wider than the capture itself.
    for(unsigned size=0;size<4;++size)for(unsigned dst=0;dst<4;++dst)
      for(unsigned src=0;src<4;++src)for(unsigned mode:{0u,2u}){
        DisplayRegisters r{mode<<16,0,(size<<20)|(dst<<18)|(src<<26)|(1u<<29),0,0};
        const unsigned width=size?256:128,height=size?size*64:128;
        for(unsigned line=0;line<192;++line)for(unsigned first:{0u,1u,31u,63u,127u,191u}){
            const auto input=displayLineInputs(r,line,true,0);
            bool expected=false;
            const unsigned last=line<height?line:height;
            for(unsigned x=0;x<(mode==2?256u:width);++x){
                const unsigned logical=(input.wordOffset+x+65536u-dst*16384u)&65535u;
                expected|=input.vram&&first<last&&logical>=first*width&&logical<last*width;
            }
            assert(captureReadDependsOnPendingRows(r,input,first,line,mode==2?256u:width)==expected);
            auto other=input;other.bank=1;
            assert(!captureReadDependsOnPendingRows(r,other,first,line,mode==2?256u:width));
        }
      }
    assert(!displayLineInputs({},192,true,0).vram);
    std::puts("PASS DS display register boundaries, brightness, capture source, FIFO and wrap");
}
