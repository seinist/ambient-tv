// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_scanline.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;
struct Gpu {
    uint32_t DispCnt=0;
    uint16_t BGXPos[4]{},BGYPos[4]{},BGCnt[4]{};
    int32_t BGXRefInternal[2]{},BGYRefInternal[2]{};
    int16_t BGRotA[2]{},BGRotB[2]{},BGRotC[2]{},BGRotD[2]{};
    uint8_t BGMosaicSize[2]{},OBJMosaicSize[2]{},BGMosaicLine=0;
    uint8_t WinCnt[4]{},Win0Coords[2]{},Win1Coords[2]{},Win0Active=0,Win1Active=0;
};
int main(){
    Gpu gpu;
    DsScanline s{};
    gpu.BGXPos[1]=12;gpu.BGYPos[1]=23;gpu.BGCnt[1]=64;
    gpu.BGMosaicSize[0]=3;gpu.BGMosaicLine=9;
    gpu.BGXRefInternal[0]=-512;gpu.BGYRefInternal[0]=1234;
    gpu.BGRotA[0]=256;gpu.BGRotD[0]=-256;
    gpu.DispCnt=0x6000;gpu.Win0Active=1;gpu.Win1Active=3;
    gpu.Win0Coords[0]=200;gpu.Win0Coords[1]=20;
    gpu.Win1Coords[0]=10;gpu.Win1Coords[1]=100;
    gpu.WinCnt[0]=0x12;gpu.WinCnt[1]=0x34;gpu.WinCnt[2]=0x56;
    extractScanline(s,gpu,10,14,511,0x1234);
    assert(s.BGOffset[0][0]==-1&&s.BGOffset[0][1]==14&&!s.BGMosaicEnable[0]);
    assert(s.BGOffset[1][0]==12&&s.BGOffset[1][1]==32&&s.BGMosaicEnable[1]);
    assert(s.BGOffset[2][0]==-512&&s.BGOffset[2][1]==1234&&s.BGRotscale[0][3]==-256);
    assert(s.BackColor==0x1234&&s.MosaicSize[0]==3);
    assert(s.WinRegs==0x1234ff56u&&s.WinMask==((1u<<2)|(1u<<3)|(1u<<4)));
    assert(s.WinPos[0]==20&&s.WinPos[1]==200&&gpu.Win0Active==3&&gpu.Win1Active==1);
    gpu.DispCnt=0;extractScanline(s,gpu,0,15,0,0);
    assert(s.WinRegs==0xffffffffu&&s.WinMask==0&&s.WinPos[0]==256);
    DsCompositorConfig c{};
    gpu.BGCnt[0]=2;gpu.BGCnt[2]=3;
    extractCompositor(c,8,0x15,gpu.BGCnt,0xc0,7,9,16);
    assert(c.uBGPrio[0]==2&&c.uBGPrio[1]==0xffffffffu&&c.uBGPrio[2]==3);
    assert(c.uEnableOBJ&&c.uEnable3D&&c.uBlendEffect==3&&c.uBlendCoef[2]==16);
    std::puts("PASS shared DS scanline, affine, mosaic, window wrap and compositor registers");
}
