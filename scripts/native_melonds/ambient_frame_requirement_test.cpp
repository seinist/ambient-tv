// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <initializer_list>
#include "ambient_queue_retirement.h"

using VkDeviceSize=uint64_t;
using VkPhysicalDevice=unsigned;
using VkDevice=unsigned;
using VkBuffer=unsigned;
using VkBufferUsageFlags=unsigned;
using VkImageUsageFlags=unsigned;
using VkMemoryPropertyFlags=unsigned;
enum VkResult {VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,
    VK_ERROR_DEVICE_LOST,VK_ERROR_INITIALIZATION_FAILED,VK_ERROR_FEATURE_NOT_PRESENT};
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
constexpr unsigned VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO=1,VK_SHARING_MODE_EXCLUSIVE=2;
constexpr unsigned VK_BUFFER_USAGE_TRANSFER_SRC_BIT=1,VK_BUFFER_USAGE_VERTEX_BUFFER_BIT=2,
    VK_BUFFER_USAGE_INDEX_BUFFER_BIT=4,VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT=8;
constexpr unsigned VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT=1,VK_IMAGE_USAGE_TRANSFER_SRC_BIT=2,
    VK_IMAGE_USAGE_SAMPLED_BIT=4,VK_FORMAT_R8G8B8A8_UNORM=5,VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT=8;
