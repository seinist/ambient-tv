// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from GPU2D_OpenGL.cpp, Copyright 2016-2026 melonDS team.
#pragma once
#include <cstdint>
#include <cstddef>
namespace ambient::melonds {

struct alignas(16) DsLayerConfig {
    uint32_t uVRAMMask=0,pad[3]{};
    struct Background {
        uint32_t Size[2]{},Type=0,PalOffset=0,TileOffset=0,MapOffset=0,Clamp=0,pad=0;
    } uBGConfig[4]{};
};
struct alignas(16) DsSpriteConfig {
    uint32_t uVRAMMask=0,pad[3]{};
    int32_t uRotscale[32][4]{};
    struct Sprite {
        int32_t Position[2]{},Flip[2]{},Size[2]{},BoundSize[2]{};
        uint32_t OBJMode=0,Type=0,PalOffset=0,TileOffset=0,TileStride=0,Rotscale=0,BGPrio=0,Mosaic=0;
    } uOAM[128]{};
};
static_assert(sizeof(DsLayerConfig)==144&&offsetof(DsLayerConfig,uBGConfig)==16);
static_assert(sizeof(DsSpriteConfig::Sprite)==64&&offsetof(DsSpriteConfig,uOAM)==528&&
              sizeof(DsSpriteConfig)==8720);

// Select the existing background target by the upstream allocation-table
// index; the 3D/capture texture cases are selected by the shader Type.
template<class Config,class Gpu2D,class Ranges,class Select>
void extractLayers(Config& config,Gpu2D& gpu,uint32_t display,Ranges& ranges,Select&& select) {
    constexpr uint8_t baseIndex[4][4]={{2,10,6,14},{0,4,16,20},{0,4,12,16},{18,19,12,16}};
    // determine which parts of VRAM were used for captures
    int capturemask = gpu.Num ? 0x7 : 0x1F;
    int captureinfo[32];
    gpu.GetCaptureInfo_BG(captureinfo);

    uint32_t tilebase, mapbase;
    if (!gpu.Num)
    {
        tilebase = ((gpu.DispCnt >> 24) & 0x7) << 16;
        mapbase = ((gpu.DispCnt >> 27) & 0x7) << 16;
    }
    else
    {
        tilebase = 0;
        mapbase = 0;
    }

    int layertype[4] = {1, 1, 0, 0};
    switch (gpu.DispCnt & 0x7)
    {
        case 0: layertype[2] = 1; layertype[3] = 1; break;
        case 1: layertype[2] = 1; layertype[3] = 2; break;
        case 2: layertype[2] = 2; layertype[3] = 2; break;
        case 3: layertype[2] = 1; layertype[3] = 3; break;
        case 4: layertype[2] = 2; layertype[3] = 3; break;
        case 5: layertype[2] = 3; layertype[3] = 3; break;
        case 6: layertype[0] = 0; layertype[1] = 0;
                layertype[2] = 4; layertype[3] = 0; break;
        case 7: layertype[2] = 0; layertype[3] = 0; break;
    }

    for (int layer = 0; layer < 4; layer++)
    {
        int type = layertype[layer];
        if (!type)
            continue;

        uint16_t bgcnt = gpu.BGCnt[layer];
        auto& cfg = config.uBGConfig[layer];

        cfg.TileOffset = tilebase + (((bgcnt >> 2) & 0xF) << 14);
        cfg.MapOffset = mapbase + (((bgcnt >> 8) & 0x1F) << 11);
        cfg.PalOffset = 0;

        ranges[layer][0] = cfg.TileOffset;
        ranges[layer][2] = cfg.MapOffset;

        if ((layer == 0) && (gpu.DispCnt & (1<<3)))
        {
            // 3D layer

            cfg.Size[0] = 256; cfg.Size[1] = 192;
            cfg.Type = 6;
            cfg.Clamp = 1;

            ranges[layer][0] = 0xFFFFFFFF;
            ranges[layer][1] = 0xFFFFFFFF;
            ranges[layer][2] = 0xFFFFFFFF;
            ranges[layer][3] = 0xFFFFFFFF;
        }
        else if (type == 1)
        {
            // text layer

            uint32_t tilesz=0, mapsz=0;
            switch (bgcnt >> 14)
            {
                case 0: cfg.Size[0] = 256; cfg.Size[1] = 256; mapsz = 0x800; break;
                case 1: cfg.Size[0] = 512; cfg.Size[1] = 256; mapsz = 0x1000; break;
                case 2: cfg.Size[0] = 256; cfg.Size[1] = 512; mapsz = 0x1000; break;
                case 3: cfg.Size[0] = 512; cfg.Size[1] = 512; mapsz = 0x2000; break;
            }

            if (bgcnt & (1<<7))
            {
                // 256-color
                cfg.Type = 1;
                if (display & (1u<<30))
                {
                    // extended palette
                    int paloff = layer;
                    if ((layer < 2) && (bgcnt & (1<<13)))
                        paloff += 2;
                    cfg.PalOffset = 1 + (16 * paloff);
                }

                tilesz = 0x10000;
            }
            else
            {
                // 16-color
                cfg.Type = 0;

                tilesz = 0x8000;
            }

            cfg.Clamp = 0;

            int n = baseIndex[0][bgcnt >> 14] + layer;
            select(layer,n);

            ranges[layer][1] = tilesz;
            ranges[layer][3] = mapsz;
        }
        else if (type == 2)
        {
            // affine layer

            uint32_t mapsz=0;
            switch (bgcnt >> 14)
            {
                case 0: cfg.Size[0] = 128; cfg.Size[1] = 128; mapsz = 0x100; break;
                case 1: cfg.Size[0] = 256; cfg.Size[1] = 256; mapsz = 0x400; break;
                case 2: cfg.Size[0] = 512; cfg.Size[1] = 512; mapsz = 0x1000; break;
                case 3: cfg.Size[0] = 1024; cfg.Size[1] = 1024; mapsz = 0x4000; break;
            }

            cfg.Type = 2;
            cfg.Clamp = !(bgcnt & (1<<13));

            int n = baseIndex[1][bgcnt >> 14] + layer - 2;
            select(layer,n);

            ranges[layer][1] = 0x4000;
            ranges[layer][3] = mapsz;
        }
        else if (type == 3)
        {
            // extended layer

            if (bgcnt & (1<<7))
            {
                // bitmap modes

                uint32_t mapsz=0;
                switch (bgcnt >> 14)
                {
                    case 0: cfg.Size[0] = 128; cfg.Size[1] = 128; mapsz = 0x4000; break;
                    case 1: cfg.Size[0] = 256; cfg.Size[1] = 256; mapsz = 0x10000; break;
                    case 2: cfg.Size[0] = 512; cfg.Size[1] = 256; mapsz = 0x20000; break;
                    case 3: cfg.Size[0] = 512; cfg.Size[1] = 512; mapsz = 0x40000; break;
                }

                uint32_t tileoffset = 0;
                uint32_t mapoffset = ((bgcnt >> 8) & 0x1F) << 14;

                ranges[layer][0] = 0xFFFFFFFF;
                ranges[layer][1] = 0xFFFFFFFF;
                ranges[layer][2] = mapoffset;
                ranges[layer][3] = mapsz;

                if (bgcnt & (1<<2))
                {
                    mapsz <<= 1;
                    ranges[layer][3] = mapsz;

                    int capblock = -1;
                    if ((cfg.Size[0] == 128) || (cfg.Size[0] == 256))
                    {
                        // if this is a direct color bitmap, and the width is 128 or 256
                        // then it might be a display capture
                        uint32_t startaddr = mapoffset;
                        uint32_t endaddr = startaddr + mapsz;

                        startaddr >>= 14;
                        endaddr = (endaddr + 0x3FFF) >> 14;

                        for (uint32_t b = startaddr; b < endaddr; b++)
                        {
                            int blk = captureinfo[b & capturemask];
                            if (blk == -1) continue;

                            capblock = blk;
                        }
                    }

                    if (capblock != -1)
                    {
                        if (cfg.Size[0] == 128)
                        {
                            cfg.Type = 7;
                            tileoffset = capblock;
                            mapoffset = (mapoffset >> 8) & 0x7F;
                        }
                        else
                        {
                            cfg.Type = 8;
                            tileoffset = capblock >> 2;
                            mapoffset = (mapoffset >> 9) & 0xFF;
                        }
                    }
                    else
                        cfg.Type = 5;
                }
                else
                    cfg.Type = 4;

                cfg.TileOffset = tileoffset;
                cfg.MapOffset = mapoffset;

                int n = baseIndex[2][bgcnt >> 14] + layer - 2;
                select(layer,n);
            }
            else
            {
                // rotscale w/ tiles

                uint32_t mapsz=0;
                switch (bgcnt >> 14)
                {
                    case 0: cfg.Size[0] = 128; cfg.Size[1] = 128; mapsz = 0x200; break;
                    case 1: cfg.Size[0] = 256; cfg.Size[1] = 256; mapsz = 0x800; break;
                    case 2: cfg.Size[0] = 512; cfg.Size[1] = 512; mapsz = 0x2000; break;
                    case 3: cfg.Size[0] = 1024; cfg.Size[1] = 1024; mapsz = 0x8000; break;
                }

                // this layer type is always 256-color
                cfg.Type = 3;
                if (display & (1u<<30))
                {
                    // extended palette
                    int paloff = layer;
                    if ((layer < 2) && (bgcnt & (1<<13)))
                        paloff += 2;
                    cfg.PalOffset = 1 + (16 * paloff);
                }

                int n = baseIndex[1][bgcnt >> 14] + layer - 2;
                select(layer,n);

                ranges[layer][1] = 0x10000;
                ranges[layer][3] = mapsz;
            }

            cfg.Clamp = !(bgcnt & (1<<13));
        }
        else //if (type == 4)
        {
            // large layer

            uint32_t mapsz=0;
            switch (bgcnt >> 14)
            {
                case 0: cfg.Size[0] = 512; cfg.Size[1] = 1024; mapsz = 0x80000; break;
                case 1: cfg.Size[0] = 1024; cfg.Size[1] = 512; mapsz = 0x80000; break;
                case 2: cfg.Size[0] = 512; cfg.Size[1] = 256; mapsz = 0x20000; break;
                case 3: cfg.Size[0] = 512; cfg.Size[1] = 512; mapsz = 0x40000; break;
            }

            cfg.Type = 4;
            cfg.TileOffset = 0;
            cfg.MapOffset = 0;
            cfg.Clamp = !(bgcnt & (1<<13));

            int n = baseIndex[3][bgcnt >> 14];
            select(layer,n);

            ranges[layer][0] = 0xFFFFFFFF;
            ranges[layer][1] = 0xFFFFFFFF;
            ranges[layer][2] = 0;
            ranges[layer][3] = mapsz;
        }
    }


}

template<class Config,class Gpu2D>
bool extractOam(Config& cfg,Gpu2D& gpu,const uint16_t* oam,int ystart,int yend,
                int& count,bool& mosaic) {
    if(!oam||ystart<0||yend>192||ystart>yend||count<0||count>128)return false;
    // determine which parts of VRAM were used for captures
    int capturemask = gpu.Num ? 0x7 : 0xF;
    int captureinfo[16];
    gpu.GetCaptureInfo_OBJ(captureinfo);

    for (int i = 0; i < 32; i++)
    {
        const int16_t* rotscale = reinterpret_cast<const int16_t*>(&oam[(i * 16) + 3]);
        auto& rotdst = cfg.uRotscale[i];

        rotdst[0] = rotscale[0];
        rotdst[1] = rotscale[4];
        rotdst[2] = rotscale[8];
        rotdst[3] = rotscale[12];
    }

    const uint8_t spritewidth[16] =
    {
        8, 16, 8, 8,
        16, 32, 8, 8,
        32, 32, 16, 8,
        64, 64, 32, 8
    };
    const uint8_t spriteheight[16] =
    {
        8, 8, 16, 8,
        16, 8, 32, 8,
        32, 16, 32, 8,
        64, 32, 64, 8
    };

    for (int sprnum = 0; sprnum < 128; sprnum++)
    {
        const uint16_t* attrib = &oam[sprnum * 4];

        uint32_t sprtype = (attrib[0] >> 8) & 0x3;
        if (sprtype == 2) // sprite disabled
            continue;

        // note on sprite position:
        // X > 255 is interpreted as negative (-256..-1)
        // Y > 127 is interpreted as both positive (128..255) and negative (-128..-1)

        int32_t xpos = int32_t(attrib[1]&511u); if(xpos>=256)xpos-=512;
        int32_t ypos = int32_t(attrib[0]&255u); if(ypos>=128)ypos-=256;

        uint32_t sizeparam = (attrib[0] >> 14) | ((attrib[1] & 0xC000) >> 12);
        int32_t width = spritewidth[sizeparam];
        int32_t height = spriteheight[sizeparam];
        int32_t boundwidth = width;
        int32_t boundheight = height;

        if (sprtype == 3)
        {
            // double-size rotscale sprite
            boundwidth <<= 1;
            boundheight <<= 1;
        }

        if (xpos <= -boundwidth)
            continue;

        bool yc0 = ((ypos + boundheight) > ystart) && (ypos < yend);
        bool yc1 = (((ypos&0xFF) + boundheight) > ystart) && ((ypos&0xFF) < yend);
        if (!(yc0 || yc1))
            continue;

        uint32_t sprmode = (attrib[0] >> 10) & 0x3;
        if (sprmode == 3)
        {
            if ((gpu.DispCnt & 0x60) == 0x60)
                continue;
            if ((attrib[2] >> 12) == 0)
                continue;
        }

        if (count >= 128)
        {
            return false;
        }

        // add this sprite to the OAM array

        auto& sprcfg = cfg.uOAM[count];

        sprcfg.Position[0] = xpos;
        sprcfg.Position[1] = ypos;
        sprcfg.Size[0] = width;
        sprcfg.Size[1] = height;
        sprcfg.BoundSize[0] = boundwidth;
        sprcfg.BoundSize[1] = boundheight;

        if (sprtype & 1)
        {
            sprcfg.Flip[0] = 0;
            sprcfg.Flip[1] = 0;
            sprcfg.Rotscale = (attrib[1] >> 9) & 0x1F;
        }
        else
        {
            sprcfg.Flip[0] = !!(attrib[1] & (1<<12));
            sprcfg.Flip[1] = !!(attrib[1] & (1<<13));
            sprcfg.Rotscale = (uint32_t)-1;
        }

        sprcfg.OBJMode = sprmode;
        sprcfg.Mosaic = !!(attrib[0] & (1<<12)) && (sprmode != 2);
        sprcfg.BGPrio = (attrib[2] >> 10) & 0x3;

        uint32_t tilenum = attrib[2] & 0x3FF;

        if (sprmode == 3)
        {
            // bitmap sprite

            sprcfg.Type = 2;

            if (gpu.DispCnt & (1<<6))
            {
                // 1D mapping
                sprcfg.TileOffset = tilenum << (7 + ((gpu.DispCnt >> 22) & 0x1));
                sprcfg.TileStride = width * 2;
            }
            else
            {
                bool is256 = !!(gpu.DispCnt & (1<<5));
                int capblock = -1;

                uint32_t tileoffset, tilestride;
                if (is256)
                {
                    // 2D mapping, 256 pixels
                    tileoffset = ((tilenum & 0x01F) << 4) + ((tilenum & 0x3E0) << 7);
                    tilestride = 256 * 2;
                }
                else
                {
                    // 2D mapping, 128 pixels
                    tileoffset = ((tilenum & 0x00F) << 4) + ((tilenum & 0x3F0) << 7);
                    tilestride = 128 * 2;
                }

                // if this is a direct color bitmap, and the width is 128 or 256
                // then it might be a display capture
                uint32_t startaddr = tileoffset;
                uint32_t endaddr = startaddr + (height * tilestride);

                startaddr >>= 14;
                endaddr = (endaddr + 0x3FFF) >> 14;

                for (uint32_t b = startaddr; b < endaddr; b++)
                {
                    int blk = captureinfo[b & capturemask];
                    if (blk == -1) continue;

                    capblock = blk;
                }

                if (capblock != -1)
                {
                    if (!is256)
                    {
                        sprcfg.Type = 3;
                        tilestride = capblock;
                        tileoffset &= 0x7FFF;
                    }
                    else
                    {
                        sprcfg.Type = 4;
                        tilestride = capblock >> 2;
                        tileoffset &= 0x1FFFF;
                    }
                }

                sprcfg.TileOffset = tileoffset;
                sprcfg.TileStride = tilestride;
            }

            sprcfg.PalOffset = 1 + (attrib[2] >> 12); // alpha
        }
        else
        {
            if (gpu.DispCnt & (1<<4))
            {
                // 1D mapping
                sprcfg.TileOffset = tilenum << (5 + ((gpu.DispCnt >> 20) & 0x3));
                sprcfg.TileStride = (width >> 3) * 32;
                if (attrib[0] & (1<<13))
                    sprcfg.TileStride <<= 1;
            }
            else
            {
                // 2D mapping
                sprcfg.TileOffset = tilenum << 5;
                sprcfg.TileStride = 32 * 32;
            }

            if (attrib[0] & (1<<13))
            {
                // 256-color sprite
                sprcfg.Type = 1;
                if (gpu.DispCnt & (1u<<31))
                    sprcfg.PalOffset = 1 + (attrib[2] >> 12);
                else
                    sprcfg.PalOffset = 0;
            }
            else
            {
                // 16-color sprite
                sprcfg.Type = 0;
                sprcfg.PalOffset = (attrib[2] >> 12) << 4;
            }
        }

        count++;

        if (sprcfg.Mosaic && (gpu.OBJMosaicSize[0] > 0))
            mosaic = true;
    }


    return true;
}
} // namespace ambient::melonds
