// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_2d_inputs.h"

namespace ambient::melonds::vk {

// Native-resolution VRAM and FIFO auxiliary display/capture texture.
// Use packed 5-bit UNORM formats when supported; the 16-bit fallback
// preserves the same normalized precision without channel-order tricks.
class DsAuxInputs {
public:
    VkResult initialize(VkPhysicalDevice physical,VkDevice device) noexcept {
        if(format_!=VK_FORMAT_UNDEFINED)return VK_ERROR_INITIALIZATION_FAILED;
        for(auto format:{VK_FORMAT_R5G5B5A1_UNORM_PACK16,VK_FORMAT_A1R5G5B5_UNORM_PACK16,
                         VK_FORMAT_R16G16B16A16_UNORM}){
            const unsigned bytes=format==VK_FORMAT_R16G16B16A16_UNORM?8:2;
            auto r=image_.initialize(physical,device,format,{256,256},bytes,2);
            if(r==VK_SUCCESS){
                scratch_.reset(new(std::nothrow) uint16_t[256*256*bytes/2]);
                if(!scratch_){reset();return VK_ERROR_OUT_OF_HOST_MEMORY;}
                format_=format;bytes_=bytes;return VK_SUCCESS;
            }
            if(r!=VK_ERROR_FORMAT_NOT_SUPPORTED)return r;
        }
        return VK_ERROR_FORMAT_NOT_SUPPORTED;
    }
    VkImageView view() const noexcept{return image_.view();}
    VkResult update(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned layer,
                    const uint16_t* words,unsigned rows) noexcept {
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
        if(format_==VK_FORMAT_UNDEFINED||layer>1||!(prepared_&(1u<<layer))||
           !words||first>=last||last>256)return VK_ERROR_INITIALIZATION_FAILED;
        pack(words,last-first);
        return image_.uploadLayerRows(cmd,upload,layer,first,last,scratch_.get());
    }
    void reset() noexcept{image_.reset();scratch_.reset();format_=VK_FORMAT_UNDEFINED;prepared_=bytes_=0;}
private:
    void pack(const uint16_t* words,unsigned rows) noexcept {
        auto* packed=scratch_.get();
        for(unsigned i=0;i<256u*rows;++i){
            const auto word=words[i];
            if(format_==VK_FORMAT_R5G5B5A1_UNORM_PACK16)packed[i]=dsR5G5B5A1(word);
            else if(format_==VK_FORMAT_A1R5G5B5_UNORM_PACK16)packed[i]=dsA1R5G5B5(word);
            else{
                for(unsigned c=0;c<3;++c)packed[i*4+c]=uint16_t((((word>>(c*5))&31u)*65535u+15u)/31u);
                packed[i*4+3]=(word&0x8000u)?65535:0;
            }
        }
    }
    DsInputTexture image_;
    std::unique_ptr<uint16_t[]> scratch_;
    VkFormat format_=VK_FORMAT_UNDEFINED;
    unsigned prepared_=0,bytes_=0;
};
} // namespace ambient::melonds::vk
