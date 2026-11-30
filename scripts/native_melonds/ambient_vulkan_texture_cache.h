// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_target.h"
#include "ambient_ds_mapped_range.h"
#include "ambient_ds_upload_budget.h"
#include "ambient_ds_texture_layer_writes.h"
#include "ambient_ds_texture_array_budget.h"
#include <cstring>
#include <limits>
#include <memory>
#include <new>

namespace ambient::melonds::vk {

// One mapped upload buffer per retired frontend frame slot. A submitted
// buffer cannot be reused until its fence signals. The fence is borrowed
// and must remain valid until begin() observes retirement.
class TextureUploadArena {
public:
    TextureUploadArena()=default;
    TextureUploadArena(const TextureUploadArena&)=delete;
    TextureUploadArena& operator=(const TextureUploadArena&)=delete;
    ~TextureUploadArena(){reset();}
    // Requirements-only probe for an explicitly budget-rejected ring slot.
    // No buffer memory is allocated, bound or mapped on this path.
    static VkResult probeAllocation(VkPhysicalDevice physical,VkDevice device,VkDeviceSize bytes,
                                    VkBufferUsageFlags extraUsage,VkDeviceSize& required,VulkanQueueHealth* health=nullptr) noexcept {
        required=0;
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if(!physical||!device||!bytes||bytes>64ull*1024*1024)return VK_ERROR_INITIALIZATION_FAILED;
        const auto ci=bufferInfo(bytes,extraUsage);
        VkBuffer buffer{};
        auto r=run([&]{return acquireHandle(buffer,[&](auto* out){return vkCreateBuffer(device,&ci,nullptr,out);});});
        VkMemoryRequirements req{};
        if(r==VK_SUCCESS)r=run([&]{vkGetBufferMemoryRequirements(device,buffer,&req);return VK_SUCCESS;});
        if(buffer)vkDestroyBuffer(device,buffer,nullptr);
        if(r!=VK_SUCCESS)return r;
        if(!req.size)return VK_ERROR_INITIALIZATION_FAILED;
        uint32_t type{};
        r=run([&]{return memoryType(physical,req.memoryTypeBits,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT,type)?
            VK_SUCCESS:VK_ERROR_FEATURE_NOT_PRESENT;});
        if(r!=VK_SUCCESS)return r;
        required=req.size;return VK_SUCCESS;
    }
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,VkDeviceSize bytes,
                        VkBufferUsageFlags extraUsage=0,VkDeviceSize allocationLimit=UINT64_MAX,
                        VkDeviceSize* budgetRequired=nullptr,VulkanQueueHealth* health=nullptr) noexcept {
        if(budgetRequired)*budgetRequired=0;
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(device_||!physical||!device||!bytes||bytes>64ull*1024*1024)
            return VK_ERROR_INITIALIZATION_FAILED;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        device_=device;capacity_=bytes;health_=health;
        const auto ci=bufferInfo(bytes,extraUsage);
        auto r=run([&]{return acquireHandle(buffer_,[&](auto* out){return vkCreateBuffer(device_,&ci,nullptr,out);});});
        if(r!=VK_SUCCESS)return fail(r);
        VkMemoryRequirements req{};
        r=run([&]{vkGetBufferMemoryRequirements(device_,buffer_,&req);return VK_SUCCESS;});
        if(r!=VK_SUCCESS)return fail(r);
        if(!req.size)return fail(VK_ERROR_INITIALIZATION_FAILED);
        if(req.size>allocationLimit){
            if(budgetRequired)*budgetRequired=req.size;
            return fail(VK_ERROR_OUT_OF_DEVICE_MEMORY);
        }
        VkMemoryAllocateInfo ai{};
        ai.sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;ai.allocationSize=req.size;
        allocationBytes_=req.size;
        r=run([&]{
            coherent_=memoryType(physical,req.memoryTypeBits,
                                 VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                                 ai.memoryTypeIndex);
            return VK_SUCCESS;
        });
        if(r!=VK_SUCCESS)return fail(r);
        if(!coherent_){
            r=run([&]{return memoryType(physical,req.memoryTypeBits,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT,
                ai.memoryTypeIndex)?VK_SUCCESS:VK_ERROR_FEATURE_NOT_PRESENT;});
            if(r!=VK_SUCCESS)return fail(r);
        }
        if(!coherent_){
            VkPhysicalDeviceProperties props{};
            r=run([&]{vkGetPhysicalDeviceProperties(physical,&props);return VK_SUCCESS;});
            if(r!=VK_SUCCESS)return fail(r);
            atom_=props.limits.nonCoherentAtomSize;
            if(!mappedPrefixSize(bytes,allocationBytes_,atom_))return fail(VK_ERROR_INITIALIZATION_FAILED);
        }
        r=run([&]{return acquireHandle(memory_,[&](auto* out){return vkAllocateMemory(device_,&ai,nullptr,out);});});
        if(r!=VK_SUCCESS)return fail(r);
        r=run([&]{return vkBindBufferMemory(device_,buffer_,memory_,0);});
        if(r!=VK_SUCCESS)return fail(r);
        r=run([&]{return acquireHandle(mapped_,[&](auto* out){return vkMapMemory(device_,memory_,0,VK_WHOLE_SIZE,0,out);});});
        if(r!=VK_SUCCESS)return fail(r);
        return VK_SUCCESS;
    }
    VkResult begin() noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!buffer_||recording_)return VK_ERROR_INITIALIZATION_FAILED;
        if(fence_) {
            const auto r=health_?health_->run([&]{return vkGetFenceStatus(device_,fence_);}):
                vkGetFenceStatus(device_,fence_);
            if(r!=VK_SUCCESS)return r;
            fence_=VK_NULL_HANDLE;
        }
        used_=0;quadOffsets_[0]=quadOffsets_[1]=UINT64_MAX;recording_=true;return VK_SUCCESS;
    }
    VkResult append(const void* data,VkDeviceSize bytes,VkDeviceSize& offset) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(bytes%4)return VK_ERROR_INITIALIZATION_FAILED;
        return appendAligned(data,bytes,4,offset);
    }
    // These two immutable geometries are shared by all DS passes in this
    // recording. They are never carried across a fence recycle or discard.
    VkResult appendUnitQuad(VkDeviceSize& offset) noexcept {return appendQuad(false,offset);}
    VkResult appendClipQuad(VkDeviceSize& offset) noexcept {return appendQuad(true,offset);}
    // Immutable slices for packed 16-bit indices/vertices and std140
    // uniforms. Align offsets to the actual physical-device requirements.
    // Failed allocations leave the cursor and output offset unchanged.
    VkResult appendAligned(const void* data,VkDeviceSize bytes,VkDeviceSize alignment,
                           VkDeviceSize& offset) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!recording_||!data||!bytes||!alignment||(alignment&(alignment-1)))
            return VK_ERROR_INITIALIZATION_FAILED;
        uint64_t next=0;
        if(!uploadPlacement(used_,capacity_,bytes,alignment,0,next))
            return VK_ERROR_OUT_OF_HOST_MEMORY;
        std::memcpy(static_cast<uint8_t*>(mapped_)+next,data,size_t(bytes));
        used_=next+bytes;offset=next;
        return VK_SUCCESS;
    }
    VkResult flush() const noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!recording_)return VK_ERROR_INITIALIZATION_FAILED;
        if(coherent_||!used_)return VK_SUCCESS;
        // Flush only the occupied prefix, including its final atom.
        // Small frames no longer flush an entire 32MiB staging allocation.
        const auto size=mappedPrefixSize(used_,allocationBytes_,atom_);
        if(!size)return VK_ERROR_INITIALIZATION_FAILED;
        VkMappedMemoryRange r{};
        r.sType=VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
        r.memory=memory_;r.offset=0;r.size=size;
        return health_?health_->run([&]{return vkFlushMappedMemoryRanges(device_,1,&r);}):
            vkFlushMappedMemoryRanges(device_,1,&r);
    }
    bool submitted(VkFence fence) noexcept {
        if(!recording_||!fence)return false;
        fence_=fence;recording_=false;return true;
    }
    // Only after discarding/resetting the unsubmitted command buffer.
    bool discard() noexcept {
        if(!recording_)return false;
        recording_=false;used_=0;quadOffsets_[0]=quadOffsets_[1]=UINT64_MAX;return true;
    }
    bool recording() const noexcept{return recording_;}
    VkBuffer buffer() const noexcept{return buffer_;}
    VkDeviceSize used() const noexcept{return used_;}
    VkDeviceSize allocationBytes() const noexcept{return allocationBytes_;}
    bool canAppend(VkDeviceSize bytes,VkDeviceSize alignment=4,VkDeviceSize reserve=0) const noexcept {
        uint64_t offset=0;
        return (!health_||!health_->lost())&&recording_&&uploadPlacement(used_,capacity_,bytes,alignment,reserve,offset);
    }
    bool canFitFresh(VkDeviceSize bytes,VkDeviceSize alignment=4,VkDeviceSize reserve=0) const noexcept {
        uint64_t offset=0;
        return (!health_||!health_->lost())&&buffer_&&uploadPlacement(0,capacity_,bytes,alignment,reserve,offset);
    }
    // Owner must retire submitted work before destroying this object.
    void reset() noexcept {
        if(device_) {
            if(mapped_)vkUnmapMemory(device_,memory_);
            if(buffer_)vkDestroyBuffer(device_,buffer_,nullptr);
            if(memory_)vkFreeMemory(device_,memory_,nullptr);
        }
        device_=VK_NULL_HANDLE;buffer_=VK_NULL_HANDLE;memory_=VK_NULL_HANDLE;
        mapped_=nullptr;capacity_=used_=allocationBytes_=0;atom_=1;
        recording_=coherent_=false;fence_=VK_NULL_HANDLE;health_=nullptr;
        quadOffsets_[0]=quadOffsets_[1]=UINT64_MAX;
    }
