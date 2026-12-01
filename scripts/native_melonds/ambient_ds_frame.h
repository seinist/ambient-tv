// SPDX-License-Identifier: GPL-3.0-or-later
// Backend-independent DS render-state extraction. Based on melonDS
// GPU3D_OpenGL.cpp, Copyright 2016-2026 melonDS team.
#pragma once
#include "ambient_ds_geometry.h"
#include "ambient_ds_scene.h"
#include "ambient_ds_capture_range.h"
#include "ambient_ds_clear_bitmap.h"
#include "ambient_ds_texture_prune.h"
#include <cstddef>

namespace ambient::melonds {

constexpr uint32_t dsCapture128=0xffffffffu,dsCapture256=0xfffffffeu;
struct DsTextureSelection {
    uint32_t handle=0,layer=0xffffffffu;
};

inline int capturedTextureOwner(uint32_t param,const int* capture,bool nativeMetadata=true) noexcept {
    if(((param>>26)&7u)!=7)return -1;
    const auto width=textureWidth(param),height=textureHeight(param),address=param&0xffffu;
    if(width!=128&&width!=256)return -1;
    return nativeMetadata?selectCaptureRange(capture,15,15,address<<3,width*height*2,width):
        selectLegacyCaptureRange(capture,15,15,address<<3,width*height*2);
}

// Reuse melonDS's actual generic Texcache decoder, including compressed
// textures, palette tracking and VRAM dirtiness. Only the loader differs.
class DsTextureResolver {
public:
    template<class Cache>
    bool resolve(uint32_t param,uint32_t palette,bool enabled,const int* capture,
                 Cache& cache,DsTextureSelection& result,bool nativeMetadata=true) {
        if(!capture)return false;
        // The resolver lives within one polygon build; capture metadata
        // and upstream texture validity are stable for that build.
        // Canonicalize exactly the fields ignored by upstream Texcache.
        const auto canonical=textureCacheKey(param,palette);
        auto key=uint32_t(canonical);
        palette=uint32_t(canonical>>32);
        auto format=(key>>26)&7u;
        if(!enabled||!format){key=0;palette=0;format=0;}
        if(valid_&&key==param_&&palette==palette_&&nativeMetadata==nativeMetadata_){
            result=previous_;return true;
        }
        // Direct-mapped bounded cache: repeated non-adjacent polygons
        // avoid an upstream unordered-map lookup or capture-range scan.
        // Collisions only replace entries; they cannot change selection.
        uint32_t hash=key^(palette*0x9e3779b9u)^(nativeMetadata?0x85ebca6bu:0u);
        hash^=hash>>16;hash*=0x7feb352du;hash^=hash>>15;
        auto& entry=entries_[hash&(entries_.size()-1)];
        if(entry.valid&&entry.param==key&&entry.palette==palette&&entry.nativeMetadata==nativeMetadata){
            remember(key,palette,nativeMetadata,entry.selection);
            result=entry.selection;return true;
        }
        DsTextureSelection next{};
        if(enabled&&format){
            const auto width=textureWidth(key),address=key&0xffffu;
            const int captured=capturedTextureOwner(key,capture,nativeMetadata);
            if(captured>=0){
                if(width==128){
                    next.handle=dsCapture128;
                    next.layer=uint32_t(captured)|(((address>>5)&0x7fu)<<20);
                }else{
                    next.handle=dsCapture256;
                    next.layer=uint32_t(captured>>2)|(((address>>6)&0xffu)<<20);
                }
            }else{
                uint32_t* helper=nullptr;
                cache.GetTexture(key,palette,next.handle,next.layer,helper);
                if(!next.handle||next.handle>=dsCapture256||next.layer>63)return false;
                next.layer|=0xffff0000u;
            }
        }
        entry={key,palette,next,nativeMetadata,true};
        remember(key,palette,nativeMetadata,next);
        result=next;return true;
    }
private:
    void remember(uint32_t key,uint32_t palette,bool nativeMetadata,DsTextureSelection selection) noexcept {
        param_=key;palette_=palette;nativeMetadata_=nativeMetadata;valid_=true;previous_=selection;
    }
    struct Entry {
        uint32_t param=0,palette=0;
        DsTextureSelection selection{};
        bool nativeMetadata=false,valid=false;
    };
    std::array<Entry,128> entries_{};
    uint32_t param_=0,palette_=0;
    bool valid_=false,nativeMetadata_=true;
    DsTextureSelection previous_{};
};

struct alignas(16) DsShaderConfig {
    float screen[2]{};
    uint32_t display=0,pad=0;
    float toon[32][4]{},edge[8][4]{},fogColor[4]{},fogDensity[34][4]{};
    uint32_t fogOffset=0,fogShift=0,padding[2]{};
};
static_assert(sizeof(DsShaderConfig)==1232&&offsetof(DsShaderConfig,toon)==16&&
              offsetof(DsShaderConfig,edge)==528&&offsetof(DsShaderConfig,fogColor)==656&&
              offsetof(DsShaderConfig,fogDensity)==672&&offsetof(DsShaderConfig,fogOffset)==1216,
              "pinned DS std140 3D shader config");

template<class Gpu3D>
DsShaderConfig shaderConfig(const Gpu3D& gpu,uint32_t width,uint32_t height) noexcept {
    DsShaderConfig result{};
    result.screen[0]=float(width);result.screen[1]=float(height);
    result.display=gpu.RenderDispCnt;
    auto color=[](uint32_t c,float* out){
        for(unsigned i=0;i<4;++i)out[i]=float((c>>(i==3?16:i*5))&31u)/31.0f;
    };
    for(unsigned i=0;i<32;++i)color(gpu.RenderToonTable[i],result.toon[i]);
    for(unsigned i=0;i<8;++i)color(gpu.RenderEdgeTable[i],result.edge[i]);
    color(gpu.RenderFogColor,result.fogColor);
    for(unsigned i=0;i<34;++i)result.fogDensity[i][0]=float(gpu.RenderFogDensityTable[i])/127.0f;
    result.fogOffset=gpu.RenderFogOffset;result.fogShift=gpu.RenderFogShift;
    return result;
}

inline std::array<uint32_t,10> clearPlane(uint32_t attr1,uint32_t attr2) noexcept {
    return {{((attr2&0x7fffu)*0x200u)+0x1ffu,0,0,0,
             attr1&31u,(attr1>>5)&31u,(attr1>>10)&31u,(attr1>>16)&31u,
             (attr1>>24)&63u,(attr1>>15)&1u}};
}
struct ClearBitmapPush {
    float x=0,y=0;
    uint32_t id=0;
};
static_assert(sizeof(ClearBitmapPush)==12);
inline ClearBitmapPush clearBitmap(uint32_t attr1,uint32_t attr2) noexcept {
    return {float((attr2>>16)&255u)/256.0f,float((attr2>>24)&255u)/256.0f,(attr1>>24)&63u};
}
// Own this in the renderer, not on the emulation stack. Maximum DS
// polygon count times the worst clipped polygon + perspective center.
class DsFrameGeometry {
public:
    static constexpr unsigned maxPolygons=2048;
    static constexpr unsigned maxVertices=maxPolygons*dsMaxPackedVertices;
    static constexpr unsigned maxIndices=maxPolygons*dsMaxPolygonVertices*3;
    // Native Vulkan uses the same triangle/line topology as GLES, but
    // never uploads the separate perimeter index stream.
    std::array<uint32_t,maxVertices*dsVertexWords> vertices{};
    std::array<uint16_t,maxIndices> indices{};
    std::array<DsPolygonDraw,maxPolygons> draws{};
    DsShaderConfig config{};
    uint32_t vertexCount=0,indexCount=0,drawCount=0,display=0,clearAttr1=0,clearAttr2=0;
    bool valid=false,wbuffer=false;

