// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <array>
#include <bitset>
#include <cstddef>
#include <cstdint>
#include "ambient_ds_capture_pixels.h"

namespace ambient::melonds {

template<class Word>
bool dirtyLinear(const Word* words,unsigned bits,unsigned start,unsigned count) noexcept {
    if(!words||!count||start>=bits||count>bits-start)return false;
    while(count){
        const unsigned shift=start&63u;
        const unsigned n=count<64u-shift?count:64u-shift;
        const uint64_t mask=n==64?~uint64_t(0):((uint64_t(1)<<n)-1)<<shift;
        if(uint64_t(words[start>>6])&mask)return true;
        start+=n;count-=n;
    }
    return false;
}
template<class Word>
bool dirtyCircular(const Word* words,unsigned bits,unsigned start,unsigned count) noexcept {
    if(!bits||!count)return false;
    start%=bits;
    if(count>=bits)return dirtyLinear(words,bits,0,bits);
    const unsigned tail=count<bits-start?count:bits-start;
    return dirtyLinear(words,bits,start,tail)||dirtyLinear(words,bits,0,count-tail);
}
// Each 64-bit dirty word covers 32 rows of the 1024-byte VRAM texture.
template<class Word,class Emit>
bool dirtyVramRows(const Word* words,unsigned height,Emit&& emit) {
    if(!words||!height||height>512||height%32)return false;
    for(unsigned i=0;i<height/32;){
        if(!words[i]){++i;continue;}
        const unsigned first=i++;
        while(i<height/32&&words[i])++i;
        if(!emit(first*32,i*32))return false;
    }
    return true;
}
constexpr uint16_t dsR5G5B5A1(uint16_t word) noexcept {
    return uint16_t(((word&31u)<<11)|((word&0x3e0u)<<1)|((word&0x7c00u)>>9)|(word>>15));
}
constexpr uint16_t dsA1R5G5B5(uint16_t word) noexcept {
    return uint16_t((word&0x83e0u)|((word&31u)<<10)|((word&0x7c00u)>>10));
}
constexpr uint16_t dsExpand5(unsigned v) noexcept {
    return uint16_t((v<<11)|(v<<6)|(v<<1)|(v>>4));
}
enum class DsPalettePacking { R5G5B5A1, A1R5G5B5, RGBA16 };
template<DsPalettePacking Format>
inline void packDsPalette(const uint16_t* src,uint16_t* dst,size_t count) noexcept {
    for(size_t i=0;i<count;++i){
        const auto w=src[i];
        if constexpr(Format==DsPalettePacking::R5G5B5A1)dst[i]=dsR5G5B5A1(w);
        else if constexpr(Format==DsPalettePacking::A1R5G5B5)dst[i]=dsA1R5G5B5(w);
        else{
            dst[i*4]=dsExpand5(w&31u);
            dst[i*4+1]=dsExpand5((w>>5)&31u);
            dst[i*4+2]=dsExpand5((w>>10)&31u);
            dst[i*4+3]=(w&0x8000u)?65535:0;
        }
    }
}
inline void packDsPalette(const uint16_t* src,uint16_t* dst,size_t count,DsPalettePacking format) noexcept {
    switch(format){
    case DsPalettePacking::R5G5B5A1:packDsPalette<DsPalettePacking::R5G5B5A1>(src,dst,count);break;
    case DsPalettePacking::A1R5G5B5:packDsPalette<DsPalettePacking::A1R5G5B5>(src,dst,count);break;
    case DsPalettePacking::RGBA16:packDsPalette<DsPalettePacking::RGBA16>(src,dst,count);break;
    }
}
inline std::array<int8_t,256*16> dsMosaicTable() noexcept {
    std::array<int8_t,256*16> out{};
    for(unsigned m=0;m<16;++m)for(unsigned x=0;x<256;++x)
        out[m*256+x]=int8_t(x%(m+1));
    return out;
}

struct VramSyncSpan {
    unsigned first=0,last=0,wordOffset=0,dirtyFirst=0,dirtyCount=0;
};
struct VramSyncPlan {
    unsigned width=0,layer=0,count=0;
    std::array<VramSyncSpan,2> spans{};
};
// len==0 identifies one 128x128 capture; otherwise 1..4 physical
// 32KiB blocks from the 256x256 capture ring. Dirty bits are 512 bytes.
inline bool planVramSync(unsigned bank,unsigned start,unsigned len,VramSyncPlan& plan) noexcept {
    plan={};
    if(bank>=4||start>=4||len>4)return false;
    if(!len){
        plan.width=128;plan.layer=bank*4+start;plan.count=1;
        plan.spans[0]={0,128,start*16384,start*64,64};
        return true;
    }
    plan.width=256;plan.layer=bank;
    unsigned pos=start,remaining=len;
    while(remaining){
        const unsigned n=remaining<4-pos?remaining:4-pos;
        plan.spans[plan.count++]={pos*64,(pos+n)*64,pos*16384,pos*64,n*64};
        remaining-=n;pos=0;
    }
    return true;
}
inline size_t vramSyncBytes(const VramSyncPlan& plan) noexcept {
    if((plan.width!=128&&plan.width!=256)||!plan.count||plan.count>2)return 0;
    size_t bytes=0;
    for(unsigned i=0;i<plan.count;++i){
        const auto s=plan.spans[i];
        if(s.first>=s.last||s.last>plan.width)return 0;
        bytes+=size_t(s.last-s.first)*plan.width*4;
    }
    return bytes;
}
// Apply only after the GPU fence and noncoherent memory invalidation.
// All bounds are checked before modifying VRAM or its dirty bits.
template<class Dirty>
bool applyVramSync(unsigned bank,unsigned start,unsigned len,const uint8_t* rgba,
                   size_t rgbaBytes,uint8_t* vram,size_t vramBytes,Dirty&& markDirty) {
    VramSyncPlan plan;
    if(!planVramSync(bank,start,len,plan)||!rgba||!vram||rgbaBytes<vramSyncBytes(plan)||
       vramBytes<128*1024)return false;
    size_t cursor=0;
    for(unsigned i=0;i<plan.count;++i){
        const auto span=plan.spans[i];
        const size_t count=size_t(span.last-span.first)*plan.width;
        packCapturePixels<false>(rgba+cursor,vram+size_t(span.wordOffset)*2,count);
        cursor+=count*4;
        markDirty(span.dirtyFirst,span.dirtyCount);
    }
    return true;
}
// A CPU write invalidates one capture identity, not every capture in
// the frame. Track bank, start block and size independently of blend mode.
class CpuBackedCaptures {
public:
    bool mark(unsigned bank,unsigned start,unsigned size) noexcept {
        if(bank>=4||start>=4||size>=4)return false;
        keys_.set(bank|(start<<2)|(size<<4));return true;
    }
    bool contains(uint32_t capture) const noexcept{return keys_.test((capture>>16)&63u);}
    void clear(unsigned bank,unsigned start,unsigned size) noexcept {
        if(bank<4&&start<4&&size<4)keys_.reset(bank|(start<<2)|(size<<4));
    }
    void reset() noexcept{keys_.reset();}
private:
    std::bitset<64> keys_{};
};

// Track logical rows that actually exist in each high-resolution capture.
class CaptureCoverage {
public:
    using Rows=std::bitset<192>;
    static constexpr unsigned height(unsigned size) noexcept {
        return size==0?128u:size<=3?size*64u:0u;
    }
    bool allocate(unsigned bank,unsigned start,unsigned size,bool preserve) noexcept {
        if(bank>=4||start>=4||!height(size))return false;
        auto& e=entries_[bank][start];
        if(!preserve||e.size!=size){e.rows.reset();e.dirty.reset();}
        e.size=size;return true;
    }
    bool record(unsigned bank,unsigned start,unsigned size,unsigned first,unsigned last) noexcept {
        if(bank>=4||start>=4||first>=last||last>height(size))return false;
        auto& e=entries_[bank][start];
        if(e.size!=size)return false;
        for(unsigned row=first;row<last;++row){e.rows.set(row);e.dirty.set(row);}
        return true;
    }
    const Rows* rows(unsigned bank,unsigned start,unsigned size) const noexcept {
        if(bank>=4||start>=4||!height(size)||entries_[bank][start].size!=size)return nullptr;
        return &entries_[bank][start].rows;
    }
    // A VRAM display/source-B scanline is 256 pixels wide. A
    // 128px capture, even if it owns this block, has a different
    // GPU image layout and must be synchronized through raw VRAM.
    bool hasLargeRow(unsigned bank,unsigned start,unsigned wordOffset) const noexcept {
        if(bank>=4||start>=4||wordOffset>=65536||wordOffset%256)return false;
        const auto& e=entries_[bank][start];
        if(!e.size||e.size>=4)return false;
        const unsigned logical=(wordOffset/256+256-start*64)%256;
        return logical<height(e.size)&&e.rows.test(logical);
    }
    // Require the precise live capture size as well as a valid row.
    // The owner index alone is insufficient after a size-changing remap.
    bool hasLargeRow(unsigned bank,unsigned start,unsigned size,unsigned wordOffset) const noexcept {
        return size>0&&size<4&&rows(bank,start,size)&&hasLargeRow(bank,start,wordOffset);
    }
    // Valid rows remain available to GPU sampling after CPU synchronization.
    // Only rows modified since the last successful readback need DMA.
    const Rows* dirtyRows(unsigned bank,unsigned start,unsigned size) const noexcept {
        return rows(bank,start,size)?&entries_[bank][start].dirty:nullptr;
    }
    bool pending(unsigned bank,unsigned start,unsigned size) const noexcept {
        const auto* dirty=dirtyRows(bank,start,size);
        return dirty&&dirty->any();
    }
    bool fullyCovered(unsigned bank,unsigned start,unsigned size) const noexcept {
        const auto* valid=rows(bank,start,size);
        return valid&&valid->count()==height(size);
    }
    bool anyPending() const noexcept {
        for(const auto& bank:entries_)for(const auto& entry:bank)
            if(entry.dirty.any())return true;
        return false;
    }
    void synchronized(unsigned bank,unsigned start,unsigned size) noexcept {
        if(rows(bank,start,size))entries_[bank][start].dirty.reset();
    }
    void invalidate(unsigned bank,unsigned start,unsigned size) noexcept {
        if(rows(bank,start,size))entries_[bank][start]={};
    }
    void reset() noexcept{entries_={};}
private:
    struct Entry { unsigned size=4; Rows rows{},dirty{}; };
    std::array<std::array<Entry,4>,4> entries_{};
};

// Capture flags carry the exact physical owner, size and occupied length.
// Reject stale or inconsistent metadata before constructing a GPU readback.
constexpr bool captureFlagsMatch(unsigned flags,unsigned bank,unsigned start,unsigned size) noexcept {
    return bank<4&&start<4&&size<4&&(flags&0x8000u)&&
        (flags&15u)==(bank*4+start)&&((flags>>6)&3u)==size&&
        ((flags>>4)&3u)==(size?size:1u);
}

// Resolve one physical 256-word row only if its current flags and
// coverage agree. Return -1 for a native VRAM snapshot otherwise.
inline int resolveLargeCaptureRow(const CaptureCoverage& coverage,unsigned bank,
                                  unsigned flags,unsigned wordOffset) noexcept {
    if(bank>=4||wordOffset>=65536||wordOffset%256)return -1;
    const unsigned start=flags&3u,size=(flags>>6)&3u,block=wordOffset/16384;
    if(!size||!captureFlagsMatch(flags,bank,start,size)||
       ((block+4-start)&3u)>=size)return -1;
    return coverage.hasLargeRow(bank,start,size,wordOffset)?int(bank*4+start):-1;
}

// Raw display/source-B snapshots are aligned 256-word physical rows.
// A 128px capture packs two logical rows into one such row. Dirty data
// elsewhere in the owner must not force a readback for an untouched row.
// Unknown/inconsistent metadata is conservative: use the normal callback.
inline bool captureRawRowNeedsSync(const CaptureCoverage& coverage,unsigned bank,
                                   unsigned flags,unsigned wordOffset) noexcept {
    if(!(flags&0x8000u))return false;
    if(bank>=4||wordOffset>=65536||wordOffset%256)return true;
    const unsigned start=flags&3u,size=(flags>>6)&3u,block=wordOffset/16384;
    if(!captureFlagsMatch(flags,bank,start,size)||
       ((block+4-start)&3u)>=(size?size:1u))return true;
    const auto* dirty=coverage.dirtyRows(bank,start,size);
    if(!dirty)return true;
    const unsigned width=size?256u:128u;
    const unsigned first=((wordOffset+65536-start*16384)&65535u)/width;
    for(unsigned row=first;row<first+256/width&&row<CaptureCoverage::height(size);++row)
        if(dirty->test(row))return true;
    return false;
}

// A readback of one physical VRAM bank can contain up to four owners.
// Keep their full-layout offsets disjoint even for sparse row transfers.
struct CaptureReadbackBatch {
    struct Request {
        unsigned bank=0,start=0,size=0;
        size_t offset=0,bytes=0;
        CaptureCoverage::Rows rows{};
    };
    static constexpr size_t capacity=256*256*4;
    std::array<Request,4> requests{};
    unsigned count=0;
    size_t bytes=0;
    unsigned bank=4,occupied=0;
    bool append(unsigned b,unsigned start,unsigned size,const CaptureCoverage& coverage) noexcept {
        if(b>=4||start>=4||size>=4||(bank!=4&&bank!=b))return false;
        const auto* rows=coverage.dirtyRows(b,start,size);
        if(!rows||rows->none())return true;
        VramSyncPlan plan;
        if(!planVramSync(b,start,size,plan))return false;
        const size_t n=vramSyncBytes(plan);
        unsigned mask=0;
        for(unsigned i=0;i<(size?size:1u);++i)mask|=1u<<((start+i)&3u);
        if(!n||count>=requests.size()||(occupied&mask)||n>capacity-bytes)return false;
        requests[count++]={b,start,size,bytes,n,*rows};
        bytes+=n;occupied|=mask;bank=b;
        return true;
    }
};

// Batch adjacent dirty rows while retaining individual sparse updates.
template<size_t N,class Emit>
bool visitDirtyRows(const std::bitset<N>& rows,Emit&& emit) {
    for(unsigned row=0;row<N;){
        if(!rows.test(row)){++row;continue;}
        const unsigned first=row++;
        while(row<N&&rows.test(row))++row;
        if(!emit(first,row))return false;
    }
    return true;
}

// Selected rows keep their offsets in the original full-block readback
// layout. No transfer or fragment processing is needed for other rows.
template<class Emit>
bool visitVramSyncRuns(unsigned bank,unsigned start,unsigned size,const CaptureCoverage::Rows* selected,
                       Emit&& emit) {
    VramSyncPlan plan;
    if(!planVramSync(bank,start,size,plan)||(selected&&!CaptureCoverage::height(size)))return false;
    size_t cursor=0;
    for(unsigned i=0;i<plan.count;++i){
        const auto span=plan.spans[i];
        auto active=[&](unsigned row){
            if(!selected)return true;
            const unsigned logical=size?(row+256-start*64)%256:row;
            return logical<CaptureCoverage::height(size)&&selected->test(logical);
        };
        for(unsigned row=span.first;row<span.last;){
            if(!active(row)){++row;continue;}
            const unsigned first=row++;
            while(row<span.last&&active(row))++row;
            const size_t offset=cursor+size_t(first-span.first)*plan.width*4;
            if(!emit(first,row,offset))return false;
        }
        cursor+=size_t(span.last-span.first)*plan.width*4;
    }
    return true;
}

// Preserve CPU VRAM for rows never written by the current/retained capture.
// Readback follows the complete physical block layout, including wraparound.
template<class Dirty>
bool applyVramSyncSelected(unsigned bank,unsigned start,unsigned size,const CaptureCoverage::Rows& rows,
                           const uint8_t* rgba,size_t rgbaBytes,uint8_t* vram,size_t vramBytes,
                           Dirty&& markDirty,bool rawNative=false) {
    VramSyncPlan plan;
    if(!CaptureCoverage::height(size)||!planVramSync(bank,start,size,plan)||!rgba||!vram||
       rgbaBytes<vramSyncBytes(plan)||vramBytes<128*1024)return false;
    std::bitset<256> dirty;
    // Use the exact same physical runs as the GPU transfer. Convert a
    // contiguous run in one call, while retaining ascending dirty-bit
    // notification order even when the capture wraps across the bank.
    if(!visitVramSyncRuns(bank,start,size,&rows,[&](unsigned first,unsigned last,size_t offset){
        const size_t wordOffset=size?size_t(first)*256:size_t(start)*16384+size_t(first)*128;
        const size_t count=size_t(last-first)*plan.width;
        packCapturePixels(rgba+offset,vram+wordOffset*2,count,rawNative);
        for(size_t bit=wordOffset/256;bit<=(wordOffset+count-1)/256;++bit)
            dirty.set(bit);
        return true;
    }))return false;
    for(unsigned i=0;i<256;){
        if(!dirty.test(i)){++i;continue;}
        const unsigned first=i++;
        while(i<256&&dirty.test(i))++i;
        markDirty(first,i-first);
    }
    return true;
}
} // namespace ambient::melonds
