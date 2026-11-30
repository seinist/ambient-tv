// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_retro_ring.h"
#include "wrapper_abi.h"
#include <cmath>

namespace ambient::melonds::vk {
struct ScreenVertex { float x,y,u,v,layer; };
struct alignas(16) ScreenUniform {
    float width,height;
    uint32_t scale,filter;
    std::array<float,4> cursor;
    uint32_t cursorVisible;
    uint32_t pad[3]{};
};
static_assert(sizeof(ScreenVertex)==20 && sizeof(ScreenUniform)==48);
static_assert(offsetof(ScreenUniform,cursor)==16 && offsetof(ScreenUniform,cursorVisible)==32);

// Pipeline compatibility is fixed by RetroFrameRing: one RGBA8 color
// attachment, no depth. Pipeline survives sync-index changes and resizes.
class ScreenPresentation {
public:
    ~ScreenPresentation(){reset();}
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,VkRenderPass pass,
                        VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(device_||!physical||!device||!pass)return VK_ERROR_INITIALIZATION_FAILED;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        device_=device;
        VkPhysicalDeviceProperties props{};
        auto r=run([&]{vkGetPhysicalDeviceProperties(physical,&props);return VK_SUCCESS;});
        if(r==VK_SUCCESS){
            alignment_=props.limits.minUniformBufferOffsetAlignment;
            r=program_.initialize(device,wrapper_generated::wrapper_screen,health);
        }
        if(r==VK_SUCCESS)r=program_.createPipeline(pass,0,RasterState{},VK_NULL_HANDLE,pipeline_,health);
        for(unsigned i=0;i<2&&r==VK_SUCCESS;++i){
            VkSamplerCreateInfo ci{};ci.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
            ci.magFilter=ci.minFilter=i?VK_FILTER_LINEAR:VK_FILTER_NEAREST;
            ci.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;
            ci.addressModeU=ci.addressModeV=ci.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
            r=run([&]{return acquireHandle(samplers_[i],[&](auto* out){return vkCreateSampler(device,&ci,nullptr,out);});});
        }
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    template<class Ring>
    VkResult record(Ring& ring,VkImageView source,const ScreenVertex* vertices,uint32_t count,
                    const ScreenUniform& config,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        const auto extent=ring.outputExtent();
        auto* frame=ring.frame();
        const auto admission=ring.recordingStatus();
        if(admission!=VK_SUCCESS)return admission;
        if(!device_||!frame||!source||!vertices||!count||count>48||count%3||
           config.width!=float(extent.width)||config.height!=float(extent.height)||
           !extent.width||!extent.height||config.filter>1||!config.scale||config.scale>16)
            return VK_ERROR_INITIALIZATION_FAILED;
        for(uint32_t i=0;i<count;++i){
            const auto& v=vertices[i];
            if(!std::isfinite(v.x)||!std::isfinite(v.y)||!std::isfinite(v.u)||!std::isfinite(v.v)||
               (v.layer!=0.f&&v.layer!=1.f))return VK_ERROR_INITIALIZATION_FAILED;
        }
        VkDeviceSize vo{},uo{};
        auto& upload=frame->uploads();auto& descriptors=frame->descriptors();
        auto r=run([&]{return upload.append(vertices,sizeof(ScreenVertex)*count,vo);});
        if(r==VK_SUCCESS)r=run([&]{return upload.appendAligned(&config,sizeof(config),alignment_?alignment_:1,uo);});
        VkDescriptorSet set{};
        if(r==VK_SUCCESS)r=run([&]{return descriptors.allocate(program_,set);});
        if(r!=VK_SUCCESS)return r;
        const VkDescriptorImageInfo image{samplers_[config.filter],source,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        r=run([&]{return descriptors.writeUniform(program_,set,0,{upload.buffer(),uo,sizeof(config)})?
            VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;});
        if(r==VK_SUCCESS)r=run([&]{return descriptors.writeImages(program_,set,1,&image,1)?
            VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;});
        if(r!=VK_SUCCESS)return r;
        VkClearColorValue clear{};clear.float32[3]=1;
        r=run([&]{return ring.beginOutput(clear)?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;});
        if(r!=VK_SUCCESS)return r;
        const VkViewport viewport{0,0,float(extent.width),float(extent.height),0,1};
        r=run([&]{return program_.record(frame->command(),pipeline_,set,upload.buffer(),vo,VK_NULL_HANDLE,0,
                                    count,viewport,{{0,0},extent},nullptr,0)?
            VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;});
        // A nonterminal draw rejection still closes the pass so valid
        // engine capture work can be submitted without presentation.
        // On device loss discard the recording instead of recording more.
        if(r==VK_ERROR_DEVICE_LOST)return r;
        const auto ended=run([&]{return ring.endOutput()?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;});
        return ended==VK_ERROR_DEVICE_LOST?ended:r!=VK_SUCCESS?r:ended;
    }
    void reset() noexcept {
        if(device_){
            for(auto& sampler:samplers_)if(sampler)vkDestroySampler(device_,sampler,nullptr);
            if(pipeline_)vkDestroyPipeline(device_,pipeline_,nullptr);
        }
        samplers_={};pipeline_=VK_NULL_HANDLE;program_.reset();device_=VK_NULL_HANDLE;alignment_=1;
    }
private:
    VkDevice device_=VK_NULL_HANDLE;
    VkDeviceSize alignment_=1;
    RasterProgram program_;
    VkPipeline pipeline_=VK_NULL_HANDLE;
    std::array<VkSampler,2> samplers_{};
};
} // namespace ambient::melonds::vk
