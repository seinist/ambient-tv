// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from GPU_OpenGL.cpp, Copyright 2016-2026 melonDS team.
#pragma once
#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <iterator>
namespace ambient::melonds {

struct alignas(16) DsCaptureConfig {
    float uInvCaptureSize[2]{};
    uint32_t uSrcALayer=0,uSrcBLayer=0,uSrcBOffset=0,uDstMode=0,uBlendFactors[2]{};
    float uSrcAOffset[192]{};
    float uSrcBColorFactor=0;
    uint32_t pad[3]{};
};
static_assert(sizeof(DsCaptureConfig)==816&&offsetof(DsCaptureConfig,uSrcAOffset)==32&&
              offsetof(DsCaptureConfig,uSrcBColorFactor)==800);

struct CaptureSpan { int first=0,last=0,source=0; };
struct CaptureSpans { std::array<CaptureSpan,2> spans{}; unsigned count=0; };

// Split a half-open logical interval into physical ring-buffer rows,
// preserving source scanline offsets even if the whole chunk has wrapped.
inline CaptureSpans captureSpans(int start,int end,int offset,int height) noexcept {
    CaptureSpans out;
    if(height<=0||start<0||end<=start||end-start>height||offset<0||
       offset>=height||end>192)return out;
    int dst=(offset+start)%height;
    int firstCount=std::min(end-start,height-dst);
    out.spans[out.count++]={dst,dst+firstCount,start};
    if(firstCount<end-start)out.spans[out.count++]={0,end-start-firstCount,start+firstCount};
    return out;
}

struct DsCapturePlan {
    uint32_t srcA=0,srcB=0,srcBank=0,srcOffset=0,dstBank=0,dstOffset=0,size=0,mode=0,eva=0,evb=0;
    int width=0,height=0,bufferHeight=0,first=0,last=0;
    bool useB=false,highresB=false,scratchB=false;
    uint32_t sourceLayer=0,destinationLayer=0;
    CaptureSpans destination{},scratch{};
    std::array<uint16_t,48> vertices{};
    unsigned vertexCount=0;
    template<class Config>
    void configure(Config& cfg) const noexcept {
        cfg.uInvCaptureSize[0]=1.f/float(width);cfg.uInvCaptureSize[1]=1.f/float(height);
        cfg.uSrcALayer=srcA;cfg.uSrcBLayer=sourceLayer;
        cfg.uSrcBOffset=srcB?0:64*srcOffset;
        cfg.uDstMode=mode;cfg.uBlendFactors[0]=eva;cfg.uBlendFactors[1]=evb;
        cfg.uSrcBColorFactor=highresB?255.f:248.f;
    }
};

inline bool planCapture(uint32_t display,uint32_t cap,int start,int end,bool highresAvailable,
                        DsCapturePlan& p) noexcept {
    p={};
    if(start<0||end>192||start>=end)return false;
    p.srcA=(cap>>24)&1u;p.srcB=(cap>>25)&1u;
    p.srcBank=(display>>18)&3u;p.srcOffset=((display>>16)&3u)==2?0:(cap>>26)&3u;
    p.dstBank=(cap>>16)&3u;p.dstOffset=(cap>>18)&3u;p.size=(cap>>20)&3u;
    p.mode=(cap>>29)&3u;p.eva=std::min(cap&31u,16u);p.evb=std::min((cap>>8)&31u,16u);
    p.width=p.size?256:128;p.height=p.size?64*int(p.size):128;p.bufferHeight=p.size?256:128;
    p.first=start;p.last=std::min(end,p.height);
    if(p.first>=p.last)return false;
    p.useB=p.mode==1||(p.mode>=2&&p.evb>0);
    // FIFO is always the auxiliary input, never a high-resolution VRAM bank.
    p.highresB=p.useB&&!p.srcB&&highresAvailable;
    p.scratchB=p.highresB&&p.srcBank==p.dstBank;
    p.sourceLayer=p.highresB?(p.scratchB?0:p.srcBank):p.srcB;
    p.destinationLayer=p.size?p.dstBank:(p.dstBank<<2)|p.dstOffset;
    p.destination=captureSpans(p.first,p.last,p.size?int(p.dstOffset)*64:0,p.bufferHeight);
    if(p.scratchB)p.scratch=captureSpans(p.first,p.last,int(p.srcOffset)*64,256);
    for(unsigned i=0;i<p.destination.count;++i){
        const auto s=p.destination.spans[i];
        const uint16_t x=uint16_t(p.width),y0=uint16_t(s.first),y1=uint16_t(s.last),
                       t0=uint16_t(s.source),t1=uint16_t(s.source+s.last-s.first);
        const uint16_t quad[]{0,y1,0,t1,x,y0,x,t0,x,y1,x,t1,0,y1,0,t1,0,y0,0,t0,x,y0,x,t0};
        std::copy(std::begin(quad),std::end(quad),p.vertices.begin()+p.vertexCount*4);
        p.vertexCount+=6;
    }
    return p.vertexCount!=0;
}
} // namespace ambient::melonds
