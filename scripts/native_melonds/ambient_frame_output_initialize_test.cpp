// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <array>
#include <cassert>
#include <cstdio>
#include <initializer_list>
using VkDeviceSize=uint64_t;
using VkDevice=unsigned;using VkPhysicalDevice=unsigned;using VkFormat=unsigned;
using VkImageUsageFlags=unsigned;using VkImageAspectFlags=unsigned;using VkImageCreateFlags=unsigned;
using VkImage=unsigned;using VkImageView=unsigned;using VkImageViewType=unsigned;
enum VkResult{VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,
    VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,VK_ERROR_FEATURE_NOT_PRESENT=-8,
    VK_ERROR_FORMAT_NOT_SUPPORTED=-11};
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
constexpr unsigned VK_FORMAT_UNDEFINED=0,VK_IMAGE_TYPE_2D=1,VK_IMAGE_TILING_OPTIMAL=1,
    VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO=1,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT=1,
    VK_IMAGE_VIEW_TYPE_2D=1,VK_IMAGE_VIEW_TYPE_2D_ARRAY=2,VK_IMAGE_LAYOUT_UNDEFINED=0,
    VK_ATTACHMENT_LOAD_OP_LOAD=1,VK_SAMPLE_COUNT_1_BIT=1,VK_ATTACHMENT_STORE_OP_STORE=1,
    VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL=2,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL=3,
    VK_PIPELINE_BIND_POINT_GRAPHICS=1,VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO=1,
    VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO=2;
struct VkExtent2D{unsigned width=0,height=0;};
struct VkImageFormatProperties{VkExtent2D maxExtent{1024,1024};unsigned maxArrayLayers=64;};
struct VkImageCreateInfo{};
struct VkImageViewCreateInfo{unsigned image=0;};
struct VkMemoryRequirements{VkDeviceSize size=0;unsigned memoryTypeBits=0;};
struct VkMemoryAllocateInfo{unsigned sType=0;VkDeviceSize allocationSize=0;unsigned memoryTypeIndex=0;};
struct VkAttachmentDescription{unsigned format=0,samples=0,loadOp=0,storeOp=0,stencilLoadOp=0,
    stencilStoreOp=0,initialLayout=0,finalLayout=0;};
struct VkAttachmentReference{unsigned attachment=0,layout=0;};
struct VkSubpassDescription{unsigned pipelineBindPoint=0,colorAttachmentCount=0;
    const VkAttachmentReference* pColorAttachments=nullptr;const VkAttachmentReference* pDepthStencilAttachment=nullptr;};
struct VkRenderPassCreateInfo{unsigned sType=0,attachmentCount=0;const VkAttachmentDescription* pAttachments=nullptr;
    unsigned subpassCount=0;const VkSubpassDescription* pSubpasses=nullptr;};
struct VkFramebufferCreateInfo{unsigned sType=0,renderPass=0,attachmentCount=0;const VkImageView* pAttachments=nullptr;
    unsigned width=0,height=0,layers=0;};
struct TargetAttachment{unsigned view=1,format=1,load=2,stencilLoad=2,stencilStore=0,initial=3,final=3;};
struct Driver{
    VulkanQueueHealth* health=nullptr;unsigned stage=0,loseAt=0,failAt=0,created=0,destroyed=0;
    bool visible=true;VkResult failure=VK_ERROR_OUT_OF_HOST_MEMORY;
    VkResult step(){assert(!health||!health->lost());++stage;
        if(health&&stage==loseAt)health->observe(VK_ERROR_DEVICE_LOST);
        return stage==failAt?failure:VK_SUCCESS;}
    VkResult acquire(unsigned* out,unsigned bit){*out=bit;auto r=step();if(r==VK_SUCCESS)created|=bit;return r;}
    void destroy(unsigned bit){if(bit){assert((created&bit)&&!(destroyed&bit));destroyed|=bit;}}
} d;
VkResult vkGetPhysicalDeviceImageFormatProperties(unsigned,unsigned,unsigned,unsigned,unsigned,unsigned,VkImageFormatProperties* out){
    *out={};return d.step();}
