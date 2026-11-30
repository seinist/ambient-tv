// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "GPU3D.h"
#include "GPU3D_Texcache.h"
#include "ambient_vulkan_3d_target.h"
#include "ambient_vulkan_2d_inputs.h"
#include "ambient_vulkan_frame_slot.h"
#include "ambient_ds_texture_descriptor_cache.h"
#include "raster_abi.h"

namespace ambient::melonds::vk {

// Native implementation of melonDS's actual Renderer3D interface. The
// top-level renderer binds the current frame and capture images before
// entering the emulator. No GL objects or readback are involved in drawing.
class EmulatorRenderer3D final : public ::melonDS::Renderer3D {
public:
    EmulatorRenderer3D(::melonDS::GPU3D& gpu,VkPhysicalDevice physical,VkDevice device,
                       VkPipelineCache pipelineCache,unsigned scale,bool better,std::shared_ptr<VulkanQueueHealth> health={})
        : Renderer3D(gpu),physical_(physical),device_(device),cacheHandle_(pipelineCache),
          scale_(scale),better_(better),health_(std::move(health)),texcache_(GPU,VulkanTexcacheLoader{&textures_}) {}
    ~EmulatorRenderer3D() override { release(); }

    bool Init() override {
        if(status()==VK_ERROR_DEVICE_LOST)return false;
        auto run=[&](auto&& operation){return health_?health_->run(operation):operation();};
        if(initialized_||!physical_||!device_||!scale_||scale_>16){
            if(status_==VK_SUCCESS)status_=VK_ERROR_INITIALIZATION_FAILED;
            return false;
        }
        VkPhysicalDeviceProperties props{};
        auto r=run([&]{vkGetPhysicalDeviceProperties(physical_,&props);return VK_SUCCESS;});
        if(r!=VK_SUCCESS){status_=r;return false;}
        uniformAlignment_=props.limits.minUniformBufferOffsetAlignment;
        if(!uniformAlignment_)uniformAlignment_=1;
        r=run([&]{
            if(textures_.initialize(physical_,device_))return VK_SUCCESS;
            return textures_.status()==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:textures_.status();
        });
        if(r!=VK_SUCCESS){status_=r;release();return false;}
        r=target_.initialize(physical_,device_,cacheHandle_,{256u*scale_,192u*scale_},
            generated::clear,generated::clear_bitmap,generated::zbuffer,generated::wbuffer,
            generated::edge,generated::fog,health_.get());
        if(r==VK_SUCCESS)r=bitmapColor_.initialize(physical_,device_,VK_FORMAT_R8G8B8A8_UINT,{256,256},4,1,health_.get());
        if(r==VK_SUCCESS)r=bitmapDepth_.initialize(physical_,device_,VK_FORMAT_R32_UINT,{256,256},4,1,health_.get());
        for(unsigned i=0;i<samplers_.size()&&r==VK_SUCCESS;++i){
            VkSamplerCreateInfo ci{};
            ci.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
            ci.magFilter=ci.minFilter=VK_FILTER_NEAREST;ci.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;
            ci.addressModeU=wrap(i,0);ci.addressModeV=wrap(i,1);
            ci.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
            r=run([&]{return acquireHandle(samplers_[i],[&](auto* out){return vkCreateSampler(device_,&ci,nullptr,out);});});
        }
        if(r!=VK_SUCCESS){status_=r;release();return false;}
        initialized_=true;status_=VK_SUCCESS;return true;
    }
    // Reset may be called by the emulator before a frame is available.
    // The parent must quiesce submitted work and recreate this instance
    // before binding another frame if reset occurs after GPU use.
    void Reset() override {
        unbindFrame();
        if(status_!=VK_SUCCESS)return;
        if(used_)status_=VK_ERROR_INITIALIZATION_FAILED;
        else {bitmapDirty_=3;force_=true;}
    }
    bool bindFrame(NativeFrameSlot& frame,const VkDescriptorImageInfo& capture128,
                   const VkDescriptorImageInfo& capture256,TextureArrayPool::Rollover rollover,
                   void* context) noexcept {
        if(!initialized_||status()!=VK_SUCCESS||frame_||!frame.command()||
           !capture128.imageView||!capture256.imageView||!rollover||!context)return false;
        frame_=&frame;capture128_=capture128;capture256_=capture256;
        rollover_=rollover;rolloverContext_=context;return true;
    }
    void unbindFrame() noexcept {
        frame_=nullptr;capture128_={};capture256_={};rollover_=nullptr;rolloverContext_=nullptr;
    }
    VkResult status() const noexcept{return health_&&health_->lost()?VK_ERROR_DEVICE_LOST:status_;}
    void captureChanged() noexcept{force_=true;}
    VkImageView view() const noexcept {
        return status()==VK_SUCCESS&&target_.ready()?target_.color().view():VK_NULL_HANDLE;
    }
    // The hardware parent never asks for CPU scanlines (same contract as
    // melonDS GLRenderer3D). CPU capture is handled by the parent's sync.
    uint32_t* GetLine(int) override {return nullptr;}
    void RenderFrame() override {
        if(status()!=VK_SUCCESS)return;
        if(!initialized_||!frame_){status_=VK_ERROR_INITIALIZATION_FAILED;return;}
        status_=frame_->recordingStatus();
        if(status_!=VK_SUCCESS)return;
        used_=true;
        try {status_=render();}
        catch(const std::bad_alloc&){status_=VK_ERROR_OUT_OF_HOST_MEMORY;}
        catch(...){status_=VK_ERROR_INITIALIZATION_FAILED;}
        textures_.endFrame(status_==VK_SUCCESS);
        if(status_==VK_SUCCESS||textures_.status()==VK_ERROR_DEVICE_LOST)
            status_=textures_.status();
    }

