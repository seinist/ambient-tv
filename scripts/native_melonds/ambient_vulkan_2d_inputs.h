// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_ds_vram.h"
#include "ambient_vulkan_texture_cache.h"

namespace ambient::melonds::vk {

// Immutable staging slices, with all image subresources sampleable
// between uploads. The emulator serializes recording and queue submission.
class DsInputTexture {
public:
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,VkFormat format,
                        VkExtent2D extent,unsigned bytes,unsigned layers=1) noexcept {
        if(image_.image()||!bytes||(bytes&(bytes-1))||bytes>8||!layers||layers>16)return VK_ERROR_INITIALIZATION_FAILED;
        auto r=image_.initialize(physical,device,format,extent,layers,
            VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT,VK_IMAGE_ASPECT_COLOR_BIT);
        if(r==VK_SUCCESS){bytes_=bytes;layers_=layers;}
        return r;
    }
    bool ready() const noexcept{return layers_&&preparedMask_==((1u<<layers_)-1u)&&!failed_;}
    VkImageView view() const noexcept{return ready()?image_.view():VK_NULL_HANDLE;}
    VkDeviceSize allocationBytes() const noexcept{return image_.allocationBytes();}
    VkResult uploadRows(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned first,unsigned last,
                        const void* data) noexcept {
        return uploadLayerRows(cmd,upload,0,first,last,data);
    }
    VkResult uploadLayerRows(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned layer,
                             unsigned first,unsigned last,const void* data) noexcept {
        const auto extent=image_.extent();
        if(!cmd||failed_||!image_.image()||layer>=layers_||first>=last||last>extent.height||!data)
            return VK_ERROR_INITIALIZATION_FAILED;
        const bool prepared=(preparedMask_&(1u<<layer))!=0;
        if(!prepared&&(first!=0||last!=extent.height))return VK_ERROR_INITIALIZATION_FAILED;
        VkDeviceSize offset=0;
        auto r=upload.appendAligned(data,VkDeviceSize(extent.width)*(last-first)*bytes_,
            bytes_>4?bytes_:4,offset);
        if(r!=VK_SUCCESS)return r;
        VkImageMemoryBarrier barrier{};
        barrier.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barrier.oldLayout=prepared?VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL:VK_IMAGE_LAYOUT_UNDEFINED;
        barrier.newLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.srcAccessMask=prepared?VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_TRANSFER_WRITE_BIT:0;
        barrier.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        barrier.image=image_.image();barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,layer,1};
        vkCmdPipelineBarrier(cmd,prepared?VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_TRANSFER_BIT:
            VkPipelineStageFlags(VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT),VK_PIPELINE_STAGE_TRANSFER_BIT,
            0,0,nullptr,0,nullptr,1,&barrier);
        VkBufferImageCopy copy{};
        copy.bufferOffset=offset;copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,layer,1};
        copy.imageOffset={0,int32_t(first),0};copy.imageExtent={extent.width,last-first,1};
        vkCmdCopyBufferToImage(cmd,upload.buffer(),image_.image(),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&copy);
        barrier.oldLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.newLayout=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        barrier.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;barrier.dstAccessMask=VK_ACCESS_SHADER_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            0,0,nullptr,0,nullptr,1,&barrier);
        preparedMask_|=1u<<layer;
        return VK_SUCCESS;
    }
    void invalidateRecording() noexcept{failed_=true;}
    void reset() noexcept{image_.reset();bytes_=layers_=preparedMask_=0;failed_=false;}
private:
    RasterImage image_;
    unsigned bytes_=0,layers_=0,preparedMask_=0;
    bool failed_=false;
};