constexpr unsigned VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT=1;
struct VkExtent2D {unsigned width,height;};
struct VkBufferCreateInfo {unsigned sType=0;VkDeviceSize size=0;unsigned usage=0,sharingMode=0;};
struct VkMemoryRequirements {VkDeviceSize size=0;unsigned memoryTypeBits=0;};
struct Driver {
    VkResult create=VK_SUCCESS,image=VK_SUCCESS;
    VkDeviceSize requested=64,upload=80,output=256;
    bool visible=true,live=false;
    unsigned creates=0,requirements=0,destroys=0,images=0;
    VulkanQueueHealth* health=nullptr;unsigned loseAt=0;
    void stage(unsigned n){assert(!health||!health->lost());if(health&&loseAt==n)health->observe(VK_ERROR_DEVICE_LOST);}
} driver;
VkResult vkCreateBuffer(VkDevice device,const VkBufferCreateInfo* info,void*,VkBuffer* buffer){
    assert(device==2&&info->sType==VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO&&info->size==driver.requested&&
        info->usage==15&&info->sharingMode==VK_SHARING_MODE_EXCLUSIVE&&!driver.live);
    ++driver.creates;driver.stage(1);
    *buffer=99; // Even failure may modify the output parameter.
    if(driver.create==VK_SUCCESS)driver.live=true;
    return driver.create;
}
void vkGetBufferMemoryRequirements(VkDevice device,VkBuffer buffer,VkMemoryRequirements* req){
    assert(device==2&&buffer==99&&driver.live);
    ++driver.requirements;driver.stage(2);req->size=driver.upload;req->memoryTypeBits=1;
}
void vkDestroyBuffer(VkDevice device,VkBuffer buffer,void*){
    assert(device==2&&buffer==99&&driver.live);driver.live=false;++driver.destroys;
}
bool memoryType(VkPhysicalDevice physical,unsigned allowed,VkMemoryPropertyFlags required,unsigned& type){
    assert(physical==1&&allowed==1&&required==VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT);
    driver.stage(3);type=0;return driver.visible;
}
#include "frame_requirement_handle.inc"
struct TextureUploadArena {
#include "frame_requirement_buffer_info.inc"
#include "frame_requirement_upload.inc"
};
struct FrameBudget {VkDeviceSize uploadBytes=64;};
struct NativeFrameSlot {
#include "frame_requirement_usage.inc"
#include "frame_requirement_frame.inc"
};
struct Interface {VkPhysicalDevice gpu=1;VkDevice device=2;};
struct RasterImage {
    static VkResult probeAllocation(VkPhysicalDevice physical,VkDevice device,unsigned format,
        VkExtent2D extent,unsigned layers,VkImageUsageFlags usage,VkDeviceSize& required,unsigned flags,VulkanQueueHealth* health=nullptr){
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        assert(physical==1&&device==2&&format==VK_FORMAT_R8G8B8A8_UNORM&&extent.width==256&&
            extent.height==384&&layers==1&&usage==7&&flags==VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT);
        ++driver.images;driver.stage(4);const auto r=health?health->observe(driver.image):driver.image;
        required=r==VK_SUCCESS?driver.output:0;return r;
    }
};
struct Slot {
#include "frame_requirement_slot.inc"
};
int main(){
    constexpr VkResult results[]{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,
        VK_ERROR_DEVICE_LOST,VK_ERROR_INITIALIZATION_FAILED,VK_ERROR_FEATURE_NOT_PRESENT};
    unsigned cases=0;
    for(auto create:results)for(auto image:results)for(bool visible:{false,true})
      for(uint64_t upload:{uint64_t(0),uint64_t(80),UINT64_MAX})
      for(uint64_t output:{uint64_t(1),uint64_t(256),UINT64_MAX}){
        driver={};driver.create=create;driver.image=image;driver.visible=visible;
        driver.upload=upload;driver.output=output;
        VkDeviceSize required=17;
        const auto uploadStatus=create!=VK_SUCCESS?create:!upload?VK_ERROR_INITIALIZATION_FAILED:
            !visible?VK_ERROR_FEATURE_NOT_PRESENT:VK_SUCCESS;
        const auto expected=uploadStatus!=VK_SUCCESS?uploadStatus:image!=VK_SUCCESS?image:
            output>UINT64_MAX-upload?VK_ERROR_INITIALIZATION_FAILED:VK_SUCCESS;
        assert(Slot::probeRequired(Interface{},{256,384},FrameBudget{},required)==expected);
        assert(required==(expected==VK_SUCCESS?upload+output:0));
        assert(driver.creates==1&&driver.requirements==unsigned(create==VK_SUCCESS)&&
            driver.destroys==driver.requirements&&!driver.live);
        assert(driver.images==unsigned(uploadStatus==VK_SUCCESS));
        ++cases;
      }
    for(uint64_t bytes:{uint64_t(0),uint64_t(64ull*1024*1024+1),UINT64_MAX}){
        driver={};VkDeviceSize required=17;
        assert(NativeFrameSlot::probeUpload(1,2,FrameBudget{bytes},required)==VK_ERROR_INITIALIZATION_FAILED);
        assert(!required&&!driver.creates&&!driver.images);++cases;
    }
    for(auto image:results){
        driver={};driver.image=image;VkDeviceSize required=17;
        assert(Slot::completeRequirement(Interface{},{256,384},80,required)==image);
        assert(required==(image==VK_SUCCESS?336u:0u)&&!driver.creates&&driver.images==1);
        ++cases;
    }
    for(uint64_t upload:{uint64_t(0),uint64_t(1),uint64_t(80),UINT64_MAX})
      for(uint64_t output:{uint64_t(0),uint64_t(1),uint64_t(256),UINT64_MAX}){
        VkDeviceSize required=17;
        const bool valid=upload&&output&&output<=UINT64_MAX-upload;
        assert(Slot::combineRequirement(upload,output,required)==
            (valid?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED));
        assert(required==(valid?upload+output:0));++cases;
      }
    // A requirement-only buffer is destroyed even if its successful
    // creation races loss. Do not query requirements or image afterward.
    for(unsigned loss=0;loss<=4;++loss)for(bool initial:{false,true})
      for(auto create:results)for(auto image:results){
        driver={};VulkanQueueHealth health;driver.health=&health;driver.loseAt=loss;
        driver.create=create;driver.image=image;if(initial)health.observe(VK_ERROR_DEVICE_LOST);
        VkDeviceSize required=17;
        const unsigned last=initial?0:create!=VK_SUCCESS?1:4;
        const bool lost=initial||(loss&&loss<=last)||create==VK_ERROR_DEVICE_LOST||
            (create==VK_SUCCESS&&image==VK_ERROR_DEVICE_LOST);
        const auto expected=lost?VK_ERROR_DEVICE_LOST:create!=VK_SUCCESS?create:image;
        assert(Slot::probeRequired(Interface{},{256,384},FrameBudget{},required,&health)==expected);
        assert(health.lost()==lost&&required==(expected==VK_SUCCESS?336u:0u));
        assert(driver.creates==unsigned(!initial));
        assert(driver.destroys==unsigned(!initial&&create==VK_SUCCESS)&&!driver.live);
        assert(driver.requirements==unsigned(!initial&&create==VK_SUCCESS&&loss!=1));
        assert(driver.images==unsigned(!initial&&create==VK_SUCCESS&&(loss==0||loss==4)));
        ++cases;
      }
    std::printf("PASS %u production frame allocation requirement cases\n",cases);
}
