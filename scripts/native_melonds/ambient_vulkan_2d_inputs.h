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
                        VkExtent2D extent,unsigned bytes,unsigned layers=1,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(image_.image()||!bytes||(bytes&(bytes-1))||bytes>8||!layers||layers>16)return VK_ERROR_INITIALIZATION_FAILED;
        auto r=image_.initialize(physical,device,format,extent,layers,
            VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT,VK_IMAGE_ASPECT_COLOR_BIT,false,0,UINT64_MAX,nullptr,health);
        if(r==VK_SUCCESS){bytes_=bytes;layers_=layers;health_=health;}
        return r;
    }
    bool deviceLost() const noexcept{return health_&&health_->lost();}
    bool ready() const noexcept{return !deviceLost()&&layers_&&preparedMask_==((1u<<layers_)-1u)&&!failed_;}
    VkImageView view() const noexcept{return ready()?image_.view():VK_NULL_HANDLE;}
    VkDeviceSize allocationBytes() const noexcept{return image_.allocationBytes();}
    VkResult uploadRows(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned first,unsigned last,
                        const void* data) noexcept {
        return uploadLayerRows(cmd,upload,0,first,last,data);
    }
    struct RowUpload {unsigned first,last;const void* data;};
    VkResult uploadLayerRows(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned layer,
                             unsigned first,unsigned last,const void* data) noexcept {
        const std::array<RowUpload,1> rows{{{first,last,data}}};
        return uploadRowBatch(cmd,upload,layer,rows,1);
    }
    // Stage every disjoint span before changing image layout. One copy
    // and one barrier pair per layer, without copying clean rows.
    template<size_t Capacity>
    VkResult uploadRowBatch(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned layer,
                            const std::array<RowUpload,Capacity>& rows,unsigned count) noexcept {
        static_assert(Capacity>0&&Capacity<=256);
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        const auto extent=image_.extent();
        if(!cmd||failed_||!image_.image()||layer>=layers_||count>Capacity)
            return VK_ERROR_INITIALIZATION_FAILED;
        if(!count)return VK_SUCCESS;
        const bool prepared=(preparedMask_&(1u<<layer))!=0;
        if(!prepared&&(count!=1||rows[0].first!=0||rows[0].last!=extent.height))
            return VK_ERROR_INITIALIZATION_FAILED;
        const VkDeviceSize alignment=bytes_>4?bytes_:4;
        const VkDeviceSize rowBytes=VkDeviceSize(extent.width)*bytes_;
        VkDeviceSize total=0;
        unsigned previous=0;
        for(unsigned i=0;i<count;++i){
            const auto& row=rows[i];
            if(row.first<previous||row.first>=row.last||row.last>extent.height||!row.data||
               !rowBytes||row.last>uint32_t(INT32_MAX)||
               rowBytes>UINT64_MAX/(row.last-row.first))
                return VK_ERROR_INITIALIZATION_FAILED;
            const auto bytes=rowBytes*(row.last-row.first);
            uint64_t next=0;
            if(!uploadPlacement(total,UINT64_MAX,bytes,alignment,0,next))
                return VK_ERROR_OUT_OF_HOST_MEMORY;
            total=next+bytes;previous=row.last;
        }
        if(!upload.recording())return VK_ERROR_INITIALIZATION_FAILED;
        if(!upload.canAppend(total,alignment))return VK_ERROR_OUT_OF_HOST_MEMORY;
        std::array<VkBufferImageCopy,Capacity> copies;
        for(unsigned i=0;i<count;++i){
            const auto& row=rows[i];
            VkDeviceSize offset=0;
            if(deviceLost())return VK_ERROR_DEVICE_LOST;
            const auto r=upload.appendAligned(row.data,rowBytes*(row.last-row.first),alignment,offset);
            if(health_){
                const auto observed=health_->observe(r);
                if(observed!=VK_SUCCESS)return observed;
            }else if(r!=VK_SUCCESS)return r;
            auto& copy=copies[i];copy={};
            copy.bufferOffset=offset;copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,layer,1};
            copy.imageOffset={0,int32_t(row.first),0};copy.imageExtent={extent.width,row.last-row.first,1};
        }
        VkImageMemoryBarrier barrier{};
        barrier.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barrier.oldLayout=prepared?VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL:VK_IMAGE_LAYOUT_UNDEFINED;
        barrier.newLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.srcAccessMask=prepared?VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_TRANSFER_WRITE_BIT:0;
        barrier.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        barrier.image=image_.image();barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,layer,1};
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        vkCmdPipelineBarrier(cmd,prepared?VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_TRANSFER_BIT:
            VkPipelineStageFlags(VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT),VK_PIPELINE_STAGE_TRANSFER_BIT,
            0,0,nullptr,0,nullptr,1,&barrier);
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        vkCmdCopyBufferToImage(cmd,upload.buffer(),image_.image(),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,count,copies.data());
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        barrier.oldLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.newLayout=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        barrier.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;barrier.dstAccessMask=VK_ACCESS_SHADER_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            0,0,nullptr,0,nullptr,1,&barrier);
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        preparedMask_|=1u<<layer;
        return VK_SUCCESS;
    }
    void invalidateRecording() noexcept{failed_=true;}
    void reset() noexcept{image_.reset();bytes_=layers_=preparedMask_=0;failed_=false;health_=nullptr;}
private:
    RasterImage image_;
    VulkanQueueHealth* health_=nullptr; // borrowed until the owning renderer retires this image
    unsigned bytes_=0,layers_=0,preparedMask_=0;
    bool failed_=false;
};