// Coherent BG/OBJ VRAM, original DS palette colors and mosaic lookup.
// Dirty words are consumed from the emulator's 512-byte granularity
// tracking. Never sample an uninitialized palette or VRAM image.
class Ds2DInputs {
public:
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,unsigned engine) noexcept {
        if(device_||!physical||!device||engine>1)return VK_ERROR_INITIALIZATION_FAILED;
        device_=device;
        bgHeight_=engine?128:512;objHeight_=engine?128:256;
        auto r=bg_.initialize(physical,device,VK_FORMAT_R8_UINT,{1024,bgHeight_},1);
        if(r==VK_SUCCESS)r=obj_.initialize(physical,device,VK_FORMAT_R8_UINT,{1024,objHeight_},1);
        if(r==VK_SUCCESS)r=mosaic_.initialize(physical,device,VK_FORMAT_R8_SINT,{256,16},1);
        if(r==VK_SUCCESS){
            const VkFormat formats[]{VK_FORMAT_R5G5B5A1_UNORM_PACK16,VK_FORMAT_A1R5G5B5_UNORM_PACK16,
                VK_FORMAT_R16G16B16A16_UNORM};
            r=VK_ERROR_FORMAT_NOT_SUPPORTED;
            for(const auto format:formats){
                const unsigned bytes=format==VK_FORMAT_R16G16B16A16_UNORM?8:2;
                r=bgPal_.initialize(physical,device,format,{256,65},bytes);
                if(r==VK_SUCCESS)r=objPal_.initialize(physical,device,format,{256,17},bytes);
                if(r==VK_SUCCESS){paletteFormat_=format;paletteBytes_=bytes;break;}
                bgPal_.reset();objPal_.reset();
                if(r!=VK_ERROR_FORMAT_NOT_SUPPORTED)break;
            }
        }
        if(r==VK_SUCCESS){
            paletteScratch_.reset(new(std::nothrow) uint16_t[256*65*paletteBytes_/2]);
            if(!paletteScratch_)r=VK_ERROR_OUT_OF_HOST_MEMORY;
        }
        if(r!=VK_SUCCESS)reset();
        return r;
    }
    VkImageView bgVram() const noexcept{return failed_?VK_NULL_HANDLE:bg_.view();}
    VkImageView objVram() const noexcept{return failed_?VK_NULL_HANDLE:obj_.view();}
    VkImageView bgPalette() const noexcept{return failed_?VK_NULL_HANDLE:bgPal_.view();}
    VkImageView objPalette() const noexcept{return failed_?VK_NULL_HANDLE:objPal_.view();}
    VkImageView mosaic() const noexcept{return failed_?VK_NULL_HANDLE:mosaic_.view();}
    unsigned bgMask() const noexcept{return bgHeight_?bgHeight_-1:0;}
    unsigned objMask() const noexcept{return objHeight_?objHeight_-1:0;}
    VkDeviceSize allocationBytes() const noexcept {
        return bg_.allocationBytes()+obj_.allocationBytes()+bgPal_.allocationBytes()+
               objPal_.allocationBytes()+mosaic_.allocationBytes();
    }
    VkResult prepareMosaic(VkCommandBuffer cmd,TextureUploadArena& upload) noexcept {
        if(!device_||failed_)return VK_ERROR_INITIALIZATION_FAILED;
        if(mosaic_.ready())return VK_SUCCESS;
        const auto table=dsMosaicTable();
        return mosaic_.uploadRows(cmd,upload,0,16,table.data());
    }
    template<class Word>
    VkResult updateVram(VkCommandBuffer cmd,TextureUploadArena& upload,bool sprite,
                        const uint8_t* data,size_t bytes,const Word* dirty) noexcept {
        if(!device_||failed_||!cmd||!data)return VK_ERROR_INITIALIZATION_FAILED;
        auto& target=sprite?obj_:bg_;
        const unsigned height=sprite?objHeight_:bgHeight_;
        if(bytes!=size_t(height)*1024)return VK_ERROR_INITIALIZATION_FAILED;
        if(!target.ready())return target.uploadRows(cmd,upload,0,height,data);
        if(!dirty)return VK_ERROR_INITIALIZATION_FAILED;
        VkResult result=VK_SUCCESS;
        const bool ok=dirtyVramRows(dirty,height,[&](unsigned first,unsigned last){
            result=target.uploadRows(cmd,upload,first,last,data+size_t(first)*1024);
            return result==VK_SUCCESS;
        });
        if(!ok){invalidateRecording();return result==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:result;}
        return VK_SUCCESS;
    }
    VkResult updatePalette(VkCommandBuffer cmd,TextureUploadArena& upload,bool sprite,
                           const uint16_t* words,size_t count) noexcept {
        return updatePalettePrefix(cmd,upload,sprite,words,count,sprite?17:65);
    }
    VkResult updatePalettePrefix(VkCommandBuffer cmd,TextureUploadArena& upload,bool sprite,
                                 const uint16_t* words,size_t count,unsigned rows) noexcept {
        return updatePaletteRows(cmd,upload,sprite,words,count,0,rows);
    }
    VkResult updatePaletteRows(VkCommandBuffer cmd,TextureUploadArena& upload,bool sprite,
                               const uint16_t* words,size_t count,unsigned first,unsigned last) noexcept {
        auto& target=sprite?objPal_:bgPal_;
        const unsigned fullRows=sprite?17:65;
        if(!device_||failed_||!cmd||!words||first>=last||last>fullRows||
           (!target.ready()&&(first!=0||last!=fullRows))||
           count!=size_t(last-first)*256||!paletteScratch_)
            return VK_ERROR_INITIALIZATION_FAILED;
        auto* packed=paletteScratch_.get();
        const auto packing=paletteFormat_==VK_FORMAT_R5G5B5A1_UNORM_PACK16?DsPalettePacking::R5G5B5A1:
            paletteFormat_==VK_FORMAT_A1R5G5B5_UNORM_PACK16?DsPalettePacking::A1R5G5B5:DsPalettePacking::RGBA16;
        packDsPalette(words,packed,count,packing);
        return target.uploadRows(cmd,upload,first,last,packed);
    }
    void invalidateRecording() noexcept {
        failed_=true;
        bg_.invalidateRecording();obj_.invalidateRecording();bgPal_.invalidateRecording();
        objPal_.invalidateRecording();mosaic_.invalidateRecording();
    }
    void reset() noexcept {
        mosaic_.reset();objPal_.reset();bgPal_.reset();obj_.reset();bg_.reset();
        paletteScratch_.reset();paletteFormat_=VK_FORMAT_UNDEFINED;paletteBytes_=0;
        device_=VK_NULL_HANDLE;bgHeight_=objHeight_=0;failed_=false;
    }
private:
    VkDevice device_=VK_NULL_HANDLE;
    unsigned bgHeight_=0,objHeight_=0,paletteBytes_=0;
    VkFormat paletteFormat_=VK_FORMAT_UNDEFINED;
    DsInputTexture bg_,obj_,bgPal_,objPal_,mosaic_;
    std::unique_ptr<uint16_t[]> paletteScratch_;
    bool failed_=false;
};
} // namespace ambient::melonds::vk
