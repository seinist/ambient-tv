// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include "ambient_ds_descriptor_budget.h"
#include "ambient_ds_texture_layer_writes.h"
#include "ambient_ds_texture_array_budget.h"
#include <cassert>
#include <cstdio>
#include <cstddef>
#include <new>
#include <initializer_list>
using namespace ambient::melonds::vk;
using VkDeviceSize=uint64_t;
using VkDevice=unsigned;
using VkPhysicalDevice=unsigned;
using VkDescriptorPool=unsigned;
using VkDescriptorSet=unsigned;
using VkDescriptorSetLayout=unsigned;
using VkFence=unsigned;
using VkImage=unsigned;
using VkImageView=unsigned;
using VkCommandBuffer=unsigned;
using VkImageUsageFlags=unsigned;
enum VkResult {VK_SUCCESS=0,VK_NOT_READY=1,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,
    VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,VK_ERROR_OUT_OF_POOL_MEMORY=-5};
using VulkanQueueHealth=QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
constexpr unsigned VK_NULL_HANDLE=0,VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER=1,VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER=2,
    VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO=1,VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO=2,
    VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET=3,VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER=4,
    VK_IMAGE_LAYOUT_UNDEFINED=0,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL=1,
    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL=2,VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL=3,VK_IMAGE_LAYOUT_GENERAL=4,
    VK_FORMAT_R8G8B8A8_UINT=1,VK_IMAGE_ASPECT_COLOR_BIT=1,VK_IMAGE_USAGE_SAMPLED_BIT=1,
    VK_IMAGE_USAGE_TRANSFER_DST_BIT=2,VK_IMAGE_USAGE_TRANSFER_SRC_BIT=4,
    VK_ACCESS_TRANSFER_WRITE_BIT=1,VK_ACCESS_SHADER_READ_BIT=2,VK_QUEUE_FAMILY_IGNORED=~0u,
    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT=1,VK_PIPELINE_STAGE_TRANSFER_BIT=2,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT=4;
struct VkDescriptorPoolSize {unsigned type=0,descriptorCount=0;};
struct VkDescriptorPoolCreateInfo {unsigned sType=0,maxSets=0,poolSizeCount=0;const VkDescriptorPoolSize* pPoolSizes=nullptr;};
struct VkDescriptorSetAllocateInfo {unsigned sType=0,descriptorPool=0,descriptorSetCount=0;const VkDescriptorSetLayout* pSetLayouts=nullptr;};
struct VkDescriptorBufferInfo {unsigned buffer=0;VkDeviceSize offset=0,range=0;};
struct VkDescriptorImageInfo {unsigned sampler=0,imageView=0,imageLayout=0;};
struct VkWriteDescriptorSet {unsigned sType=0,dstSet=0,dstBinding=0,descriptorCount=0,descriptorType=0;
    const VkDescriptorBufferInfo* pBufferInfo=nullptr;const VkDescriptorImageInfo* pImageInfo=nullptr;};
