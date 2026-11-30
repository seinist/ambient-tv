// SPDX-License-Identifier: GPL-3.0-or-later
// Exercise the exact image upload and auxiliary conversion methods with
// a deterministic Vulkan command sink and staging arena; actual palette packing.
#include "ambient_ds_upload_budget.h"
#include "ambient_queue_retirement.h"
#include <array>
#include <bitset>
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <vector>
#include <algorithm>
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif
using namespace ambient::melonds::vk;
using VkResult=int;
using VkDeviceSize=uint64_t;
using VkCommandBuffer=unsigned;
using VkPipelineStageFlags=unsigned;
constexpr VkResult VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-1,VK_ERROR_OUT_OF_HOST_MEMORY=-2,
    VK_ERROR_DEVICE_LOST=-3,VK_ERROR_OUT_OF_DEVICE_MEMORY=-4;
using VulkanQueueHealth=QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
enum {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER=1,VK_IMAGE_LAYOUT_UNDEFINED=0,
      VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL=2,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL=3,
      VK_ACCESS_SHADER_READ_BIT=1,VK_ACCESS_TRANSFER_WRITE_BIT=2,VK_QUEUE_FAMILY_IGNORED=99,
      VK_IMAGE_ASPECT_COLOR_BIT=1,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT=1,
      VK_PIPELINE_STAGE_TRANSFER_BIT=2,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT=4};