    // Collect keys before decoding and before evicting any cached layer.
    // Use the same capture qualification as the real resolver so
    // directly sampled GPU captures do not inflate the decoder demand.
    template<class Gpu3D>
    static bool requiredTextures(const Gpu3D& gpu,const int (&capture)[16],
                                 std::array<uint64_t,maxPolygons>& keys,size_t& count) noexcept {
        count=0;
        if(gpu.RenderNumPolygons>maxPolygons)return false;
        if(!(gpu.RenderDispCnt&1u))return true;
        for(unsigned i=0;i<gpu.RenderNumPolygons;++i){
            const auto* p=gpu.RenderPolygonRAM[i];
            if(!p)return false;
            if(p->Degenerate||!((p->TexParam>>26)&7u)||
               capturedTextureOwner(p->TexParam,capture)>=0)continue;
            keys[count++]=textureCacheKey(p->TexParam,p->TexPalette);
        }
        std::sort(keys.begin(),keys.begin()+count);
        count=size_t(std::unique(keys.begin(),keys.begin()+count)-keys.begin());
        return true;
    }

    // Gpu3D is the actual melonDS GPU3D (public RenderPolygonRAM and
    // emulated registers); Cache is its existing Texcache template.
    template<class Gpu3D,class Cache>
    bool prepare(const Gpu3D& gpu,Cache& cache,const int (&capture)[16],
                 unsigned scale,bool better) {
        valid=false;vertexCount=indexCount=drawCount=0;wbuffer=false;
        if(!scale||scale>64||gpu.RenderNumPolygons>maxPolygons)return false;
        display=gpu.RenderDispCnt;clearAttr1=gpu.RenderClearAttr1;clearAttr2=gpu.RenderClearAttr2;
        config=shaderConfig(gpu,256*scale,192*scale);
        DsTextureResolver resolver;
        for(unsigned i=0;i<gpu.RenderNumPolygons;++i){
            const auto* p=gpu.RenderPolygonRAM[i];
            if(!p)return false;
            if(p->Degenerate)continue;
            if(!drawCount)wbuffer=p->WBuffer;
            else if(wbuffer!=p->WBuffer)return false;
            DsTextureSelection texture;
            if(!resolver.resolve(p->TexParam,p->TexPalette,(display&1u)!=0,capture,cache,texture))
                return false;
            PackedPolygon packed;
            if(!packPolygon<false>(*p,scale,better,texture.layer,packed)||
               !appendPolygon<false>(packed,vertices.data()+vertexCount*dsVertexWords,maxVertices-vertexCount,
                                     indices.data()+indexCount,maxIndices-indexCount,
                                     nullptr,0,vertexCount))return false;
            auto& d=draws[drawCount++];
            d={};d.firstIndex=indexCount;d.indexCount=packed.indexCount;
            d.renderKey=polygonRenderKey(*p,(display&1u)!=0);d.attr=p->Attr;
            d.texture=texture.handle;d.repeat=(p->TexParam>>16)&15u;
            d.line=packed.line;d.translucent=p->Translucent;
            d.shadow=p->IsShadow;d.shadowMask=p->IsShadowMask;
            vertexCount+=packed.vertexCount;indexCount+=packed.indexCount;
        }
        valid=true;return true;
    }
};
static_assert(DsFrameGeometry::maxVertices<65536,"DS index ABI");

} // namespace ambient::melonds
