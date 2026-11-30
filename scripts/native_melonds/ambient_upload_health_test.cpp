// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include "ambient_ds_mapped_range.h"
#include "ambient_ds_upload_budget.h"
#include <cassert>
#include <cstdio>
#include <cstring>
#include <initializer_list>
using namespace ambient::melonds::vk;
using VkDeviceSize=uint64_t;
using VkDevice=unsigned;
using VkPhysicalDevice=unsigned;
using VkBufferUsageFlags=unsigned;
using VkBuffer=unsigned;
using VkDeviceMemory=unsigned;
using VkFence=unsigned;
enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,
    VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,VK_ERROR_FEATURE_NOT_PRESENT=-8,VK_NOT_READY=1};
using VulkanQueueHealth=QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
constexpr unsigned VK_NULL_HANDLE=0,VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO=1,VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO=2,
    VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE=3,VK_BUFFER_USAGE_TRANSFER_SRC_BIT=1,VK_SHARING_MODE_EXCLUSIVE=0,
    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT=1,VK_MEMORY_PROPERTY_HOST_COHERENT_BIT=2;
constexpr uint64_t VK_WHOLE_SIZE=UINT64_MAX;
struct VkBufferCreateInfo{unsigned sType=0;VkDeviceSize size=0;unsigned usage=0,sharingMode=0;};
struct VkMemoryRequirements{VkDeviceSize size=0;unsigned memoryTypeBits=0;};
struct VkMemoryAllocateInfo{unsigned sType=0;VkDeviceSize allocationSize=0;unsigned memoryTypeIndex=0;};
struct VkPhysicalDeviceProperties{struct{VkDeviceSize nonCoherentAtomSize=16;}limits;};
struct VkMappedMemoryRange{unsigned sType=0,memory=0;VkDeviceSize offset=0,size=0;};
struct Driver {
    VulkanQueueHealth* health=nullptr;
    unsigned status=0,flush=0,destroy=0;
    bool coherent=false,lose=false;
    VkResult result=VK_SUCCESS;
    uint8_t bytes[256]{};
    VkDeviceSize allocation=64;
    VkResult call(){assert(!health||!health->lost());if(lose)health->observe(VK_ERROR_DEVICE_LOST);return result;}
} d;
VkResult vkCreateBuffer(VkDevice,const VkBufferCreateInfo* ci,void*,VkBuffer* out){d.allocation=ci->size;*out=1;return VK_SUCCESS;}
void vkGetBufferMemoryRequirements(VkDevice,VkBuffer,VkMemoryRequirements* out){*out={d.allocation,1};}
bool memoryType(VkPhysicalDevice,unsigned,unsigned flags,unsigned& type){type=0;return flags==1||d.coherent;}
void vkGetPhysicalDeviceProperties(VkPhysicalDevice,VkPhysicalDeviceProperties* out){*out={};}
VkResult vkAllocateMemory(VkDevice,const VkMemoryAllocateInfo*,void*,VkDeviceMemory* out){*out=2;return VK_SUCCESS;}
VkResult vkBindBufferMemory(VkDevice,VkBuffer,VkDeviceMemory,VkDeviceSize){return VK_SUCCESS;}
VkResult vkMapMemory(VkDevice,VkDeviceMemory,VkDeviceSize,VkDeviceSize,unsigned,void** out){*out=d.bytes;return VK_SUCCESS;}
void vkUnmapMemory(VkDevice,VkDeviceMemory){++d.destroy;}
void vkDestroyBuffer(VkDevice,VkBuffer,void*){++d.destroy;}
void vkFreeMemory(VkDevice,VkDeviceMemory,void*){++d.destroy;}
VkResult vkGetFenceStatus(VkDevice,VkFence f){assert(f==7);++d.status;return d.call();}
VkResult vkFlushMappedMemoryRanges(VkDevice,unsigned count,const VkMappedMemoryRange* r){
    assert(count==1&&r->memory==2&&r->offset==0&&r->size==16);++d.flush;return d.call();
}
#include "frame_requirement_handle.inc"
#include "render_upload_arena.inc"
int main(){
    unsigned count=0;
    for(bool coherent:{false,true})for(bool initialLoss:{false,true})for(bool duringCall:{false,true})
      for(auto result:{VK_SUCCESS,VK_NOT_READY,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST}){
        VulkanQueueHealth health;d={};d.health=&health;d.coherent=coherent;
        TextureUploadArena a;assert(a.initialize(1,2,64,0,UINT64_MAX,nullptr,&health)==VK_SUCCESS);
        assert(a.begin()==VK_SUCCESS);const uint32_t data=0x12345678;VkDeviceSize offset=99;
        assert(a.append(&data,4,offset)==VK_SUCCESS&&offset==0&&a.used()==4);
        d.result=result;d.lose=duringCall;
        if(initialLoss)health.observe(VK_ERROR_DEVICE_LOST);
        const auto expected=initialLoss?VK_ERROR_DEVICE_LOST:coherent?VK_SUCCESS:
            duringCall?VK_ERROR_DEVICE_LOST:result;
        assert(a.flush()==expected&&d.flush==unsigned(!initialLoss&&!coherent));
        const bool lost=health.lost();
        if(lost){offset=99;assert(a.append(&data,4,offset)==VK_ERROR_DEVICE_LOST&&offset==99&&a.used()==4);
            assert(a.appendAligned(&data,4,4,offset)==VK_ERROR_DEVICE_LOST&&!a.canAppend(4)&&!a.canFitFresh(4));}
        // Accepted-submission bookkeeping remains possible even after loss.
        assert(a.submitted(7));
        const auto before=d.status;
        const auto waitExpected=lost?VK_ERROR_DEVICE_LOST:duringCall?VK_ERROR_DEVICE_LOST:result;
        assert(a.begin()==waitExpected&&d.status==before+unsigned(!lost));
        assert(a.recording()==(waitExpected==VK_SUCCESS));
        a.reset();assert(d.destroy==3);
        // An arena can be initialized with a fresh device after reset.
        VulkanQueueHealth fresh;d={};d.health=&fresh;
        assert(a.initialize(1,2,64,0,UINT64_MAX,nullptr,&fresh)==VK_SUCCESS&&a.begin()==VK_SUCCESS);
        a.reset();assert(d.destroy==3);++count;
      }
    std::printf("PASS %u mapped upload owner-health cases\n",count);
    // Compare the actual staged byte streams, both orderings, repeated
    // consumers, nonzero offsets, exhaustion and every reset boundary.
    unsigned quads=0;
    constexpr float expected[2][12]{{0,1,1,0,1,1,0,1,0,0,1,0},{-1,-1,1,-1,-1,1,-1,1,1,-1,1,1}};
    for(bool reverse:{false,true})for(unsigned prefix:{0u,4u,16u,64u})
      for(unsigned capacity:{48u,64u,96u,128u,256u})for(bool discard:{false,true}){
        if(prefix>capacity)continue;
        VulkanQueueHealth health;d={};d.health=&health;d.coherent=true;
        TextureUploadArena a;assert(a.initialize(1,2,capacity,0,UINT64_MAX,nullptr,&health)==VK_SUCCESS);
        for(unsigned epoch=0;epoch<2;++epoch){
            assert(a.begin()==VK_SUCCESS);
            VkDeviceSize offset=99;
            const uint8_t padding[64]{};
            const unsigned lead=epoch?0:prefix;
            if(lead)assert(a.append(padding,lead,offset)==VK_SUCCESS&&offset==0);
            unsigned used=lead;
            for(unsigned k=0;k<2;++k){
                const unsigned kind=k^unsigned(reverse);
                auto append=[&](VkDeviceSize& dst){return kind?a.appendClipQuad(dst):a.appendUnitQuad(dst);};
                offset=UINT64_MAX;
                if(capacity-used<48){
                    assert(append(offset)==VK_ERROR_OUT_OF_HOST_MEMORY&&offset==UINT64_MAX&&a.used()==used);
                }else{
                    assert(append(offset)==VK_SUCCESS&&offset==used);
                    assert(std::memcmp(d.bytes+offset,expected[kind],48)==0);
                    used+=48;
                    for(unsigned repeat=0;repeat<32;++repeat){
                        VkDeviceSize cached=UINT64_MAX;
                        assert(append(cached)==VK_SUCCESS&&cached==offset&&a.used()==used);
                    }
                }
            }
            assert(a.used()==used);
            if(discard)assert(a.discard());
            else assert(a.submitted(7));
            offset=99;assert(a.appendClipQuad(offset)==VK_ERROR_INITIALIZATION_FAILED&&offset==99);
        }
        a.reset();assert(d.destroy==3);++quads;
      }
    {VulkanQueueHealth health;d={};d.health=&health;TextureUploadArena a;
     assert(a.initialize(1,2,64,0,UINT64_MAX,nullptr,&health)==VK_SUCCESS&&a.begin()==VK_SUCCESS);
     VkDeviceSize offset=99;assert(a.appendUnitQuad(offset)==VK_SUCCESS&&offset==0);
     health.observe(VK_ERROR_DEVICE_LOST);offset=99;
     assert(a.appendUnitQuad(offset)==VK_ERROR_DEVICE_LOST&&offset==99&&a.used()==48);++quads;}
    std::printf("PASS %u immutable quad staging/recycle cases\n",quads);
}