struct Extent {unsigned width,height;};
struct Image {Extent size;unsigned image()const{return 1;}Extent extent()const{return size;}};
struct VkBufferImageCopy {
    uint64_t bufferOffset;
    struct {unsigned aspect,mip,layer,count;} imageSubresource;
    struct {int32_t x,y,z;} imageOffset;
    struct {unsigned width,height,depth;} imageExtent;
};
struct VkImageMemoryBarrier {
    unsigned sType,oldLayout,newLayout,srcAccessMask,dstAccessMask,srcQueueFamilyIndex,dstQueueFamilyIndex,image;
    struct {unsigned aspect,mip,levels,layer,count;} subresourceRange;
};
struct Sink {
    std::vector<VkImageMemoryBarrier> barriers;
    std::vector<VkBufferImageCopy> regions;
    unsigned copies=0;
    VulkanQueueHealth* health=nullptr;
    unsigned loseAfter=0,calls=0;
    void called(){if(++calls==loseAfter&&health)health->observe(VK_ERROR_DEVICE_LOST);}
};
static Sink sink;
static void vkCmdPipelineBarrier(unsigned,unsigned,unsigned,unsigned,unsigned,const void*,unsigned,const void*,
                                 unsigned count,const VkImageMemoryBarrier* barrier){
    assert(count==1);sink.barriers.push_back(*barrier);sink.called();
}
static void vkCmdCopyBufferToImage(unsigned,unsigned,unsigned,unsigned layout,unsigned count,const VkBufferImageCopy* regions){
    assert(layout==VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
    ++sink.copies;sink.regions.assign(regions,regions+count);sink.called();
}
struct TextureUploadArena {
    uint64_t cursor=3,capacity=1024*1024;
    int failAt=-1;unsigned calls=0;
    VulkanQueueHealth* health=nullptr;
    unsigned loseAfter=0;
    VkResult failure=VK_ERROR_OUT_OF_HOST_MEMORY;
    bool active=true;
    std::vector<uint8_t> data=std::vector<uint8_t>(1024*1024,0x55);
    bool recording()const{return active;}
    unsigned buffer()const{return 1;}
    bool canAppend(uint64_t bytes,uint64_t alignment)const{
        uint64_t offset=0;return active&&uploadPlacement(cursor,capacity,bytes,alignment,0,offset);
    }
    VkResult appendAligned(const void* src,uint64_t bytes,uint64_t alignment,uint64_t& offset){
        if(int(calls++)==failAt)return failure;
        if(calls==loseAfter&&health)health->observe(VK_ERROR_DEVICE_LOST);
        if(!uploadPlacement(cursor,capacity,bytes,alignment,0,offset))return VK_ERROR_OUT_OF_HOST_MEMORY;
        std::memcpy(data.data()+offset,src,size_t(bytes));cursor=offset+bytes;return VK_SUCCESS;
    }
};
class DsInputTexture {
public:
    Image image_{{7,16}};
    unsigned bytes_=1,layers_=2,preparedMask_=3;
    bool failed_=false;
    VulkanQueueHealth* health_=nullptr;
    bool deviceLost()const{return health_&&health_->lost();}
    bool ready()const{return !deviceLost()&&preparedMask_==((1u<<layers_)-1u)&&!failed_;}
    VkResult uploadRows(VkCommandBuffer cmd,TextureUploadArena& upload,unsigned first,unsigned last,const void* data){
        return uploadLayerRows(cmd,upload,0,first,last,data);
    }
#include "ambient_input_row_batch_hook.inc"
};
enum {VK_FORMAT_UNDEFINED=0,VK_FORMAT_R5G5B5A1_UNORM_PACK16=1,VK_FORMAT_A1R5G5B5_UNORM_PACK16=2,
      VK_FORMAT_R16G16B16A16_UNORM=3};
#include "ambient_palette_pack_hook.inc"
// Independent reference in channel space, rather than the production
// masks/shifts. Verify all real packed and expanded formats.
static uint16_t referenceColor(uint16_t word,unsigned format,unsigned component){
    const unsigned r=word%32,g=(word/32)%32,b=(word/1024)%32,a=word/32768;
    if(format==1)return uint16_t(r*2048+g*64+b*2+a);
    if(format==2)return uint16_t(a*32768+r*1024+g*32+b);
    const unsigned channels[]{r,g,b,a*31};
    return uint16_t((channels[component]*65535u+15)/31);
}
template<size_t N,class Emit>
bool visitDirtyRows(const std::bitset<N>& rows,Emit&& emit){
    for(unsigned row=0;row<N;){
        if(!rows.test(row)){++row;continue;}
        const unsigned first=row++;
        while(row<N&&rows.test(row))++row;
        if(!emit(first,row))return false;
    }
    return true;
}
struct Aux {
    unsigned format_=1,bytes_=2,prepared_=3;
    std::unique_ptr<uint16_t[]> scratch_;
    DsInputTexture image_;
#include "ambient_aux_dirty_batch_hook.inc"
};
#include "ambient_palette_plan_hook.inc"
struct PaletteOwner {
    unsigned device_=1,paletteFormat_=1,paletteBytes_=2;
    bool failed_=false;
    std::unique_ptr<uint16_t[]> paletteScratch_;
    DsInputTexture objPal_,bgPal_,bg_;
#include "ambient_palette_batch_hook.inc"
};
template<unsigned ExtendedRows>
unsigned testPalette(){
    unsigned cases=0;
    std::vector<uint16_t> words((ExtendedRows+1)*256);
    for(unsigned i=0;i<words.size();++i)words[i]=uint16_t(i*17);
    for(unsigned format=1;format<=3;++format)
    for(unsigned pattern=0;pattern<64;++pattern)
    for(bool full:{false,true}){
        PaletteOwner owner;
        owner.paletteFormat_=format;owner.paletteBytes_=format==3?8:2;
        owner.paletteScratch_.reset(new uint16_t[65*256*owner.paletteBytes_/2]);
        auto& image=ExtendedRows==16?owner.objPal_:owner.bgPal_;
        image.image_.size={256,ExtendedRows+1};image.bytes_=owner.paletteBytes_;
        image.preparedMask_=full?0:1;image.layers_=1;
        uint64_t extended=0;
        for(unsigned row=0;row<ExtendedRows;++row)
            if((row+pattern)%((pattern%7)+2)==0)extended|=uint64_t(1)<<row;
        if(pattern==63)extended=uint64_t(1)<<(ExtendedRows-1);
        const bool standard=(pattern&1)!=0;
        PaletteUploadPlan<ExtendedRows> plan(!full,true,standard,extended);
        TextureUploadArena staged;sink={};
        assert(owner.updatePalettePlan(1,staged,plan,words.data())==VK_SUCCESS);
        assert(sink.copies==1&&sink.barriers.size()==2);
        std::bitset<ExtendedRows+1> seen;
        for(const auto& region:sink.regions){
            const auto first=unsigned(region.imageOffset.y),count=region.imageExtent.height;
            const auto components=owner.paletteBytes_/2;
            for(unsigned y=first;y<first+count;++y){
                assert(!seen.test(y));seen.set(y);
                for(unsigned x=0;x<256;++x)for(unsigned j=0;j<components;++j){
                    uint16_t actual;
                    const size_t offset=region.bufferOffset+((y-first)*256+x)*owner.paletteBytes_+j*2;
                    std::memcpy(&actual,staged.data.data()+offset,2);
                    assert(actual==referenceColor(words[y*256+x],format,j));
                }
            }
        }
        for(unsigned y=0;y<=ExtendedRows;++y)
            assert(seen.test(y)==(full||(y?bool(extended&(uint64_t(1)<<(y-1))):standard)));
        assert(image.preparedMask_==1);
        if(full)assert(sink.barriers[0].oldLayout==VK_IMAGE_LAYOUT_UNDEFINED);
        ++cases;
    }
    PaletteOwner owner;
    owner.paletteScratch_.reset(new uint16_t[65*256]);
    TextureUploadArena staged;sink={};
    PaletteUploadPlan<ExtendedRows> empty(true,true,false,0);
    assert(owner.updatePalettePlan(1,staged,empty,words.data())==VK_SUCCESS&&!sink.copies&&!staged.calls);
    return cases;
}
#include "ambient_dirty_vram_rows_hook.inc"
struct VramOwner {
    unsigned device_=1,bgHeight_=512,objHeight_=256;
    bool failed_=false;
    DsInputTexture bg_,obj_;
    void invalidateRecording(){failed_=true;}
#include "ambient_update_vram_batch_hook.inc"
};
static unsigned testVram(){
    unsigned cases=0;
    for(unsigned height:{128u,256u,512u})
    for(unsigned pattern=0;pattern<256;++pattern)
    for(bool sprite:{false,true}){
        VramOwner owner;
        owner.bgHeight_=owner.objHeight_=height;
        auto& image=sprite?owner.obj_:owner.bg_;
        image.image_.size={1024,height};image.layers_=1;image.preparedMask_=1;
        std::array<uint64_t,16> dirty{};
        for(unsigned i=0;i<height/32;++i){
            const auto v=(pattern==255)?1u:(pattern>>(i%8))&1u;
            if(v)dirty[i]=uint64_t(1)<<(i*3%64);
        }
        std::vector<uint8_t> data(size_t(height)*1024);
        for(unsigned i=0;i<height;++i)std::fill_n(data.data()+i*1024,1024,uint8_t(i));
        TextureUploadArena upload;sink={};
        assert(owner.updateVram(1,upload,sprite,data.data(),data.size(),dirty.data())==VK_SUCCESS);
        std::bitset<512> seen;
        for(const auto& region:sink.regions){
            const auto first=unsigned(region.imageOffset.y),count=region.imageExtent.height;
            for(unsigned row=first;row<first+count;++row){
                assert(!seen.test(row));seen.set(row);
                assert(!std::memcmp(upload.data.data()+region.bufferOffset+(row-first)*1024,data.data()+row*1024,1024));
            }
        }
        for(unsigned row=0;row<height;++row)assert(seen.test(row)==bool(dirty[row/32]));
        assert(sink.copies==unsigned(seen.any())&&sink.barriers.size()==2u*unsigned(seen.any()));
        assert(!owner.failed_);
        if(seen.any()){
            TextureUploadArena tight;tight.capacity=3;sink={};
            assert(owner.updateVram(1,tight,sprite,data.data(),data.size(),dirty.data())==VK_ERROR_OUT_OF_HOST_MEMORY);
            assert(owner.failed_&&sink.barriers.empty()&&!sink.copies&&!tight.calls);
        }
        ++cases;
    }
    VramOwner owner;owner.bgHeight_=128;owner.bg_.image_.size={1024,128};
    owner.bg_.layers_=1;owner.bg_.preparedMask_=0;
    std::vector<uint8_t> initial(128*1024,123);
    TextureUploadArena upload;sink={};
    assert(owner.updateVram<uint64_t>(1,upload,false,initial.data(),initial.size(),nullptr)==VK_SUCCESS);
    assert(sink.copies==1&&sink.regions.size()==1&&sink.regions[0].imageExtent.height==128);
    assert(owner.bg_.ready());
    return cases;
}
static void testDeviceLoss(){
    uint8_t pixels[112]{};
    const std::array<DsInputTexture::RowUpload,1> rows{{{0,16,pixels}}};
    // Loss at entry, during staging, or at each of the three driver calls.
    for(unsigned phase=0;phase<5;++phase){
        VulkanQueueHealth health;DsInputTexture image;image.health_=&health;image.preparedMask_=0;
        TextureUploadArena upload;upload.health=&health;
        sink={};sink.health=&health;
        if(phase==0)health.observe(VK_ERROR_DEVICE_LOST);
        if(phase==1)upload.loseAfter=1;
        if(phase>=2)sink.loseAfter=phase-1;
        assert(image.uploadRowBatch(1,upload,0,rows,1)==VK_ERROR_DEVICE_LOST);
        assert(health.lost()&&!image.ready()&&!image.preparedMask_);
        assert(upload.calls==unsigned(phase!=0));
        assert(sink.calls==(phase>=2?phase-1:0));
        const auto calls=sink.calls,staged=upload.calls;
        assert(image.uploadRowBatch(1,upload,0,rows,0)==VK_ERROR_DEVICE_LOST);
        assert(image.uploadRowBatch(1,upload,0,rows,1)==VK_ERROR_DEVICE_LOST);
        assert(sink.calls==calls&&upload.calls==staged);
    }
    VulkanQueueHealth health;DsInputTexture image;image.health_=&health;
    TextureUploadArena upload;upload.failAt=0;upload.failure=VK_ERROR_DEVICE_LOST;sink={};
    assert(image.uploadRowBatch(1,upload,0,rows,1)==VK_ERROR_DEVICE_LOST);
    assert(health.lost()&&!image.ready()&&!sink.calls);
    Aux aux;aux.image_.health_=&health;
    std::bitset<256> empty;
    uint16_t word=0;
    assert(aux.updateDirtyRows(1,upload,0,empty,&word)==VK_ERROR_DEVICE_LOST);
    PaletteOwner palette;palette.bg_.health_=&health;
    PaletteUploadPlan<16> emptyPalette(true,true,false,0);
    assert(palette.updatePalettePlan(1,upload,emptyPalette,&word)==VK_ERROR_DEVICE_LOST);
    VramOwner vram;vram.bg_.health_=&health;
    uint8_t byte=0;
    assert(vram.updateVram<uint64_t>(1,upload,false,&byte,1,nullptr)==VK_ERROR_DEVICE_LOST);
    sink={};
}
int main(){
    testDeviceLoss();
    unsigned cases=0;
    for(unsigned width:{1u,7u,16u})for(unsigned bytes:{1u,2u,4u,8u})
    for(unsigned mask=0;mask<256;++mask){
        DsInputTexture image;image.image_.size={width,8};image.bytes_=bytes;
        std::array<uint8_t,16*8*8> source{};
        for(unsigned i=0;i<source.size();++i)source[i]=uint8_t(i*13+mask);
        std::array<DsInputTexture::RowUpload,4> rows;
        unsigned count=0;
        for(unsigned i=0;i<8;){
            if(!(mask&(1u<<i))){++i;continue;}
            unsigned first=i++;
            while(i<8&&(mask&(1u<<i)))++i;
            rows[count++]={first,i,source.data()+first*width*bytes};
        }
        TextureUploadArena upload;sink={};
        const auto initial=upload.cursor;
        assert(image.uploadRowBatch(1,upload,1,rows,count)==VK_SUCCESS);
        assert(sink.copies==unsigned(count!=0)&&sink.barriers.size()==2u*unsigned(count!=0));
        assert(sink.regions.size()==count&&image.preparedMask_==3);
        uint64_t end=initial;
        for(unsigned i=0;i<count;++i){
            const auto& c=sink.regions[i];const auto& row=rows[i];
            assert(c.imageOffset.y==int(row.first)&&c.imageExtent.height==row.last-row.first);
            assert(c.imageSubresource.layer==1&&c.imageSubresource.count==1&&c.imageExtent.width==width);
            const auto alignment=bytes>4?bytes:4u;
            assert(c.bufferOffset==((end+alignment-1)&~uint64_t(alignment-1)));
            const unsigned n=(row.last-row.first)*width*bytes;
            assert(!std::memcmp(upload.data.data()+c.bufferOffset,row.data,n));
            end=c.bufferOffset+n;
        }
        assert(upload.cursor==end);
        if(count){
            assert(sink.barriers[0].oldLayout==VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL&&
                   sink.barriers[1].newLayout==VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            TextureUploadArena tight;tight.capacity=end-1;sink={};
            assert(image.uploadRowBatch(1,tight,1,rows,count)==VK_ERROR_OUT_OF_HOST_MEMORY);
            assert(!tight.calls&&tight.cursor==initial&&sink.barriers.empty()&&!sink.copies);
            for(unsigned fail=0;fail<count;++fail){
                TextureUploadArena rejected;rejected.failAt=int(fail);sink={};
                assert(image.uploadRowBatch(1,rejected,1,rows,count)==VK_ERROR_OUT_OF_HOST_MEMORY);
                assert(sink.barriers.empty()&&!sink.copies&&image.preparedMask_==3);
            }
        }
        ++cases;
    }
    DsInputTexture fresh;fresh.preparedMask_=0;TextureUploadArena upload;
    uint8_t full[7*16]{};
    std::array<DsInputTexture::RowUpload,2> bad{{{0,8,full},{8,16,full+56}}};
    sink={};assert(fresh.uploadRowBatch(1,upload,0,bad,2)==VK_ERROR_INITIALIZATION_FAILED);
    assert(!upload.calls&&sink.barriers.empty());
    assert(fresh.uploadLayerRows(1,upload,0,0,16,full)==VK_SUCCESS&&fresh.preparedMask_==1);
    assert(sink.barriers[0].oldLayout==VK_IMAGE_LAYOUT_UNDEFINED);
    bad[1].first=7;sink={};const auto before=upload.cursor;
    assert(fresh.uploadRowBatch(1,upload,0,bad,2)==VK_ERROR_INITIALIZATION_FAILED);
    assert(upload.cursor==before&&sink.barriers.empty());
    unsigned auxCases=0;
    std::vector<uint16_t> words(256*256);
    for(unsigned i=0;i<words.size();++i)words[i]=uint16_t(i*31);
    for(unsigned format=1;format<=3;++format)for(unsigned pattern=0;pattern<64;++pattern){
        Aux aux;aux.format_=format;aux.bytes_=format==3?8:2;
        aux.scratch_.reset(new uint16_t[256*256*aux.bytes_/2]);
        aux.image_.image_.size={256,256};aux.image_.bytes_=aux.bytes_;
        std::bitset<256> dirty;
        for(unsigned i=0;i<256;++i)if((i+pattern)%((pattern%7)+2)==0)dirty.set(i);
        TextureUploadArena staged;sink={};
        assert(aux.updateDirtyRows(1,staged,1,dirty,words.data())==VK_SUCCESS);
        assert(sink.copies==1&&sink.barriers.size()==2);
        unsigned rows=0;
        for(const auto& region:sink.regions){
            const auto first=unsigned(region.imageOffset.y);
            const auto count=region.imageExtent.height;rows+=count;
            const auto components=aux.bytes_/2;
            for(unsigned y=first;y<first+count;++y){
                assert(dirty.test(y));
                for(unsigned x=0;x<256;++x)for(unsigned j=0;j<components;++j){
                    uint16_t actual;
                    const size_t offset=region.bufferOffset+((y-first)*256+x)*aux.bytes_+j*2;
                    std::memcpy(&actual,staged.data.data()+offset,2);
                    assert(actual==referenceColor(words[y*256+x],format,j));
                }
            }
        }
        assert(rows==dirty.count());++auxCases;
    }
    std::printf("PASS %u upload batch configurations and %u sparse auxiliary conversion configurations\n",cases,auxCases);
    std::printf("PASS %u production VRAM row batch configurations\n",testVram());
    const auto paletteCases=testPalette<16>()+testPalette<64>();
    std::printf("PASS %u sparse and initial palette batch configurations\n",paletteCases);
}
