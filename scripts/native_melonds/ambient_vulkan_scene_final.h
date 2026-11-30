// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_target.h"
#include "ambient_vulkan_descriptors.h"
#include "ambient_ds_frame.h"

namespace ambient::melonds::vk {

// Native counterpart of melonDS GLRenderer3D's final edge/fog passes.
// The color attachment is loaded, never sampled while being written. The
// attribute and depth/stencil images are transitioned together after MRT
// rendering. The caller owns the images, frame arena and queue retirement.
class SceneFinalPass {
public:
    SceneFinalPass()=default;
    SceneFinalPass(const SceneFinalPass&)=delete;
    SceneFinalPass& operator=(const SceneFinalPass&)=delete;
    ~SceneFinalPass(){reset();}

    VkResult initialize(VkDevice device,VkPipelineCache cache,VkExtent2D extent,
                        VkImageView color,VkFormat format,
                        const RasterSpec& edge,const RasterSpec& fog,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(device_||!device||edge.colorCount!=1||fog.colorCount!=1||
           edge.push.size||fog.push.size||edge.stride!=8||fog.stride!=8)
            return VK_ERROR_INITIALIZATION_FAILED;
        device_=device;health_=health;
        TargetAttachment attachment{};
        attachment.view=color;attachment.format=format;
        auto r=target_.initialize(device,extent,&attachment,1,nullptr,health);
        if(r==VK_SUCCESS)r=edge_.initialize(device,edge,health);
        if(r==VK_SUCCESS)r=fog_.initialize(device,fog,health);
        if(r==VK_SUCCESS)r=edge_.createPipeline(target_.pass(),0,edgeState(),cache,pipelines_[0],health);
        if(r==VK_SUCCESS)r=fog_.createPipeline(target_.pass(),0,fogState(false),cache,pipelines_[1],health);
        if(r==VK_SUCCESS)r=fog_.createPipeline(target_.pass(),0,fogState(true),cache,pipelines_[2],health);
        if(r!=VK_SUCCESS){reset();return r;}
        extent_=extent;colorView_=color;
        return VK_SUCCESS;
    }
    static RasterState edgeState() noexcept {
        RasterState s;
        auto& a=s.color[0];
        a.blendEnable=VK_TRUE;
        a.srcColorBlendFactor=VK_BLEND_FACTOR_SRC_ALPHA;
        a.dstColorBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        a.srcAlphaBlendFactor=VK_BLEND_FACTOR_ZERO;
        a.dstAlphaBlendFactor=VK_BLEND_FACTOR_ONE;
        return s;
    }
    static RasterState fogState(bool alphaOnly) noexcept {
        RasterState s;
        auto& a=s.color[0];
        a.blendEnable=VK_TRUE;
        a.srcColorBlendFactor=alphaOnly?VK_BLEND_FACTOR_ZERO:VK_BLEND_FACTOR_CONSTANT_COLOR;
        a.dstColorBlendFactor=alphaOnly?VK_BLEND_FACTOR_ONE:VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        s.dynamicBlendConstants=true;
        a.srcAlphaBlendFactor=VK_BLEND_FACTOR_CONSTANT_ALPHA;
        a.dstAlphaBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        return s;
    }

