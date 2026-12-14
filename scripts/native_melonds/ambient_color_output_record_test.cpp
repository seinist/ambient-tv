// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <initializer_list>
using VkCommandBuffer=unsigned;
struct VkExtent2D{unsigned width,height;};
struct VkOffset2D{int x,y;};
struct VkRect2D{VkOffset2D offset;VkExtent2D extent;};
struct VkSubresource{unsigned aspect,mip,layer,count;};
struct VkOffset3D{int x,y,z;};
struct VkExtent3D{unsigned width,height,depth;};
struct VkImageCopy{VkSubresource srcSubresource,dstSubresource;VkOffset3D srcOffset,dstOffset;VkExtent3D extent;};
struct VkRange{unsigned aspect,mip,mips,layer,layers;};
struct VkImageMemoryBarrier{unsigned sType,oldLayout,newLayout,srcAccessMask,dstAccessMask,srcQueueFamilyIndex,dstQueueFamilyIndex,image;VkRange subresourceRange;};
struct VkClearColorValue{float f[4];};struct VkClearValue{VkClearColorValue color;};
enum :unsigned { VK_SUCCESS=0,VK_IMAGE_ASPECT_COLOR_BIT=1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL=2,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL=3,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL=4,VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER=5,VK_IMAGE_LAYOUT_GENERAL=6,VK_IMAGE_LAYOUT_UNDEFINED=7,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL=8,VK_ACCESS_MEMORY_READ_BIT=16,VK_ACCESS_MEMORY_WRITE_BIT=32,VK_ACCESS_COLOR_ATTACHMENT_READ_BIT=64,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT=128,VK_QUEUE_FAMILY_IGNORED=255,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT=256,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT=512,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT=1024};
struct Driver {
    unsigned calls=0,lossAt=0;bool lost=false;
    void step(){assert(!lost);if(++calls==lossAt)lost=true;}
} d;
struct Image {
    VkExtent2D e{8,8};unsigned id=1;
    VkExtent2D extent()const{return e;}
    unsigned image()const{return id;}
};
void vkCmdCopyImage(unsigned,unsigned src,unsigned,unsigned dst,unsigned,unsigned n,const VkImageCopy* c){
    assert(src!=dst&&n>=1&&n<=2);
    for(unsigned i=0;i<n;++i){
        assert(c[i].extent.width&&c[i].extent.height&&c[i].extent.depth==1&&
            c[i].srcOffset.x==c[i].dstOffset.x&&c[i].srcOffset.y==c[i].dstOffset.y);
    }
    d.step();
}
void vkCmdPipelineBarrier(unsigned,unsigned,unsigned,unsigned,unsigned,const void*,unsigned,const void*,unsigned count,const VkImageMemoryBarrier* b){
    assert(count==1&&b->image&&b->oldLayout!=b->newLayout);d.step();
}
void vkCmdEndRenderPass(unsigned cmd){assert(cmd);d.step();}
struct SampledColorLayers {
    unsigned device_=1,layers_=2;Image image_;bool prepared=true;
    bool deviceLost()const{return d.lost;}
    bool ready()const{return prepared&&!d.lost;}
    bool prepare(unsigned){
        if(d.lost)return false;
        if(!prepared){d.step();if(d.lost)return false;prepared=true;}
        return true;
    }
    bool transition(unsigned,unsigned,unsigned,unsigned,unsigned){
        if(d.lost)return false;
        d.step();return !d.lost;
    }
#include "ambient_color_copy_hook.inc"
};
struct Slot {
    bool defined=false;Image image;
    struct Frame{unsigned command()const{return 1;}}frame;
    struct Target{bool begin(unsigned,const VkClearValue*,unsigned){d.step();return true;}}target;
};
struct Ring {
    Slot s;Slot* active_=&s;bool inside_=false,finished_=false,poisoned_=false;
    bool deviceLost()const{return d.lost;}
    unsigned recordingStatus()const{return d.lost||poisoned_?1u:unsigned(VK_SUCCESS);}
#include "ambient_output_record_hook.inc"
};
int main(){
    unsigned copyCases=0,ringCases=0;
    for(int x=-1;x<=9;++x)for(int y=-1;y<=9;++y)
      for(unsigned w:{0u,1u,4u,8u,9u,UINT32_MAX})
      for(unsigned h:{0u,1u,4u,8u,9u,UINT32_MAX})
      for(unsigned layers:{0u,1u,2u})for(bool prepared:{false,true})
      for(unsigned loss=0;loss<=6;++loss){
        d={};d.lossAt=loss;SampledColorLayers src,dst;
        dst.image_.id=2;dst.prepared=prepared;VkRect2D r{{x,y},{w,h}};
        const bool valid=x>=0&&y>=0&&w&&h&&uint64_t(x)+w<=8&&uint64_t(y)+h<=8&&layers<2;
        unsigned steps=valid?5+unsigned(!prepared):0;
        bool succeeds=valid&&(!loss||loss>steps);
        assert(src.copyRows(1,layers,dst,0,&r,1)==succeeds);
        assert(d.calls==(valid&&loss&&loss<=steps?loss:steps));
        if(!valid)assert(dst.prepared==prepared);
        ++copyCases;
      }
    for(bool defined:{false,true})for(unsigned loss=0;loss<=5;++loss){
        d={};d.lossAt=loss;Ring ring;ring.s.defined=defined;VkClearColorValue c{};
        bool begin=ring.beginOutput(c);
        assert(begin==(!loss||loss>2));
        if(begin){
            bool end=ring.endOutput();
            assert(end==(!loss||loss>4));
            assert(ring.finished_==end&&!ring.inside_);
        }else assert(!ring.endOutput());
        unsigned expected=loss&&loss<=4?loss:4;
        assert(d.calls==expected);
        assert(ring.poisoned_==(loss&&loss<=4));
        ++ringCases;
    }
    std::printf("PASS %u copy validation/loss cases; %u output ring cases\n",copyCases,ringCases);
}