// Coherent BG/OBJ VRAM, original DS palette colors and mosaic lookup.
// Dirty words are consumed from the emulator's 512-byte granularity
// tracking. Never sample an uninitialized palette or VRAM image.
class Ds2DInputs {
public:
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,unsigned engine,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(device_||!physical||!device||engine>1)return VK_ERROR_INITIALIZATION_FAILED;
        device_=device;
        bgHeight_=engine?128:512;objHeight_=engine?128:256;
        auto r=bg_.initialize(physical,device,VK_FORMAT_R8_UINT,{1024,bgHeight_},1,1,health);
        if(r==VK_SUCCESS)r=obj_.initialize(physical,device,VK_FORMAT_R8_UINT,{1024,objHeight_},1,1,health);
        if(r==VK_SUCCESS)r=mosaic_.initialize(physical,device,VK_FORMAT_R8_SINT,{256,16},1,1,health);
        if(r==VK_SUCCESS){
            const VkFormat formats[]{VK_FORMAT_R5G5B5A1_UNORM_PACK16,VK_FORMAT_A1R5G5B5_UNORM_PACK16,
                VK_FORMAT_R16G16B16A16_UNORM};
            r=VK_ERROR_FORMAT_NOT_SUPPORTED;
            for(const auto format:formats){
                const unsigned bytes=format==VK_FORMAT_R16G16B16A16_UNORM?8:2;
                r=bgPal_.initialize(physical,device,format,{256,65},bytes,1,health);
                if(r==VK_SUCCESS)r=objPal_.initialize(physical,device,format,{256,17},bytes,1,health);
                if(r==VK_SUCCESS){paletteFormat_=format;paletteBytes_=bytes;break;}
                bgPal_.reset();objPal_.reset();
                if(r!=VK_ERROR_FORMAT_NOT_SUPPORTED)break;
            }
        }
        if(r==VK_SUCCESS){
            paletteScratch_.reset(new(std::nothrow) uint16_t[256*65*paletteBytes_/2]);
            if(!paletteScratch_)r=VK_ERROR_OUT_OF_HOST_MEMORY;
        }
        if(health)r=health->observe(r);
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
        if(bg_.deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_)return VK_ERROR_INITIALIZATION_FAILED;
        if(mosaic_.ready())return VK_SUCCESS;
        const auto table=dsMosaicTable();
        return mosaic_.uploadRows(cmd,upload,0,16,table.data());
    }
    template<class Word>
    VkResult updateVram(VkCommandBuffer cmd,TextureUploadArena& upload,bool sprite,
                        const uint8_t* data,size_t bytes,const Word* dirty) noexcept {
        if(bg_.deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_||!cmd||!data)return VK_ERROR_INITIALIZATION_FAILED;
        auto& target=sprite?obj_:bg_;
        const unsigned height=sprite?objHeight_:bgHeight_;
        if(bytes!=size_t(height)*1024)return VK_ERROR_INITIALIZATION_FAILED;
        if(!target.ready())return target.uploadRows(cmd,upload,0,height,data);
        if(!dirty)return VK_ERROR_INITIALIZATION_FAILED;
        // At most eight alternating runs in sixteen dirty words.
        std::array<DsInputTexture::RowUpload,8> rows;
        unsigned count=0;
        const bool ok=dirtyVramRows(dirty,height,[&](unsigned first,unsigned last){
            if(count==rows.size())return false;
            rows[count++]={first,last,data+size_t(first)*1024};
            return true;
        });
        const auto result=ok?target.uploadRowBatch(cmd,upload,0,rows,count):VK_ERROR_INITIALIZATION_FAILED;
        if(result!=VK_SUCCESS)invalidateRecording();
        return result;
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
        if(bg_.deviceLost())return VK_ERROR_DEVICE_LOST;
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
    // The caller supplies a full-addressed snapshot of just the rows
    // selected by the plan. Stage the converted spans once, preserving
    // each source row's identity and the unmodified image regions.
    template<unsigned ExtendedRows>
    VkResult updatePalettePlan(VkCommandBuffer cmd,TextureUploadArena& upload,
                                const PaletteUploadPlan<ExtendedRows>& plan,
                                const uint16_t* words) noexcept {
        constexpr bool sprite=ExtendedRows==16;
        static_assert(sprite||ExtendedRows==64);
        if(bg_.deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!device_||failed_||!cmd||!words||!paletteScratch_)return VK_ERROR_INITIALIZATION_FAILED;
        if(!plan.any())return VK_SUCCESS;
        auto& target=sprite?objPal_:bgPal_;
        std::array<DsInputTexture::RowUpload,(ExtendedRows+2)/2> rows;
        unsigned count=0;
        const auto packing=paletteFormat_==VK_FORMAT_R5G5B5A1_UNORM_PACK16?DsPalettePacking::R5G5B5A1:
            paletteFormat_==VK_FORMAT_A1R5G5B5_UNORM_PACK16?DsPalettePacking::A1R5G5B5:DsPalettePacking::RGBA16;
        const bool ok=plan.visit([&](unsigned first,unsigned last){
            if(count==rows.size())return false;
            auto* dst=paletteScratch_.get()+size_t(first)*256*paletteBytes_/2;
            packDsPalette(words+size_t(first)*256,dst,size_t(last-first)*256,packing);
            rows[count++]={first,last,dst};
            return true;
        });
        return ok?target.uploadRowBatch(cmd,upload,0,rows,count):VK_ERROR_INITIALIZATION_FAILED;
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
