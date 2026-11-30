// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_layers.h"
#include "ambient_ds_sprites.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;
struct Gpu {
    uint32_t DispCnt=0;
    uint8_t Num=0,OBJMosaicSize[2]{};
    uint16_t BGCnt[4]{};
    int captures[32]{};
    void GetCaptureInfo_BG(int* out){for(unsigned i=0;i<32;++i)out[i]=captures[i];}
    void GetCaptureInfo_OBJ(int* out){for(unsigned i=0;i<16;++i)out[i]=captures[i];}
};
int main(){
    Gpu gpu;
    for(auto& c:gpu.captures)c=-1;
    DsLayerConfig layer{};
    uint32_t ranges[4][4]{};
    int selected[4]{-1,-1,-1,-1};
    auto select=[&](int n,int i){assert(i>=0&&i<22);selected[n]=i;};
    gpu.DispCnt=8;
    extractLayers(layer,gpu,gpu.DispCnt,ranges,select);
    assert(layer.uBGConfig[0].Type==6&&ranges[0][0]==0xffffffffu);
    assert(layer.uBGConfig[1].Size[0]==256&&selected[1]==3);
    gpu.DispCnt=5;
    gpu.BGCnt[2]=0x684;
    gpu.captures[6]=gpu.captures[7]=0x8000|0x10|3;
    extractLayers(layer,gpu,gpu.DispCnt,ranges,select);
    assert(layer.uBGConfig[2].Type==7&&layer.uBGConfig[2].TileOffset==3);
    assert(ranges[2][3]==0x8000);
    gpu.captures[7]=-1;
    extractLayers(layer,gpu,gpu.DispCnt,ranges,select);
    assert(layer.uBGConfig[2].Type==5);
    gpu.captures[7]=0x8000|0x10|3;
    gpu.captures[6]|=0x40; // width mismatch
    extractLayers(layer,gpu,gpu.DispCnt,ranges,select);
    assert(layer.uBGConfig[2].Type==5);
    // The existing GLES engine reports owner-only capture metadata.
    // Opting into that ABI keeps the old high-resolution BG path.
    gpu.captures[6]=gpu.captures[7]=3;
    extractLayers(layer,gpu,gpu.DispCnt,ranges,select,false);
    assert(layer.uBGConfig[2].Type==7&&layer.uBGConfig[2].TileOffset==3);
    extractLayers(layer,gpu,gpu.DispCnt,ranges,select);
    assert(layer.uBGConfig[2].Type==5);
    gpu.DispCnt=6;gpu.BGCnt[2]=0;
    extractLayers(layer,gpu,gpu.DispCnt,ranges,select);
    assert(layer.uBGConfig[2].Size[0]==512&&ranges[2][2]==0);
    DsSpriteConfig sprites{};
    uint16_t oam[512]{};
    for(unsigned i=0;i<128;++i)oam[i*4]=0x200;
    oam[0]=0x1000|250;oam[1]=0x1fe;oam[2]=0x400;
    gpu.DispCnt=0;gpu.OBJMosaicSize[0]=2;
    int count=0;bool mosaic=false;
    assert(extractOam(sprites,gpu,oam,0,192,count,mosaic));
    assert(count==1&&mosaic&&sprites.uOAM[0].Position[0]==-2&&sprites.uOAM[0].Position[1]==-6);
    assert(sprites.uOAM[0].BGPrio==1&&sprites.uOAM[0].Type==0);
    assert(!extractOam(sprites,gpu,oam,-1,192,count,mosaic));
    uint16_t verts[maxSpriteVertices*5]{};
    unsigned n=0;
    assert(packSpritePre(sprites,count,verts,18,n)&&n==6);
    assert(packSprites(sprites,count,false,true,0,192,verts,30,n)&&n==6);
    assert(verts[0]==uint16_t(-2)&&verts[1]==2);
    assert(!packSprites(sprites,count,false,true,0,192,verts,29,n));
    sprites.uOAM[0].Position[1]=5;
    assert(packSprites(sprites,count,false,true,0,192,verts,30,n)&&n==6);
    sprites.uOAM[0].OBJMode=2;
    assert(packSprites(sprites,count,true,false,0,192,verts,30,n)&&n==0);
    assert(packSprites(sprites,count,true,true,0,192,verts,30,n)&&n==6);
    // Bitmap sprites can start at X=8 inside a complete 128px capture.
    for(auto& c:gpu.captures)c=-1;
    gpu.captures[0]=gpu.captures[1]=0x8010;
    oam[0]=0x0c00;oam[1]=0;oam[2]=0xf001;
    count=0;mosaic=false;
    assert(extractOam(sprites,gpu,oam,0,192,count,mosaic));
    assert(count==1&&sprites.uOAM[0].Type==3&&sprites.uOAM[0].TileOffset==16);
    // An X=120, 16px sprite crosses the physical row boundary.
    oam[1]=0x4000;oam[2]=0xf00f;
    count=0;
    assert(extractOam(sprites,gpu,oam,0,192,count,mosaic));
    assert(count==1&&sprites.uOAM[0].Type==2&&sprites.uOAM[0].TileStride==256);
    // 256px pitch, non-zero X, and the matching 256px capture array.
    gpu.DispCnt=1u<<5;gpu.captures[0]=gpu.captures[1]=0x8050;
    oam[1]=0;oam[2]=0xf001;count=0;
    assert(extractOam(sprites,gpu,oam,0,192,count,mosaic));
    assert(count==1&&sprites.uOAM[0].Type==4&&sprites.uOAM[0].TileOffset==16);
    // Owner-only GLES sprites remain GPU sampled, without admitting
    // incomplete metadata into the native Vulkan capture path.
    gpu.captures[0]=gpu.captures[1]=0;
    count=0;
    assert(extractOam(sprites,gpu,oam,0,192,count,mosaic,false));
    assert(count==1&&sprites.uOAM[0].Type==4&&sprites.uOAM[0].TileStride==0);
    count=0;
    assert(extractOam(sprites,gpu,oam,0,192,count,mosaic));
    assert(count==1&&sprites.uOAM[0].Type==2&&sprites.uOAM[0].TileStride==512);
    std::puts("PASS DS background target selection, capture VRAM ranges, OAM and sprite vertex packing");
}
