// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from GPU2D_OpenGL.cpp, Copyright 2016-2026 melonDS team.
#pragma once
#include <cstddef>
#include <cstdint>
namespace ambient::melonds {

constexpr unsigned maxSpritePreVertices=128*6,maxSpriteVertices=128*12;

// Both GL and Vulkan consume the original packed 16-bit vertex ABI.
template<class Config>
bool packSpritePre(const Config& cfg,int count,uint16_t* out,size_t capacity,
                   unsigned& vertices) noexcept {
    vertices=0;
    if(count<0||count>128||!out)return false;
    for(int i=0;i<count;++i){
        if(cfg.uOAM[i].Type>=3)continue;
        if(capacity<18)return false;
        const uint16_t n=uint16_t(i);
        const uint16_t quad[]{0,1,n,1,0,n,1,1,n,0,1,n,0,0,n,1,0,n};
        for(auto v:quad)*out++=v;
        capacity-=18;vertices+=6;
    }
    return true;
}
template<class Sprite>
bool packSpriteGeometry(const Sprite& s,unsigned i,int first,int last,
                        uint16_t*& out,size_t& capacity,unsigned& vertices) noexcept {
    const int x=s.Position[0],y=s.Position[1],w=s.BoundSize[0],h=s.BoundSize[1];
    if(x< -256||x>255||y< -128||y>127||w<=0||w>128||h<=0||h>128)return false;
    const int positions[]{y,y&255};
    for(unsigned j=0;j<2;++j){
        const int pos=positions[j];
        if((j&&pos==positions[0])||pos+h<=first||pos>=last)continue;
        if(capacity<30)return false;
        const uint16_t x0=uint16_t(x),x1=uint16_t(x+w),y0=uint16_t(pos),
                       y1=uint16_t(pos+h),n=uint16_t(i);
        const uint16_t quad[]{x0,y1,0,1,n,x1,y0,1,0,n,x1,y1,1,1,n,
                              x0,y1,0,1,n,x0,y0,0,0,n,x1,y0,1,0,n};
        for(auto v:quad)*out++=v;
        capacity-=30;vertices+=6;
    }
    return true;
}
template<class Config>
bool packSprites(const Config& cfg,int count,bool window,bool windowEnabled,int first,int last,
                 uint16_t* out,size_t capacity,unsigned& vertices) noexcept {
    vertices=0;
    if(count<0||count>128||!out||first<0||last>192||first>last)return false;
    if(first==last||(window&&!windowEnabled))return true;
    for(int i=0;i<count;++i){
        const auto& s=cfg.uOAM[i];
        if((s.OBJMode==2)!=window)continue;
        if(!packSpriteGeometry(s,unsigned(i),first,last,out,capacity,vertices))return false;
    }
    return true;
}
// Native Vulkan needs both lists for the same scanline chunk. Preserve
// OAM order independently in each list and inspect each sprite only once.
template<class Config>
bool packSpriteLists(const Config& cfg,int count,bool windowEnabled,int first,int last,
                     uint16_t* normal,size_t normalCapacity,unsigned& normalVertices,
                     uint16_t* windows,size_t windowCapacity,unsigned& windowVertices) noexcept {
    normalVertices=windowVertices=0;
    if(count<0||count>128||!normal||!windows||first<0||last>192||first>last)return false;
    if(first==last)return true;
    for(int i=0;i<count;++i){
        const auto& s=cfg.uOAM[i];
        if(s.OBJMode==2){
            if(windowEnabled&&!packSpriteGeometry(s,unsigned(i),first,last,
                windows,windowCapacity,windowVertices))return false;
        }else if(!packSpriteGeometry(s,unsigned(i),first,last,
            normal,normalCapacity,normalVertices))return false;
    }
    return true;
}
} // namespace ambient::melonds
