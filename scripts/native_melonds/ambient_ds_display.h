// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from GPU_OpenGL.cpp, Copyright 2016-2026 melonDS team.
#pragma once
#include <cstdint>
#include <cstddef>
namespace ambient::melonds {
struct alignas(16) DsDisplayConfig {
    uint32_t uScreenSwap[192]{};
    uint32_t uScaleFactor=1,uAuxLayer=0,uDispModeA=0,uDispModeB=0;
    uint32_t uBrightModeA=0,uBrightModeB=0,uBrightFactorA=0,uBrightFactorB=0;
    float uAuxColorFactor=62.f;
    uint32_t pad[3]{};
};
static_assert(sizeof(DsDisplayConfig)==816&&offsetof(DsDisplayConfig,uScaleFactor)==768&&
              offsetof(DsDisplayConfig,uAuxColorFactor)==800);
struct DisplayRegisters {
    uint32_t a=0,b=0,capture=0;
    uint16_t brightA=0,brightB=0;
    // Defaults preserve the legacy GLES aggregate initializers. Native
    // Vulkan latches the actual master screen-enable bit per scanline.
    bool screensEnabled=true;
};
struct DisplayBoundary { bool render=false,capture=false; };
// Capture destination identity excludes source, blend and enable bits.
constexpr unsigned captureDestinationKey(uint32_t capture) noexcept { return (capture>>16)&63u; }
constexpr bool captureDestinationMapped(uint32_t capture,bool enabled,unsigned lcdcMask) noexcept {
    return enabled&&(lcdcMask&(1u<<((capture>>16)&3u)));
}
struct CaptureMappingTransition { bool flush=false,refresh=false; };
constexpr CaptureMappingTransition captureMappingTransition(unsigned line,bool previousMapped,
    unsigned allocatedKey,bool nextMapped,uint32_t nextCapture) noexcept {
    const bool refresh=nextMapped&&(allocatedKey!=captureDestinationKey(nextCapture)||(line&&!previousMapped));
    return {line!=0&&(previousMapped!=nextMapped||refresh),refresh};
}
constexpr DisplayBoundary displayBoundary(DisplayRegisters old,DisplayRegisters next,bool captureEnabled) noexcept {
    // Display mode selects the source-B VRAM offset; display bank
    // changes select its physical bank even with unchanged CaptureCnt.
    const bool cap=captureEnabled&&(((old.capture^next.capture)&0x7fffffffu)||
        (((old.a^next.a)&0xf0000u)&&((next.capture>>29)&3u)&&!(next.capture&(1u<<25))));
    return {cap||bool((old.a^next.a)&0xf0000u)||bool((old.b^next.b)&0x10000u)||
            old.brightA!=next.brightA||old.brightB!=next.brightB||
            old.screensEnabled!=next.screensEnabled,cap};
}
struct DisplayAux { bool highres=false; unsigned layer=0; float factor=62.f; };
constexpr DisplayAux displayAux(uint32_t a,int captureBlock) noexcept {
    const unsigned mode=(a>>16)&3u;
    return mode==2&&captureBlock>=0&&captureBlock<16?
        DisplayAux{true,unsigned(captureBlock)>>2,63.75f}:
        DisplayAux{false,mode>=2?mode-2:0,62.f};
}
template<class Config>
void configureDisplay(Config& config,DisplayRegisters r,unsigned scale,int captureBlock) noexcept {
    config.uScaleFactor=scale;
    config.uDispModeA=(r.a>>16)&3u;config.uDispModeB=(r.b>>16)&1u;
    config.uBrightModeA=(r.brightA>>14)&3u;config.uBrightModeB=(r.brightB>>14)&3u;
    const unsigned a=r.brightA&31u,b=r.brightB&31u;
    config.uBrightFactorA=a>16?16:a;config.uBrightFactorB=b>16?16:b;
    const auto aux=displayAux(r.a,captureBlock);
    config.uAuxLayer=aux.layer;config.uAuxColorFactor=aux.factor;
}
struct DisplayLineInputs {
    bool vram=false,fifo=false,captureA=false;
    unsigned bank=0,wordOffset=0;
    float captureX=0;
};
constexpr DisplayLineInputs displayLineInputs(DisplayRegisters r,unsigned line,bool captureEnabled,int renderX) noexcept {
    if(line>=192)return {};
    const auto mode=(r.a>>16)&3u,sel=(r.capture>>29)&3u;
    const bool srcA=(r.capture&(1u<<24))!=0,srcB=(r.capture&(1u<<25))!=0;
    // Match the actual capture raster plan: small captures end before
    // VBlank, and blend modes with EVB=0 cannot use source B. Avoid
    // snapshotting or synchronizing those unused auxiliary rows.
    const unsigned size=(r.capture>>20)&3u;
    const bool capturing=captureEnabled&&line<(size?size*64u:128u);
    const bool b=capturing&&(sel==1||(sel>=2&&((r.capture>>8)&31u)));
    const unsigned raw=unsigned(renderX)&511u;
    const int x=int(raw)-((raw&256u)?512:0);
    return {mode==2||(b&&!srcB),mode==3||(b&&srcB),capturing&&sel!=1,
        (r.a>>18)&3u,(line*256u+(mode==2?0u:((r.capture>>26)&3u)*16384u))&65535u,
        srcA?float(x)/256.f:0.f};
}
// A capture may read VRAM written by an earlier scanline of itself.
// The destination is a contiguous circular word interval, even for
// 128px captures. Source rows are always aligned to 256 words.
// A same-row read/write does not require splitting: the shader snapshots
// its input before the destination render pass.
constexpr bool captureReadDependsOnPendingRows(DisplayRegisters r,DisplayLineInputs input,
    unsigned first,unsigned line,unsigned sourceWords) noexcept {
    if(!input.vram||line>=192||first>=line||input.bank!=((r.capture>>16)&3u))return false;
    const unsigned size=(r.capture>>20)&3u,width=size?256u:128u,height=size?size*64u:128u;
    const unsigned end=line<height?line:height;
    if(first>=end)return false;
    const unsigned base=(((r.capture>>18)&3u)*16384u+first*width)&65535u;
    const unsigned words=(end-first)*width;
    const unsigned distance=(input.wordOffset+65536u-base)&65535u;
    // Either the source starts within the pending destination or the
    // pending destination begins within the source (including wrap).
    return distance<words||((base+65536u-input.wordOffset)&65535u)<sourceWords;
}
} // namespace ambient::melonds
