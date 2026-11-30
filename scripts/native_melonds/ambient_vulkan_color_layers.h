// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_target.h"

namespace ambient::melonds::vk {

// All array layers are in SHADER_READ_ONLY_OPTIMAL between operations.
// This is important even when shaders index only one layer of a descriptor.
// A partially transitioned array must not be sampled via its full view.
// The caller serializes recording and submits in the same graphics queue.
class SampledColorLayers {
public:
    SampledColorLayers()=default;
    SampledColorLayers(const SampledColorLayers&)=delete;
    SampledColorLayers& operator=(const SampledColorLayers&)=delete;
    ~SampledColorLayers(){reset();}
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,VkExtent2D extent,
                        uint32_t layers,bool arrayView=true,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if(device_||!physical||!device||!layers||layers>targets_.size())
            return VK_ERROR_INITIALIZATION_FAILED;
        device_=device;layers_=layers;health_=health;
        auto r=image_.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,layers,
            VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_SAMPLED_BIT|
            VK_IMAGE_USAGE_TRANSFER_SRC_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT,
            VK_IMAGE_ASPECT_COLOR_BIT,arrayView,0,UINT64_MAX,nullptr,health);
        for(unsigned i=0;i<layers&&r==VK_SUCCESS;++i){
            r=run([&]{return image_.layerView(i,VK_IMAGE_ASPECT_COLOR_BIT,views_[i]);});
            if(r!=VK_SUCCESS)break;
            TargetAttachment a{};
            a.view=views_[i];a.format=VK_FORMAT_R8G8B8A8_UNORM;
            r=targets_[i].initialize(device,extent,&a,1,nullptr,health);
        }
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    // Two array layers (OBJ color and flags) plus the original D16 depth
    // target. Partial scanline clears are performed by Scene2DRaster.
    VkResult initializeSprite(VkPhysicalDevice physical,VkDevice device,VkExtent2D extent,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(device_)return VK_ERROR_INITIALIZATION_FAILED;
        auto r=initialize(physical,device,extent,2,true,health);
        if(r!=VK_SUCCESS)return r;
        r=depth_.initialize(physical,device,VK_FORMAT_D16_UNORM,extent,1,
            VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,VK_IMAGE_ASPECT_DEPTH_BIT,false,0,UINT64_MAX,nullptr,health);
        if(r==VK_SUCCESS){
            TargetAttachment colors[2]{};
            for(unsigned i=0;i<2;++i){colors[i].view=views_[i];colors[i].format=VK_FORMAT_R8G8B8A8_UNORM;}
            TargetAttachment depth{};
            depth.view=depth_.view();depth.format=VK_FORMAT_D16_UNORM;
            depth.load=VK_ATTACHMENT_LOAD_OP_DONT_CARE;
            depth.initial=depth.final=VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
            r=mrt_.initialize(device,extent,colors,2,&depth,health);
        }
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    // Dual-screen display has two color attachments, no depth. Both
    // preserve previous scanline chunks and return to sampled layout.
    VkResult initializeDisplay(VkPhysicalDevice physical,VkDevice device,VkExtent2D extent,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(device_)return VK_ERROR_INITIALIZATION_FAILED;
        auto r=initialize(physical,device,extent,2,true,health);
        if(r!=VK_SUCCESS)return r;
        TargetAttachment colors[2]{};
        for(unsigned i=0;i<2;++i){colors[i].view=views_[i];colors[i].format=VK_FORMAT_R8G8B8A8_UNORM;}
        r=mrt_.initialize(device,extent,colors,2,nullptr,health);
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    bool beginDisplay(VkCommandBuffer cmd) noexcept {
        if(depth_.image()||!mrt_.pass()||layers_!=2||!prepare(cmd))return false;
        if(!transition(cmd,0,2,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL))return false;
        VkClearValue unused[2]{};
        if(!mrt_.begin(cmd,unused,2)){failed_=true;return false;}
        active_=int(layers_);command_=cmd;return !deviceLost();
    }
    const RasterImage& image() const noexcept{return image_;}
    VkRenderPass spritePass() const noexcept{return mrt_.pass();}
    VkRenderPass displayPass() const noexcept{return mrt_.pass();}
    VkDeviceSize allocationBytes() const noexcept{return image_.allocationBytes()+depth_.allocationBytes();}
    VkRenderPass pass() const noexcept{return targets_[0].pass();}
    uint32_t layers() const noexcept{return layers_;}
    bool deviceLost() const noexcept{return health_&&health_->lost();}
    bool ready() const noexcept{return !deviceLost()&&prepared_&&!failed_&&active_<0;}
    bool prepare(VkCommandBuffer cmd) noexcept {
        if(deviceLost()||!cmd||!device_||failed_||active_>=0)return false;
        if(prepared_)return true;
        if(!transition(cmd,0,layers_,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL))return false;
        const VkClearColorValue zero{};
        const VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,layers_};
        vkCmdClearColorImage(cmd,image_.image(),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&zero,1,&range);
        if(!transition(cmd,0,layers_,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL))return false;
        prepared_=true;
        return true;
    }
    bool begin(VkCommandBuffer cmd,unsigned layer) noexcept {
        if(layer>=layers_||!prepare(cmd))return false;
        if(!transition(cmd,layer,1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL))return false;
        VkClearValue unused{};
        if(!targets_[layer].begin(cmd,&unused,1)){failed_=true;return false;}
        active_=int(layer);command_=cmd;return !deviceLost();
    }
    bool beginSprite(VkCommandBuffer cmd) noexcept {
        if(!depth_.image()||!mrt_.pass()||layers_!=2||!prepare(cmd))return false;
        if(!transition(cmd,0,2,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL))return false;
        VkImageMemoryBarrier depth{};
        depth.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        depth.oldLayout=depthPrepared_?VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL:VK_IMAGE_LAYOUT_UNDEFINED;
        depth.newLayout=VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
        depth.srcAccessMask=depthPrepared_?VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT:0;
        depth.dstAccessMask=VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT|VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        depth.srcQueueFamilyIndex=depth.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        depth.image=depth_.image();depth.subresourceRange={VK_IMAGE_ASPECT_DEPTH_BIT,0,1,0,1};
        constexpr auto tests=VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT|VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        vkCmdPipelineBarrier(cmd,depthPrepared_?tests:VkPipelineStageFlags(VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT),
            tests,0,0,nullptr,0,nullptr,1,&depth);
        if(deviceLost())return false;
        VkClearValue unused[3]{};
        if(!mrt_.begin(cmd,unused,3)){failed_=true;return false;}
        depthPrepared_=true;active_=int(layers_);command_=cmd;return !deviceLost();
    }
    bool end(VkCommandBuffer cmd) noexcept {
        if(deviceLost()||!cmd||cmd!=command_||active_<0||failed_)return false;
        vkCmdEndRenderPass(cmd);
        const bool sprite=active_==int(layers_);
        if(!transition(cmd,sprite?0u:unsigned(active_),sprite?layers_:1u,
            VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL))return false;
        active_=-1;command_=VK_NULL_HANDLE;return true;
    }
    // Snapshot one or more row spans into a disjoint image. No overlapping
    // image views, and both full-array descriptors remain valid afterwards.
    bool copyRows(VkCommandBuffer cmd,unsigned srcLayer,SampledColorLayers& dst,
                  unsigned dstLayer,const VkRect2D* rows,unsigned count) noexcept {
        if(!cmd||this==&dst||device_!=dst.device_||!rows||!count||count>2||
           srcLayer>=layers_||dstLayer>=dst.layers_||!ready()||dst.deviceLost())
            return false;
        const auto srcExtent=image_.extent(),dstExtent=dst.image_.extent();
        VkImageCopy copies[2]{};
        for(unsigned i=0;i<count;++i){
            const auto& r=rows[i];
            if(r.offset.x<0||r.offset.y<0||!r.extent.width||!r.extent.height||
               uint64_t(r.offset.x)+r.extent.width>srcExtent.width||
               uint64_t(r.offset.x)+r.extent.width>dstExtent.width||
               uint64_t(r.offset.y)+r.extent.height>srcExtent.height||
               uint64_t(r.offset.y)+r.extent.height>dstExtent.height)return false;
            auto& c=copies[i];
            c.srcSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,srcLayer,1};
            c.dstSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,dstLayer,1};
            c.srcOffset=c.dstOffset={r.offset.x,r.offset.y,0};
            c.extent={r.extent.width,r.extent.height,1};
        }
        // Validate every region before initializing the destination. An
        // invalid request must not consume GPU work or change its ledger.
        if(!dst.prepare(cmd)||deviceLost()||
           !transition(cmd,srcLayer,1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)||
           !dst.transition(cmd,dstLayer,1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)||
           deviceLost()||dst.deviceLost())return false;
        vkCmdCopyImage(cmd,image_.image(),VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,dst.image_.image(),
            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,count,copies);
        if(deviceLost()||dst.deviceLost())return false;
        return transition(cmd,srcLayer,1,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)&&
            dst.transition(cmd,dstLayer,1,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)&&!deviceLost();
    }
    // Buffer must have transfer-dst usage and sufficient storage. Caller
    // adds transfer-to-host visibility and waits for retirement before read.
    bool copyToBuffer(VkCommandBuffer cmd,unsigned layer,VkBuffer buffer,VkDeviceSize offset,
                      VkRect2D region) noexcept {
        VkBufferImageCopy copy{};
        copy.bufferOffset=offset;copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,layer,1};
        copy.imageOffset={region.offset.x,region.offset.y,0};
        copy.imageExtent={region.extent.width,region.extent.height,1};
        return copyRegionsToBuffer(cmd,layer,buffer,&copy,1);
    }
    // Batch disjoint tightly packed RGBA8 regions with one transition
    // pair. The caller owns buffer bounds and non-overlap of destinations.
    bool copyRegionsToBuffer(VkCommandBuffer cmd,unsigned layer,VkBuffer buffer,
                             const VkBufferImageCopy* copies,unsigned count) noexcept {
        const auto extent=image_.extent();
        if(!cmd||!ready()||layer>=layers_||!buffer||!copies||!count||count>256)return false;
        for(unsigned i=0;i<count;++i){
            const auto& c=copies[i];
            if(c.bufferOffset%4||c.bufferRowLength||c.bufferImageHeight||
               c.imageSubresource.aspectMask!=VK_IMAGE_ASPECT_COLOR_BIT||
               c.imageSubresource.mipLevel||c.imageSubresource.baseArrayLayer!=layer||
               c.imageSubresource.layerCount!=1||c.imageOffset.x<0||c.imageOffset.y<0||
               c.imageOffset.z||c.imageExtent.depth!=1||!c.imageExtent.width||!c.imageExtent.height||
               uint64_t(c.imageOffset.x)+c.imageExtent.width>extent.width||
               uint64_t(c.imageOffset.y)+c.imageExtent.height>extent.height)return false;
        }
        if(!transition(cmd,layer,1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL))return false;
        vkCmdCopyImageToBuffer(cmd,image_.image(),VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,count,copies);
        return transition(cmd,layer,1,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }
    // Capture-only checkpoint: color images return to shader-read layout
    // after each complete operation. No depth or open pass may be saved.
    bool checkpointColorState(bool& prepared) const noexcept {
        if(deviceLost()||!device_||depth_.image()||failed_||active_>=0)return false;
        prepared=prepared_;return true;
    }
    // Only after discarding the speculative recording and retiring the
    // queue. The submitted state, not the abandoned recording, owns layout.
    void restoreSubmittedColorState(bool prepared) noexcept {
        if(deviceLost())return;
        prepared_=prepared;failed_=false;active_=-1;command_=VK_NULL_HANDLE;
    }
    void invalidateRecording() noexcept{failed_=true;}
    // Only after queue retirement; reset an aborted command buffer first.
    void reset() noexcept {
        mrt_.reset();depth_.reset();depthPrepared_=false;
        for(auto& t:targets_)t.reset();
        if(device_)for(auto& v:views_)if(v)vkDestroyImageView(device_,v,nullptr);
        views_={};image_.reset();device_=VK_NULL_HANDLE;layers_=0;
        active_=-1;command_=VK_NULL_HANDLE;prepared_=failed_=false;health_=nullptr;
    }
private:
    // The logical sampled state can follow reads, a copy, or an attachment
    // write. Include those producers when transitioning out of that state.
    struct Access { VkPipelineStageFlags stage; VkAccessFlags access; };
    static Access access(VkImageLayout layout,bool source) noexcept {
        switch(layout){
        case VK_IMAGE_LAYOUT_UNDEFINED:return {VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,0};
        case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL:return {VK_PIPELINE_STAGE_TRANSFER_BIT,VK_ACCESS_TRANSFER_READ_BIT};
        case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL:return {VK_PIPELINE_STAGE_TRANSFER_BIT,VK_ACCESS_TRANSFER_WRITE_BIT};
        case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL:return {VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
            VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT};
        default:
            if(source)return {VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|
                VK_PIPELINE_STAGE_TRANSFER_BIT,VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT|
                VK_ACCESS_TRANSFER_WRITE_BIT|VK_ACCESS_TRANSFER_READ_BIT};
            return {VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,VK_ACCESS_SHADER_READ_BIT};
        }
    }
    bool transition(VkCommandBuffer cmd,unsigned base,unsigned count,VkImageLayout oldLayout,
                    VkImageLayout next) const noexcept {
        if(deviceLost())return false;
        const auto src=access(oldLayout,true),dst=access(next,false);
        VkImageMemoryBarrier b{};b.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.oldLayout=oldLayout;b.newLayout=next;b.srcAccessMask=src.access;b.dstAccessMask=dst.access;
        b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        b.image=image_.image();b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,base,count};
        vkCmdPipelineBarrier(cmd,src.stage,dst.stage,0,0,nullptr,0,nullptr,1,&b);
        return !deviceLost();
    }
    VulkanQueueHealth* health_=nullptr;
    VkDevice device_=VK_NULL_HANDLE;
    RasterImage image_,depth_;
    RasterTarget mrt_;
    bool depthPrepared_=false;
    std::array<VkImageView,16> views_{};
    std::array<RasterTarget,16> targets_;
    uint32_t layers_=0;
    int active_=-1;
    VkCommandBuffer command_=VK_NULL_HANDLE;
    bool prepared_=false,failed_=false;
};
} // namespace ambient::melonds::vk
