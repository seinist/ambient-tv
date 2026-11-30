// SPDX-License-Identifier: GPL-3.0-or-later
// Scanline register extraction adapted from GPU2D_OpenGL.cpp.
// Copyright 2016-2026 melonDS team.
#pragma once
#include <cstdint>
#include <cstddef>

namespace ambient::melonds {

struct alignas(16) DsScanline {
    int32_t BGOffset[4][4]{};
    int32_t BGRotscale[2][4]{};
    uint32_t BackColor=0,WinRegs=0,WinMask=0,pad=0;
    int32_t WinPos[4]{};
    uint32_t BGMosaicEnable[4]{};
    int32_t MosaicSize[4]{};
};
struct alignas(16) DsScanlineConfig { DsScanline uScanline[192]{}; };
static_assert(sizeof(DsScanline)==160&&offsetof(DsScanline,BackColor)==96&&
              offsetof(DsScanline,WinPos)==112&&offsetof(DsScanline,MosaicSize)==144&&
              sizeof(DsScanlineConfig)==30720,"DS 2D std140 ABI");

struct alignas(16) DsCompositorConfig {
    uint32_t uBGPrio[4]{};
    uint32_t uEnableOBJ=0,uEnable3D=0,uBlendCnt=0,uBlendEffect=0;
    uint32_t uBlendCoef[4]{};
};
static_assert(sizeof(DsCompositorConfig)==48&&offsetof(DsCompositorConfig,uBlendCoef)==32);

// Use latched display control for the current rendering chunk, but live
// window/mosaic registers per scanline. Window wrap state is deliberately
// updated exactly once, on the emulation thread, just like the GLES engine.
template<class Config,class Gpu2D>
void extractScanline(Config& cfg,Gpu2D& gpu,uint32_t display,int line,
                     int renderX,uint16_t backdrop) noexcept {
    // update BG layer coordinates
    // Y coordinates are adjusted to account for vertical mosaic
    // horizontal mosaic will be done during compositing

    uint32_t bgmode = display & 0x7;
    bool xmosaic = (gpu.BGMosaicSize[0] > 0);

    if (display & (1<<3))
    {
        // 3D layer
        int xpos = renderX & 0x1FF;
        cfg.BGOffset[0][0] = xpos - ((xpos & 0x100) << 1);
        cfg.BGOffset[0][1] = line;
        cfg.BGMosaicEnable[0] = false;
    }
    else
    {
        // text layer
        cfg.BGOffset[0][0] = gpu.BGXPos[0];
        if (gpu.BGCnt[0] & (1<<6))
        {
            cfg.BGOffset[0][1] = gpu.BGYPos[0] + gpu.BGMosaicLine;
            cfg.BGMosaicEnable[0] = xmosaic;
        }
        else
        {
            cfg.BGOffset[0][1] = gpu.BGYPos[0] + line;
            cfg.BGMosaicEnable[0] = false;
        }
    }

    // always a text layer
    cfg.BGOffset[1][0] = gpu.BGXPos[1];
    if (gpu.BGCnt[1] & (1<<6))
    {
        cfg.BGOffset[1][1] = gpu.BGYPos[1] + gpu.BGMosaicLine;
        cfg.BGMosaicEnable[1] = xmosaic;
    }
    else
    {
        cfg.BGOffset[1][1] = gpu.BGYPos[1] + line;
        cfg.BGMosaicEnable[1] = false;
    }

    if ((bgmode == 2) || (bgmode >= 4 && bgmode <= 6))
    {
        // rotscale layer
        cfg.BGOffset[2][0] = gpu.BGXRefInternal[0];
        cfg.BGOffset[2][1] = gpu.BGYRefInternal[0];
        cfg.BGRotscale[0][0] = gpu.BGRotA[0];
        cfg.BGRotscale[0][1] = gpu.BGRotB[0];
        cfg.BGRotscale[0][2] = gpu.BGRotC[0];
        cfg.BGRotscale[0][3] = gpu.BGRotD[0];
    }
    else
    {
        // text layer
        cfg.BGOffset[2][0] = gpu.BGXPos[2];
        if (gpu.BGCnt[2] & (1<<6))
            cfg.BGOffset[2][1] = gpu.BGYPos[2] + gpu.BGMosaicLine;
        else
            cfg.BGOffset[2][1] = gpu.BGYPos[2] + line;
    }

    if (gpu.BGCnt[2] & (1<<6))
        cfg.BGMosaicEnable[2] = xmosaic;
    else
        cfg.BGMosaicEnable[2] = false;

    if (bgmode >= 1 && bgmode <= 5)
    {
        // rotscale layer
        cfg.BGOffset[3][0] = gpu.BGXRefInternal[1];
        cfg.BGOffset[3][1] = gpu.BGYRefInternal[1];
        cfg.BGRotscale[1][0] = gpu.BGRotA[1];
        cfg.BGRotscale[1][1] = gpu.BGRotB[1];
        cfg.BGRotscale[1][2] = gpu.BGRotC[1];
        cfg.BGRotscale[1][3] = gpu.BGRotD[1];
    }
    else
    {
        // text layer
        cfg.BGOffset[3][0] = gpu.BGXPos[3];
        if (gpu.BGCnt[3] & (1<<6))
            cfg.BGOffset[3][1] = gpu.BGYPos[3] + gpu.BGMosaicLine;
        else
            cfg.BGOffset[3][1] = gpu.BGYPos[3] + line;
    }

    if (gpu.BGCnt[3] & (1<<6))
        cfg.BGMosaicEnable[3] = xmosaic;
    else
        cfg.BGMosaicEnable[3] = false;

    cfg.BackColor = backdrop;

    // mosaic

    cfg.MosaicSize[0] = gpu.BGMosaicSize[0];
    cfg.MosaicSize[1] = gpu.BGMosaicSize[1];
    cfg.MosaicSize[2] = gpu.OBJMosaicSize[0];
    cfg.MosaicSize[3] = gpu.OBJMosaicSize[1];

    // windows

    //cfg.WinRegs = gpu.WinCnt[2] | (gpu.WinCnt[3] << 8) | (gpu.WinCnt[1] << 16) | (gpu.WinCnt[0] << 24);
    if (gpu.DispCnt & 0xE000)
        cfg.WinRegs = gpu.WinCnt[2];
    else
        cfg.WinRegs = 0xFF;

    if (gpu.DispCnt & (1<<15))
        cfg.WinRegs |= (gpu.WinCnt[3] << 8);
    else
        cfg.WinRegs |= 0xFF00;

    if (gpu.DispCnt & (1<<14))
        cfg.WinRegs |= (gpu.WinCnt[1] << 16);
    else
        cfg.WinRegs |= 0xFF0000;

    if (gpu.DispCnt & (1<<13))
        cfg.WinRegs |= (gpu.WinCnt[0] << 24);
    else
        cfg.WinRegs |= 0xFF000000;

    cfg.WinMask = 0;

    if ((gpu.DispCnt & (1<<13)) && (gpu.Win0Active & 0x1))
    {
        int x0 = gpu.Win0Coords[0];
        int x1 = gpu.Win0Coords[1];

        if (x0 <= x1)
        {
            cfg.WinPos[0] = x0;
            cfg.WinPos[1] = x1;
            if (gpu.Win0Active == 0x3)
                cfg.WinMask |= (1<<0);
            cfg.WinMask |= (1<<1);
            gpu.Win0Active &= ~0x2;
        }
        else
        {
            cfg.WinPos[0] = x1;
            cfg.WinPos[1] = x0;
            if (gpu.Win0Active == 0x3)
                cfg.WinMask |= (1<<0);
            cfg.WinMask |= (1<<2);
            gpu.Win0Active |= 0x2;
        }
    }
    else
    {
        cfg.WinPos[0] = 256;
        cfg.WinPos[1] = 256;
    }

    if ((gpu.DispCnt & (1<<14)) && (gpu.Win1Active & 0x1))
    {
        int x0 = gpu.Win1Coords[0];
        int x1 = gpu.Win1Coords[1];

        if (x0 <= x1)
        {
            cfg.WinPos[2] = x0;
            cfg.WinPos[3] = x1;
            if (gpu.Win1Active == 0x3)
                cfg.WinMask |= (1<<3);
            cfg.WinMask |= (1<<4);
            gpu.Win1Active &= ~0x2;
        }
        else
        {
            cfg.WinPos[2] = x1;
            cfg.WinPos[3] = x0;
            if (gpu.Win1Active == 0x3)
                cfg.WinMask |= (1<<3);
            cfg.WinMask |= (1<<5);
            gpu.Win1Active |= 0x2;
        }
    }
    else
    {
        cfg.WinPos[2] = 256;
        cfg.WinPos[3] = 256;
    }

}

// Backend-neutral compositor UBO; values have already been latched and
// clamped by the emulator at the same chunk boundary as the GLES renderer.
template<class Config,class Bg>
void extractCompositor(Config& cfg,uint32_t display,uint32_t layerEnable,
                       const Bg& bg,uint32_t blend,uint32_t eva,uint32_t evb,
                       uint32_t evy) noexcept {
    for(unsigned i=0;i<4;++i)
        cfg.uBGPrio[i]=(layerEnable&(1u<<i))?(bg[i]&3u):0xffffffffu;
    cfg.uEnableOBJ=!!(layerEnable&(1u<<4));
    cfg.uEnable3D=!!(display&(1u<<3));
    cfg.uBlendCnt=blend;
    cfg.uBlendEffect=(blend>>6)&3u;
    cfg.uBlendCoef[0]=eva;cfg.uBlendCoef[1]=evb;cfg.uBlendCoef[2]=evy;
    cfg.uBlendCoef[3]=0;
}
} // namespace ambient::melonds
