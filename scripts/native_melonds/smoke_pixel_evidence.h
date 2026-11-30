// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <limits>

namespace ambient::melonds::smoke {

inline bool validGeometry(unsigned width,unsigned height,size_t pitch) noexcept {
    return width&&width<=8192&&height<=8192&&width%256==0&&
        height==(width/256)*384&&pitch>=size_t(width)*4&&
        pitch<=std::numeric_limits<size_t>::max()/height;
}

// Both the RGBA8 GPU readback and native XRGB8888 software frames use
// the low 24 bits for color on the Linux smoke host. Ignore padding,
// alpha, screen edges and top-screen content. Require at least threshold
// pixels outside every single color, independent of the first pixel.
inline bool bottomScreenContent(const void* data,unsigned width,unsigned height,size_t pitch) noexcept {
    if(!data||!validGeometry(width,height,pitch))return false;
    const auto* bytes=static_cast<const uint8_t*>(data);
    const unsigned scale=width/256,margin=8*scale;
    const size_t threshold=size_t(128)*scale*scale;
    auto rgb=[&](unsigned x,unsigned y){
        uint32_t pixel{};
        std::memcpy(&pixel,bytes+size_t(y)*pitch+size_t(x)*4,sizeof(pixel));
        return pixel&0xffffffu;
    };
    uint32_t candidate=0;
    size_t balance=0,pairs=0;
    // Every disjoint unequal pair contains a pixel outside any chosen color.
    // Stop immediately when enough such evidence has been established.
    for(unsigned y=height/2+margin;y<height-margin;++y)
        for(unsigned x=margin;x<width-margin;++x){
            const auto color=rgb(x,y);
            if(!balance){candidate=color;balance=1;}
            else if(color==candidate)++balance;
            else {--balance;if(++pairs>=threshold)return true;}
        }
    if(!pairs)return false;
    // Fewer than threshold pairs leave a strict majority of identical
    // unpaired pixels at this geometry. Verify all outliers against it;
    // pairs of two minority colors may have undercounted the evidence.
    size_t different=0;
    for(unsigned y=height/2+margin;y<height-margin;++y)
        for(unsigned x=margin;x<width-margin;++x)
            if(rgb(x,y)!=candidate&&++different>=threshold)return true;
    return false;
}

} // namespace ambient::melonds::smoke
