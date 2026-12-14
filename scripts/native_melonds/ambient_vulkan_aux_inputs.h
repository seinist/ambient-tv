// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_2d_inputs.h"

namespace ambient::melonds::vk {

// Native-resolution VRAM and FIFO auxiliary display/capture texture.
// Use packed 5-bit UNORM formats when supported; the 16-bit fallback
// preserves the same normalized precision without channel-order tricks.
class DsAuxInputs {
public:
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(format_!=VK_FORMAT_UNDEFINED)return VK_ERROR_INITIALIZATION_FAILED;
        for(auto format:{VK_FORMAT_R5G5B5A1_UNORM_PACK16,VK_FORMAT_A1R5G5B5_UNORM_PACK16,
                         VK_FORMAT_R16G16B16A16_UNORM}){
            const unsigned bytes=format==VK_FORMAT_R16G16B16A16_UNORM?8:2;
            auto r=image_.initialize(physical,device,format,{256,256},bytes,2,health);
            if(r==VK_SUCCESS){
                scratch_.reset(new(std::nothrow) uint16_t[256*256*bytes/2]);
                r=scratch_?VK_SUCCESS:VK_ERROR_OUT_OF_HOST_MEMORY;
                if(health)r=health->observe(r);
                if(r!=VK_SUCCESS){reset();return r;}
                format_=format;bytes_=bytes;return VK_SUCCESS;
            }
            if(r!=VK_ERROR_FORMAT_NOT_SUPPORTED)return r;
        }
        return VK_ERROR_FORMAT_NOT_SUPPORTED;
    }
    VkImageView view() const noexcept{return image_.view();}
    VkResult update(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned layer,
                    const uint16_t* words,unsigned rows) noexcept {
        if(image_.deviceLost())return VK_ERROR_DEVICE_LOST;
        if(format_==VK_FORMAT_UNDEFINED||layer>1||!words||!rows||rows>256)return VK_ERROR_INITIALIZATION_FAILED;
        pack(words,rows);
        auto* packed=scratch_.get();
        // FIFO has only 192 rows. Define the unused rows on first upload.
        if(!(prepared_&(1u<<layer))){
            std::memset(packed+256u*rows*bytes_/2,0,256u*(256-rows)*bytes_);
            rows=256;
        }
        const auto r=image_.uploadLayerRows(cmd,upload,layer,0,rows,packed);
        if(r==VK_SUCCESS)prepared_|=1u<<layer;
        return r;
    }
    // words points at the first changed row, not the beginning of the layer.
    VkResult updateRows(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned layer,
                        unsigned first,unsigned last,const uint16_t* words) noexcept {
        if(image_.deviceLost())return VK_ERROR_DEVICE_LOST;
        if(format_==VK_FORMAT_UNDEFINED||layer>1||!(prepared_&(1u<<layer))||
           !words||first>=last||last>256)return VK_ERROR_INITIALIZATION_FAILED;
        pack(words,last-first);
        return image_.uploadLayerRows(cmd,upload,layer,first,last,scratch_.get());
    }
    // Convert only changed rows into their disjoint scratch slices;
    // all slices stay valid until the single batched upload stages them.
    VkResult updateDirtyRows(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned layer,
                             const std::bitset<256>& dirty,const uint16_t* words) noexcept {
        if(image_.deviceLost())return VK_ERROR_DEVICE_LOST;
        if(format_==VK_FORMAT_UNDEFINED||layer>1||!(prepared_&(1u<<layer))||!words||!scratch_)
            return VK_ERROR_INITIALIZATION_FAILED;
        if(dirty.none())return VK_SUCCESS;
        std::array<DsInputTexture::RowUpload,128> rows;
        unsigned count=0;
        const auto packing=format_==VK_FORMAT_R5G5B5A1_UNORM_PACK16?DsPalettePacking::R5G5B5A1:
            format_==VK_FORMAT_A1R5G5B5_UNORM_PACK16?DsPalettePacking::A1R5G5B5:DsPalettePacking::RGBA16;
        const bool ok=visitDirtyRows(dirty,[&](unsigned first,unsigned last){
            if(count==rows.size())return false;
            auto* dst=scratch_.get()+size_t(first)*256*bytes_/2;
            packDsPalette(words+size_t(first)*256,dst,size_t(last-first)*256,packing);
            rows[count++]={first,last,dst};
            return true;
        });
        return ok?image_.uploadRowBatch(cmd,upload,layer,rows,count):VK_ERROR_INITIALIZATION_FAILED;
    }
    void reset() noexcept{image_.reset();scratch_.reset();format_=VK_FORMAT_UNDEFINED;prepared_=bytes_=0;}
private:
    void pack(const uint16_t* words,unsigned rows) noexcept {
        auto* packed=scratch_.get();
        const auto packing=format_==VK_FORMAT_R5G5B5A1_UNORM_PACK16?DsPalettePacking::R5G5B5A1:
            format_==VK_FORMAT_A1R5G5B5_UNORM_PACK16?DsPalettePacking::A1R5G5B5:DsPalettePacking::RGBA16;
        packDsPalette(words,packed,256u*rows,packing);
    }
    DsInputTexture image_;
    std::unique_ptr<uint16_t[]> scratch_;
    VkFormat format_=VK_FORMAT_UNDEFINED;
    unsigned prepared_=0,bytes_=0;
};
} // namespace ambient::melonds::vk