private:
    static VkBufferCreateInfo bufferInfo(VkDeviceSize bytes,VkBufferUsageFlags extraUsage) noexcept {
        VkBufferCreateInfo ci{};ci.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
        ci.size=bytes;ci.usage=VK_BUFFER_USAGE_TRANSFER_SRC_BIT|extraUsage;
        ci.sharingMode=VK_SHARING_MODE_EXCLUSIVE;return ci;
    }
    friend class NativeFrameSlot;
    // Only NativeFrameSlot may bypass the driver status query, after
    // its own wait succeeded for this exact submission fence.
    VkResult beginAfterRetirement(VkFence fence) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!buffer_||recording_||!fence||fence_!=fence)return VK_ERROR_INITIALIZATION_FAILED;
        fence_=VK_NULL_HANDLE;used_=0;quadOffsets_[0]=quadOffsets_[1]=UINT64_MAX;
        recording_=true;return VK_SUCCESS;
    }
    VkResult fail(VkResult r) noexcept{reset();return r;}
    VkResult appendQuad(bool clip,VkDeviceSize& offset) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!recording_)return VK_ERROR_INITIALIZATION_FAILED;
        auto& cached=quadOffsets_[unsigned(clip)];
        if(cached!=UINT64_MAX){offset=cached;return VK_SUCCESS;}
        constexpr float unit[]{0,1,1,0,1,1,0,1,0,0,1,0};
        constexpr float clipSpace[]{-1,-1,1,-1,-1,1,-1,1,1,-1,1,1};
        VkDeviceSize placed=0;
        const auto r=append(clip?clipSpace:unit,sizeof(unit),placed);
        if(r==VK_SUCCESS){cached=placed;offset=placed;}
        return r;
    }
    VkDevice device_=VK_NULL_HANDLE;
    VkBuffer buffer_=VK_NULL_HANDLE;
    VkDeviceMemory memory_=VK_NULL_HANDLE;
    void* mapped_=nullptr;
    VkDeviceSize capacity_=0,used_=0,allocationBytes_=0,atom_=1;
    VkDeviceSize quadOffsets_[2]{UINT64_MAX,UINT64_MAX};
    bool recording_=false,coherent_=false;
    VkFence fence_=VK_NULL_HANDLE;
    // Borrowed from the owning frame/context, which outlives this arena.
    VulkanQueueHealth* health_=nullptr;
};