struct VkDescriptorSetLayoutBinding {unsigned binding=0,descriptorType=0,descriptorCount=0;};
struct Spec {const VkDescriptorSetLayoutBinding* bindings;unsigned bindingCount;};
struct RasterProgram {
    static constexpr VkDescriptorSetLayoutBinding bindings[]{{0,VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,1},{1,VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,2}};
    Spec s{bindings,2};
    const Spec* spec() const{return &s;}
    VkDescriptorSetLayout descriptorLayout() const{return 5;}
};
struct Driver {
    VulkanQueueHealth* health=nullptr;
    unsigned calls=0,lossAt=0,failAt=0,pools=0,poolDestroyed=0,sets=0,
        images=0,imagesDestroyed=0,barriers=0,copies=0,clears=0,rollovers=0;
    VkResult failure=VK_ERROR_OUT_OF_DEVICE_MEMORY;
    VkResult call(){
        assert(!health||!health->lost());++calls;
        if(health&&lossAt==calls)health->observe(VK_ERROR_DEVICE_LOST);
        return failAt==calls?failure:VK_SUCCESS;
    }
} d;
VkResult vkCreateDescriptorPool(VkDevice,const VkDescriptorPoolCreateInfo* info,void*,VkDescriptorPool* out){
    assert(info->maxSets==2&&info->poolSizeCount==2);*out=7;
    const auto r=d.call();if(r==VK_SUCCESS)++d.pools;return r;
}
void vkDestroyDescriptorPool(VkDevice,VkDescriptorPool pool,void*){
    assert(pool==7&&d.poolDestroyed<d.pools);++d.poolDestroyed;d.sets=0;
}
VkResult vkAllocateDescriptorSets(VkDevice,const VkDescriptorSetAllocateInfo* info,VkDescriptorSet* out){
    assert(info->descriptorPool==7&&info->descriptorSetCount==1&&*info->pSetLayouts==5);*out=9;
    const auto r=d.call();if(r==VK_SUCCESS)++d.sets;return r;
}
void vkUpdateDescriptorSets(VkDevice,unsigned count,const VkWriteDescriptorSet* write,unsigned,void*){
    assert(count>=1&&count<=2&&d.sets);
    for(unsigned i=0;i<count;++i){
        const auto& w=write[i];assert(w.dstSet==9);
        if(w.dstBinding==0)assert(w.pBufferInfo&&w.pBufferInfo->buffer==6&&w.descriptorCount==1&&!w.pImageInfo);
        else {assert(w.dstBinding==1&&w.pImageInfo&&w.descriptorCount==2&&!w.pBufferInfo);
            assert(w.pImageInfo[0].imageView==2&&w.pImageInfo[1].imageView==3);}
    }
    (void)d.call();
}
VkResult vkGetFenceStatus(VkDevice,VkFence fence){assert(fence==2);return d.call();}
VkResult vkResetDescriptorPool(VkDevice,VkDescriptorPool pool,unsigned){
    assert(pool==7);const auto r=d.call();if(r==VK_SUCCESS)d.sets=0;return r;
}
struct VkExtent2D {unsigned width,height;};
struct VkExtent3D {unsigned width,height,depth;};
struct VkImageSubresourceRange {unsigned aspectMask=0,baseMipLevel=0,levelCount=0,baseArrayLayer=0,layerCount=0;};
struct VkImageSubresourceLayers {unsigned aspectMask=0,mipLevel=0,baseArrayLayer=0,layerCount=0;};
struct VkImageMemoryBarrier {unsigned sType=0,srcAccessMask=0,dstAccessMask=0,oldLayout=0,newLayout=0,
    srcQueueFamilyIndex=0,dstQueueFamilyIndex=0;VkImage image=0;VkImageSubresourceRange subresourceRange{};};
