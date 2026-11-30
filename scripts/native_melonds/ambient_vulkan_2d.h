// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_raster.h"
#include "ambient_ds_capture.h"
#include "ambient_ds_scanline.h"
#include "ambient_ds_layers.h"
#include "ambient_ds_sprites.h"

namespace ambient::melonds::vk {

// Each pass is initialized for a compatible render target. Images,
// frame-local descriptor sets and immutable upload slices are owned by the
// renderer; the caller must retire GPU users before destruction.
class NativeDrawPass {
public:
    NativeDrawPass()=default;
    NativeDrawPass(const NativeDrawPass&)=delete;
    NativeDrawPass& operator=(const NativeDrawPass&)=delete;
    ~NativeDrawPass(){reset();}
    VkResult initialize(VkDevice device,VkRenderPass pass,VkPipelineCache cache,
                        const RasterSpec& spec,const RasterState* states,
                        unsigned count=1,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(device_||!device||!pass||!states||!count||count>pipelines_.size())
            return VK_ERROR_INITIALIZATION_FAILED;
        device_=device;
        auto r=program_.initialize(device,spec,health);
        for(unsigned i=0;i<count&&r==VK_SUCCESS;++i)
            r=program_.createPipeline(pass,0,states[i],cache,pipelines_[i],health);
        if(r!=VK_SUCCESS){reset();return r;}
        count_=count;
        return VK_SUCCESS;
    }
    const RasterProgram& program() const noexcept{return program_;}
    bool record(VkCommandBuffer cmd,unsigned variant,VkDescriptorSet set,VkBuffer vertices,
                VkDeviceSize offset,uint32_t count,VkExtent2D extent,const VkRect2D& scissor,
                const void* push=nullptr,uint32_t bytes=0) const noexcept {
        if(program_.deviceLost()||variant>=count_||!extent.width||!extent.height||
           scissor.offset.x<0||scissor.offset.y<0||
           uint64_t(scissor.offset.x)+scissor.extent.width>extent.width||
           uint64_t(scissor.offset.y)+scissor.extent.height>extent.height)
            return false;
        const VkViewport viewport{0,0,float(extent.width),float(extent.height),0,1};
        return program_.record(cmd,pipelines_[variant],set,vertices,offset,VK_NULL_HANDLE,0,
                               count,viewport,scissor,push,bytes);
    }
    void reset() noexcept {
        if(device_)for(auto p:pipelines_)if(p)vkDestroyPipeline(device_,p,nullptr);
        pipelines_={};count_=0;program_.reset();device_=VK_NULL_HANDLE;
    }
private:
    VkDevice device_=VK_NULL_HANDLE;
    RasterProgram program_;
    std::array<VkPipeline,3> pipelines_{};
    unsigned count_=0;
};

inline bool dsScanlineRegion(unsigned scale,int first,int last,VkExtent2D& extent,
                             VkRect2D& rect) noexcept {
    if(!scale||scale>64||first<0||last>192||first>=last)return false;
    extent={256u*scale,192u*scale};
    rect={{0,int32_t(first*scale)},{extent.width,uint32_t(last-first)*scale}};
    return true;
}

class Scene2DRaster {
public:
    VkResult initialize(VkDevice device,VkPipelineCache cache,
                        VkRenderPass bgTarget,VkRenderPass spritePreTarget,
                        VkRenderPass spriteTarget,VkRenderPass compositorTarget,
                        const RasterSpec& bg,const RasterSpec& spritePre,
                        const RasterSpec& sprite,const RasterSpec& compositor,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(bg_.program().spec()||bg.push.size!=4||bg.colorCount!=1||bg.stride!=8||
           spritePre.push.size||spritePre.colorCount!=1||spritePre.stride!=6||
           sprite.push.size!=4||sprite.colorCount!=2||sprite.stride!=10||
           compositor.push.size!=4||compositor.colorCount!=1||compositor.stride!=8)
            return VK_ERROR_INITIALIZATION_FAILED;
        const RasterState plain;
        const auto spriteStates=spritePassStates();
        auto r=bg_.initialize(device,bgTarget,cache,bg,&plain,1,health);
        if(r==VK_SUCCESS)r=pre_.initialize(device,spritePreTarget,cache,spritePre,&plain,1,health);
        if(r==VK_SUCCESS)r=sprite_.initialize(device,spriteTarget,cache,sprite,spriteStates.data(),3,health);
        if(r==VK_SUCCESS)r=compositor_.initialize(device,compositorTarget,cache,compositor,&plain,1,health);
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    const RasterProgram& backgroundProgram() const noexcept{return bg_.program();}
    const RasterProgram& spritePreProgram() const noexcept{return pre_.program();}
    const RasterProgram& spriteProgram() const noexcept{return sprite_.program();}
    const RasterProgram& compositorProgram() const noexcept{return compositor_.program();}

    static std::array<RasterState,3> spritePassStates() noexcept {
        std::array<RasterState,3> s{};
        // Transparent mosaic flags, OBJ-window mask, then visible sprite
        // color/depth. Exactly the GLES per-attachment masks.
        s[0].color[0].colorWriteMask=0;
        s[0].color[1].colorWriteMask=VK_COLOR_COMPONENT_G_BIT|VK_COLOR_COMPONENT_A_BIT;
        s[1].color[0].colorWriteMask=0;
        s[1].color[1].colorWriteMask=VK_COLOR_COMPONENT_B_BIT;
        s[2].color[1].colorWriteMask=VK_COLOR_COMPONENT_R_BIT|VK_COLOR_COMPONENT_G_BIT|VK_COLOR_COMPONENT_A_BIT;
        s[2].depth.depthTestEnable=s[2].depth.depthWriteEnable=VK_TRUE;
        s[2].depth.depthCompareOp=VK_COMPARE_OP_LESS;
        return s;
    }

    bool recordBackground(VkCommandBuffer cmd,const DsLayerConfig& config,unsigned layer,
                          VkDescriptorSet set,VkBuffer rect,VkDeviceSize offset) const noexcept {
        if(bg_.program().deviceLost()||layer>=4)return false;
        const auto& bg=config.uBGConfig[layer];
        if(bg.Type>=6)return true; // 3D/capture texture selected at compositing
        if(!bg.Size[0]||!bg.Size[1]||bg.Size[0]>1024||bg.Size[1]>1024)return false;
        const VkExtent2D extent{bg.Size[0],bg.Size[1]};
        return bg_.record(cmd,0,set,rect,offset,6,extent,{{0,0},extent},&layer,4);
    }
    bool recordSpritePre(VkCommandBuffer cmd,VkDescriptorSet set,VkBuffer vertices,
                         VkDeviceSize offset,uint32_t count) const noexcept {
        if(pre_.program().deviceLost())return false;
        if(!count)return true;
        constexpr VkExtent2D extent{1024,512};
        return count<=maxSpritePreVertices&&count%6==0&&
            pre_.record(cmd,0,set,vertices,offset,count,extent,{{0,0},extent});
    }

    // Clear just the current scanline chunk, preserving earlier output.
    // The active pass must have two color attachments and a depth target.
    bool recordSprites(VkCommandBuffer cmd,unsigned scale,int first,int last,bool mosaic,
                       VkDescriptorSet set,VkBuffer vertices,VkDeviceSize normalOffset,
                       uint32_t normalCount,VkDeviceSize windowOffset,uint32_t windowCount) const noexcept {
        VkExtent2D extent{};VkRect2D rect{};
        if(sprite_.program().deviceLost()||!sprite_.program().spec()||!cmd||!dsScanlineRegion(scale,first,last,extent,rect)||
           normalCount>maxSpriteVertices||windowCount>maxSpriteVertices||
           normalCount%6||windowCount%6||((normalCount||windowCount)&&(!vertices||!set)))
            return false;
        VkClearAttachment clear[3]{};
        for(unsigned i=0;i<2;++i){clear[i].aspectMask=VK_IMAGE_ASPECT_COLOR_BIT;clear[i].colorAttachment=i;}
        clear[2].aspectMask=VK_IMAGE_ASPECT_DEPTH_BIT;clear[2].clearValue.depthStencil={1.f,0};
        const VkClearRect region{rect,0,1};
        vkCmdClearAttachments(cmd,3,clear,1,&region);
        if(sprite_.program().deviceLost())return false;
        const uint32_t transparent=1,opaque=0;
        if(mosaic&&normalCount&&!sprite_.record(cmd,0,set,vertices,normalOffset,normalCount,
                    extent,rect,&transparent,4))return false;
        if(windowCount&&!sprite_.record(cmd,1,set,vertices,windowOffset,windowCount,
                    extent,rect,&opaque,4))return false;
        return !normalCount||sprite_.record(cmd,2,set,vertices,normalOffset,normalCount,
                    extent,rect,&opaque,4);
    }
    bool recordCompositor(VkCommandBuffer cmd,unsigned scale,int first,int last,unsigned engine,
                          bool enabled,bool forcedBlank,VkDescriptorSet set,VkBuffer vertices,
                          VkDeviceSize offset) const noexcept {
        VkExtent2D extent{};VkRect2D rect{};
        if(compositor_.program().deviceLost()||!compositor_.program().spec()||!cmd||engine>1||!dsScanlineRegion(scale,first,last,extent,rect))return false;
        if(forcedBlank||!enabled){
            VkClearAttachment clear{};
            clear.aspectMask=VK_IMAGE_ASPECT_COLOR_BIT;
            const float value=(enabled||engine)?1.f:0.f;
            clear.clearValue.color.float32[0]=clear.clearValue.color.float32[1]=
                clear.clearValue.color.float32[2]=value;
            clear.clearValue.color.float32[3]=1.f;
            const VkClearRect region{rect,0,1};
            vkCmdClearAttachments(cmd,1,&clear,1,&region);
            return !compositor_.program().deviceLost();
        }
        return compositor_.record(cmd,0,set,vertices,offset,6,extent,rect,&scale,4);
    }
    void reset() noexcept {compositor_.reset();sprite_.reset();pre_.reset();bg_.reset();}
private:
    NativeDrawPass bg_,pre_,sprite_,compositor_;
};

class CaptureRaster {
public:
    VkResult initialize(VkDevice device,VkPipelineCache cache,VkRenderPass captureTarget,
                        VkRenderPass downscaleTarget,const RasterSpec& capture,
                        const RasterSpec& downscale,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(capture_.program().spec()||capture.push.size||capture.stride!=8||capture.colorCount!=1||
           downscale.push.size!=4||downscale.stride!=8||downscale.colorCount!=1)
            return VK_ERROR_INITIALIZATION_FAILED;
        const RasterState state;
        auto r=capture_.initialize(device,captureTarget,cache,capture,&state,1,health);
        if(r==VK_SUCCESS)r=downscale_.initialize(device,downscaleTarget,cache,downscale,&state,1,health);
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    const RasterProgram& captureProgram() const noexcept{return capture_.program();}
    const RasterProgram& downscaleProgram() const noexcept{return downscale_.program();}
    bool recordCapture(VkCommandBuffer cmd,const DsCapturePlan& plan,unsigned scale,
                       VkDescriptorSet set,VkBuffer vertices,VkDeviceSize offset) const noexcept {
        if(!scale||scale>64||(plan.width!=128&&plan.width!=256)||
           plan.bufferHeight!=plan.width||(plan.vertexCount!=6&&plan.vertexCount!=12))
            return false;
        const VkExtent2D extent{uint32_t(plan.width)*scale,uint32_t(plan.bufferHeight)*scale};
        return capture_.record(cmd,0,set,vertices,offset,plan.vertexCount,extent,{{0,0},extent});
    }
    bool recordDownscale(VkCommandBuffer cmd,unsigned width,unsigned height,unsigned layer,
                         VkDescriptorSet set,VkBuffer rectangle,VkDeviceSize offset,
                         unsigned first=0,unsigned last=0) const noexcept {
        if(!last)last=height;
        if((width!=128&&width!=256)||!height||height>width||layer>=(width==128?16u:4u)||
           first>=last||last>height)return false;
        const VkExtent2D extent{width,height};
        const VkRect2D rows{{0,int32_t(first)},{width,last-first}};
        return downscale_.record(cmd,0,set,rectangle,offset,6,extent,rows,&layer,4);
    }
    void reset() noexcept {downscale_.reset();capture_.reset();}
private:
    NativeDrawPass capture_,downscale_;
};

} // namespace ambient::melonds::vk
