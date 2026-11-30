// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_color_layers.h"
#include "ambient_ds_vram.h"
#include "ambient_vulkan_2d.h"
#include "ambient_vulkan_descriptors.h"
#include "ambient_vulkan_texture_cache.h"

namespace ambient::melonds::vk {

// Owns both DS capture banks, same-bank snapshot storage and the native
// resolution synchronization target. No CPU readback until explicitly
// requested by VRAM synchronization. All GPU work uses one graphics queue.
class CaptureTargets {
public:
    CaptureTargets()=default;
    CaptureTargets(const CaptureTargets&)=delete;
    CaptureTargets& operator=(const CaptureTargets&)=delete;
    ~CaptureTargets(){reset();}
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,VkPipelineCache cache,
                        unsigned scale,const RasterSpec& capture,const RasterSpec& downscale,
                        VkDeviceSize budget=256ull*1024*1024,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if(device_||!physical||!device||!scale||scale>64)return VK_ERROR_INITIALIZATION_FAILED;
        constexpr VkDeviceSize perScale=(128ull*128*16+256ull*256*5)*4;
        const VkDeviceSize minimum=perScale*scale*scale+256ull*256*4;
        if(minimum>budget)return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        device_=device;scale_=scale;health_=health;
        VkPhysicalDeviceProperties props{};
        auto r=run([&]{vkGetPhysicalDeviceProperties(physical,&props);return VK_SUCCESS;});
        if(r!=VK_SUCCESS){reset();return r;}
        uniformAlignment_=props.limits.minUniformBufferOffsetAlignment;
        if(!uniformAlignment_)uniformAlignment_=1;
        r=small_.initialize(physical,device,{128u*scale,128u*scale},16,true,health);
        if(r==VK_SUCCESS)r=large_.initialize(physical,device,{256u*scale,256u*scale},4,true,health);
        if(r==VK_SUCCESS)r=scratch_.initialize(physical,device,{256u*scale,256u*scale},1,true,health);
        if(r==VK_SUCCESS)r=sync_.initialize(physical,device,{256,256},1,false,health);
        if(r==VK_SUCCESS&&allocationBytes()>budget)r=VK_ERROR_OUT_OF_DEVICE_MEMORY;
        if(r==VK_SUCCESS)r=raster_.initialize(device,cache,large_.pass(),sync_.pass(),capture,downscale,health);
        if(r==VK_SUCCESS)r=run([&]{return makeSampler(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER,border_);});
        if(r==VK_SUCCESS)r=run([&]{return makeSampler(VK_SAMPLER_ADDRESS_MODE_REPEAT,repeat_);});
        if(r==VK_SUCCESS)r=run([&]{return makeSampler(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,edge_);});
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    VkDeviceSize allocationBytes() const noexcept {
        return small_.image().allocationBytes()+large_.image().allocationBytes()+
               scratch_.image().allocationBytes()+sync_.image().allocationBytes();
    }
    bool deviceLost() const noexcept{return health_&&health_->lost();}
    bool prepare(VkCommandBuffer cmd) noexcept {
        return !deviceLost()&&device_&&!failed_&&small_.prepare(cmd)&&large_.prepare(cmd)&&scratch_.prepare(cmd);
    }
    VkDescriptorImageInfo sampled128() const noexcept {
        return {repeat_,small_.ready()?small_.image().view():VK_NULL_HANDLE,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    }
    VkDescriptorImageInfo sampled256() const noexcept {
        return {repeat_,large_.ready()?large_.image().view():VK_NULL_HANDLE,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    }
    // inputA is the selected 2D/3D output, auxB is the two-layer VRAM/FIFO
    // input. Their layouts must already be shader-read-only.
    VkResult record(VkCommandBuffer cmd,uint32_t display,uint32_t capture,int first,int last,
                    bool highresAvailable,const DsCaptureConfig& scanlines,
                    VkImageView inputA,VkImageView auxB,TextureUploadArena& uploads,
                    DescriptorArena& descriptors) noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_||!cmd||first<0||last>192||first>last)return VK_ERROR_INITIALIZATION_FAILED;
        if(first==last)return VK_SUCCESS;
        DsCapturePlan plan;
        if(!planCapture(display,capture,first,last,highresAvailable,plan))return VK_SUCCESS;
        if(!inputA||!auxB||!uploads.recording())return VK_ERROR_INITIALIZATION_FAILED;
        // A full-array sampled view and a framebuffer view of any of its
        // layers must not have different layouts during the same draw.
        // For 256px captures snapshot even a different source bank.
        if(plan.highresB&&plan.size&&!plan.scratchB){
            plan.scratchB=true;plan.sourceLayer=0;
            plan.scratch=captureSpans(plan.first,plan.last,int(plan.srcOffset)*64,256);
        }
        auto config=scanlines;plan.configure(config);
        VkDeviceSize uniformOffset=0,vertexOffset=0;
        auto r=uploads.appendAligned(&config,sizeof(config),uniformAlignment_,uniformOffset);
        if(r==VK_SUCCESS)r=uploads.appendAligned(plan.vertices.data(),plan.vertexCount*8,4,vertexOffset);
        if(r!=VK_SUCCESS)return r;
        if(!prepare(cmd))return fail(VK_ERROR_INITIALIZATION_FAILED);
        if(plan.scratchB){
            VkRect2D rows[2]{};
            for(unsigned i=0;i<plan.scratch.count;++i){
                const auto s=plan.scratch.spans[i];
                rows[i]={{0,int32_t(s.first*scale_)},{256u*scale_,uint32_t(s.last-s.first)*scale_}};
            }
            if(!large_.copyRows(cmd,plan.srcBank,scratch_,0,rows,plan.scratch.count))
                return fail(VK_ERROR_INITIALIZATION_FAILED);
        }
        const auto& program=raster_.captureProgram();
        VkDescriptorSet set{};
        r=descriptors.allocate(program,set);
        if(r!=VK_SUCCESS)return fail(r);
        const VkDescriptorImageInfo a{border_,inputA,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        const VkDescriptorImageInfo b{repeat_,plan.highresB?
            (plan.scratchB?scratch_.image().view():large_.image().view()):auxB,
            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        if(!descriptors.writeUniform(program,set,9,{uploads.buffer(),uniformOffset,sizeof(config)})||
           !descriptors.writeImages(program,set,19,&a,1)||!descriptors.writeImages(program,set,20,&b,1))
            return fail(VK_ERROR_INITIALIZATION_FAILED);
        auto& dst=plan.size?large_:small_;
        if(!dst.begin(cmd,plan.destinationLayer))return fail(VK_ERROR_INITIALIZATION_FAILED);
        const bool ok=!deviceLost()&&raster_.recordCapture(cmd,plan,scale_,set,uploads.buffer(),vertexOffset);
        const bool ended=dst.end(cmd);
        return ok&&ended?VK_SUCCESS:fail(VK_ERROR_INITIALIZATION_FAILED);
    }
    // Downscale into the persistent native-resolution sync target. The
    // rectangle uses [0,1] coordinates, unlike the 3D clear rectangle.
    VkResult downscale(VkCommandBuffer cmd,unsigned width,unsigned layer,VkBuffer rectangle,
                       VkDeviceSize offset,DescriptorArena& descriptors,
                       unsigned first=0,unsigned last=0) noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!last)last=width;
        if((width!=128&&width!=256)||first>=last||last>width)return VK_ERROR_INITIALIZATION_FAILED;
        std::bitset<256> rows;
        for(unsigned row=first;row<last;++row)rows.set(row);
        return downscaleRows(cmd,width,layer,rectangle,offset,descriptors,rows);
    }
    // One descriptor and render pass for all contiguous dirty spans.
    // Avoid fragment work in the gaps, especially across the bank wrap.
    VkResult downscaleRows(VkCommandBuffer cmd,unsigned width,unsigned layer,VkBuffer rectangle,
                          VkDeviceSize offset,DescriptorArena& descriptors,
                          const std::bitset<256>& rows) noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_||!cmd||!rectangle||(width!=128&&width!=256)||
           layer>=(width==128?16u:4u)||rows.none()||(width==128&&(rows>>128).any()))
            return VK_ERROR_INITIALIZATION_FAILED;
        if(!prepare(cmd))return fail(VK_ERROR_INITIALIZATION_FAILED);
        VkDescriptorSet set{};
        const auto& program=raster_.downscaleProgram();
        auto r=descriptors.allocate(program,set);
        if(r!=VK_SUCCESS)return fail(r);
        const auto& src=width==128?small_:large_;
        const VkDescriptorImageInfo image{edge_,src.image().view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        if(!descriptors.writeImages(program,set,21,&image,1)||!sync_.begin(cmd,0))
            return fail(VK_ERROR_INITIALIZATION_FAILED);
        const bool ok=visitDirtyRows(rows,[&](unsigned first,unsigned last){
            return !deviceLost()&&raster_.recordDownscale(cmd,width,width,layer,set,rectangle,offset,first,last);
        });
        const bool ended=sync_.end(cmd);
        syncWidth_=ok&&ended&&!deviceLost()?width:0;
        syncRows_=syncWidth_?rows:std::bitset<256>{};
        return syncWidth_?VK_SUCCESS:fail(VK_ERROR_INITIALIZATION_FAILED);
    }
    bool copySync(VkCommandBuffer cmd,VkBuffer buffer,VkDeviceSize offset,
                  unsigned first,unsigned last) noexcept {
        if(deviceLost()||failed_||!syncWidth_||first>=last||last>syncWidth_)return false;
        for(unsigned row=first;row<last;++row)if(!syncRows_.test(row))return false;
        return sync_.copyToBuffer(cmd,0,buffer,offset,
            {{0,int32_t(first)},{syncWidth_,last-first}});
    }
    // Copy only the requested physical blocks into a compact RGBA8 buffer.
    // The CPU must wait for the transfer fence before applying to emulated VRAM.
    VkResult recordVramSync(VkCommandBuffer cmd,unsigned bank,unsigned start,unsigned len,
                           VkBuffer rectangle,VkDeviceSize rectOffset,DescriptorArena& descriptors,
                           VkBuffer readback,VkDeviceSize offset,VkDeviceSize capacity,
                           const CaptureCoverage::Rows* selected=nullptr,bool rawNative=false) noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        VramSyncPlan plan;
        if((rawNative&&scale_!=1)||!planVramSync(bank,start,len,plan)||!readback||offset%4||
           offset>capacity||vramSyncBytes(plan)>capacity-offset)
            return VK_ERROR_INITIALIZATION_FAILED;
        std::bitset<256> physicalRows;
        std::array<VkBufferImageCopy,192> copies{};
        unsigned count=0;
        size_t firstByte=vramSyncBytes(plan),lastByte=0;
        if(!visitVramSyncRuns(bank,start,len,selected,[&](unsigned a,unsigned b,size_t bytes){
            if(count>=copies.size())return false;
            for(unsigned row=a;row<b;++row)physicalRows.set(row);
            auto& copy=copies[count++];
            copy.bufferOffset=offset+bytes;
            copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,rawNative?plan.layer:0u,1};
            copy.imageOffset={0,int32_t(a),0};
            copy.imageExtent={plan.width,b-a,1};
            firstByte=std::min(firstByte,bytes);
            lastByte=std::max(lastByte,bytes+size_t(b-a)*plan.width*4);
            return true;
        }))return VK_ERROR_INITIALIZATION_FAILED;
        if(physicalRows.none()){
            syncWidth_=0;syncRows_.reset();return VK_SUCCESS;
        }
        if(rawNative){
            // Native resolution already has the desired pixel grid. Keep
            // the raw RGBA8 bytes and quantize while applying CPU VRAM.
            // There is no downscale descriptor, draw or intermediate image.
            syncWidth_=0;syncRows_.reset();
            if(!prepare(cmd))return fail(VK_ERROR_INITIALIZATION_FAILED);
            auto& src=plan.width==128?small_:large_;
            if(!src.copyRegionsToBuffer(cmd,plan.layer,readback,copies.data(),count))
                return fail(VK_ERROR_INITIALIZATION_FAILED);
        }else{
            auto r=downscaleRows(cmd,plan.width,plan.layer,rectangle,rectOffset,descriptors,physicalRows);
            if(r!=VK_SUCCESS)return r;
            if(!sync_.copyRegionsToBuffer(cmd,0,readback,copies.data(),count))
                return fail(VK_ERROR_INITIALIZATION_FAILED);
        }
        VkBufferMemoryBarrier barrier{};
        barrier.sType=VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
        barrier.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;barrier.dstAccessMask=VK_ACCESS_HOST_READ_BIT;
        barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        barrier.buffer=readback;barrier.offset=offset+firstByte;barrier.size=lastByte-firstByte;
        if(deviceLost())return fail(VK_ERROR_DEVICE_LOST);
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
            0,0,nullptr,1,&barrier,0,nullptr);
        return deviceLost()?fail(VK_ERROR_DEVICE_LOST):VK_SUCCESS;
    }
    // Called only after the driver accepted a complete command buffer.
    // These are tiny layout checkpoints, not a per-frame GPU readback.
    bool checkpointSubmitted() noexcept {
        // An accepted new submission supersedes the older layout ledger,
        // even if its own checkpoint cannot be established. Never restore
        // layouts from an earlier generation after newer GPU writes.
        invalidateSubmittedCheckpoint();
        std::array<bool,4> prepared{};
        if(deviceLost()||failed_||!small_.checkpointColorState(prepared[0])||
           !large_.checkpointColorState(prepared[1])||
           !scratch_.checkpointColorState(prepared[2])||
           !sync_.checkpointColorState(prepared[3]))return false;
        submittedPrepared_=prepared;haveSubmitted_=true;return true;
    }
    void invalidateSubmittedCheckpoint() noexcept {
        haveSubmitted_=false;submittedPrepared_={};
    }
    bool hasSubmittedCheckpoint() const noexcept{return !deviceLost()&&haveSubmitted_;}
    // Caller must permanently abandon the unsubmitted recording and
    // successfully wait for the queue before restoring this known layout.
    // The old buffer may remain recording until nested callbacks unwind;
    // it must never be submitted after this restore.
    bool restoreSubmitted() noexcept {
        if(deviceLost()||!haveSubmitted_)return false;
        small_.restoreSubmittedColorState(submittedPrepared_[0]);
        large_.restoreSubmittedColorState(submittedPrepared_[1]);
        scratch_.restoreSubmittedColorState(submittedPrepared_[2]);
        sync_.restoreSubmittedColorState(submittedPrepared_[3]);
        failed_=false;syncWidth_=0;syncRows_.reset();return true;
    }
    void invalidateRecording() noexcept {
        failed_=true;syncWidth_=0;syncRows_.reset();
        small_.invalidateRecording();large_.invalidateRecording();
        scratch_.invalidateRecording();sync_.invalidateRecording();
    }
    // Queue users must have retired before reset.
    void reset() noexcept {
        raster_.reset();
        if(device_)for(auto sampler:{border_,repeat_,edge_})if(sampler)vkDestroySampler(device_,sampler,nullptr);
        border_=repeat_=edge_=VK_NULL_HANDLE;
        sync_.reset();scratch_.reset();large_.reset();small_.reset();
        device_=VK_NULL_HANDLE;uniformAlignment_=1;scale_=syncWidth_=0;failed_=false;
        submittedPrepared_={};haveSubmitted_=false;syncRows_.reset();health_=nullptr;
    }
private:
    VkResult fail(VkResult r) noexcept{invalidateRecording();return health_?health_->observe(r):r;}
    VkResult makeSampler(VkSamplerAddressMode wrap,VkSampler& sampler) noexcept {
        VkSamplerCreateInfo ci{};
        ci.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
        ci.magFilter=ci.minFilter=VK_FILTER_NEAREST;
        ci.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;
        ci.addressModeU=ci.addressModeV=ci.addressModeW=wrap;
        ci.borderColor=VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK;
        return acquireHandle(sampler,[&](auto* out){return vkCreateSampler(device_,&ci,nullptr,out);});
    }
    VulkanQueueHealth* health_=nullptr;
    VkDevice device_=VK_NULL_HANDLE;
    unsigned scale_=0,syncWidth_=0;
    std::bitset<256> syncRows_{};
    VkDeviceSize uniformAlignment_=1;
    VkSampler border_=VK_NULL_HANDLE,repeat_=VK_NULL_HANDLE,edge_=VK_NULL_HANDLE;
    SampledColorLayers small_,large_,scratch_,sync_;
    CaptureRaster raster_;
    std::array<bool,4> submittedPrepared_{};
    bool failed_=false,haveSubmitted_=false;
};
} // namespace ambient::melonds::vk