struct VkBufferImageCopy {VkDeviceSize bufferOffset=0;VkImageSubresourceLayers imageSubresource{};VkExtent3D imageExtent{};};
struct VkClearColorValue {unsigned value[4]{};};
struct RasterImage {
    VkImage handle=0;VkDeviceSize bytes=0;
    ~RasterImage(){if(handle){assert(d.imagesDestroyed<d.images);++d.imagesDestroyed;}}
    VkResult initialize(VkPhysicalDevice,VkDevice,unsigned,VkExtent2D extent,unsigned layers,
        VkImageUsageFlags,unsigned,bool,unsigned,VkDeviceSize limit,VkDeviceSize*,VulkanQueueHealth*){
        assert(!handle);const auto r=d.call();
        if(r==VK_SUCCESS){bytes=VkDeviceSize(extent.width)*extent.height*layers*4;assert(bytes<=limit);handle=++d.images;}
        return r;
    }
    VkDeviceSize allocationBytes() const{return bytes;}
    VkImage image() const{return handle;}
    VkImageView view() const{return handle;}
};
struct TextureUploadArena {
    bool room=true;
    bool recording() const{return true;}
    bool canAppend(VkDeviceSize,unsigned,VkDeviceSize) const{return room;}
    bool canFitFresh(VkDeviceSize,unsigned,VkDeviceSize) const{return true;}
    VkResult append(const void*,VkDeviceSize,VkDeviceSize& offset){offset=0;return d.call();}
    unsigned buffer() const{return 6;}
};
void vkCmdPipelineBarrier(VkCommandBuffer,unsigned,unsigned,unsigned,unsigned,void*,unsigned,void*,
    unsigned count,const VkImageMemoryBarrier* barriers){
    assert(count&&barriers[0].image);++d.barriers;(void)d.call();
}
void vkCmdClearColorImage(VkCommandBuffer,VkImage image,unsigned,const VkClearColorValue*,unsigned count,const VkImageSubresourceRange*){
    assert(image&&count);++d.clears;(void)d.call();
}
void vkCmdCopyBufferToImage(VkCommandBuffer,unsigned,VkImage image,unsigned,unsigned count,const VkBufferImageCopy*){
    assert(image&&count==1);++d.copies;(void)d.call();
}
#include "frame_requirement_handle.inc"
#include "render_descriptor_arena.inc"
#include "render_texture_pool.inc"
VkResult rollover(void* ctx) noexcept {
    ++d.rollovers;const auto r=d.call();if(r==VK_SUCCESS)static_cast<TextureUploadArena*>(ctx)->room=true;return r;
}
int main(){
    unsigned descriptors=0,textures=0;
    // Healthy trace: create, allocate, two writes, fence query, pool reset.
    for(bool shared:{false,true})for(unsigned loss=0;loss<=6;++loss)
      for(unsigned fail=0;fail<=6;++fail)
      for(auto error:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST,VK_NOT_READY}){
        // The driver can report errors only on result-bearing operations.
        if(fail==3||fail==4||(!shared&&loss))continue;
        VulkanQueueHealth health;d={};d.health=shared?&health:nullptr;d.lossAt=loss;d.failAt=fail;d.failure=error;
        DescriptorArena arena;RasterProgram program;VkDescriptorSet set{};
        VkResult result=arena.initialize(1,2,2,4,shared?&health:nullptr);
        if(result==VK_SUCCESS)result=arena.allocate(program,set);
        const bool allocated=set!=0;
        if(result==VK_SUCCESS&&!arena.writeUniform(program,set,0,{6,0,16}))result=VK_ERROR_DEVICE_LOST;
        const VkDescriptorImageInfo images[]{{1,2,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL},{1,3,VK_IMAGE_LAYOUT_GENERAL}};
        if(result==VK_SUCCESS&&!arena.writeImages(program,set,1,images,2))result=VK_ERROR_DEVICE_LOST;
        if(result==VK_SUCCESS)result=arena.recycle(2);
        const unsigned terminal=fail&&(!shared||!loss||fail<loss)?fail:shared&&loss?loss:6;
        assert(d.calls==terminal);
        const auto expected=shared&&loss&&loss<=terminal?VK_ERROR_DEVICE_LOST:fail?error:VK_SUCCESS;
        assert(result==expected);
        assert(allocated==(terminal>2));
        const auto used=arena.used();
        assert(used.sets==d.sets&&used.uniforms==d.sets&&used.images==2*d.sets);
        if(shared&&health.lost()){
            const auto calls=d.calls;VkDescriptorSet next=0;
            // A failed initialization never attaches the health pointer.
            if(arena.queueHealth()){
                assert(arena.allocate(program,next)==VK_ERROR_DEVICE_LOST&&!next);
                assert(!arena.hasCapacity({1,1,2})&&!arena.writeUniform(program,9,0,{6,0,16}));
                assert(arena.discardUnsubmitted()==VK_ERROR_DEVICE_LOST);
            }
            assert(d.calls==calls);
        }
        arena.reset();assert(d.pools==d.poolDestroyed&&!d.sets);++descriptors;
      }
    unsigned batchCases=0;
    for(bool reverse:{false,true})for(unsigned fault=0;fault<9;++fault){
        VulkanQueueHealth health;d={};d.health=&health;
        DescriptorArena arena;RasterProgram program;VkDescriptorSet set{};
        assert(arena.initialize(1,2,2,4,&health)==VK_SUCCESS&&arena.allocate(program,set)==VK_SUCCESS);
        VkDescriptorImageInfo images[]{{1,2,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL},{1,3,VK_IMAGE_LAYOUT_GENERAL}};
        DescriptorArena::Binding u{0,{6,0,16}},i{1,{},images,2};
        if(fault==1)u.buffer.range=0;
        if(fault==2)i.binding=0;
        if(fault==3)i.count=1;
        if(fault==4)images[1].imageLayout=VK_IMAGE_LAYOUT_UNDEFINED;
        if(fault==5)i.binding=99;
        if(fault==6)health.observe(VK_ERROR_DEVICE_LOST);
        if(fault==7)d.lossAt=3;
        if(fault==8)images[1].sampler=0;
        const auto calls=d.calls;
        const bool ok=reverse?arena.writeBatch(program,set,{i,u}):arena.writeBatch(program,set,{u,i});
        assert(ok==(fault==0));
        assert(d.calls==calls+unsigned(fault==0||fault==7));
        arena.reset();assert(d.pools==d.poolDestroyed);++batchCases;
    }
    std::printf("PASS %u atomic descriptor batch validation cases\n",batchCases);
    // Adaptive OOM retry, repeated upload, pending clears and staging
    // rollover: loss at every operation forbids all subsequent driver work.
    for(bool adaptive:{false,true})for(bool pressure:{false,true})
      for(unsigned loss=0;loss<=13;++loss){
        VulkanQueueHealth health;d={};d.health=&health;d.lossAt=loss;
        if(adaptive)d.failAt=1;
        TextureUploadArena arena;TextureArrayPool pool;assert(pool.initialize(1,2));
        assert(pool.beginFrame(1,arena,rollover,&arena,0,nullptr,nullptr,&health));
        unsigned actual=99;const auto handle=pool.generate(8,8,4,adaptive?&actual:nullptr);
        uint32_t data[64]{};
        if(handle){
            pool.upload(handle,8,8,0,data);
            arena.room=!pressure;
            pool.upload(handle,8,8,0,data);
        }
        pool.endFrame();
        const auto expectedCalls=unsigned(adaptive)+(pressure?11u:9u);
        const bool lost=loss&&loss<=expectedCalls;
        assert(d.calls==(lost?loss:expectedCalls));
        assert(pool.status()==(lost?VK_ERROR_DEVICE_LOST:VK_SUCCESS));
        if(!lost)assert(handle&&pool.view(handle)&&d.copies==2&&d.rollovers==unsigned(pressure));
        else assert(!pool.view(handle));
        const auto before=d.calls;
        assert(!pool.beginFrame(1,arena,rollover,&arena,0,nullptr,nullptr,&health)==lost);
        pool.endFrame(false);assert(d.calls==before);
        pool.reset();assert(d.images==d.imagesDestroyed);++textures;
      }
    // Cross the 64-barrier emission boundary. A failed transfer batch
    // must keep its image owners until the caller discards/retires work.
    unsigned batches=0;
    for(unsigned loss=0;loss<=197;++loss){
        VulkanQueueHealth health;d={};d.health=&health;
        TextureUploadArena arena;TextureArrayPool pool;assert(pool.initialize(1,2));
        assert(pool.beginFrame(1,arena,nullptr,nullptr,0,nullptr,nullptr,&health));
        for(unsigned n=0;n<65;++n)assert(pool.generate(8,8,2)==n+1);
        assert(d.calls==130);
        // 65 pending clears, two barrier emissions, no further allocation.
        d.lossAt=loss>130?loss:0;
        pool.endFrame();
        const bool lost=loss>130;
        assert(d.calls==(lost?loss:197));
        assert(pool.status()==(lost?VK_ERROR_DEVICE_LOST:VK_SUCCESS));
        assert(d.images==65&&!d.imagesDestroyed);
        for(unsigned n=1;n<=65;++n)assert(bool(pool.view(n))==!lost);
        pool.reset();assert(d.images==d.imagesDestroyed);++batches;
        // Avoid repeating the identical successful batch 130 times.
        if(!loss)loss=130;
    }
    std::printf("PASS %u descriptor health cases, %u texture recording health cases, %u multi-array transfer cases\n",
        descriptors,textures,batches);
}
