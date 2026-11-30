// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_color_layers.h"
#include "ambient_vulkan_2d.h"
#include "ambient_vulkan_descriptors.h"
#include "ambient_vulkan_texture_cache.h"

namespace ambient::melonds::vk {

// Per DS engine (A/B). GPU targets and all per-chunk descriptor/UBO
// bindings are managed here; the emulator provides coherent VRAM/palette
// views and snapshots of its scanline registers.
class Scene2DTargets {
public:
    Scene2DTargets()=default;
    Scene2DTargets(const Scene2DTargets&)=delete;
    Scene2DTargets& operator=(const Scene2DTargets&)=delete;
    ~Scene2DTargets(){reset();}
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,VkPipelineCache cache,
                        unsigned scale,const RasterSpec& bg,const RasterSpec& pre,
                        const RasterSpec& sprite,const RasterSpec& composite,
                        VkDeviceSize budget=128ull*1024*1024,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if(device_||!physical||!device||!scale||scale>64)return VK_ERROR_INITIALIZATION_FAILED;
        constexpr VkDeviceSize atlasBytes=1024ull*512*4;
        if(atlasBytes+256ull*192*14*scale*scale>budget)return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        device_=device;physical_=physical;scale_=scale;budget_=budget;health_=health;
        VkPhysicalDeviceProperties props{};
        auto r=run([&]{vkGetPhysicalDeviceProperties(physical,&props);return VK_SUCCESS;});
        if(r!=VK_SUCCESS){reset();return r;}
        uniformAlign_=props.limits.minUniformBufferOffsetAlignment;
        if(!uniformAlign_)uniformAlign_=1;
        const VkExtent2D extent{256u*scale,192u*scale};
        r=dummy_.initialize(physical,device,{1,1},1,false,health);
        if(r==VK_SUCCESS)r=atlas_.initialize(physical,device,{1024,512},1,false,health);
        if(r==VK_SUCCESS)r=sprites_.initializeSprite(physical,device,extent,health);
        if(r==VK_SUCCESS)r=output_.initialize(physical,device,extent,1,false,health);
        if(r==VK_SUCCESS&&allocationBytes()>budget_)r=VK_ERROR_OUT_OF_DEVICE_MEMORY;
        if(r==VK_SUCCESS)r=raster_.initialize(device,cache,dummy_.pass(),atlas_.pass(),
            sprites_.spritePass(),output_.pass(),bg,pre,sprite,composite,health);
        if(r==VK_SUCCESS)r=run([&]{return makeSampler(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,edge_);});
        if(r==VK_SUCCESS)r=run([&]{return makeSampler(VK_SAMPLER_ADDRESS_MODE_REPEAT,repeat_);});
        if(r==VK_SUCCESS)r=run([&]{return makeSampler(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER,border_);});
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    VkDeviceSize allocationBytes() const noexcept {
        auto n=dummy_.allocationBytes()+atlas_.allocationBytes()+sprites_.allocationBytes()+output_.allocationBytes();
        for(const auto& target:backgrounds_)n+=target.allocationBytes();
        return n;
    }
    bool prepare(VkCommandBuffer cmd) noexcept {
        return (!health_||!health_->lost())&&device_&&!failed_&&dummy_.prepare(cmd)&&atlas_.prepare(cmd)&&sprites_.prepare(cmd)&&output_.prepare(cmd);
    }
    VkDescriptorImageInfo sampledOutput() const noexcept {
        return {edge_,!failed_&&output_.ready()?output_.image().view():VK_NULL_HANDLE,
            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    }
    bool copyOutput(VkCommandBuffer cmd,VkBuffer buffer,VkDeviceSize offset,VkRect2D rect) noexcept {
        return !failed_&&output_.copyToBuffer(cmd,0,buffer,offset,rect);
    }

    VkResult recordBackground(VkCommandBuffer cmd,const DsLayerConfig& config,unsigned layer,
                              unsigned targetIndex,VkImageView vram,VkImageView palette,
                              TextureUploadArena& upload,DescriptorArena& descriptors,
                              VkDeviceSize rectOffset) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(layer>=4||targetIndex>unsigned(INT32_MAX))return VK_ERROR_INITIALIZATION_FAILED;
        std::array<int,4> selection{{-1,-1,-1,-1}};
        selection[layer]=int(targetIndex);
        return recordBackgrounds(cmd,config,1u<<layer,selection,vram,palette,upload,descriptors,rectOffset);
    }
    // All dirty layers in one emulated scanline share an immutable
    // register snapshot and the same VRAM/palette views. Allocate/write
    // one descriptor set, then keep the original ordered render passes.
    VkResult recordBackgrounds(VkCommandBuffer cmd,const DsLayerConfig& config,unsigned mask,
                               const std::array<int,4>& selection,VkImageView vram,VkImageView palette,
                               TextureUploadArena& upload,DescriptorArena& descriptors,
                               VkDeviceSize rectOffset) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_||!cmd||(mask&~15u))return VK_ERROR_INITIALIZATION_FAILED;
        unsigned draws=0,usedTargets=0;
        for(unsigned layer=0;layer<4;++layer){
            if(!(mask&(1u<<layer)))continue;
            const auto& bg=config.uBGConfig[layer];
            if(bg.Type>=6)continue;
            const int index=selection[layer];
            if(index<0||unsigned(index)>=backgrounds_.size())return VK_ERROR_INITIALIZATION_FAILED;
            // Two different layer snapshots cannot share one output image.
            const unsigned targetBit=1u<<unsigned(index);
            if(usedTargets&targetBit)return VK_ERROR_INITIALIZATION_FAILED;
            usedTargets|=targetBit;
            const auto extent=backgroundExtent(unsigned(index));
            if(extent.width!=bg.Size[0]||extent.height!=bg.Size[1])
                return VK_ERROR_INITIALIZATION_FAILED;
            draws|=1u<<layer;
        }
        if(draws&&(!vram||!palette||!upload.recording()))return VK_ERROR_INITIALIZATION_FAILED;
        // Allocate all targets before recording. A rejected later target
        // cannot leave an earlier layer's draw partially recorded.
        for(unsigned layer=0;layer<4;++layer){
            if(!(draws&(1u<<layer)))continue;
            const auto index=unsigned(selection[layer]);
            const auto extent=backgroundExtent(index);
            auto& target=backgrounds_[index];
            if(target.image().image())continue;
            const auto used=allocationBytes();
            if(used>budget_||VkDeviceSize(extent.width)*extent.height*4>budget_-used)
                return VK_ERROR_OUT_OF_DEVICE_MEMORY;
            auto r=target.initialize(physical_,device_,extent,1,false,health_);
            if(r!=VK_SUCCESS)return r;
            if(allocationBytes()>budget_){target.reset();return VK_ERROR_OUT_OF_DEVICE_MEMORY;}
        }
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        VkDescriptorSet set{};
        if(draws){
            const auto& program=raster_.backgroundProgram();
            auto r=descriptors.allocate(program,set);
            if(r==VK_SUCCESS)r=writeUniform(program,set,4,config,upload,descriptors);
            if(r!=VK_SUCCESS)return r;
            if(!writeImage(program,set,11,vram,edge_,descriptors)||
               !writeImage(program,set,12,palette,edge_,descriptors))return health_&&health_->lost()?VK_ERROR_DEVICE_LOST:VK_ERROR_INITIALIZATION_FAILED;
            if(!prepare(cmd))return fail(VK_ERROR_INITIALIZATION_FAILED);
        }
        for(unsigned layer=0;layer<4;++layer){
            if(health_&&health_->lost())return fail(VK_ERROR_DEVICE_LOST);
            if(!(mask&(1u<<layer)))continue;
            if(!(draws&(1u<<layer))){selected_[layer]=-1;continue;}
            const auto index=unsigned(selection[layer]);
            auto& target=backgrounds_[index];
            if(!target.begin(cmd,0))return fail(VK_ERROR_INITIALIZATION_FAILED);
            const bool ok=raster_.recordBackground(cmd,config,layer,set,upload.buffer(),rectOffset);
            const bool ended=target.end(cmd);
            if(!ok||!ended)return fail(VK_ERROR_INITIALIZATION_FAILED);
            selected_[layer]=int(index);
        }
        return VK_SUCCESS;
    }
    VkResult recordSpritePre(VkCommandBuffer cmd,const DsSpriteConfig& config,int count,
                             VkImageView vram,VkImageView palette,
                             TextureUploadArena& upload,DescriptorArena& descriptors) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_||!cmd||!upload.recording()||count<0||count>128)
            return VK_ERROR_INITIALIZATION_FAILED;
        // Only the emitted prefix is uploaded; avoid clearing unused vertices.
        std::array<uint16_t,maxSpritePreVertices*3> vertices;
        unsigned n=0;
        if(!packSpritePre(config,count,vertices.data(),vertices.size(),n))return VK_ERROR_INITIALIZATION_FAILED;
        if(!n)return VK_SUCCESS;
        if(!vram||!palette)return VK_ERROR_INITIALIZATION_FAILED;
        VkDeviceSize offset=0;
        auto r=upload.appendAligned(vertices.data(),n*6,2,offset);
        const auto& program=raster_.spritePreProgram();
        VkDescriptorSet set{};
        if(r==VK_SUCCESS)r=descriptors.allocate(program,set);
        if(r==VK_SUCCESS)r=writeUniform(program,set,7,config,upload,descriptors);
        if(r!=VK_SUCCESS)return r;
        if(!writeImage(program,set,11,vram,edge_,descriptors)||
           !writeImage(program,set,12,palette,edge_,descriptors))return health_&&health_->lost()?VK_ERROR_DEVICE_LOST:VK_ERROR_INITIALIZATION_FAILED;
        if(!prepare(cmd)||!atlas_.begin(cmd,0))return fail(VK_ERROR_INITIALIZATION_FAILED);
        const bool ok=raster_.recordSpritePre(cmd,set,upload.buffer(),offset,n);
        const bool ended=atlas_.end(cmd);
        return ok&&ended?VK_SUCCESS:fail(VK_ERROR_INITIALIZATION_FAILED);
    }
    VkResult recordSprites(VkCommandBuffer cmd,const DsSpriteConfig& config,int count,
                           const std::array<int32_t,192>& mosaicLines,bool mosaic,bool window,
                           int first,int last,const VkDescriptorImageInfo& capture128,
                           const VkDescriptorImageInfo& capture256,TextureUploadArena& upload,
                           DescriptorArena& descriptors) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_||!cmd||!upload.recording()||first<0||last>192||first>=last)
            return VK_ERROR_INITIALIZATION_FAILED;
        std::array<uint16_t,maxSpriteVertices*5> normal,windows;
        unsigned n=0,w=0;
        if(!packSpriteLists(config,count,window,first,last,normal.data(),normal.size(),n,
                            windows.data(),windows.size(),w))
            return VK_ERROR_INITIALIZATION_FAILED;
        VkDeviceSize no=0,wo=0;
        VkDescriptorSet set{};
        if(!prepare(cmd))return fail(VK_ERROR_INITIALIZATION_FAILED);
        if(n||w){
            if(!capture128.imageView||!capture256.imageView)return fail(VK_ERROR_INITIALIZATION_FAILED);
            auto r=n?upload.appendAligned(normal.data(),n*10,2,no):VK_SUCCESS;
            if(r==VK_SUCCESS&&w)r=upload.appendAligned(windows.data(),w*10,2,wo);
            const auto& program=raster_.spriteProgram();
            if(r==VK_SUCCESS)r=descriptors.allocate(program,set);
            if(r==VK_SUCCESS)r=writeUniform(program,set,7,config,upload,descriptors);
            if(r==VK_SUCCESS)r=writeUniform(program,set,8,mosaicLines,upload,descriptors);
            if(r!=VK_SUCCESS)return fail(r);
            if(!writeImage(program,set,18,atlas_.image().view(),edge_,descriptors)||
               !descriptors.writeImages(program,set,15,&capture128,1)||
               !descriptors.writeImages(program,set,16,&capture256,1))
                return fail(VK_ERROR_INITIALIZATION_FAILED);
        }
        if(!sprites_.beginSprite(cmd))return fail(VK_ERROR_INITIALIZATION_FAILED);
        const bool ok=raster_.recordSprites(cmd,scale_,first,last,mosaic,set,upload.buffer(),no,n,wo,w);
        const bool ended=sprites_.end(cmd);
        return ok&&ended?VK_SUCCESS:fail(VK_ERROR_INITIALIZATION_FAILED);
    }
    VkResult recordCompositor(VkCommandBuffer cmd,const DsLayerConfig& layerConfig,
                              const DsScanlineConfig& scanlines,const DsCompositorConfig& config,
                              unsigned engine,bool enabled,bool forcedBlank,int first,int last,
                              VkImageView input3D,VkImageView mosaic,
                              const VkDescriptorImageInfo& capture128,const VkDescriptorImageInfo& capture256,
                              TextureUploadArena& upload,DescriptorArena& descriptors,
                              VkDeviceSize rectOffset) noexcept {
        if(health_&&health_->lost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_||!cmd||!upload.recording()||engine>1||first<0||last>192||first>=last)
            return VK_ERROR_INITIALIZATION_FAILED;
        if(!prepare(cmd))return fail(VK_ERROR_INITIALIZATION_FAILED);
        VkDescriptorSet set{};
        if(enabled&&!forcedBlank){
            if(!mosaic||!capture128.imageView||!capture256.imageView)
                return fail(VK_ERROR_INITIALIZATION_FAILED);
            auto layer=layerConfig;
            VkDescriptorImageInfo bg[4]{};
            for(unsigned i=0;i<4;++i){
                auto& b=layer.uBGConfig[i];
                VkImageView view=dummy_.image().view();
                if(config.uBGPrio[i]>3){
                    // The pinned compositor samples all four layers even
                    // when disabled. Supply a valid transparent texture and
                    // avoid zero denominators or invalid capture indices.
                    b.Size[0]=b.Size[1]=1;b.Type=0;b.Clamp=1;
                }else if(i==0&&config.uEnable3D){
                    if(!input3D)return fail(VK_ERROR_INITIALIZATION_FAILED);
                    view=input3D;
                }else if(b.Type<6){
                    const int index=selected_[i];
                    if(index<0||!backgrounds_[unsigned(index)].ready())return fail(VK_ERROR_INITIALIZATION_FAILED);
                    view=backgrounds_[unsigned(index)].image().view();
                }else if(b.Type>8||b.Type==6)return fail(VK_ERROR_INITIALIZATION_FAILED);
                if(!b.Size[0]||!b.Size[1])return fail(VK_ERROR_INITIALIZATION_FAILED);
                bg[i]={b.Clamp?border_:repeat_,view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
            }
            const auto& program=raster_.compositorProgram();
            auto r=descriptors.allocate(program,set);
            if(r==VK_SUCCESS)r=writeUniform(program,set,4,layer,upload,descriptors);
            if(r==VK_SUCCESS)r=writeUniform(program,set,5,scanlines,upload,descriptors);
            if(r==VK_SUCCESS)r=writeUniform(program,set,6,config,upload,descriptors);
            if(r!=VK_SUCCESS)return fail(r);
            if(!descriptors.writeImages(program,set,13,bg,4)||
               !writeImage(program,set,14,sprites_.image().view(),edge_,descriptors)||
               !descriptors.writeImages(program,set,15,&capture128,1)||
               !descriptors.writeImages(program,set,16,&capture256,1)||
               !writeImage(program,set,17,mosaic,edge_,descriptors))
                return fail(VK_ERROR_INITIALIZATION_FAILED);
        }
        if(!output_.begin(cmd,0))return fail(VK_ERROR_INITIALIZATION_FAILED);
        const bool ok=raster_.recordCompositor(cmd,scale_,first,last,engine,enabled,forcedBlank,
            set,upload.buffer(),rectOffset);
        const bool ended=output_.end(cmd);
        return ok&&ended?VK_SUCCESS:fail(VK_ERROR_INITIALIZATION_FAILED);
    }
    void invalidateRecording() noexcept {
        failed_=true;
        for(auto& t:backgrounds_)t.invalidateRecording();
        dummy_.invalidateRecording();atlas_.invalidateRecording();
        sprites_.invalidateRecording();output_.invalidateRecording();
    }
    void reset() noexcept {
        raster_.reset();
        if(device_)for(auto sampler:{edge_,repeat_,border_})if(sampler)vkDestroySampler(device_,sampler,nullptr);
        edge_=repeat_=border_=VK_NULL_HANDLE;
        for(auto& target:backgrounds_)target.reset();
        output_.reset();sprites_.reset();atlas_.reset();dummy_.reset();
        selected_.fill(-1);device_=VK_NULL_HANDLE;physical_=VK_NULL_HANDLE;
        scale_=0;budget_=0;uniformAlign_=1;failed_=false;health_=nullptr;
    }
private:
    static VkExtent2D backgroundExtent(unsigned i) noexcept {
        if(i<2)return {128,128};
        if(i<6)return {256,256};
        if(i<10)return {256,512};
        if(i<14)return {512,256};
        if(i<18)return {512,512};
        if(i==18)return {512,1024};
        if(i==19)return {1024,512};
        return {1024,1024};
    }
    template<class T>
    VkResult writeUniform(const RasterProgram& program,VkDescriptorSet set,uint32_t binding,
                          const T& value,TextureUploadArena& upload,DescriptorArena& descriptors) noexcept {
        VkDeviceSize offset=0;
        const auto r=upload.appendAligned(&value,sizeof(value),uniformAlign_,offset);
        if(r!=VK_SUCCESS)return r;
        return descriptors.writeUniform(program,set,binding,{upload.buffer(),offset,sizeof(value)})?
            VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
    }
    static bool writeImage(const RasterProgram& program,VkDescriptorSet set,uint32_t binding,
                           VkImageView view,VkSampler sampler,DescriptorArena& descriptors) noexcept {
        const VkDescriptorImageInfo image{sampler,view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        return descriptors.writeImages(program,set,binding,&image,1);
    }
    VkResult makeSampler(VkSamplerAddressMode wrap,VkSampler& sampler) noexcept {
        VkSamplerCreateInfo ci{};
        ci.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
        ci.magFilter=ci.minFilter=VK_FILTER_NEAREST;
        ci.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;
        ci.addressModeU=ci.addressModeV=ci.addressModeW=wrap;
        ci.borderColor=VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK;
        return acquireHandle(sampler,[&](auto* out){return vkCreateSampler(device_,&ci,nullptr,out);});
    }
    VkResult fail(VkResult r) noexcept{invalidateRecording();return health_?health_->observe(r):r;}
    // Borrowed from the owning renderer, which outlives these targets.
    VulkanQueueHealth* health_=nullptr;
    VkPhysicalDevice physical_=VK_NULL_HANDLE;
    VkDevice device_=VK_NULL_HANDLE;
    VkDeviceSize budget_=0,uniformAlign_=1;
    unsigned scale_=0;
    bool failed_=false;
    VkSampler edge_=VK_NULL_HANDLE,repeat_=VK_NULL_HANDLE,border_=VK_NULL_HANDLE;
    SampledColorLayers dummy_,atlas_,sprites_,output_;
    std::array<SampledColorLayers,22> backgrounds_;
    std::array<int,4> selected_{{-1,-1,-1,-1}};
    Scene2DRaster raster_;
};
} // namespace ambient::melonds::vk