    // Input layouts: COLOR_ATTACHMENT_OPTIMAL (color/attr),
    // DEPTH_STENCIL_ATTACHMENT_OPTIMAL (depth). On successful recording
    // with an enabled effect, attr and depth become read-only; color
    // remains COLOR_ATTACHMENT_OPTIMAL. No-op if neither effect is enabled.
    VkResult record(VkCommandBuffer cmd,uint32_t display,const DsShaderConfig& config,
                    DescriptorArena& arena,const VkDescriptorBufferInfo& uniform,
                    const RasterImage& color,const RasterImage& attr,const RasterImage& depth,
                    VkSampler sampler,VkBuffer rectangle,VkDeviceSize offset) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!(display&0xa0u))return VK_SUCCESS;
        if(!device_||!cmd||!rectangle||!sampler||!color.image()||!attr.image()||
           !depth.image()||color.view()!=colorView_||!uniform.buffer||uniform.range<sizeof(DsShaderConfig)||
           color.extent().width!=extent_.width||color.extent().height!=extent_.height||
           attr.extent().width!=extent_.width||attr.extent().height!=extent_.height||
           depth.extent().width!=extent_.width||depth.extent().height!=extent_.height||
           config.display!=display)
            return VK_ERROR_INITIALIZATION_FAILED;
        const VkDescriptorImageInfo images[]{
            {sampler,depth.view(),VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL},
            {sampler,attr.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL}};
        VkDescriptorSet sets[2]{};
        // Resolve descriptors before touching command-buffer/image state.
        for(unsigned i=0;i<2;++i){
            if(!(display&(i?0x80u:0x20u)))continue;
            const auto& program=i?fog_:edge_;
            const auto r=arena.allocate(program,sets[i]);
            if(r!=VK_SUCCESS)return r;
            if(!arena.writeUniform(program,sets[i],0,uniform)||
               !arena.writeImages(program,sets[i],1,images,1)||
               !arena.writeImages(program,sets[i],2,images+1,1))
                return health_&&health_->lost()?VK_ERROR_DEVICE_LOST:VK_ERROR_INITIALIZATION_FAILED;
        }
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        VkImageMemoryBarrier barriers[3]{};
        for(auto& b:barriers){
            b.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
            b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
            b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
            b.oldLayout=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
            b.srcAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        }
        barriers[0].image=color.image();
        barriers[0].newLayout=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        barriers[0].dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        barriers[1].image=attr.image();
        barriers[1].newLayout=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        barriers[1].dstAccessMask=VK_ACCESS_SHADER_READ_BIT;
        barriers[2].image=depth.image();
        barriers[2].subresourceRange.aspectMask=VK_IMAGE_ASPECT_DEPTH_BIT|VK_IMAGE_ASPECT_STENCIL_BIT;
        barriers[2].oldLayout=VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
        barriers[2].newLayout=VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL;
        barriers[2].srcAccessMask=VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        barriers[2].dstAccessMask=VK_ACCESS_SHADER_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|
            VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT|VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
            VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            0,0,nullptr,0,nullptr,3,barriers);

        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        VkClearValue unused{};
        if(!target_.begin(cmd,&unused,1))return health_&&health_->lost()?VK_ERROR_DEVICE_LOST:VK_ERROR_INITIALIZATION_FAILED;
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        const VkViewport viewport{0,0,float(extent_.width),float(extent_.height),0,1};
        const VkRect2D rect{{0,0},extent_};
        bool ok=true;
        if(sets[0])ok=edge_.record(cmd,pipelines_[0],sets[0],rectangle,offset,
            VK_NULL_HANDLE,0,6,viewport,rect,nullptr,0);
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(ok&&sets[1]){
            // Blend constants vary with the emulated register, not the pipeline.
            vkCmdSetBlendConstants(cmd,config.fogColor);
            if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
            ok=fog_.record(cmd,pipelines_[(display&0x40u)?2:1],sets[1],rectangle,offset,
                VK_NULL_HANDLE,0,6,viewport,rect,nullptr,0);
        }
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        vkCmdEndRenderPass(cmd);
        const auto result=ok?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
        return health_?health_->observe(result):result;
    }
    void reset() noexcept {
        if(device_)for(auto pipeline:pipelines_)if(pipeline)vkDestroyPipeline(device_,pipeline,nullptr);
        pipelines_={};
        edge_.reset();fog_.reset();target_.reset();
        device_=VK_NULL_HANDLE;extent_={};colorView_=VK_NULL_HANDLE;health_=nullptr;
    }
private:
    VulkanQueueHealth* health_=nullptr;
    VkDevice device_=VK_NULL_HANDLE;
    VkExtent2D extent_{};
    VkImageView colorView_=VK_NULL_HANDLE;
    RasterTarget target_;
    RasterProgram edge_,fog_;
    std::array<VkPipeline,3> pipelines_{};
};
} // namespace ambient::melonds::vk
