// SPDX-License-Identifier: GPL-3.0-or-later
// Geometry packing and tessellation derived from melonDS GPU3D_OpenGL.cpp,
// Copyright 2016-2026 melonDS team. No GL/Vulkan calls or resource handles.
#pragma once
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <limits>

namespace ambient::melonds {

constexpr unsigned dsVertexWords = 7;
constexpr unsigned dsMaxPolygonVertices = 10;
constexpr unsigned dsMaxPackedVertices = dsMaxPolygonVertices + 1;

struct PackedPolygon {
    std::array<uint32_t, dsMaxPackedVertices * dsVertexWords> vertices{};
    std::array<uint16_t, dsMaxPolygonVertices * 3> triangles{};
    std::array<uint16_t, dsMaxPolygonVertices * 2> edges{};
    unsigned vertexCount = 0, indexCount = 0, edgeCount = 0;
    bool line = false;
};

constexpr uint32_t textureWidth(uint32_t param) noexcept { return 8u << ((param >> 20) & 7u); }
constexpr uint32_t textureHeight(uint32_t param) noexcept { return 8u << ((param >> 23) & 7u); }

inline uint32_t packPair(uint32_t low, uint32_t high) noexcept {
    return (low & 0xffffu) | ((high & 0xffffu) << 16);
}
inline uint32_t packColor(uint32_t r, uint32_t g, uint32_t b, uint32_t a) noexcept {
    return (r & 255u) | ((g & 255u) << 8) | ((b & 255u) << 16) | ((a & 31u) << 24);
}
inline unsigned normalizeZ(uint32_t& z) noexcept {
    if(z<=0xffffu)return 0;
#if defined(__GNUC__) || defined(__clang__)
    const unsigned shift=std::numeric_limits<unsigned>::digits-16u-unsigned(__builtin_clz(z));
    z>>=shift;return shift;
#else
    unsigned shift=0;
    while(z>0xffffu){z>>=1;++shift;}
    return shift;
#endif
}
inline uint32_t scaledPosition(int32_t value, unsigned scale) noexcept {
    return (uint32_t(value) * scale) >> 4;
}

template<class Polygon>
uint32_t polygonRenderKey(const Polygon& p, bool textureEnabled) noexcept {
    uint32_t key = (p.Attr >> 14) & 1u;
    if (p.IsShadowMask) key |= 0x30000u;
    else if (p.Translucent) {
        key |= p.IsShadow ? 0x20000u : 0x10000u;
        key |= (p.Attr >> 10) & 2u;
        key |= (p.Attr >> 13) & 4u;
        key |= (p.Attr & 0x3f000000u) >> 16;
        if ((p.Attr & 0x001f0000u) == 0x001f0000u) key |= 0x4000u;
    } else {
        if (!(p.Attr & 0x001f0000u)) key |= 2u;
        key |= (p.Attr & 0x3f000000u) >> 16;
    }
    if (textureEnabled && ((p.TexParam >> 26) & 7u))
        key |= 0x80000u | (((p.TexParam >> 16) & 0x3ffu) << 20);
    return key;
}

// Accept the actual melonDS Polygon type without requiring its GL headers.
// All output is local until success; invalid/clipped-overflow geometry
// never writes into another polygon's vertex/index range.
template<bool EmitEdges=true,class Polygon>
bool packPolygon(const Polygon& p, unsigned scale, bool better, uint32_t textureLayer,
                 PackedPolygon& output) noexcept {
    output = {};
    if (!scale || scale > 64 || p.NumVertices < 2 ||
        p.NumVertices > dsMaxPolygonVertices ||
        (p.Type != 0 && p.Type != 1) || (p.Type == 0 && p.NumVertices < 3))
        return false;
    for (unsigned i=0;i<p.NumVertices;++i)
        if (!p.Vertices[i]) return false;
    PackedPolygon packed{};
    packed.line = p.Type == 1;
    const auto alpha = (p.Attr >> 16) & 31u;
    uint32_t flags = p.Attr & 0x1f00c8f0u;
    if (p.FacingView) flags |= 1u << 8;
    if (p.WBuffer) flags |= 1u << 9;
    const uint32_t dimensions = packPair(textureWidth(p.TexParam),textureHeight(p.TexParam));
    auto append = [&](uint32_t x,uint32_t y,uint32_t z,uint32_t w,uint32_t rgba,
                      uint32_t s,uint32_t t) noexcept {
        auto* v = packed.vertices.data() + packed.vertexCount++ * dsVertexWords;
        const auto shift = normalizeZ(z);
        v[0]=packPair(x,y); v[1]=packPair(z,w); v[2]=rgba; v[3]=packPair(s,t);
        v[4]=flags | (shift << 16); v[5]=textureLayer; v[6]=dimensions;
    };
    auto vertex = [&](unsigned i) noexcept {
        const auto& v = *p.Vertices[i];
        const uint32_t x = scale>1 ? scaledPosition(v.HiresPosition[0],scale) : uint32_t(v.FinalPosition[0]);
        const uint32_t y = scale>1 ? scaledPosition(v.HiresPosition[1],scale) : uint32_t(v.FinalPosition[1]);
        append(x,y,uint32_t(p.FinalZ[i]),uint32_t(p.FinalW[i]),
               packColor(uint32_t(v.FinalColor[0]>>1),uint32_t(v.FinalColor[1]>>1),
                         uint32_t(v.FinalColor[2]>>1),alpha),
               uint16_t(v.TexCoords[0]),uint16_t(v.TexCoords[1]));
    };
    auto triangle = [&](unsigned a,unsigned b,unsigned c) noexcept {
        packed.triangles[packed.indexCount++]=uint16_t(a);
        packed.triangles[packed.indexCount++]=uint16_t(b);
        packed.triangles[packed.indexCount++]=uint16_t(c);
    };
    auto edge = [&](unsigned a,unsigned b) noexcept {
        packed.edges[packed.edgeCount++]=uint16_t(a);
        packed.edges[packed.edgeCount++]=uint16_t(b);
    };
    if (packed.line) {
        // Match upstream's first distinct endpoint selection, but do not
        // create edges to skipped vertices or submit an incomplete line.
        vertex(0);
        const auto& first = *p.Vertices[0];
        for (unsigned i=1;i<p.NumVertices;++i) {
            const auto& v = *p.Vertices[i];
            if (v.FinalPosition[0]==first.FinalPosition[0] &&
                v.FinalPosition[1]==first.FinalPosition[1]) continue;
            vertex(i);
            break;
        }
        if (packed.vertexCount==2) {
            packed.triangles[0]=0; packed.triangles[1]=1; packed.indexCount=2;
            if constexpr(EmitEdges)edge(0,1);
        }
        output=packed;
        return true;
    }
    bool center = better && p.NumVertices>3;
    // The perspective-weighted center follows the desktop algorithm.
    // Degenerate zero/negative W cannot be converted to an integer center;
    // retain normal fan triangulation for those polygons.
    for (unsigned i=0;i<p.NumVertices && center;++i)
        if (p.FinalW[i]<=0) center=false;
    if (center) {
        uint32_t cx=0,cy=0;
        float z=0,w=0,r=0,g=0,b=0,s=0,t=0;
        for (unsigned i=0;i<p.NumVertices;++i) {
            const auto& v=*p.Vertices[i];
            cx+=uint32_t(v.HiresPosition[0]); cy+=uint32_t(v.HiresPosition[1]);
            const float fw=float(p.FinalW[i])*float(p.NumVertices);
            w+=1.0f/fw;
            z+=p.WBuffer ? float(p.FinalZ[i])/fw : float(p.FinalZ[i]);
            r+=float(v.FinalColor[0]>>1)/fw; g+=float(v.FinalColor[1]>>1)/fw;
            b+=float(v.FinalColor[2]>>1)/fw;
            s+=float(v.TexCoords[0])/fw; t+=float(v.TexCoords[1])/fw;
        }
        w=1.0f/w; z=p.WBuffer ? z*w : z/float(p.NumVertices);
        r*=w; g*=w; b*=w; s*=w; t*=w;
        auto unsignedRange=[](float v) { return std::isfinite(v) && v>=0 && double(v)<4294967296.0; };
        auto texRange=[](float v) { return std::isfinite(v) && v>=-32768.0f && v<=32767.0f; };
        if (unsignedRange(w)&&unsignedRange(z)&&unsignedRange(r)&&unsignedRange(g)&&unsignedRange(b)&&
            texRange(s)&&texRange(t)) {
            append(((cx/p.NumVertices)*scale)>>4,((cy/p.NumVertices)*scale)>>4,
                   uint32_t(z),uint32_t(w),packColor(uint32_t(r),uint32_t(g),uint32_t(b),alpha),
                   uint16_t(int32_t(s)),uint16_t(int32_t(t)));
        } else center=false;
    }
    const unsigned start=center ? 1u : 0u;
    for (unsigned i=0;i<p.NumVertices;++i) vertex(i);
    if (center) {
        for (unsigned i=0;i<p.NumVertices;++i)
            triangle(0,start+i,start+((i+1)%p.NumVertices));
    } else {
        for (unsigned i=2;i<p.NumVertices;++i) triangle(0,i-1,i);
    }
    // Wireframe must use the perimeter, never the artificial center.
    if constexpr(EmitEdges)
        for(unsigned i=0;i<p.NumVertices;++i)
            edge(start+i,start+((i+1)%p.NumVertices));
    output=packed;
    return true;
}

// Checked append to the actual packed engine buffers. Callers may use the
// same geometry for GLES VBO upload or Vulkan vertex/index staging.
template<bool EmitEdges=true>
inline bool appendPolygon(const PackedPolygon& p,uint32_t* vertices,size_t vertexCapacity,
                          uint16_t* indices,size_t indexCapacity,
                          uint16_t* edges,size_t edgeCapacity,
                          unsigned base) noexcept {
    if (!vertices || !indices || p.vertexCount>dsMaxPackedVertices ||
        p.indexCount>p.triangles.size() ||
        p.vertexCount>vertexCapacity || p.indexCount>indexCapacity ||
        base>65535u || p.vertexCount>65536u-base) return false;
    if constexpr(EmitEdges){
        if(!edges||p.edgeCount>p.edges.size()||p.edgeCount>edgeCapacity)return false;
        for(unsigned i=0;i<p.edgeCount;++i)if(p.edges[i]>=p.vertexCount)return false;
    }else if(p.edgeCount)return false;
    for(unsigned i=0;i<p.indexCount;++i)if(p.triangles[i]>=p.vertexCount)return false;
    for(unsigned i=0;i<p.vertexCount*dsVertexWords;++i)vertices[i]=p.vertices[i];
    for(unsigned i=0;i<p.indexCount;++i)indices[i]=uint16_t(base+p.triangles[i]);
    if constexpr(EmitEdges)
        for(unsigned i=0;i<p.edgeCount;++i)edges[i]=uint16_t(base+p.edges[i]);
    return true;
}

} // namespace ambient::melonds
