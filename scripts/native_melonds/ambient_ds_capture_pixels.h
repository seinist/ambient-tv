// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <stddef.h>
#include <stdint.h>
#if (defined(__ARM_NEON) || defined(__ARM_NEON__)) && defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
#include <arm_neon.h>
#define AMBIENT_DS_CAPTURE_NEON 1
#endif

namespace ambient::melonds {
constexpr uint16_t dsRgba8To5551(uint8_t r,uint8_t g,uint8_t b,uint8_t a) noexcept {
    return uint16_t((unsigned(r)*31+127)/255|(((unsigned(g)*31+127)/255)<<5)|
        (((unsigned(b)*31+127)/255)<<10)|(a>=128?0x8000:0));
}
// CaptureDownscaleFS truncates RGB to five bits and treats any
// nonzero alpha as opaque. A native-size raw transfer can do exactly
// that on the CPU, avoiding the separate GPU downscale render pass.
constexpr uint16_t dsRawCaptureTo5551(uint8_t r,uint8_t g,uint8_t b,uint8_t a) noexcept {
    return uint16_t((r>>3)|((g>>3)<<5)|((b>>3)<<10)|(a?0x8000:0));
}

#ifdef AMBIENT_DS_CAPTURE_NEON
// Exact division by 255 for the entire 8-bit channel domain. The largest
// intermediate is 255*31+127, well below a 16-bit overflow.
inline uint16x8_t dsRoundCaptureChannel(uint8x8_t channel) noexcept {
    const auto n=vaddq_u16(vmull_u8(channel,vdup_n_u8(31)),vdupq_n_u16(127));
    return vshrq_n_u16(vaddq_u16(vaddq_u16(n,vdupq_n_u16(1)),vshrq_n_u16(n,8)),8);
}
template<bool Raw>
inline uint16x8_t dsPackCapture8(uint8x8_t r,uint8x8_t g,uint8x8_t b,uint8x8_t a) noexcept {
    uint16x8_t rr,gg,bb,aa;
    if constexpr(Raw){
        rr=vshrq_n_u16(vmovl_u8(r),3);
        gg=vshrq_n_u16(vmovl_u8(g),3);
        bb=vshrq_n_u16(vmovl_u8(b),3);
        aa=vmovl_u8(vcgt_u8(a,vdup_n_u8(0)));
    }else{
        rr=dsRoundCaptureChannel(r);
        gg=dsRoundCaptureChannel(g);
        bb=dsRoundCaptureChannel(b);
        aa=vmovl_u8(vcge_u8(a,vdup_n_u8(128)));
    }
    const auto alpha=vshlq_n_u16(vshrq_n_u16(aa,7),15);
    return vorrq_u16(vorrq_u16(rr,vshlq_n_u16(gg,5)),vorrq_u16(vshlq_n_u16(bb,10),alpha));
}
#endif

// Source and destination are disjoint, tightly packed byte arrays.
// Use byte stores on NEON as well, so no alignment or uint16_t aliasing
// requirement is introduced for emulated VRAM.
template<bool Raw>
inline void packCapturePixels(const uint8_t* src,uint8_t* dst,size_t count) noexcept {
#ifdef AMBIENT_DS_CAPTURE_NEON
    while(count>=16){
        const auto rgba=vld4q_u8(src);
        const auto lo=dsPackCapture8<Raw>(vget_low_u8(rgba.val[0]),vget_low_u8(rgba.val[1]),
                                        vget_low_u8(rgba.val[2]),vget_low_u8(rgba.val[3]));
        const auto hi=dsPackCapture8<Raw>(vget_high_u8(rgba.val[0]),vget_high_u8(rgba.val[1]),
                                        vget_high_u8(rgba.val[2]),vget_high_u8(rgba.val[3]));
        vst1q_u8(dst,vreinterpretq_u8_u16(lo));
        vst1q_u8(dst+16,vreinterpretq_u8_u16(hi));
        src+=64;dst+=32;count-=16;
    }
#endif
    while(count--){
        const auto word=Raw?dsRawCaptureTo5551(src[0],src[1],src[2],src[3]):
                            dsRgba8To5551(src[0],src[1],src[2],src[3]);
        dst[0]=uint8_t(word);dst[1]=uint8_t(word>>8);
        src+=4;dst+=2;
    }
}
inline void packCapturePixels(const uint8_t* src,uint8_t* dst,size_t count,bool rawNative) noexcept {
    if(rawNative)packCapturePixels<true>(src,dst,count);
    else packCapturePixels<false>(src,dst,count);
}
} // namespace ambient::melonds

#ifdef AMBIENT_DS_CAPTURE_NEON
#undef AMBIENT_DS_CAPTURE_NEON
#endif
