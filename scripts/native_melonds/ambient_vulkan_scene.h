// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_ds_frame.h"
#include "ambient_vulkan_raster.h"

namespace ambient::melonds::vk {

inline RasterState sceneState(const DsDrawPacket& d) noexcept {
    RasterState s;
    s.topology=d.line?VK_PRIMITIVE_TOPOLOGY_LINE_LIST:VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
    s.depth.depthTestEnable=d.pass!=DsPass::ResetShadow;
    s.depth.depthWriteEnable=d.depthWrite;
    s.depth.depthCompareOp=d.depthEqual?VK_COMPARE_OP_LESS_OR_EQUAL:VK_COMPARE_OP_LESS;
    s.depth.stencilTestEnable=VK_TRUE;
    auto& stencil=s.depth.front;
    stencil.compareOp=VK_COMPARE_OP_ALWAYS;
    stencil.failOp=stencil.depthFailOp=VK_STENCIL_OP_KEEP;
    stencil.passOp=VK_STENCIL_OP_REPLACE;
    constexpr VkColorComponentFlags rg=VK_COLOR_COMPONENT_R_BIT|VK_COLOR_COMPONENT_G_BIT;
    constexpr VkColorComponentFlags b=VK_COLOR_COMPONENT_B_BIT;
    s.color[1].colorWriteMask=d.pass==DsPass::Opaque?(rg|(d.fog?b:0u)):(d.fog?b:0u);
    bool blend=false,masked=false;
    switch(d.pass) {
    case DsPass::Opaque:break;
    case DsPass::BackgroundMask:
        stencil.compareOp=VK_COMPARE_OP_EQUAL;
        stencil.depthFailOp=VK_STENCIL_OP_INVERT;stencil.passOp=VK_STENCIL_OP_KEEP;
        masked=true;break;
    case DsPass::BackgroundShadow:
    case DsPass::BackgroundTranslucent:
        stencil.compareOp=VK_COMPARE_OP_EQUAL;stencil.passOp=VK_STENCIL_OP_INVERT;
        blend=d.pass==DsPass::BackgroundShadow;break;
    case DsPass::ResetShadow:
        s.depth.depthCompareOp=VK_COMPARE_OP_ALWAYS;masked=true;break;
    case DsPass::Mask:
        stencil.depthFailOp=VK_STENCIL_OP_REPLACE;stencil.passOp=VK_STENCIL_OP_KEEP;
        masked=true;break;
    case DsPass::RejectShadowSameId:
        stencil.compareOp=VK_COMPARE_OP_EQUAL;stencil.passOp=VK_STENCIL_OP_ZERO;
        masked=true;break;
    case DsPass::Shadow:
        stencil.compareOp=VK_COMPARE_OP_EQUAL;blend=true;break;
    case DsPass::Translucent:
        stencil.compareOp=VK_COMPARE_OP_NOT_EQUAL;blend=true;break;
    }
    s.depth.back=stencil;
    if(masked)s.color[0].colorWriteMask=s.color[1].colorWriteMask=0;
    if(blend) {
        auto& a=s.color[0];
        a.blendEnable=VK_TRUE;
        a.srcColorBlendFactor=d.alphaBlend?VK_BLEND_FACTOR_SRC_ALPHA:VK_BLEND_FACTOR_ONE;
        a.dstColorBlendFactor=d.alphaBlend?VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA:VK_BLEND_FACTOR_ZERO;
        a.colorBlendOp=VK_BLEND_OP_ADD;
        a.srcAlphaBlendFactor=a.dstAlphaBlendFactor=VK_BLEND_FACTOR_ONE;
        a.alphaBlendOp=VK_BLEND_OP_MAX;
        // The attribute shader emits alpha=1 for all surviving pixels,
        // so its fog component is a replace, not a color blend.
    }
    return s;
}

// One instance per compatible DS MRT/depth render pass. Owns the cached
// graphics variants and Z/W shader layouts. The caller must retire queued
// users before reset (e.g. at context destruction or resolution change).
class SceneRaster {
public:
    SceneRaster()=default;
    SceneRaster(const SceneRaster&)=delete;
    SceneRaster& operator=(const SceneRaster&)=delete;
    ~SceneRaster(){reset();}
    VkResult initialize(VkDevice device,VkRenderPass pass,VkPipelineCache cache,
                        const RasterSpec& clear,const RasterSpec& z,const RasterSpec& w,
                        const RasterSpec* bitmap=nullptr) noexcept {
        if(device_||!device||!pass||clear.colorCount!=2||z.colorCount!=2||w.colorCount!=2||
           clear.push.size!=40||z.push.size!=4||w.push.size!=4||
           z.stride!=28||w.stride!=28||clear.stride!=8)
            return VK_ERROR_INITIALIZATION_FAILED;
        device_=device;pass_=pass;cache_=cache;
        auto r=clear_.initialize(device,clear);
        if(r==VK_SUCCESS)r=z_.initialize(device,z);
        if(r==VK_SUCCESS)r=w_.initialize(device,w);
        if(r==VK_SUCCESS&&bitmap){
            if(bitmap->colorCount!=2||bitmap->stride!=8||bitmap->push.size!=12)
                r=VK_ERROR_INITIALIZATION_FAILED;
            else r=bitmap_.initialize(device,*bitmap);
        }
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    const RasterProgram& polygonProgram(bool wbuffer) const noexcept{return wbuffer?w_:z_;}
    size_t pipelineCount() const noexcept{return used_;}
    const RasterProgram& bitmapProgram() const noexcept{return bitmap_;}

    // Clear the real color, attributes, depth and stencil in the same pass
    // as the polygons. Bitmap descriptors refer to the decoded VRAM images.
    VkResult recordClear(VkCommandBuffer cmd,uint32_t display,uint32_t attr1,uint32_t attr2,
                         VkBuffer rectangle,VkDeviceSize offset,const VkViewport& viewport,
                         const VkRect2D& scissor,VkDescriptorSet bitmapSet=VK_NULL_HANDLE) noexcept {
        if(!device_)return VK_ERROR_INITIALIZATION_FAILED;
        const bool bitmap=(display&(1u<<14))!=0;
        auto& program=bitmap?bitmap_:clear_;
        if(!program.spec()||(bitmap&&!bitmapSet))return VK_ERROR_INITIALIZATION_FAILED;
        auto& pipeline=clearPipelines_[bitmap?1:0];
        if(!pipeline){
            RasterState state;
            state.depth.depthTestEnable=state.depth.depthWriteEnable=VK_TRUE;
            state.depth.depthCompareOp=VK_COMPARE_OP_ALWAYS;
            state.depth.stencilTestEnable=VK_TRUE;
            auto& stencil=state.depth.front;
            stencil.compareOp=VK_COMPARE_OP_ALWAYS;
            stencil.failOp=stencil.depthFailOp=stencil.passOp=VK_STENCIL_OP_REPLACE;
            state.depth.back=stencil;
            const auto r=program.createPipeline(pass_,0,state,cache_,pipeline);
            if(r!=VK_SUCCESS)return r;
        }
        const auto plain=clearPlane(attr1,attr2);
        const auto image=clearBitmap(attr1,attr2);
        const void* push=bitmap?static_cast<const void*>(&image):static_cast<const void*>(plain.data());
        return program.record(cmd,pipeline,bitmap?bitmapSet:VK_NULL_HANDLE,rectangle,offset,
            VK_NULL_HANDLE,0,6,viewport,scissor,push,bitmap?sizeof(image):sizeof(uint32_t)*plain.size(),
            0xff,0xff,0xff)?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
    }

    // Records into an already active DS color/attribute/depth render pass.
    // Descriptor resolver returns a set with the actual texture/capture views
    // and UBO for the selected Z/W program. It must not mutate in-flight sets.
    template<class Resolve>
    VkResult record(VkCommandBuffer cmd,bool wbuffer,const DsPolygonDraw* polygons,size_t count,
                    uint32_t indexLimit,uint32_t display,uint32_t clearAttr,
                    VkBuffer vertices,VkDeviceSize vertexOffset,VkBuffer indices,VkDeviceSize indexOffset,
                    VkBuffer rectangle,VkDeviceSize rectOffset,const VkViewport& viewport,
                    const VkRect2D& scissor,Resolve&& resolve) {
        if(!device_||!cmd||!vertices||!indices||!rectangle||indexOffset%2)
            return VK_ERROR_INITIALIZATION_FAILED;
        VkResult status=VK_SUCCESS;
        const bool ok=planDsScene(polygons,count,indexLimit,display,clearAttr,[&](const DsDrawPacket& d){
            const bool resetMask=d.pass==DsPass::ResetShadow;
            auto& program=resetMask?clear_:(wbuffer?w_:z_);
            VkPipeline pipeline{};
            status=getPipeline(program,d,resetMask?2u:(wbuffer?1u:0u),pipeline);
            if(status!=VK_SUCCESS)return false;
            bool recorded=false;
            if(resetMask) {
                alignas(16) const uint32_t push[10]{};
                recorded=program.record(cmd,pipeline,VK_NULL_HANDLE,rectangle,rectOffset,
                    VK_NULL_HANDLE,0,6,viewport,scissor,push,sizeof(push),
                    d.stencilCompare,d.stencilWrite,d.stencilReference);
            } else {
                const int32_t mode=d.shaderMode();
                const auto set=resolve(d,program);
                recorded=program.record(cmd,pipeline,set,vertices,vertexOffset,indices,
                    indexOffset+VkDeviceSize(d.firstIndex)*2,d.indexCount,viewport,scissor,
                    &mode,sizeof(mode),d.stencilCompare,d.stencilWrite,d.stencilReference);
            }
            if(!recorded)status=VK_ERROR_INITIALIZATION_FAILED;
            return recorded;
        });
        return ok?VK_SUCCESS:(status==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:status);
    }
    // Real emulator frame overload: no caller-side reconstruction of
    // polygon render keys, texture IDs, index ranges or DS registers.
    template<class Resolve>
    VkResult recordFrame(VkCommandBuffer cmd,const DsFrameGeometry& frame,
                         VkBuffer vertices,VkDeviceSize vertexOffset,VkBuffer indices,VkDeviceSize indexOffset,
                         VkBuffer rectangle,VkDeviceSize rectOffset,const VkViewport& viewport,
                         const VkRect2D& scissor,Resolve&& resolve) {
        if(!frame.valid)return VK_ERROR_INITIALIZATION_FAILED;
        return record(cmd,frame.wbuffer,frame.draws.data(),frame.drawCount,frame.indexCount,
                      frame.display,frame.clearAttr1,vertices,vertexOffset,indices,indexOffset,
                      rectangle,rectOffset,viewport,scissor,resolve);
    }
    void reset() noexcept {
        if(device_)for(size_t i=0;i<used_;++i)
            vkDestroyPipeline(device_,entries_[i].pipeline,nullptr);
        used_=0;
        if(device_)for(auto& pipeline:clearPipelines_)if(pipeline)vkDestroyPipeline(device_,pipeline,nullptr);
        clearPipelines_={};
        bitmap_.reset();clear_.reset();z_.reset();w_.reset();
        device_=VK_NULL_HANDLE;pass_=VK_NULL_HANDLE;cache_=VK_NULL_HANDLE;
    }
private:
    struct Entry{uint32_t key=0;VkPipeline pipeline=VK_NULL_HANDLE;};
    VkResult getPipeline(const RasterProgram& program,const DsDrawPacket& d,unsigned shader,
                         VkPipeline& result) noexcept {
        // Stencil reference and masks are dynamic; polygon IDs never create
        // new pipelines. No hash of padded Vulkan structs or pointer fields.
        const uint32_t key=uint32_t(d.pass)|(shader<<4)|(uint32_t(d.line)<<6)|
            (uint32_t(d.depthEqual)<<7)|(uint32_t(d.depthWrite)<<8)|
            (uint32_t(d.fog)<<9)|(uint32_t(d.alphaBlend)<<10);
        for(size_t i=0;i<used_;++i)if(entries_[i].key==key){
            result=entries_[i].pipeline;return VK_SUCCESS;
        }
        if(used_==entries_.size())return VK_ERROR_OUT_OF_HOST_MEMORY;
        const auto status=program.createPipeline(pass_,0,sceneState(d),cache_,result);
        if(status==VK_SUCCESS)entries_[used_++]={key,result};
        return status;
    }
    VkDevice device_=VK_NULL_HANDLE;
    VkRenderPass pass_=VK_NULL_HANDLE;
    VkPipelineCache cache_=VK_NULL_HANDLE;
    RasterProgram clear_,z_,w_,bitmap_;
    std::array<VkPipeline,2> clearPipelines_{};
    std::array<Entry,512> entries_{};
    size_t used_=0;
};
} // namespace ambient::melonds::vk
