// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <stddef.h>
#include <stdint.h>
#if (defined(__ARM_NEON) || defined(__ARM_NEON__)) && defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
#include <arm_neon.h>
#define AMBIENT_DS_CLEAR_BITMAP_NEON 1
#endif

namespace ambient::melonds {

constexpr uint32_t clearBitmapColor(uint16_t word) noexcept {
    uint32_t r=(word<<1)&62u,g=(word>>4)&62u,b=(word>>9)&62u;
    if(r)++r;
    if(g)++g;
    if(b)++b;
    return r|(g<<8)|(b<<16)|((word&0x8000u)?0x1f000000u:0u);
}
constexpr uint32_t clearBitmapDepth(uint16_t word) noexcept {
    return ((uint32_t(word)&0x7fffu)*0x200u+0x1ffu)|((uint32_t(word)&0x8000u)<<9);
}

#ifdef AMBIENT_DS_CLEAR_BITMAP_NEON
template<bool Depth>
inline uint32x4_t convertClearBitmap4(uint16x4_t src) noexcept {
    const auto word=vmovl_u16(src);
    if constexpr(Depth){
        return vorrq_u32(vshlq_n_u32(word,9),vdupq_n_u32(0x1ff));
    }else{
        const auto mask=vdupq_n_u32(62);
        const auto one=vdupq_n_u32(1);
        auto r=vandq_u32(vshlq_n_u32(word,1),mask);
        auto g=vandq_u32(vshrq_n_u32(word,4),mask);
        auto b=vandq_u32(vshrq_n_u32(word,9),mask);
        r=vorrq_u32(r,vminq_u32(r,one));
        g=vorrq_u32(g,vminq_u32(g,one));
        b=vorrq_u32(b,vminq_u32(b,one));
        const auto alpha=vmulq_n_u32(vshrq_n_u32(word,15),0x1f000000u);
        return vorrq_u32(vorrq_u32(r,vshlq_n_u32(g,8)),vorrq_u32(vshlq_n_u32(b,16),alpha));
    }
}
#endif

// The VRAM address need not be uint16_t-aligned. Read its little-endian
// bytes explicitly; the destination is a disjoint uint32_t upload array.
template<bool Depth>
inline void convertClearBitmap(const uint8_t* src,uint32_t* dst,size_t count) noexcept {
#ifdef AMBIENT_DS_CLEAR_BITMAP_NEON
    while(count>=8){
        const auto bytes=vld2_u8(src);
        const auto words=vorrq_u16(vmovl_u8(bytes.val[0]),vshlq_n_u16(vmovl_u8(bytes.val[1]),8));
        vst1q_u32(dst,convertClearBitmap4<Depth>(vget_low_u16(words)));
        vst1q_u32(dst+4,convertClearBitmap4<Depth>(vget_high_u16(words)));
        src+=16;dst+=8;count-=8;
    }
#endif
    while(count--){
        const auto word=uint16_t(uint16_t(src[0])|(uint16_t(src[1])<<8));
        *dst++=Depth?clearBitmapDepth(word):clearBitmapColor(word);
        src+=2;
    }
}
inline void convertClearBitmap(const uint8_t* src,uint32_t* dst,size_t count,bool depth) noexcept {
    if(depth)convertClearBitmap<true>(src,dst,count);
    else convertClearBitmap<false>(src,dst,count);
}

} // namespace ambient::melonds

#ifdef AMBIENT_DS_CLEAR_BITMAP_NEON
#undef AMBIENT_DS_CLEAR_BITMAP_NEON
#endif