VkResult vkCreateImage(unsigned,const VkImageCreateInfo*,void*,unsigned* out){return d.acquire(out,1);}
void vkGetImageMemoryRequirements(unsigned,unsigned,VkMemoryRequirements* out){(void)d.step();*out={80,1};}
void vkDestroyImage(unsigned,unsigned image,void*){d.destroy(image);}
bool memoryType(unsigned,unsigned,unsigned,unsigned& type){(void)d.step();type=0;return d.visible;}
VkResult vkAllocateMemory(unsigned,const VkMemoryAllocateInfo*,void*,unsigned* out){return d.acquire(out,2);}
VkResult vkBindImageMemory(unsigned,unsigned,unsigned,VkDeviceSize){return d.step();}
VkResult vkCreateRenderPass(unsigned,const VkRenderPassCreateInfo*,void*,unsigned* out){return d.acquire(out,8);}
VkResult vkCreateFramebuffer(unsigned,const VkFramebufferCreateInfo*,void*,unsigned* out){return d.acquire(out,16);}
#include "frame_requirement_handle.inc"
struct Image {
    unsigned device_=0,format_=0,layers_=0,image_=0,memory_=0,view_=0;VkExtent2D extent_{};
    VkImageViewCreateInfo viewInfo_{};VkDeviceSize allocationBytes_=0;
    static VkImageCreateInfo imageInfo(VkFormat,VkExtent2D,unsigned,VkImageUsageFlags,VkImageCreateFlags){return {};}
    VkImageViewCreateInfo viewInfo(unsigned,unsigned,unsigned,unsigned){return {image_};}
    VkResult makeView(unsigned,unsigned,unsigned,unsigned,unsigned& out){return acquireHandle(out,[&](auto* ptr){return d.acquire(ptr,4);});}
    void reset(){d.destroy(view_);d.destroy(image_);d.destroy(memory_);device_=format_=layers_=image_=memory_=view_=0;
        extent_={};viewInfo_={};allocationBytes_=0;}
    VkResult fail(VkResult r){reset();return r;}
#include "frame_image_initialize_hook.inc"
};
struct Target{
    VulkanQueueHealth* health_=nullptr;
    unsigned device_=0,attachmentCount_=0,pass_=0,framebuffer_=0;VkExtent2D extent_{};
    void reset(){d.destroy(framebuffer_);d.destroy(pass_);device_=attachmentCount_=pass_=framebuffer_=0;extent_={};health_=nullptr;}
    VkResult fail(VkResult r){reset();return r;}
#include "frame_target_initialize_hook.inc"
};
int main(){
    unsigned count=0;
    for(unsigned mode=0;mode<3;++mode)for(bool initial:{false,true})
      for(unsigned loss=0;loss<=9;++loss)for(auto limit:{uint64_t(64),uint64_t(80),UINT64_MAX}){
        d={};VulkanQueueHealth health;d.health=&health;d.loseAt=loss;if(initial)health.observe(VK_ERROR_DEVICE_LOST);
        Image image;Target target;VkDeviceSize required=17;
        const unsigned last=mode==0?4:limit<80?3:mode==1?7:9;
        const bool lost=initial||(loss&&loss<=last);
        const auto expected=lost?VK_ERROR_DEVICE_LOST:mode!=0&&limit<80?VK_ERROR_OUT_OF_DEVICE_MEMORY:VK_SUCCESS;
        auto r=mode==0?Image::probeAllocation(1,2,1,{16,16},1,1,required,0,&health):
            image.initialize(1,2,1,{16,16},1,1,1,false,0,limit,&required,&health);
        if(r==VK_SUCCESS&&mode==2){const TargetAttachment attachment{};r=target.initialize(2,{16,16},&attachment,1,nullptr,&health);}
        assert(r==expected&&health.lost()==lost);
        assert(d.stage==(initial?0:lost?loss:last));
        assert(required==(mode==0&&expected==VK_SUCCESS?80u:expected==VK_ERROR_OUT_OF_DEVICE_MEMORY?80u:0u));
        if(mode==0)assert(d.created==d.destroyed);
        target.reset();image.reset();assert(d.created==d.destroyed);++count;
      }
    for(unsigned fail:{1u,2u,5u,6u,7u,8u,9u})
      for(auto error:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST})
      for(bool simultaneous:{false,true}){
        d={};VulkanQueueHealth health;d.health=&health;d.failAt=fail;d.failure=error;if(simultaneous)d.loseAt=fail;
        Image image;Target target;VkDeviceSize required=17;
        auto r=image.initialize(1,2,1,{16,16},1,1,1,false,0,UINT64_MAX,&required,&health);
        if(r==VK_SUCCESS){const TargetAttachment attachment{};r=target.initialize(2,{16,16},&attachment,1,nullptr,&health);}
        const auto expected=simultaneous?VK_ERROR_DEVICE_LOST:error;
        assert(r==expected&&d.stage==fail&&!required&&health.lost()==(expected==VK_ERROR_DEVICE_LOST));
        target.reset();image.reset();assert(d.created==d.destroyed);++count;
      }
    std::printf("PASS %u output image, requirement probe and target allocation health cases\n",count);
}