// Direct adapter for melonDS's existing generic Texcache decoder. Each
// texture array contains the original RGB6A5 integer texels, not normalized
// RGBA8. Decode/VRAM dirtiness/palette hashes remain owned by melonDS.
// All commands use the same externally synchronized graphics queue.
class TextureArrayPool {
public:
    TextureArrayPool()=default;
    TextureArrayPool(const TextureArrayPool&)=delete;
    TextureArrayPool& operator=(const TextureArrayPool&)=delete;
    bool initialize(VkPhysicalDevice physical,VkDevice device,VkDeviceSize budget=128ull*1024*1024) noexcept {
        if(device_||!physical||!device||!budget||budget>512ull*1024*1024)return false;
        physical_=physical;device_=device;budget_=budget;return true;
    }
    // Rollover is permitted only while decoding textures, before any
    // scene render pass or scene descriptor/uniform allocation. The
    // callback retires and begins the same slot and command-buffer handle.
    using Rollover=VkResult(*)(void*) noexcept;
    using Admission=VkResult(*)(void*) noexcept;
    bool beginFrame(VkCommandBuffer cmd,TextureUploadArena& arena,
                    Rollover rollover=nullptr,void* context=nullptr,VkDeviceSize reserve=0,
                    Admission admission=nullptr,void* admissionContext=nullptr,
                    VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost()){failed(VK_ERROR_DEVICE_LOST);return false;}
        if(!device_||cmd_||!cmd||!arena.recording()||failure_!=VK_SUCCESS||
           (rollover&&!context)||(!rollover&&(context||reserve))||
           bool(admission)!=bool(admissionContext))return false;
        if(admission){
            auto r=admission(admissionContext);
            if(health)r=health->observe(r);
            if(r!=VK_SUCCESS){failed(r);return false;}
        }
        cmd_=cmd;arena_=&arena;rollover_=rollover;context_=context;reserve_=reserve;
        admission_=admission;admissionContext_=admissionContext;health_=health;
        if(!deviceHealthy()){endFrame(false);return false;}
        return true;
    }
    void endFrame(bool complete=true) noexcept{
        // A failed decode is abandoned by the owner; never record more
        // commands into a possibly failed slot. Reset drops its ledger.
        if(complete&&cmd_&&admitRecording())flushWrites();
        (void)deviceHealthy();
        cmd_=VK_NULL_HANDLE;arena_=nullptr;rollover_=nullptr;context_=nullptr;reserve_=0;
        admission_=nullptr;admissionContext_=nullptr;health_=nullptr;
    }
    VkResult status() const noexcept{return health_&&health_->lost()?VK_ERROR_DEVICE_LOST:failure_;}
    VkDeviceSize allocatedBytes() const noexcept{return allocated_;}
    bool pressured() const noexcept {
        return allocated_>=budget_-budget_/4||activeCount_>=arrays_.size()*3/4;
    }
    VkDeviceSize remainingBytes() const noexcept {
        return allocated_<=budget_?budget_-allocated_:0;
    }
    size_t remainingArrays() const noexcept {return arrays_.size()-activeCount_;}
    bool criticallyPressured() const noexcept {
        return allocated_>=budget_-budget_/8||activeCount_>=arrays_.size()*7/8;
    }
    uint32_t preferredLayers(uint32_t width,uint32_t height,uint32_t ordinal,uint32_t upstream) const noexcept {
        return preferredTextureLayers(width,height,ordinal,upstream,remainingBytes());
    }
    uint32_t generate(uint32_t width,uint32_t height,uint32_t layers,uint32_t* actualLayers=nullptr) noexcept {
        if(actualLayers)*actualLayers=0;
        if(!admitRecording())return 0;
        if(!cmd_||!width||!height||width>1024||height>1024||!layers||layers>64||
           (width&(width-1))||(height&(height-1))||width<8||height<8||
           activeCount_>=arrays_.size())return failed(VK_ERROR_INITIALIZATION_FAILED);
        size_t slot=0;
        while(slot<used_&&arrays_[slot])++slot;
        if(slot>=arrays_.size())return failed(VK_ERROR_INITIALIZATION_FAILED);
        auto entry=std::unique_ptr<Entry>(new(std::nothrow) Entry);
        if(!entry)return failed(VK_ERROR_OUT_OF_HOST_MEMORY);
        // Retry smaller arrays only before recording anything, and only
        // for device-memory exhaustion. Never retry a lost device.
        VkResult result=VK_ERROR_INITIALIZATION_FAILED;
        layers=allocateTextureLayers(layers,actualLayers!=nullptr,[&](uint32_t candidate) noexcept {
            if(!deviceHealthy()){result=VK_ERROR_DEVICE_LOST;return TextureLayerAttempt::Stop;}
            const VkDeviceSize nominal=VkDeviceSize(width)*height*candidate*4;
            result=nominal>remainingBytes()?VK_ERROR_OUT_OF_DEVICE_MEMORY:
                entry->image.initialize(physical_,device_,VK_FORMAT_R8G8B8A8_UINT,{width,height},
                    candidate,textureUsage_,VK_IMAGE_ASPECT_COLOR_BIT,true,0,remainingBytes(),nullptr,health_);
            if(health_)result=health_->observe(result);
            return result==VK_SUCCESS?TextureLayerAttempt::Success:
                result==VK_ERROR_OUT_OF_DEVICE_MEMORY?TextureLayerAttempt::Retry:TextureLayerAttempt::Stop;
        });
        if(!layers)return failed(result);
        if(!admitRecording())return 0;
        const auto bytes=entry->image.allocationBytes();
        if(allocated_>budget_||bytes>budget_-allocated_)return failed(VK_ERROR_OUT_OF_DEVICE_MEMORY);
        entry->width=width;entry->height=height;entry->layers=layers;
        // Transition all layers now but defer zero initialization until
        // flushWrites. Full uploads replace their pending clear, while
        // the dummy and unused layers still become deterministic zero.
        VkImageMemoryBarrier barrier{};
        barrier.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barrier.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.oldLayout=VK_IMAGE_LAYOUT_UNDEFINED;
        barrier.newLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        barrier.image=entry->image.image();
        barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,layers};
        // Retain the image before the first recorded reference, even if
        // device loss is observed immediately after recording the barrier.
        (void)entry->pendingClear.markAll(layers);
        (void)entry->writes.markAll(layers);
        dirtyArrays_[dirtyCount_++]=uint32_t(slot);
        allocated_+=bytes;
        arrays_[slot]=std::move(entry);
        if(slot==used_)++used_;
        ++activeCount_;
        if(!deviceHealthy())return 0;
        vkCmdPipelineBarrier(cmd_,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,
            0,0,nullptr,0,nullptr,1,&barrier);
        if(!deviceHealthy())return 0;
        if(actualLayers)*actualLayers=layers;
        return uint32_t(slot+1);
    }
    void upload(uint32_t handle,uint32_t width,uint32_t height,uint32_t layer,const void* data) noexcept {
        if(!admitRecording())return;
        auto* entry=find(handle);
        if(!cmd_||!arena_||!entry||width!=entry->width||height!=entry->height||layer>=entry->layers||!data){
            failed(VK_ERROR_INITIALIZATION_FAILED);return;
        }
        const auto bytes=VkDeviceSize(width)*height*4;
        if(!arena_->canAppend(bytes,4,reserve_)){
            // An impossible request must not submit any speculative work.
            if(!rollover_||!arena_->canFitFresh(bytes,4,reserve_)){
                failed(VK_ERROR_OUT_OF_HOST_MEMORY);return;
            }
            // Finish all pending layer transitions before submitting
            // this command buffer and resetting its staging resources.
            flushWrites();
            if(!admitRecording())return;
            const auto retired=rollover_(context_);
            if(retired!=VK_SUCCESS){failed(retired);return;}
            if(!admitRecording())return;
            if(!arena_->canAppend(bytes,4,reserve_)){failed(VK_ERROR_OUT_OF_HOST_MEMORY);return;}
        }
        VkDeviceSize offset=0;
        const auto r=arena_->append(data,bytes,offset);
        if(r!=VK_SUCCESS){failed(r);return;}
        if(!deviceHealthy())return;
        VkImageMemoryBarrier barrier{};
        barrier.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        const bool rewriting=entry->writes.contains(layer);
        barrier.srcAccessMask=rewriting?VK_ACCESS_TRANSFER_WRITE_BIT:
            VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.oldLayout=rewriting?VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL:VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        barrier.newLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        barrier.image=entry->image.image();
        barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,layer,1};
        // A first full upload needs no extra barrier: the initial
        // UNDEFINED -> TRANSFER_DST transition already admitted this write.
        // Repeated uploads and previously visible layers retain their WAW
        // or shader-read -> transfer-write dependencies.
        if(!deviceHealthy())return;
        if(!entry->pendingClear.remove(layer))
            vkCmdPipelineBarrier(cmd_,rewriting?VK_PIPELINE_STAGE_TRANSFER_BIT:
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,1,&barrier);
        VkBufferImageCopy copy{};
        copy.bufferOffset=offset;copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,layer,1};
        copy.imageExtent={width,height,1};
        if(!deviceHealthy())return;
        vkCmdCopyBufferToImage(cmd_,arena_->buffer(),barrier.image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&copy);
        if(entry->writes.empty())dirtyArrays_[dirtyCount_++]=handle-1;
        (void)entry->writes.mark(layer);
        (void)deviceHealthy();
    }
    VkImageView view(uint32_t handle) const noexcept {
        const auto* entry=find(handle);
        return failure_==VK_SUCCESS&&(!health_||!health_->lost())&&entry&&entry->writes.empty()?
            entry->image.view():VK_NULL_HANDLE;
    }
    VkImage image(uint32_t handle) const noexcept {
        const auto* entry=find(handle);return entry?entry->image.image():VK_NULL_HANDLE;
    }
    // The generic Texcache calls DeleteTexture at reset. Do not free a
    // potentially in-flight array or reuse its handle until full retirement.
    void retire(uint32_t handle) noexcept {
        if(auto* entry=find(handle))entry->retired=true;
    }
    // Caller has removed all upstream references and retired every queue
    // user. Never recycle a slot while its decode batch is still bound.
    size_t releaseRetired() noexcept {
        if(cmd_||dirtyCount_||failure_!=VK_SUCCESS)return 0;
        size_t count=0;
        for(size_t i=0;i<used_;++i){
            auto& e=arrays_[i];
            if(!e||!e->retired)continue;
            allocated_-=e->image.allocationBytes();
            e.reset();--activeCount_;++count;
        }
        while(used_&&!arrays_[used_-1])--used_;
        return count;
    }
    // Call only after all queue users retire and Texcache.Reset() drops
    // its handles. Also required after a failed/discarded upload frame.
    void reset() noexcept {
        cmd_=VK_NULL_HANDLE;arena_=nullptr;rollover_=nullptr;context_=nullptr;reserve_=0;
        admission_=nullptr;admissionContext_=nullptr;health_=nullptr;
        for(size_t i=0;i<used_;++i)arrays_[i].reset();
        used_=activeCount_=dirtyCount_=0;allocated_=budget_=0;failure_=VK_SUCCESS;
        physical_=VK_NULL_HANDLE;device_=VK_NULL_HANDLE;
    }
