// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_scene.h"
#include "ambient_vulkan_scene_final.h"

namespace ambient::melonds::vk {

// Owns the persistent 3D framebuffer and all compatible pipelines.
// All access is on the same graphics queue. The color view is consumed by
// the 2D compositor/capture only; it is not a frontend presentation image.
// The owner must retire queue users before reset or a scale change.
class Scene3DTarget {
public:
    Scene3DTarget()=default;
    Scene3DTarget(const Scene3DTarget&)=delete;
    Scene3DTarget& operator=(const Scene3DTarget&)=delete;
    ~Scene3DTarget(){reset();}
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,VkPipelineCache cache,
                        VkExtent2D extent,const RasterSpec& clear,const RasterSpec& bitmap,
                        const RasterSpec& z,const RasterSpec& w,const RasterSpec& edge,
                        const RasterSpec& fog,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if(device_||!physical||!device||!extent.width||!extent.height)
            return VK_ERROR_INITIALIZATION_FAILED;
        device_=device;health_=health;
        extent_=extent;
        constexpr auto colorUsage=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_SAMPLED_BIT|
                                  VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        auto r=color_.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,colorUsage,VK_IMAGE_ASPECT_COLOR_BIT,false,0,UINT64_MAX,nullptr,health);
        if(r==VK_SUCCESS)r=attr_.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,colorUsage,VK_IMAGE_ASPECT_COLOR_BIT,false,0,UINT64_MAX,nullptr,health);
        // Keep the 24-bit precision of the original engine. D32 is a
        // fallback for devices without sampled D24S8, never D16.
        if(r==VK_SUCCESS){
            for(const auto format:{VK_FORMAT_D24_UNORM_S8_UINT,VK_FORMAT_D32_SFLOAT_S8_UINT}){
                VkFormatProperties props{};
                r=run([&]{vkGetPhysicalDeviceFormatProperties(physical,format,&props);return VK_SUCCESS;});
                if(r!=VK_SUCCESS)break;
                constexpr auto required=VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT|VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
                if((props.optimalTilingFeatures&required)!=required){r=VK_ERROR_FORMAT_NOT_SUPPORTED;continue;}
                r=depth_.initialize(physical,device,format,extent,1,VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT|
                    VK_IMAGE_USAGE_SAMPLED_BIT,VK_IMAGE_ASPECT_DEPTH_BIT,false,0,UINT64_MAX,nullptr,health);
                if(r==VK_SUCCESS){depthFormat_=format;break;}
                if(r!=VK_ERROR_FORMAT_NOT_SUPPORTED)break;
            }
        }
        if(r==VK_SUCCESS)r=run([&]{return depth_.layerView(0,VK_IMAGE_ASPECT_DEPTH_BIT|VK_IMAGE_ASPECT_STENCIL_BIT,depthView_);});
        if(r==VK_SUCCESS){
            TargetAttachment colors[2]{};
            colors[0].view=color_.view();colors[1].view=attr_.view();
            for(auto& a:colors){a.format=VK_FORMAT_R8G8B8A8_UNORM;a.load=VK_ATTACHMENT_LOAD_OP_CLEAR;}
            TargetAttachment depth{};
            depth.view=depthView_;depth.format=depthFormat_;
            depth.initial=depth.final=VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
            depth.load=depth.stencilLoad=VK_ATTACHMENT_LOAD_OP_CLEAR;
            depth.stencilStore=VK_ATTACHMENT_STORE_OP_STORE;
            r=target_.initialize(device,extent,colors,2,&depth,health);
        }
        if(r==VK_SUCCESS)r=scene_.initialize(device,target_.pass(),cache,clear,z,w,&bitmap,health);
        if(r==VK_SUCCESS)r=final_.initialize(device,cache,extent,color_.view(),
            VK_FORMAT_R8G8B8A8_UNORM,edge,fog,health);
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    const RasterImage& color() const noexcept{return color_;}
    const RasterImage& attributes() const noexcept{return attr_;}
    const SceneRaster& scene() const noexcept{return scene_;}
    bool ready() const noexcept{return state_==State::Sampled&&(!health_||!health_->lost());}
    VkDeviceSize allocationBytes() const noexcept {
        return color_.allocationBytes()+attr_.allocationBytes()+depth_.allocationBytes();
    }

    // The full clear -> polygons -> edge -> fog sequence. All upload and
    // descriptor resolution must be prepared before this recording, except
    // immutable descriptor allocation (no transfer commands in a render pass).
    // If any recording fails, discard that command buffer and recreate this
    // target after retiring previous queue users. Never publish partial pixels.
    template<class Resolve>
    VkResult record(VkCommandBuffer cmd,const DsShaderConfig& config,uint32_t attr1,uint32_t attr2,
                    bool wbuffer,const DsPolygonDraw* polygons,size_t polygonCount,uint32_t indexLimit,
                    VkBuffer vertices,VkDeviceSize vertexOffset,VkBuffer indices,VkDeviceSize indexOffset,
                    VkBuffer rectangle,VkDeviceSize rectOffset,VkDescriptorSet bitmapSet,
                    DescriptorArena& descriptors,const VkDescriptorBufferInfo& uniform,VkSampler sampler,
                    Resolve&& resolve) {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!device_||!cmd||!rectangle||state_==State::Failed||
           (polygonCount&&(!vertices||!indices||indexOffset%2))||
           config.screen[0]!=float(extent_.width)||config.screen[1]!=float(extent_.height)||
           !planDsScene(polygons,polygonCount,indexLimit,config.display,attr1,[](const DsDrawPacket&){return true;}))
            return VK_ERROR_INITIALIZATION_FAILED;
        if((config.display&(1u<<14))&&!bitmapSet)return VK_ERROR_INITIALIZATION_FAILED;
        if(polygonCount&&(config.display&0xa0u)&&(!sampler||!uniform.buffer||uniform.range<sizeof(DsShaderConfig)))
            return VK_ERROR_INITIALIZATION_FAILED;

        const bool first=state_==State::Undefined;
        // Only the color was always made sampled on the previous frame.
        // Attributes/depth are sampled by final effects only when enabled.
        const auto colorOld=first?VK_IMAGE_LAYOUT_UNDEFINED:VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        const auto attrOld=first?VK_IMAGE_LAYOUT_UNDEFINED:
            (effects_?VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL:VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        const auto depthOld=first?VK_IMAGE_LAYOUT_UNDEFINED:
            (effects_?VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL:VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        VkImageMemoryBarrier barriers[3]{};
        barriers[0]=barrier(color_.image(),VK_IMAGE_ASPECT_COLOR_BIT,colorOld,
            VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,first?0:(VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT),
            VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
        barriers[1]=barrier(attr_.image(),VK_IMAGE_ASPECT_COLOR_BIT,attrOld,
            VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,first?0:(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT|(effects_?VK_ACCESS_SHADER_READ_BIT:0)),
            VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
        barriers[2]=barrier(depth_.image(),VK_IMAGE_ASPECT_DEPTH_BIT|VK_IMAGE_ASPECT_STENCIL_BIT,depthOld,
            VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL,first?0:(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT|(effects_?VK_ACCESS_SHADER_READ_BIT:0)),
            VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT|VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
        vkCmdPipelineBarrier(cmd,first?VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT:
            VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|
            VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT|VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
            VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT|
            VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,0,0,nullptr,0,nullptr,3,barriers);

        state_=State::Failed;
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        VkClearValue clears[3]{};
        clears[2].depthStencil={1.f,0xff};
        if(!target_.begin(cmd,clears,3))return health_&&health_->lost()?VK_ERROR_DEVICE_LOST:VK_ERROR_INITIALIZATION_FAILED;
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        const VkViewport viewport{0,0,float(extent_.width),float(extent_.height),0,1};
        const VkRect2D rect{{0,0},extent_};
        auto r=scene_.recordClear(cmd,config.display,attr1,attr2,rectangle,rectOffset,viewport,rect,bitmapSet);
        if(r==VK_SUCCESS&&polygonCount)
            r=scene_.record(cmd,wbuffer,polygons,polygonCount,indexLimit,config.display,attr1,
                vertices,vertexOffset,indices,indexOffset,rectangle,rectOffset,viewport,rect,resolve);
        // A terminal loss abandons this recording; it is never submitted.
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        vkCmdEndRenderPass(cmd);
        if(health_)r=health_->observe(r);
        if(r!=VK_SUCCESS)return r;
        // Original GL renderer does not execute final effects for empty
        // polygon lists, but the clear still defines all output pixels.
        if(polygonCount)r=final_.record(cmd,config.display,config,descriptors,uniform,color_,attr_,depth_,sampler,rectangle,rectOffset);
        if(health_)r=health_->observe(r);
        if(r!=VK_SUCCESS)return r;
        auto sampled=barrier(color_.image(),VK_IMAGE_ASPECT_COLOR_BIT,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT);
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            0,0,nullptr,0,nullptr,1,&sampled);
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        effects_=polygonCount&&(config.display&0xa0u)!=0;
        state_=State::Sampled;
        return VK_SUCCESS;
    }
    // A discarded recording invalidates the layout ledger. The caller
    // must recreate the target rather than silently reuse stale state.
    void invalidateRecording() noexcept{if(device_)state_=State::Failed;}
    void reset() noexcept {
        final_.reset();scene_.reset();target_.reset();
        if(device_&&depthView_)vkDestroyImageView(device_,depthView_,nullptr);
        depthView_=VK_NULL_HANDLE;depth_.reset();attr_.reset();color_.reset();
        depthFormat_=VK_FORMAT_UNDEFINED;device_=VK_NULL_HANDLE;extent_={};
        state_=State::Undefined;effects_=false;health_=nullptr;
    }
private:
    enum class State {Undefined,Sampled,Failed};
    static VkImageMemoryBarrier barrier(VkImage image,VkImageAspectFlags aspect,
        VkImageLayout oldLayout,VkImageLayout next,VkAccessFlags src,VkAccessFlags dst) noexcept {
        VkImageMemoryBarrier b{};b.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.srcAccessMask=src;b.dstAccessMask=dst;b.oldLayout=oldLayout;b.newLayout=next;
        b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        b.image=image;b.subresourceRange={aspect,0,1,0,1};return b;
    }
    VulkanQueueHealth* health_=nullptr;
    VkDevice device_=VK_NULL_HANDLE;
    VkExtent2D extent_{};
    RasterImage color_,attr_,depth_;
    VkFormat depthFormat_=VK_FORMAT_UNDEFINED;
    VkImageView depthView_=VK_NULL_HANDLE;
    RasterTarget target_;
    SceneRaster scene_;
    SceneFinalPass final_;
    State state_=State::Undefined;
    bool effects_=false;
};
} // namespace ambient::melonds::vk
