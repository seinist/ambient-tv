// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>
namespace ambient::melonds {
// The GLES candidate uses the upstream owner-only ABI and has no native
// capture coverage ledger. Keep its established selection semantics
// separate from native Vulkan's strict full-metadata contract.
inline int selectLegacyCaptureRange(const int* info,unsigned mask,unsigned blockShift,
                                    uint32_t address,uint32_t bytes) noexcept {
    if(!info||!bytes||mask>31||(mask&(mask+1))||(blockShift!=14&&blockShift!=15))return -1;
    const uint64_t first=address>>blockShift,last=(uint64_t(address)+bytes-1)>>blockShift;
    // The final valid owner wins. Walk backwards through at most one
    // ring revolution: all earlier blocks repeat these same entries.
    const uint64_t span=last-first+1;
    const unsigned limit=span>mask?mask+1:unsigned(span);
    for(unsigned i=0;i<limit;++i){
        const int block=info[(last-i)&mask];
        if(block>=0&&block<16)return block;
    }
    return -1;
}
// The native engine exposes the original capture flags, not only the owner.
// A direct GPU sample is legal only for one contiguous, width-compatible
// owner. Otherwise consumers use the already synchronized native VRAM.
inline int selectCaptureRange(const int* info,unsigned mask,unsigned blockShift,
                              uint32_t address,uint32_t bytes,unsigned width,bool rowAligned=true) noexcept {
    if(!info||!bytes||bytes%2||(width!=128&&width!=256)||(blockShift!=14&&blockShift!=15)||
       mask>31||(mask&(mask+1))||address%2||(rowAligned&&address%(width*2)))return -1;
    const uint64_t end=uint64_t(address)+bytes;
    const uint64_t first=address>>blockShift,last=(end-1)>>blockShift;
    if(last-first>mask)return -1;
    const int flags=info[first&mask];
    if(flags<0||!(flags&0x8000))return -1;
    const unsigned size=(unsigned(flags)>>6)&3u,owner=unsigned(flags)&15u;
    if(((unsigned(flags)>>4)&3u)!=(size?size:1u))return -1;
    if((size==0)!=(width==128))return -1;
    // Physical block offsets are derived from the logical mapping's low
    // bits (the DS maps entire 128KiB capture banks at aligned addresses).
    const unsigned start=(owner&3u)*32768u;
    const unsigned logical=(address+131072u-start)&131071u;
    const unsigned capacity=(size?size:1u)*32768u;
    if(logical>=capacity||bytes>capacity-logical)return -1;
    for(uint64_t b=first;b<=last;++b){
        const int other=info[b&mask];
        if(other<0||!(other&0x8000)||(unsigned(other)&0xffu)!=(unsigned(flags)&0xffu))return -1;
    }
    return int(owner);
}
// The sprite shader derives X and Y from the byte address separately.
// Horizontal wrap has no carry into the next row in that shader, so
// crossing a row edge must use ordinary VRAM address arithmetic instead.
inline int selectCaptureSprite(const int* info,unsigned mask,uint32_t address,
                               unsigned stridePixels,unsigned width,unsigned height) noexcept {
    if((stridePixels!=128&&stridePixels!=256)||!width||!height||height>192||
       address%2||width>stridePixels||address/2%stridePixels>stridePixels-width)return -1;
    return selectCaptureRange(info,mask,14,address,
        (height-1)*stridePixels*2+width*2,stridePixels,false);
}
} // namespace ambient::melonds
