// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_sprites.h"
#include "ambient_queue_retirement.h"
#include <array>
#include <cassert>
#include <cstdio>
#include <vector>
#include <algorithm>
using namespace ambient::melonds;
using VkResult=int;
using VkDeviceSize=uint64_t;
using VkCommandBuffer=unsigned;
using VkImageView=unsigned;
using VkDescriptorSet=unsigned;
constexpr VkResult VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,VK_ERROR_DEVICE_LOST=-4,VK_ERROR_OUT_OF_HOST_MEMORY=-5;
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
struct VkExtent2D {unsigned width,height;};
struct DsLayerConfig {
    struct Background {unsigned Type=0,Size[2]{256,256};} uBGConfig[4];
};
struct TextureUploadArena {
    bool active=true;
    bool recording()const{return active;}
    unsigned buffer()const{return 1;}
};
struct VkDescriptorBufferInfo {unsigned buffer=0;VkDeviceSize offset=0,range=0;};
struct VkDescriptorImageInfo {unsigned sampler=0,imageView=0,imageLayout=0;};
struct DescriptorArena {
    struct Binding {unsigned binding;VkDescriptorBufferInfo buffer{};const VkDescriptorImageInfo* images=nullptr;unsigned count=0;};
    unsigned allocations=0,images=0,batches=0;
    bool reject=false;
    VkResult allocate(unsigned,VkDescriptorSet& set){
        ++allocations;if(reject)return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        set=1;return VK_SUCCESS;
    }
    bool writeBatch(unsigned,unsigned set,std::initializer_list<Binding> bindings){
        assert(set==1&&bindings.size()==3);++batches;
        for(const auto& b:bindings){if(b.binding==4)assert(b.buffer.buffer&&b.buffer.range);else{assert(b.images&&b.count==1&&b.images->imageView);++images;}}
        return true;
    }
};
struct Image {unsigned handle=0;unsigned image()const{return handle;}};
struct Target {
    Image value;
    bool open=false;
    VkDeviceSize bytes=0;
    const Image& image()const{return value;}
    VkResult initialize(unsigned,unsigned,VkExtent2D extent,unsigned,bool,VulkanQueueHealth* health=nullptr){
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        value.handle=1;bytes=uint64_t(extent.width)*extent.height*4;return VK_SUCCESS;
    }
    void reset(){value={};bytes=0;}
    bool begin(unsigned,unsigned){assert(!open&&value.handle);open=true;return true;}
    bool end(unsigned){assert(open);open=false;return true;}
};
struct Raster {
    std::vector<unsigned> order;
    int reject=-1;
    unsigned backgroundProgram()const{return 1;}
    bool recordBackground(unsigned,const DsLayerConfig&,unsigned layer,unsigned set,unsigned,unsigned){
        assert(set==1);order.push_back(layer);return int(layer)!=reject;
    }
};
struct Owner {
    unsigned device_=1,physical_=1,edge_=1,uniforms=0,images=0,prepares=0;
    bool failed_=false;
    VulkanQueueHealth* health_=nullptr;
    VkDeviceSize budget_=64ull*1024*1024;
    std::array<Target,22> backgrounds_{};
    std::array<int,4> selected_{{-1,-1,-1,-1}};
    Raster raster_;
    VkDeviceSize allocationBytes()const{
        VkDeviceSize n=0;for(const auto& t:backgrounds_)n+=t.bytes;return n;
    }
    VkResult stageUniform(const DsLayerConfig&,TextureUploadArena&,VkDescriptorBufferInfo& info){
        ++uniforms;info={1,0,16};return VK_SUCCESS;
    }
    static VkDescriptorImageInfo imageInfo(unsigned view,unsigned sampler){return {sampler,view,1};}
    bool prepare(unsigned){++prepares;return true;}
    VkResult fail(VkResult r){failed_=true;return r;}
#include "ambient_background_batch_hook.inc"
#include "ambient_background_extent_hook.inc"
};
// Independent pre-batch geometry oracle: original traversal and quad packing.
template<class Config>
bool referenceSprites(const Config& cfg,int count,bool window,bool enabled,int first,int last,
                      uint16_t* out,size_t capacity,unsigned& vertices){
    vertices=0;
    if(count<0||count>128||!out||first<0||last>192||first>last)return false;
    if(first==last||(window&&!enabled))return true;
    for(int i=0;i<count;++i){
        const auto& s=cfg.uOAM[i];
        if((s.OBJMode==2)!=window)continue;
        const int x=s.Position[0],y=s.Position[1],w=s.BoundSize[0],h=s.BoundSize[1];
        if(x< -256||x>255||y< -128||y>127||w<=0||w>128||h<=0||h>128)return false;
        const int positions[]{y,y&255};
        for(unsigned j=0;j<2;++j){
            const int pos=positions[j];
            if((j&&pos==positions[0])||pos+h<=first||pos>=last)continue;
            if(capacity<30)return false;
            const uint16_t x0=uint16_t(x),x1=uint16_t(x+w),y0=uint16_t(pos),
                           y1=uint16_t(pos+h),n=uint16_t(i);
            const uint16_t quad[]{x0,y1,0,1,n,x1,y0,1,0,n,x1,y1,1,1,n,
                                  x0,y1,0,1,n,x0,y0,0,0,n,x1,y0,1,0,n};
            for(auto v:quad)*out++=v;
            capacity-=30;vertices+=6;
        }
    }
    return true;
}
int main(){
    unsigned batches=0;
    for(unsigned mask=0;mask<16;++mask)
    for(unsigned captures=0;captures<16;++captures)
    for(unsigned invalid=0;invalid<5;++invalid)
    for(unsigned fault=0;fault<4;++fault){
        Owner owner;DsLayerConfig config;TextureUploadArena upload;DescriptorArena descriptors;
        std::array<int,4> selection{{2,3,4,5}};
        std::vector<unsigned> expected;
        bool bad=false;
        for(unsigned i=0;i<4;++i){
            if(captures&(1u<<i))config.uBGConfig[i].Type=7;
            if(invalid==i)selection[i]=-1;
            if((mask&(1u<<i))&&!(captures&(1u<<i))){
                expected.push_back(i);bad|=invalid==i;
            }
        }
        if(fault==1)descriptors.reject=true;
        if(fault==2)owner.budget_=0;
        if(fault==3&&!expected.empty())owner.raster_.reject=int(expected.back());
        const auto r=owner.recordBackgrounds(1,config,mask,selection,1,1,upload,descriptors,0);
        const bool draws=!expected.empty();
        const bool success=!bad&&(!draws||fault==0);
        assert((r==VK_SUCCESS)==success);
        const bool admitted=!bad&&draws&&fault!=2;
        assert(descriptors.allocations==unsigned(admitted));
        assert(owner.uniforms==unsigned(admitted&&fault!=1));
        assert(descriptors.images==2u*unsigned(admitted&&fault!=1));
        assert(descriptors.batches==unsigned(admitted&&fault!=1));
        assert(owner.prepares==unsigned(admitted&&fault!=1));
        if(!bad&&draws&&(fault==0||fault==3))assert(owner.raster_.order==expected);
        else assert(owner.raster_.order.empty());
        for(unsigned i=0;i<4;++i){
            const bool drawn=std::find(expected.begin(),expected.end(),i)!=expected.end();
            const bool committed=drawn&&!bad&&(fault==0||(fault==3&&i!=expected.back()));
            assert(owner.selected_[i]==(committed?selection[i]:-1));
        }
        assert(owner.failed_==(!bad&&draws&&fault==3));
        ++batches;
    }
    // Duplicate targets and malformed admission must be rejected before
    // allocations, descriptor writes, selection changes or command emission.
    unsigned admissionCases=0;
    for(unsigned fault=0;fault<7;++fault){
        Owner owner;DsLayerConfig config;TextureUploadArena upload;DescriptorArena descriptors;
        std::array<int,4> selection{{2,3,4,5}};
        unsigned mask=15,vram=1,palette=1;
        switch(fault){
        case 0:selection[3]=selection[0];break;
        case 1:config.uBGConfig[3].Size[0]=128;break;
        case 2:selection[3]=22;break;
        case 3:mask|=16;break;
        case 4:vram=0;break;
        case 5:palette=0;break;
        case 6:upload.active=false;break;
        }
        assert(owner.recordBackgrounds(1,config,mask,selection,vram,palette,upload,descriptors,0)
               ==VK_ERROR_INITIALIZATION_FAILED);
        assert(!owner.allocationBytes()&&!descriptors.allocations&&!owner.uniforms&&
               !owner.images&&!owner.prepares&&owner.raster_.order.empty());
        for(int selected:owner.selected_)assert(selected==-1);
        ++admissionCases;
    }
    // Even a fully cached background set must not record after loss.
    for(bool cached:{false,true}){
        Owner owner;DsLayerConfig config;TextureUploadArena upload;DescriptorArena descriptors;
        VulkanQueueHealth health;owner.health_=&health;
        const std::array<int,4> selection{{2,3,4,5}};
        if(cached)assert(owner.recordBackgrounds(1,config,15,selection,1,1,upload,descriptors,0)==VK_SUCCESS);
        const auto calls=descriptors.allocations;const auto bytes=owner.allocationBytes();
        const auto order=owner.raster_.order;const auto selected=owner.selected_;
        health.observe(VK_ERROR_DEVICE_LOST);
        assert(owner.recordBackgrounds(1,config,15,selection,1,1,upload,descriptors,0)==VK_ERROR_DEVICE_LOST);
        assert(descriptors.allocations==calls&&owner.allocationBytes()==bytes&&owner.raster_.order==order&&owner.selected_==selected);
        ++admissionCases;
    }
    std::printf("PASS %u background admission controls\n",admissionCases);
    struct Sprite {int Position[2],BoundSize[2];unsigned OBJMode;};
    struct Config {Sprite uOAM[128];} cfg{};
    std::array<uint16_t,maxSpriteVertices*5> normal{},windows{},refN{},refW{};
    unsigned sprites=0;
    for(unsigned pattern=0;pattern<128;++pattern){
        for(unsigned i=0;i<128;++i){
            auto& s=cfg.uOAM[i];
            s.Position[0]=int((i*37+pattern)&511u)-256;
            s.Position[1]=int((i*13+pattern*17)&255u)-128;
            s.BoundSize[0]=8<<(i%5);s.BoundSize[1]=8<<((i+pattern)%5);
            s.OBJMode=(i+pattern)%4;
        }
        for(unsigned first=0;first<192;first+=7)
        for(unsigned end: {first,first+1,std::min(first+31,192u),192u})
        for(bool window:{false,true}){
            unsigned n=0,w=0,rn=0,rw=0;
            assert(referenceSprites(cfg,128,false,window,int(first),int(end),refN.data(),refN.size(),rn));
            assert(referenceSprites(cfg,128,true,window,int(first),int(end),refW.data(),refW.size(),rw));
            assert(packSprites(cfg,128,false,window,int(first),int(end),normal.data(),normal.size(),n));
            assert(n==rn&&std::equal(normal.begin(),normal.begin()+n*5,refN.begin()));
            assert(packSprites(cfg,128,true,window,int(first),int(end),windows.data(),windows.size(),w));
            assert(w==rw&&std::equal(windows.begin(),windows.begin()+w*5,refW.begin()));
            assert(packSpriteLists(cfg,128,window,int(first),int(end),normal.data(),normal.size(),n,
                windows.data(),windows.size(),w));
            assert(n==rn&&w==rw);
            assert(std::equal(normal.begin(),normal.begin()+n*5,refN.begin()));
            assert(std::equal(windows.begin(),windows.begin()+w*5,refW.begin()));
            if(n)assert(!packSpriteLists(cfg,128,window,int(first),int(end),normal.data(),n*5-1,n,
                windows.data(),windows.size(),w));
            ++sprites;
        }
    }
    std::printf("PASS %u background batch/fault cases, %u sprite list equivalence cases\n",batches,sprites);
}
