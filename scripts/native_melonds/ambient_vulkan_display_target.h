// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_ds_display.h"
#include "ambient_vulkan_color_layers.h"
#include "ambient_vulkan_descriptors.h"
#include "ambient_vulkan_texture_cache.h"

namespace ambient::melonds::vk {

// Actual DS master brightness/screen-swap shader. An entire DS frame
// can be assembled in scanline chunks without clearing prior chunks.
// The resulting two-layer image is sampled by the wrapper presentation
// pass; it is not itself handed to the frontend as a 2D image.
class DisplayTarget {
public:
    DisplayTarget()=default;
    DisplayTarget(const DisplayTarget&)=delete;
    DisplayTarget& operator=(const DisplayTarget&)=delete;
    ~DisplayTarget(){reset();}
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,VkPipelineCache cache,
                        unsigned scale,const RasterSpec& spec,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if(device_||!physical||!device||!scale||scale>16||spec.colorCount!=2||spec.stride!=8||spec.push.size)
            return VK_ERROR_INITIALIZATION_FAILED;
        device_=device;scale_=scale;health_=health;
        VkPhysicalDeviceProperties props{};
        auto r=run([&]{vkGetPhysicalDeviceProperties(physical,&props);return VK_SUCCESS;});
        if(r!=VK_SUCCESS){reset();return r;}
        alignment_=props.limits.minUniformBufferOffsetAlignment;
        if(!alignment_)alignment_=1;
        r=target_.initializeDisplay(physical,device,{256u*scale,192u*scale},health);
        if(r==VK_SUCCESS)r=program_.initialize(device,spec,health);
        if(r==VK_SUCCESS)r=program_.createPipeline(target_.displayPass(),0,RasterState{},cache,pipeline_,health);
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    bool deviceLost() const noexcept{return health_&&health_->lost();}
    VkImageView view() const noexcept{return !failed_&&complete_&&target_.ready()?target_.image().view():VK_NULL_HANDLE;}
    VkDeviceSize allocationBytes() const noexcept{return target_.allocationBytes();}
    bool beginFrame() noexcept {
        if(deviceLost()||!device_||failed_||recording_)return false;
        nextLine_=0;complete_=false;recording_=true;return true;
    }
    VkResult record(VkCommandBuffer cmd,DsDisplayConfig config,bool screensEnabled,int first,int last,
                    const VkDescriptorImageInfo& main,const VkDescriptorImageInfo& sub,
                    const VkDescriptorImageInfo& aux,TextureUploadArena& upload,DescriptorArena& arena,
                    VkDeviceSize rectOffset) noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_||!recording_||!cmd||!upload.recording()||
           first!=nextLine_||first<0||last<=first||last>192)return VK_ERROR_INITIALIZATION_FAILED;
        VkDescriptorSet set{};
        if(screensEnabled){
            if(config.uScaleFactor!=scale_||config.uDispModeA>3||config.uDispModeB>1||
               config.uBrightFactorA>16||config.uBrightFactorB>16)return VK_ERROR_INITIALIZATION_FAILED;
            VkDeviceSize offset{};
            auto r=upload.appendAligned(&config,sizeof(config),alignment_,offset);
            if(r==VK_SUCCESS)r=arena.allocate(program_,set);
            if(r!=VK_SUCCESS)return r;
            if(!arena.writeUniform(program_,set,10,{upload.buffer(),offset,sizeof(config)})||
               !arena.writeImages(program_,set,22,&main,1)||!arena.writeImages(program_,set,23,&sub,1)||
               !arena.writeImages(program_,set,24,&aux,1))return fail();
        }
        if(!target_.beginDisplay(cmd))return fail();
        const auto extent=target_.image().extent();
        const VkRect2D rect{{0,int32_t(first*scale_)},{extent.width,uint32_t(last-first)*scale_}};
        if(deviceLost())return fail();
        bool ok=true;
        if(screensEnabled){
            const VkViewport viewport{0,0,float(extent.width),float(extent.height),0,1};
            ok=program_.record(cmd,pipeline_,set,upload.buffer(),rectOffset,VK_NULL_HANDLE,0,6,
                              viewport,rect,nullptr,0);
        }else{
            VkClearAttachment clears[2]{};
            for(unsigned i=0;i<2;++i){
                clears[i].aspectMask=VK_IMAGE_ASPECT_COLOR_BIT;clears[i].colorAttachment=i;
                clears[i].clearValue.color.float32[3]=1.f;
            }
            const VkClearRect region{rect,0,1};
            if(deviceLost())return fail();
            vkCmdClearAttachments(cmd,2,clears,1,&region);
        }
        const bool ended=target_.end(cmd);
        if(!ok||!ended||deviceLost())return fail();
        nextLine_=last;
        if(last==192){recording_=false;complete_=true;}
        return VK_SUCCESS;
    }
    bool copyScreen(VkCommandBuffer cmd,unsigned layer,VkBuffer buffer,VkDeviceSize offset) noexcept {
        return view()&&target_.copyToBuffer(cmd,layer,buffer,offset,{{0,0},target_.image().extent()});
    }
    void invalidateRecording() noexcept{failed_=true;complete_=recording_=false;target_.invalidateRecording();}
    void reset() noexcept {
        if(device_&&pipeline_)vkDestroyPipeline(device_,pipeline_,nullptr);
        pipeline_=VK_NULL_HANDLE;program_.reset();target_.reset();
        device_=VK_NULL_HANDLE;alignment_=1;scale_=0;nextLine_=0;
        failed_=recording_=complete_=false;health_=nullptr;
    }
private:
    VkResult fail() noexcept{invalidateRecording();return deviceLost()?VK_ERROR_DEVICE_LOST:VK_ERROR_INITIALIZATION_FAILED;}
    VulkanQueueHealth* health_=nullptr;
    VkDevice device_=VK_NULL_HANDLE;
    VkDeviceSize alignment_=1;
    unsigned scale_=0;
    int nextLine_=0;
    bool failed_=false,recording_=false,complete_=false;
    SampledColorLayers target_;
    RasterProgram program_;
    VkPipeline pipeline_=VK_NULL_HANDLE;
};
} // namespace ambient::melonds::vk
