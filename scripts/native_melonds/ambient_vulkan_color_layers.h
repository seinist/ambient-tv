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
                        uint32_t layers,bool arrayView=true) noexcept {
        if(device_||!physical||!device||!layers||layers>targets_.size())
            return VK_ERROR_INITIALIZATION_FAILED;
        device_=device;layers_=layers;
        auto r=image_.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,layers,
            VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_SAMPLED_BIT|
            VK_IMAGE_USAGE_TRANSFER_SRC_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT,
            VK_IMAGE_ASPECT_COLOR_BIT,arrayView);
        for(unsigned i=0;i<layers&&r==VK_SUCCESS;++i){
            r=image_.layerView(i,VK_IMAGE_ASPECT_COLOR_BIT,views_[i]);
            if(r!=VK_SUCCESS)break;
            TargetAttachment a{};
            a.view=views_[i];a.format=VK_FORMAT_R8G8B8A8_UNORM;
            r=targets_[i].initialize(device,extent,&a,1);
        }
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    const RasterImage& image() const noexcept{return image_;}
    VkRenderPass pass() const noexcept{return targets_[0].pass();}
    uint32_t layers() const noexcept{return layers_;}
    bool ready() const noexcept{return prepared_&&!failed_&&active_<0;}
    bool prepare(VkCommandBuffer cmd) noexcept {
        if(!cmd||!device_||failed_||active_>=0)return false;
        if(prepared_)return true;
        transition(cmd,0,layers_,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        const VkClearColorValue zero{};
        const VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,layers_};
        vkCmdClearColorImage(cmd,image_.image(),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&zero,1,&range);
        transition(cmd,0,layers_,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        prepared_=true;
        return true;
    }
    bool begin(VkCommandBuffer cmd,unsigned layer) noexcept {
        if(layer>=layers_||!prepare(cmd))return false;
        transition(cmd,layer,1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        VkClearValue unused{};
        if(!targets_[layer].begin(cmd,&unused,1)){failed_=true;return false;}
        active_=int(layer);command_=cmd;return true;
    }
    bool end(VkCommandBuffer cmd) noexcept {
        if(!cmd||cmd!=command_||active_<0||failed_)return false;
        vkCmdEndRenderPass(cmd);
        transition(cmd,unsigned(active_),1,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        active_=-1;command_=VK_NULL_HANDLE;return true;
    }
    // Snapshot one or more row spans into a disjoint image. No overlapping
    // image views, and both full-array descriptors remain valid afterwards.
    bool copyRows(VkCommandBuffer cmd,unsigned srcLayer,SampledColorLayers& dst,
                  unsigned dstLayer,const VkRect2D* rows,unsigned count) noexcept {
        if(!cmd||this==&dst||device_!=dst.device_||!rows||!count||count>2||
           srcLayer>=layers_||dstLayer>=dst.layers_||!ready()||!dst.prepare(cmd))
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
        transition(cmd,srcLayer,1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        dst.transition(cmd,dstLayer,1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        vkCmdCopyImage(cmd,image_.image(),VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,dst.image_.image(),
            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,count,copies);
        transition(cmd,srcLayer,1,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        dst.transition(cmd,dstLayer,1,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        return true;
    }
    // Buffer must have transfer-dst usage and sufficient storage. Caller
    // adds transfer-to-host visibility and waits for retirement before read.
    bool copyToBuffer(VkCommandBuffer cmd,unsigned layer,VkBuffer buffer,VkDeviceSize offset,
                      VkRect2D region) noexcept {
        const auto extent=image_.extent();
        if(!cmd||!ready()||layer>=layers_||!buffer||offset%4||
           region.offset.x<0||region.offset.y<0||!region.extent.width||!region.extent.height||
           uint64_t(region.offset.x)+region.extent.width>extent.width||
           uint64_t(region.offset.y)+region.extent.height>extent.height)return false;
        transition(cmd,layer,1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        VkBufferImageCopy copy{};
        copy.bufferOffset=offset;copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,layer,1};
        copy.imageOffset={region.offset.x,region.offset.y,0};
        copy.imageExtent={region.extent.width,region.extent.height,1};
        vkCmdCopyImageToBuffer(cmd,image_.image(),VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
        transition(cmd,layer,1,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        return true;
    }
    void invalidateRecording() noexcept{failed_=true;}
    // Only after queue retirement; reset an aborted command buffer first.
    void reset() noexcept {
        for(auto& t:targets_)t.reset();
        if(device_)for(auto& v:views_)if(v)vkDestroyImageView(device_,v,nullptr);
        views_={};image_.reset();device_=VK_NULL_HANDLE;layers_=0;
        active_=-1;command_=VK_NULL_HANDLE;prepared_=failed_=false;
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
    void transition(VkCommandBuffer cmd,unsigned base,unsigned count,VkImageLayout oldLayout,
                    VkImageLayout next) const noexcept {
        const auto src=access(oldLayout,true),dst=access(next,false);
        VkImageMemoryBarrier b{};b.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.oldLayout=oldLayout;b.newLayout=next;b.srcAccessMask=src.access;b.dstAccessMask=dst.access;
        b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        b.image=image_.image();b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,base,count};
        vkCmdPipelineBarrier(cmd,src.stage,dst.stage,0,0,nullptr,0,nullptr,1,&b);
    }
    VkDevice device_=VK_NULL_HANDLE;
    RasterImage image_;
    std::array<VkImageView,16> views_{};
    std::array<RasterTarget,16> targets_;
    uint32_t layers_=0;
    int active_=-1;
    VkCommandBuffer command_=VK_NULL_HANDLE;
    bool prepared_=false,failed_=false;
};
} // namespace ambient::melonds::vk
