// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <cassert>
#include <cstdio>
#include <initializer_list>
using VkDeviceSize=uint64_t;
using VkDevice=unsigned;
using VkPhysicalDevice=unsigned;
using VkBufferUsageFlags=unsigned;
using VkBuffer=unsigned;
enum VkResult {VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,
    VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,VK_ERROR_FEATURE_NOT_PRESENT=-8};
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
constexpr unsigned VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO=1,VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO=2,
    VK_STRUCTURE_TYPE_FENCE_CREATE_INFO=3,VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO=4,VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO=5,
    VK_COMMAND_POOL_CREATE_TRANSIENT_BIT=1,VK_COMMAND_BUFFER_LEVEL_PRIMARY=0,VK_FENCE_CREATE_SIGNALED_BIT=1,
    VK_BUFFER_USAGE_TRANSFER_SRC_BIT=1,VK_BUFFER_USAGE_VERTEX_BUFFER_BIT=2,VK_BUFFER_USAGE_INDEX_BUFFER_BIT=4,
    VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT=8,VK_SHARING_MODE_EXCLUSIVE=0,
    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT=1,VK_MEMORY_PROPERTY_HOST_COHERENT_BIT=2;
constexpr uint64_t VK_WHOLE_SIZE=UINT64_MAX;
struct VkCommandPoolCreateInfo{unsigned sType=0,flags=0,queueFamilyIndex=0;};
struct VkCommandBufferAllocateInfo{unsigned sType=0,commandPool=0,level=0,commandBufferCount=0;};
struct VkFenceCreateInfo{unsigned sType=0,flags=0;};
struct VkBufferCreateInfo{unsigned sType=0;VkDeviceSize size=0;unsigned usage=0,sharingMode=0;};
struct VkMemoryRequirements{VkDeviceSize size=0;unsigned memoryTypeBits=0;};
struct VkMemoryAllocateInfo{unsigned sType=0;VkDeviceSize allocationSize=0;unsigned memoryTypeIndex=0;};
struct VkPhysicalDeviceProperties{struct{VkDeviceSize nonCoherentAtomSize=16;}limits;};
struct Driver {
    VulkanQueueHealth* health=nullptr;
    unsigned lose=0,fail=0,stage=0,created=0,destroyed=0;
    bool coherent=true,visible=true;
    VkResult error=VK_ERROR_OUT_OF_HOST_MEMORY;
    VkResult call(){assert(!health||!health->lost());++stage;
        if(health&&stage==lose)health->observe(VK_ERROR_DEVICE_LOST);
        return stage==fail?error:VK_SUCCESS;}
    VkResult acquire(unsigned* out,unsigned bit){*out=bit;const auto r=call();if(r==VK_SUCCESS)created|=bit;return r;}
    void destroy(unsigned bit){if(bit){assert((created&bit)&&!(destroyed&bit));destroyed|=bit;}}
} d;
VkResult vkCreateCommandPool(VkDevice,const VkCommandPoolCreateInfo*,void*,unsigned* out){return d.acquire(out,1);}
VkResult vkAllocateCommandBuffers(VkDevice,const VkCommandBufferAllocateInfo*,unsigned* out){return d.acquire(out,2);}
VkResult vkCreateFence(VkDevice,const VkFenceCreateInfo*,void*,unsigned* out){return d.acquire(out,4);}
VkResult vkCreateBuffer(VkDevice,const VkBufferCreateInfo*,void*,unsigned* out){return d.acquire(out,8);}
void vkGetBufferMemoryRequirements(VkDevice,unsigned,VkMemoryRequirements* out){(void)d.call();*out={80,1};}
bool memoryType(VkPhysicalDevice,unsigned,unsigned flags,unsigned& type){(void)d.call();type=0;return d.visible&&(flags==1||d.coherent);}
void vkGetPhysicalDeviceProperties(VkPhysicalDevice,VkPhysicalDeviceProperties* out){(void)d.call();*out={};}
VkResult vkAllocateMemory(VkDevice,const VkMemoryAllocateInfo*,void*,unsigned* out){return d.acquire(out,16);}
VkResult vkBindBufferMemory(VkDevice,unsigned,unsigned,VkDeviceSize){return d.call();}
VkResult vkMapMemory(VkDevice,unsigned,VkDeviceSize,VkDeviceSize,unsigned,void** out){
    *out=reinterpret_cast<void*>(uintptr_t(32));const auto r=d.call();if(r==VK_SUCCESS)d.created|=32;return r;
}
uint64_t mappedPrefixSize(uint64_t size,uint64_t allocation,uint64_t atom){return atom&&size<=allocation?size:0;}
#include "frame_requirement_handle.inc"
struct TextureUploadArena {
    VkDevice device_=0;VkDeviceSize capacity_=0,allocationBytes_=0,atom_=1;
    unsigned buffer_=0,memory_=0;void* mapped_=nullptr;bool coherent_=false;
    VulkanQueueHealth* health_=nullptr;
#include "frame_requirement_buffer_info.inc"
#include "frame_upload_initialize_hook.inc"
    void reset(){d.destroy(mapped_?32:0);d.destroy(buffer_);d.destroy(memory_);
        device_=buffer_=memory_=0;mapped_=nullptr;capacity_=allocationBytes_=0;atom_=1;coherent_=false;health_=nullptr;}
    VkResult fail(VkResult r){reset();return r;}
};
struct FrameBudget{VkDeviceSize uploadBytes=64;unsigned descriptorSets=4,uniforms=8,images=16;};
struct DescriptorArena{unsigned pool=0;VkResult initialize(VkDevice,unsigned,unsigned,unsigned,VulkanQueueHealth* =nullptr){
    return acquireHandle(pool,[&](auto* out){return d.acquire(out,64);});}
    void reset(){d.destroy(pool);pool=0;}
};
struct Frame {
    unsigned device_=0,pool_=0,cmd_=0,fence_=0;
    TextureUploadArena uploads_;DescriptorArena descriptors_;
#include "frame_requirement_usage.inc"
#include "frame_initialize_hook.inc"
    void reset(){d.destroy(cmd_);d.destroy(pool_);uploads_.reset();descriptors_.reset();d.destroy(fence_);
        device_=pool_=cmd_=fence_=0;}
};
int main(){
    unsigned count=0;
    for(bool coherent:{false,true})for(bool initialLoss:{false,true})
      for(unsigned loss=0;loss<=12;++loss)
      for(auto limit:{uint64_t(64),uint64_t(80),UINT64_MAX}){
        VulkanQueueHealth health;d={};d.health=&health;d.coherent=coherent;d.lose=loss;
        if(initialLoss)health.observe(VK_ERROR_DEVICE_LOST);
        Frame frame;VkDeviceSize required=999;
        const unsigned normal=limit<80?5:coherent?10:12;
        const bool lost=initialLoss||(loss&&loss<=normal);
        const auto expected=lost?VK_ERROR_DEVICE_LOST:limit<80?VK_ERROR_OUT_OF_DEVICE_MEMORY:VK_SUCCESS;
        assert(frame.initialize(1,2,0,{},limit,&required,&health)==expected);
        assert(d.stage==(initialLoss?0:lost?loss:normal));
        assert(health.lost()==lost&&required==(expected==VK_ERROR_OUT_OF_DEVICE_MEMORY?80u:0u));
        if(expected!=VK_SUCCESS)assert(d.created==d.destroyed&&!frame.device_);
        frame.reset();assert(d.created==d.destroyed);++count;
      }
    // Driver failures can write non-owned handles: only successfully
    // created resources are destroyed, including after a later loss.
    for(unsigned fail:{1u,2u,3u,4u,7u,8u,9u,10u})
      for(auto error:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST})
      for(bool simultaneous:{false,true}){
        VulkanQueueHealth health;d={};d.health=&health;d.fail=fail;d.error=error;
        if(simultaneous)d.lose=fail;
        Frame frame;VkDeviceSize required=999;
        const auto expected=simultaneous?VK_ERROR_DEVICE_LOST:error;
        assert(frame.initialize(1,2,0,{},UINT64_MAX,&required,&health)==expected);
        assert(d.stage==fail&&d.created==d.destroyed&&!frame.device_&&!required);
        assert(health.lost()==(expected==VK_ERROR_DEVICE_LOST));++count;
      }
    std::printf("PASS %u native frame allocation health and ownership cases\n",count);
}
