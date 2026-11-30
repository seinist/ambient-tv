// SPDX-License-Identifier: GPL-3.0-or-later
// Pass order and DS stencil rules derived from melonDS GPU3D_OpenGL.cpp,
// Copyright 2016-2026 melonDS team.
#pragma once
#include <array>
#include <cstddef>
#include <cstdint>

namespace ambient::melonds {

enum class DsPass : uint8_t {
    Opaque, BackgroundMask, BackgroundShadow, BackgroundTranslucent,
    ResetShadow, Mask, RejectShadowSameId, Shadow, Translucent,
};

struct DsPolygonDraw {
    uint32_t firstIndex=0, indexCount=0, renderKey=0, attr=0;
    uint32_t texture=0, repeat=0;
    bool line=false, translucent=false, shadow=false, shadowMask=false;
};

struct DsDrawPacket {
    DsPass pass=DsPass::Opaque;
    uint32_t firstIndex=0, indexCount=0, texture=0, repeat=0;
    uint8_t stencilReference=0, stencilCompare=0xff, stencilWrite=0xff;
    bool line=false, depthEqual=false, depthWrite=false, fog=false, alphaBlend=false;
    // 0 opaque, 1 translucent, 2 shadow mask, matches the original shader.
    int shaderMode() const noexcept {
        if (pass==DsPass::Opaque) return 0;
        if (pass==DsPass::Mask || pass==DsPass::BackgroundMask) return 2;
        return 1;
    }
};

// Dense, collision-free indexing of the same static raster state used
// by the Vulkan pipeline builder. Dynamic stencil IDs, masks, texture
// bindings and index ranges never affect pipeline identity.
constexpr size_t dsPipelineVariants=9u*3u*32u;
constexpr size_t dsPipelineIndex(const DsDrawPacket& d,unsigned shader) noexcept {
    const auto pass=unsigned(d.pass);
    if(pass>=9||shader>=3)return dsPipelineVariants;
    const unsigned flags=unsigned(d.line)|(unsigned(d.depthEqual)<<1)|
        (unsigned(d.depthWrite)<<2)|(unsigned(d.fog)<<3)|(unsigned(d.alphaBlend)<<4);
    return (pass*3u+shader)*32u+flags;
}

template<class Handle>
class DsPipelineCache {
public:
    size_t size() const noexcept{return used_;}
    // Publish only successfully created non-null handles. A failed
    // creation cannot occupy a slot or return a stale handle.
    template<class Create>
    bool get(const DsDrawPacket& d,unsigned shader,Handle& result,Create&& create) noexcept {
        result={};
        const auto key=dsPipelineIndex(d,shader);
        if(key>=entries_.size())return false;
        auto& entry=entries_[key];
        if(!entry){
            Handle next{};
            if(!create(next)||!next)return false;
            entry=next;++used_;
        }
        result=entry;
        return true;
    }
    template<class Destroy>
    void reset(Destroy&& destroy) noexcept {
        for(auto& entry:entries_)if(entry){destroy(entry);entry={};}
        used_=0;
    }
private:
    std::array<Handle,dsPipelineVariants> entries_{};
    size_t used_=0;
};

// Only used for a single uninterrupted scene recording, with a fixed
// viewport/scissor. Pipeline changes deliberately invalidate all cached
// bindings, including descriptor compatibility and dynamic stencil state.
template<class Pipeline,class Buffer,class Descriptor>
class DsDrawBindings {
public:
    struct Request {
        Pipeline pipeline{};
        Buffer vertices{},indices{};
        uint64_t vertexOffset=0,indexOffset=0;
        Descriptor descriptor{};
        uint32_t compare=0,write=0,reference=0;
    };
    struct Changes {
        bool pipeline=false,vertex=false,index=false,descriptor=false;
        bool compare=false,write=false,reference=false;
    };
    Changes admit(const Request& next) noexcept {
        const bool changed=!valid_||previous_.pipeline!=next.pipeline;
        Changes out{
            changed,
            changed||previous_.vertices!=next.vertices||previous_.vertexOffset!=next.vertexOffset,
            changed||previous_.indices!=next.indices||previous_.indexOffset!=next.indexOffset,
            changed||previous_.descriptor!=next.descriptor,
            changed||previous_.compare!=next.compare,
            changed||previous_.write!=next.write,
            changed||previous_.reference!=next.reference
        };
        previous_=next;valid_=true;return out;
    }
private:
    Request previous_{};
    bool valid_=false;
};

inline bool needOpaque(const DsPolygonDraw& p) noexcept {
    return (p.attr & 0x001f0000u)==0x001f0000u;
}

inline DsDrawPacket makePacket(DsPass pass,const DsPolygonDraw& p,
                               uint32_t count,uint32_t display) noexcept {
    DsDrawPacket d{};
    d.pass=pass;d.firstIndex=p.firstIndex;d.indexCount=count;
    d.texture=p.texture;d.repeat=p.repeat;d.line=p.line;
    d.depthEqual=(p.attr&(1u<<14))!=0;
    d.depthWrite=(p.attr&(1u<<11))!=0;
    d.fog=(display&(1u<<7))!=0 && !(p.attr&(1u<<15));
    d.alphaBlend=(display&(1u<<3))!=0;
    const auto id=uint8_t((p.attr>>24)&63u);
    switch(pass) {
    case DsPass::Opaque:
        d.stencilReference=id; d.depthWrite=true; d.fog=(display&(1u<<7))!=0;
        break;
    case DsPass::BackgroundMask:
        d.stencilReference=0xff;d.stencilWrite=1;d.depthWrite=false;d.depthEqual=false;
        break;
    case DsPass::BackgroundShadow:
        d.stencilReference=0xfe;d.stencilWrite=uint8_t(~(0x40u|id));
        break;
    case DsPass::BackgroundTranslucent:
        d.stencilReference=0xff;d.stencilCompare=0xfe;d.stencilWrite=uint8_t(~(0x40u|id));
        break;
    case DsPass::ResetShadow:
        d.stencilReference=0;d.stencilWrite=0x80;d.depthWrite=false;d.depthEqual=false;d.line=false;
        break;
    case DsPass::Mask:
        d.stencilReference=0x80;d.stencilCompare=0x80;d.stencilWrite=0x80;
        d.depthWrite=false;d.depthEqual=false;
        break;
    case DsPass::RejectShadowSameId:
        d.stencilReference=id;d.stencilCompare=0x3f;d.stencilWrite=0x80;d.depthWrite=false;
        break;
    case DsPass::Shadow:
        d.stencilReference=uint8_t(0xc0u|id);d.stencilCompare=0x80;d.stencilWrite=0x7f;
        break;
    case DsPass::Translucent:
        d.stencilReference=uint8_t(0x40u|id);d.stencilCompare=0x7f;d.stencilWrite=0x7f;
        break;
    }
    return d;
}

inline bool sameBatch(const DsPolygonDraw& a,const DsPolygonDraw& b) noexcept {
    return a.renderKey==b.renderKey && a.texture==b.texture && a.repeat==b.repeat &&
           a.line==b.line && a.translucent==b.translucent &&
           a.shadow==b.shadow && a.shadowMask==b.shadowMask &&
           // Guard the state bits used by the pass planner even if the
           // caller's upstream RenderKey changes in a future core update.
           ((a.attr^b.attr)&0x3f1fc800u)==0;
}

// Streams the real ordered draw packets without per-polygon heap allocation.
// All indices are checked before emission. A failed callback means the caller
// must discard its unfinished command buffer; do not submit a partial scene.
template<class Emit>
bool planDsScene(const DsPolygonDraw* polygons,size_t size,uint32_t indexLimit,
                 uint32_t display,uint32_t clearAttr,Emit&& emit) {
    if ((!polygons&&size)||size>2048) return false;
    for(size_t i=0;i<size;++i) {
        const auto& p=polygons[i];
        if(p.firstIndex>indexLimit||p.indexCount>indexLimit-p.firstIndex||
           (p.indexCount%(p.line?2u:3u))) return false;
    }
    auto batch=[&](size_t i,bool single) {
        size_t end=i+1;
        if(!single) {
            uint32_t offset=polygons[i].firstIndex+polygons[i].indexCount;
            while(end<size&&sameBatch(polygons[i],polygons[end])&&polygons[end].firstIndex==offset) {
                offset+=polygons[end].indexCount;
                ++end;
            }
        }
        return end;
    };
    auto draw=[&](DsPass pass,size_t i,size_t end) {
        const auto& p=polygons[i];
        const auto& last=polygons[end-1];
        const auto count=last.firstIndex+last.indexCount-p.firstIndex;
        return !count||emit(makePacket(pass,p,count,display));
    };
    for(size_t i=0;i<size;) {
        const auto& p=polygons[i];
        if(p.shadowMask||p.translucent){++i;continue;}
        const auto end=batch(i,false);
        if(!draw(DsPass::Opaque,i,end))return false;
        i=end;
    }
    if(!(clearAttr&0x001f0000u)) {
        for(size_t i=0;i<size;) {
            const auto& p=polygons[i];
            if(p.shadowMask) {
                const auto end=batch(i,false);
                if(!draw(DsPass::BackgroundMask,i,end))return false;
                i=end;
            } else if(p.translucent) {
                const bool opaque=needOpaque(p);
                if(opaque&&!draw(DsPass::Opaque,i,i+1))return false;
                if(p.shadow&&((p.attr^clearAttr)&0x3f000000u)){++i;continue;}
                const auto end=batch(i,opaque);
                if(!draw(p.shadow?DsPass::BackgroundShadow:DsPass::BackgroundTranslucent,i,end))
                    return false;
                i=end;
            } else ++i;
        }
    }
    for(size_t i=0;i<size;) {
        const auto& p=polygons[i];
        if(p.shadowMask) {
            // Clear bit 7 only; a full stencil clear destroys polygon IDs.
            if(!emit(makePacket(DsPass::ResetShadow,p,0,display)))return false;
            const auto end=batch(i,false);
            if(!draw(DsPass::Mask,i,end))return false;
            i=end;
        } else if(p.translucent) {
            const bool opaque=needOpaque(p);
            if(opaque&&!draw(DsPass::Opaque,i,i+1))return false;
            if(p.shadow) {
                if(!draw(DsPass::RejectShadowSameId,i,i+1)||
                   !draw(DsPass::Shadow,i,i+1))return false;
                ++i;
            } else {
                const auto end=batch(i,opaque);
                if(!draw(DsPass::Translucent,i,end))return false;
                i=end;
            }
        } else ++i;
    }
    return true;
}

} // namespace ambient::melonds
