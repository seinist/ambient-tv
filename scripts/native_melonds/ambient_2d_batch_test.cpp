// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_sprites.h"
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
constexpr VkResult VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2;
struct VkExtent2D {unsigned width,height;};
struct DsLayerConfig {
    struct Background {unsigned Type=0,Size[2]{256,256};} uBGConfig[4];
};
struct TextureUploadArena {
    bool active=true;
    bool recording()const{return active;}
    unsigned buffer()const{return 1;}
};
struct DescriptorArena {
    unsigned allocations=0;
    bool reject=false;
    VkResult allocate(unsigned,VkDescriptorSet& set){
        ++allocations;if(reject)return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        set=1;return VK_SUCCESS;
    }
};
struct Image {unsigned handle=0;unsigned image()const{return handle;}};
struct Target {
    Image value;
    bool open=false;
    VkDeviceSize bytes=0;
    const Image& image()const{return value;}
    VkResult initialize(unsigned,unsigned,VkExtent2D extent,unsigned,bool){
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
    VkDeviceSize budget_=64ull*1024*1024;
    std::array<Target,22> backgrounds_{};
    std::array<int,4> selected_{{-1,-1,-1,-1}};
    Raster raster_;
    VkDeviceSize allocationBytes()const{
        VkDeviceSize n=0;for(const auto& t:backgrounds_)n+=t.bytes;return n;
    }
    VkResult writeUniform(unsigned,unsigned,unsigned,const DsLayerConfig&,TextureUploadArena&,DescriptorArena&){
        ++uniforms;return VK_SUCCESS;
    }
    bool writeImage(unsigned,unsigned,unsigned,unsigned,unsigned,DescriptorArena&){++images;return true;}
    bool prepare(unsigned){++prepares;return true;}
    VkResult fail(VkResult r){failed_=true;return r;}
#include "ambient_background_batch_hook.inc"
#include "ambient_background_extent_hook.inc"
};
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
        assert(owner.images==2u*unsigned(admitted&&fault!=1));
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
            assert(packSprites(cfg,128,false,window,int(first),int(end),refN.data(),refN.size(),rn));
            assert(packSprites(cfg,128,true,window,int(first),int(end),refW.data(),refW.size(),rw));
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