private:
    static constexpr VkImageUsageFlags textureUsage_=VK_IMAGE_USAGE_SAMPLED_BIT|
        VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    struct Entry {
        RasterImage image;
        uint32_t width=0,height=0,layers=0;
        bool retired=false;
        TextureLayerWrites writes,pendingClear;
    };
    void flushWrites() noexcept {
        // Use the owning array entries, not find(): a retired entry may
        // still be referenced by an earlier recorded transfer.
        std::array<VkImageMemoryBarrier,64> barriers{};
        uint32_t count=0;
        auto emit=[&](){
            if(!count)return;
            if(deviceHealthy())vkCmdPipelineBarrier(cmd_,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                0,0,nullptr,0,nullptr,count,barriers.data());
            count=0;
            (void)deviceHealthy();
        };
        for(size_t i=0;i<dirtyCount_;++i){
            if(!deviceHealthy())return;
            auto& entry=*arrays_[dirtyArrays_[i]];
            if(!entry.pendingClear.empty()){
                // Only layers not overwritten by an upload require a clear.
                // Disjoint ranges are cleared in one command per array.
                std::array<VkImageSubresourceRange,64> ranges{};
                uint32_t rangeCount=0;
                entry.pendingClear.drain([&](unsigned first,unsigned layers){
                    ranges[rangeCount++]={VK_IMAGE_ASPECT_COLOR_BIT,0,1,first,layers};
                });
                VkClearColorValue zero{};
                if(!deviceHealthy())return;
                vkCmdClearColorImage(cmd_,entry.image.image(),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    &zero,rangeCount,ranges.data());
                if(!deviceHealthy())return;
            }
            entry.writes.drain([&](unsigned first,unsigned layers){
                auto& b=barriers[count++];
                b={};b.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
                b.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;b.dstAccessMask=VK_ACCESS_SHADER_READ_BIT;
                b.oldLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;b.newLayout=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
                b.image=entry.image.image();b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,first,layers};
                if(count==barriers.size())emit();
            });
        }
        emit();
        if(deviceHealthy())dirtyCount_=0;
    }
    Entry* find(uint32_t h) noexcept {
        return h&&h<=used_&&arrays_[h-1]&&!arrays_[h-1]->retired?arrays_[h-1].get():nullptr;
    }
    const Entry* find(uint32_t h) const noexcept {
        return h&&h<=used_&&arrays_[h-1]&&!arrays_[h-1]->retired?arrays_[h-1].get():nullptr;
    }
    // The upstream decoder can enter CPU capture callbacks between texture
    // allocations/uploads. A retained command handle is not admission to
    // allocate or record more GPU work after that nested operation failed.
    bool admitRecording() noexcept {
        if(!deviceHealthy()||failure_!=VK_SUCCESS)return false;
        if(admission_){
            const auto r=admission_(admissionContext_);
            if(r!=VK_SUCCESS){failed(r);return false;}
        }
        return deviceHealthy();
    }
    bool deviceHealthy() noexcept {
        if(!health_||!health_->lost())return true;
        failure_=VK_ERROR_DEVICE_LOST;return false;
    }
    uint32_t failed(VkResult r) noexcept{
        if(health_)r=health_->observe(r);
        if(failure_==VK_SUCCESS||r==VK_ERROR_DEVICE_LOST)failure_=r;
        return 0;
    }
    VkPhysicalDevice physical_=VK_NULL_HANDLE;
    VkDevice device_=VK_NULL_HANDLE;
    VkCommandBuffer cmd_=VK_NULL_HANDLE;
    TextureUploadArena* arena_=nullptr;
    Rollover rollover_=nullptr;
    void* context_=nullptr;
    Admission admission_=nullptr;
    void* admissionContext_=nullptr;
    VulkanQueueHealth* health_=nullptr;
    VkDeviceSize reserve_=0;
    std::array<std::unique_ptr<Entry>,256> arrays_{};
    std::array<uint32_t,256> dirtyArrays_{};
    size_t used_=0,activeCount_=0,dirtyCount_=0;
    VkDeviceSize allocated_=0,budget_=0;
    VkResult failure_=VK_SUCCESS;
};