    // Owner must wait for the queue and discard any unsubmitted command
    // before destroying. NativeFrameSlot alone cannot retire a different slot.
    void release() noexcept {
        unbindFrame();texcache_.Reset();textures_.reset();
        bitmapColor_.reset();bitmapDepth_.reset();target_.reset();
        if(device_)for(auto& sampler:samplers_)if(sampler){vkDestroySampler(device_,sampler,nullptr);sampler=VK_NULL_HANDLE;}
        initialized_=used_=false;force_=true;bitmapDirty_=3;dummy_=0;
    }
private:
    static VkSamplerAddressMode wrap(unsigned repeat,unsigned axis) noexcept {
        return !(repeat&(1u<<axis))?VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE:
            (repeat&(1u<<(axis+2)))?VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT:VK_SAMPLER_ADDRESS_MODE_REPEAT;
    }
    VkResult render() {
        auto& upload=frame_->uploads();auto& descriptors=frame_->descriptors();
        const auto cmd=frame_->command();
        uint8_t dirty=0;
        const bool changed=texcache_.Update(dirty);
        // Upstream VRAM coherence can synchronously enter capture recovery.
        // The command handle may survive for unwinding, but no new work is legal.
        if(const auto admission=frame_->recordingStatus();admission!=VK_SUCCESS)return admission;
        bitmapDirty_|=dirty;
        if(!force_&&!changed&&GPU3D.RenderFrameIdentical)return VK_SUCCESS;
        // Invalidated arrays can otherwise occupy the bounded Vulkan
        // budget for an entire session. Prune at a scene boundary only,
        // after Texcache.Update has removed its stale layer entries.
        int capture[16]{};
        GPU.GetCaptureInfo_Texture(capture);
        // Even a moderately occupied pool may not fit the next scene.
        // Skip key collection when no reclaimable pool exists or the
        // polygon count bounds demand below both pressure thresholds.
        const bool pressured=textures_.pressured(),critical=textures_.criticallyPressured();
        const auto remainingBytes=textures_.remainingBytes();
        const auto remainingArrays=textures_.remainingArrays();
        const uint64_t possibleKeys=(GPU3D.RenderDispCnt&1u)?GPU3D.RenderNumPolygons:0u;
        if(textures_.allocatedBytes()&&needsTexturePressurePlan(possibleKeys,remainingBytes,
            remainingArrays,pressured,critical)){
            std::array<uint64_t,DsFrameGeometry::maxPolygons> required;
            size_t count=0;
            if(!DsFrameGeometry::requiredTextures(GPU3D,capture,required,count))
                return VK_ERROR_INITIALIZATION_FAILED;
            const auto retired=relieveTexturePressure(texcache_,required.data(),count,
                remainingBytes,remainingArrays,pressured,critical);
            if(retired){
                const auto result=rollover_(rolloverContext_);
                if(result!=VK_SUCCESS)return result;
                if(const auto admission=frame_->recordingStatus();admission!=VK_SUCCESS)return admission;
                if(textures_.releaseRetired()!=retired)return VK_ERROR_INITIALIZATION_FAILED;
            }
        }
        // All final geometry and clear-bitmap uploads must fit after the
        // decoder finishes. No scene descriptors or render pass exist yet.
        constexpr VkDeviceSize geometryBytes=VkDeviceSize(DsFrameGeometry::maxVertices)*dsVertexWords*4+
            VkDeviceSize(DsFrameGeometry::maxIndices)*2+2ull*256*256*4+sizeof(DsShaderConfig)+48;
        // Final-pass uniforms share the geometry uniform. Allow alignment
        // padding for each of the remaining staging allocations.
        const VkDeviceSize reserve=geometryBytes+8*uniformAlignment_+256;
        if(!upload.canAppend(1,4,reserve)){
            if(!upload.canFitFresh(1,4,reserve))return VK_ERROR_OUT_OF_HOST_MEMORY;
            const auto retired=rollover_(rolloverContext_);
            if(retired!=VK_SUCCESS)return retired;
            if(!upload.canAppend(1,4,reserve))return VK_ERROR_OUT_OF_HOST_MEMORY;
        }
        if(!textures_.beginFrame(cmd,upload,rollover_,rolloverContext_,reserve,
            [](void* context) noexcept {
                return static_cast<NativeFrameSlot*>(context)->recordingStatus();
            },frame_,frame_->queueHealth()))
            return textures_.status()==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:textures_.status();
        if(!dummy_)dummy_=textures_.generate(8,8,1);
        if(!dummy_)return textures_.status()==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:textures_.status();
        if(!geometry_.prepare(GPU3D,texcache_,capture,scale_,better_))
            return textures_.status()==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:textures_.status();
        if(textures_.status()!=VK_SUCCESS)return textures_.status();
        if(const auto admission=frame_->recordingStatus();admission!=VK_SUCCESS)return admission;
        textures_.endFrame();
        if(textures_.status()!=VK_SUCCESS)return textures_.status();
        VkDeviceSize uniformOffset{},vertexOffset{},indexOffset{},rectOffset{};
        auto r=upload.appendAligned(&geometry_.config,sizeof(geometry_.config),uniformAlignment_,uniformOffset);
        if(r==VK_SUCCESS&&geometry_.vertexCount)
            r=upload.appendAligned(geometry_.vertices.data(),VkDeviceSize(geometry_.vertexCount)*dsVertexWords*4,4,vertexOffset);
        if(r==VK_SUCCESS&&geometry_.indexCount)
            r=upload.appendAligned(geometry_.indices.data(),VkDeviceSize(geometry_.indexCount)*2,2,indexOffset);
        constexpr float rectangle[]{-1,-1,1,-1,-1,1,-1,1,1,-1,1,1};
        if(r==VK_SUCCESS)r=upload.append(rectangle,sizeof(rectangle),rectOffset);
        if(r!=VK_SUCCESS)return r;
        const VkDescriptorBufferInfo uniform{upload.buffer(),uniformOffset,sizeof(geometry_.config)};
        VkDescriptorSet bitmapSet{};
        if(geometry_.display&(1u<<14)){
            for(unsigned i=0;i<2;++i){
                auto& input=i?bitmapDepth_:bitmapColor_;
                if(!(bitmapDirty_&(1u<<i))&&input.ready())continue;
                const auto* src=GPU.VRAMFlat_Texture+(i?0x60000:0x40000);
                convertClearBitmap(src,bitmap_.data(),bitmap_.size(),i!=0);
                r=input.uploadRows(cmd,upload,0,256,bitmap_.data());
                if(r!=VK_SUCCESS)return r;
            }
            bitmapDirty_=0;
            const auto& program=target_.scene().bitmapProgram();
            r=descriptors.allocate(program,bitmapSet);
            if(r!=VK_SUCCESS)return r;
            const VkDescriptorImageInfo color{samplers_[3],bitmapColor_.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
            const VkDescriptorImageInfo depth{samplers_[3],bitmapDepth_.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
            if(!descriptors.writeImages(program,bitmapSet,1,&color,1)||
               !descriptors.writeImages(program,bitmapSet,2,&depth,1))return VK_ERROR_INITIALIZATION_FAILED;
        }
        VkResult descriptorStatus=VK_SUCCESS;
        // Descriptor sets are immutable. Reuse by texture + wrap state
        // across all passes of this 3D frame, not by polygon ID.
        textureDescriptors_.clear();
        auto resolve=[&](const DsDrawPacket& packet,const RasterProgram& program)->VkDescriptorSet{
            if(descriptorStatus!=VK_SUCCESS)return VK_NULL_HANDLE;
            const auto repeat=packet.repeat&15u;
            const auto cached=textureDescriptors_.getOrCreate(packet.texture,repeat,[&]()->VkDescriptorSet{
                const bool captured=packet.texture==dsCapture128||packet.texture==dsCapture256;
                const auto handle=(!packet.texture||captured)?dummy_:packet.texture;
                const auto view=textures_.view(handle);
                if(!view){descriptorStatus=VK_ERROR_INITIALIZATION_FAILED;return VK_NULL_HANDLE;}
                VkDescriptorSet set{};
                descriptorStatus=descriptors.allocate(program,set);
                if(descriptorStatus!=VK_SUCCESS)return VK_NULL_HANDLE;
                const VkDescriptorImageInfo texture{samplers_[repeat],view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
                auto c128=capture128_,c256=capture256_;
                c128.sampler=c256.sampler=samplers_[repeat];
                if(!descriptors.writeUniform(program,set,0,uniform)||!descriptors.writeImages(program,set,1,&texture,1)||
                   !descriptors.writeImages(program,set,2,&c128,1)||!descriptors.writeImages(program,set,3,&c256,1)){
                    descriptorStatus=VK_ERROR_INITIALIZATION_FAILED;return VK_NULL_HANDLE;
                }
                return set;
            });
            if(!cached&&descriptorStatus==VK_SUCCESS)descriptorStatus=VK_ERROR_OUT_OF_HOST_MEMORY;
            return cached;
        };
        r=target_.record(cmd,geometry_.config,geometry_.clearAttr1,geometry_.clearAttr2,
            geometry_.wbuffer,geometry_.draws.data(),geometry_.drawCount,geometry_.indexCount,
            upload.buffer(),vertexOffset,upload.buffer(),indexOffset,upload.buffer(),rectOffset,
            bitmapSet,descriptors,uniform,samplers_[0],resolve);
        if(r!=VK_SUCCESS)return r==VK_ERROR_DEVICE_LOST||descriptorStatus==VK_SUCCESS?r:descriptorStatus;
        force_=false;return VK_SUCCESS;
    }
    VkPhysicalDevice physical_;
    VkDevice device_;
    VkPipelineCache cacheHandle_;
    unsigned scale_;
    bool better_;
    std::shared_ptr<VulkanQueueHealth> health_;
    VkDeviceSize uniformAlignment_=1;
    VkResult status_=VK_SUCCESS;
    bool initialized_=false,used_=false,force_=true;
    uint8_t bitmapDirty_=3;
    uint32_t dummy_=0;
    NativeFrameSlot* frame_=nullptr;
    TextureArrayPool::Rollover rollover_=nullptr;
    void* rolloverContext_=nullptr;
    VkDescriptorImageInfo capture128_{},capture256_{};
    TextureArrayPool textures_;
    ::melonDS::Texcache<VulkanTexcacheLoader,uint32_t> texcache_;
    DsFrameGeometry geometry_;
    // Member storage avoids a large per-frame stack allocation.
    DsTextureDescriptorCache<VkDescriptorSet,DsFrameGeometry::maxPolygons> textureDescriptors_;
    Scene3DTarget target_;
    DsInputTexture bitmapColor_,bitmapDepth_;
    std::array<uint32_t,256*256> bitmap_{};
    std::array<VkSampler,16> samplers_{};
};
} // namespace ambient::melonds::vk