// Matches Texcache<TexLoaderT, TexHandleT>'s copied loader interface.
// The renderer checks pool.status() after GetTexture and discards a failed
// frame and resets both cache and pool before another decode.
struct VulkanTexcacheLoader {
    TextureArrayPool* pool=nullptr;
    uint32_t PreferredArrayLayers(uint32_t w,uint32_t h,uint32_t ordinal,uint32_t upstream) const noexcept {
        return pool?pool->preferredLayers(w,h,ordinal,upstream):upstream;
    }
    uint32_t GenerateTexture(uint32_t w,uint32_t h,uint32_t layers) const noexcept {
        return pool?pool->generate(w,h,layers):0;
    }
    void UploadTexture(uint32_t handle,uint32_t w,uint32_t h,uint32_t layer,void* data) const noexcept {
        if(pool)pool->upload(handle,w,h,layer,data);
    }
    bool TryAllocateTexture(uint32_t w,uint32_t h,uint32_t& layers,uint32_t& handle) const noexcept {
        handle=pool?pool->generate(w,h,layers,&layers):0;
        return handle!=0;
    }
    bool TryUploadTexture(uint32_t handle,uint32_t w,uint32_t h,uint32_t layer,void* data) const noexcept {
        if(!pool)return false;
        pool->upload(handle,w,h,layer,data);
        return pool->status()==VK_SUCCESS;
    }
    void DeleteTexture(uint32_t handle) const noexcept{if(pool)pool->retire(handle);}
};

} // namespace ambient::melonds::vk
