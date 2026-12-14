// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <cassert>
#include <cstdio>
#include <memory>
#include <new>
#include <array>
#include <initializer_list>
using VkDeviceSize=uint64_t;
using VkDevice=unsigned;using VkPhysicalDevice=unsigned;using VkFormat=unsigned;
using VkRenderPass=unsigned;using VkPipelineCache=unsigned;using VkPipeline=unsigned;
enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,
    VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,VK_ERROR_FORMAT_NOT_SUPPORTED=-11};
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
constexpr unsigned VK_FORMAT_UNDEFINED=0,VK_FORMAT_R8G8B8A8_UNORM=1,VK_FORMAT_D16_UNORM=2,
    VK_FORMAT_R8_UINT=3,VK_FORMAT_R8_SINT=4,VK_FORMAT_R5G5B5A1_UNORM_PACK16=5,
    VK_FORMAT_A1R5G5B5_UNORM_PACK16=6,VK_FORMAT_R16G16B16A16_UNORM=7,
    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT=1,VK_IMAGE_USAGE_SAMPLED_BIT=2,VK_IMAGE_USAGE_TRANSFER_SRC_BIT=4,
    VK_IMAGE_USAGE_TRANSFER_DST_BIT=8,VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT=16,
    VK_IMAGE_ASPECT_COLOR_BIT=1,VK_IMAGE_ASPECT_DEPTH_BIT=2,VK_ATTACHMENT_LOAD_OP_DONT_CARE=1,
    VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL=2,VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER=1,
    VK_SAMPLER_ADDRESS_MODE_REPEAT=2,VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE=3;
struct VkExtent2D{unsigned width,height;};
struct VkPhysicalDeviceProperties{struct{unsigned minUniformBufferOffsetAlignment=16;}limits;};
struct RasterSpec{unsigned colorCount=2,stride=8;struct{unsigned size=0;}push;};
struct RasterState{};struct DsDrawPacket{};
RasterState sceneState(const DsDrawPacket&){return {};}
struct TargetAttachment{unsigned view=0,format=0,load=0,initial=0,final=0;};
struct Driver {
    VulkanQueueHealth* health=nullptr;
    unsigned calls=0,lose=0,fail=0,live=0;
    VkResult failure=VK_ERROR_OUT_OF_HOST_MEMORY;
    unsigned unsupported=0;
    VkResult step(unsigned* handle=nullptr,bool reject=false){
        assert(!health||!health->lost());++calls;
        if(health&&calls==lose)health->observe(VK_ERROR_DEVICE_LOST);
        auto r=calls==fail?failure:reject?VK_ERROR_FORMAT_NOT_SUPPORTED:VK_SUCCESS;
        if(handle&&r==VK_SUCCESS){assert(!*handle);*handle=1;++live;}
        return r;
    }
    void drop(unsigned& handle){if(handle){assert(live);--live;handle=0;}}
} d;
void vkGetPhysicalDeviceProperties(unsigned,VkPhysicalDeviceProperties* props){(void)d.step();*props={};}
VkResult create(unsigned& handle,VulkanQueueHealth* health,bool reject=false){
    assert(health==d.health);
    auto op=[&]{return d.step(&handle,reject);};
    auto r=health?health->run(op):op();
    if(r!=VK_SUCCESS)d.drop(handle);
    return r;
}
struct Image {
    unsigned handle=0;
    VkResult initialize(unsigned,unsigned,unsigned,VkExtent2D,unsigned,unsigned,unsigned,bool,unsigned,
                        uint64_t,uint64_t*,VulkanQueueHealth* health){return create(handle,health);}
    VkResult layerView(unsigned,unsigned,unsigned& view){assert(handle);return d.step(&view);}
    unsigned view()const{return handle;}
    void reset(){d.drop(handle);}
};
struct Target {
    unsigned handle=0;
    VkResult initialize(unsigned,VkExtent2D,const TargetAttachment* a,unsigned count,const TargetAttachment* depth,
                        VulkanQueueHealth* health){assert(a&&count&&a[0].view&&(!depth||depth->view));return create(handle,health);}
    void reset(){d.drop(handle);}
};
struct Layers {
    VulkanQueueHealth* health_=nullptr;
    unsigned device_=0,layers_=0;Image image_,depth_;Target mrt_;
    std::array<Target,16> targets_{};std::array<unsigned,16> views_{};
#include "layers.inc"
    unsigned pass()const{return targets_[0].handle;}
    unsigned displayPass()const{return mrt_.handle;}
    void reset(){mrt_.reset();depth_.reset();for(auto& t:targets_)t.reset();for(auto& v:views_)d.drop(v);image_.reset();device_=layers_=0;}
};
struct RasterProgram {
    unsigned handle=0;
    VkResult initialize(unsigned,const RasterSpec&,VulkanQueueHealth* health){return create(handle,health);}
    VkResult createPipeline(unsigned,unsigned,const RasterState&,unsigned,unsigned& out,VulkanQueueHealth* health)const{
        assert(handle);return create(out,health);
    }
    void reset(){d.drop(handle);}
};
struct Draw {
    unsigned device_=0,count_=0;RasterProgram program_;std::array<unsigned,3> pipelines_{};
#include "draw.inc"
    void reset(){for(auto& p:pipelines_)d.drop(p);program_.reset();device_=count_=0;}
};
struct CaptureRaster {
    unsigned handle=0;
    VkResult initialize(unsigned,unsigned,unsigned a,unsigned b,const RasterSpec&,const RasterSpec&,VulkanQueueHealth* health){
        assert(a&&b);return create(handle,health);
    }
    void reset(){d.drop(handle);}
};
struct Capture {
    VulkanQueueHealth* health_=nullptr;
    unsigned device_=0,scale_=0,uniformAlignment_=1,border_=0,repeat_=0,edge_=0;
    Layers small_,large_,scratch_,sync_;CaptureRaster raster_;
#include "capture.inc"
    uint64_t allocationBytes()const{return 1024;}
    VkResult makeSampler(unsigned,unsigned& s){return d.step(&s);}
    void reset(){raster_.reset();sync_.reset();scratch_.reset();large_.reset();small_.reset();
        d.drop(border_);d.drop(repeat_);d.drop(edge_);device_=scale_=0;}
};
struct Display {
    VulkanQueueHealth* health_=nullptr;
    unsigned device_=0,scale_=0,alignment_=1,pipeline_=0;Layers target_;RasterProgram program_;
#include "display.inc"
    void reset(){d.drop(pipeline_);program_.reset();target_.reset();device_=scale_=0;}
};
struct InputTexture {
    unsigned handle=0;
    VkResult initialize(unsigned,unsigned,unsigned format,VkExtent2D,unsigned,unsigned,VulkanQueueHealth* health){
        return create(handle,health,format>=5&&format<5+d.unsupported);
    }
    void reset(){d.drop(handle);}
};
struct Inputs {
    unsigned device_=0,bgHeight_=0,objHeight_=0,paletteFormat_=0,paletteBytes_=0;
    InputTexture bg_,obj_,mosaic_,bgPal_,objPal_;std::unique_ptr<uint16_t[]> paletteScratch_;
#include "inputs.inc"
    void reset(){bg_.reset();obj_.reset();mosaic_.reset();bgPal_.reset();objPal_.reset();paletteScratch_.reset();device_=0;}
};
struct Aux {
    unsigned format_=0,bytes_=0;InputTexture image_;std::unique_ptr<uint16_t[]> scratch_;
#include "aux.inc"
    void reset(){image_.reset();scratch_.reset();format_=bytes_=0;}
};
struct PipelineCache {
    unsigned handle=0;bool loseOnHit=false;
    template<class Create> bool get(const DsDrawPacket&,unsigned,VkPipeline& out,Create create){
        if(!handle&&!create(handle))return false;
        out=handle;
        if(loseOnHit)d.health->observe(VK_ERROR_DEVICE_LOST);
        return true;
    }
};
struct Scene {
    VulkanQueueHealth* health_=nullptr;unsigned pass_=1,cache_=1;PipelineCache pipelines_;
#include "pipeline.inc"
};
int main(){
    unsigned cases=0;
    const RasterSpec spec{};const RasterState states[3]{};
    // Each owner type has a different number of nested creation stages.
    // Exercise every possible first failure and simultaneous shared loss.
    const unsigned totals[]{33,7,6,4,53,9,5,1};
    for(unsigned mode=0;mode<8;++mode)for(unsigned loss=0;loss<=totals[mode]+1;++loss)
      for(unsigned fail=0;fail<=totals[mode]+1;++fail)
      for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST}){
        // Properties queries have no VkResult; exclude direct failure at that stage.
        if((mode==4||mode==5)&&fail==1)continue;
        d={};VulkanQueueHealth health;d.health=&health;d.lose=loss;d.fail=fail;d.failure=failure;
        Layers layers;Draw draw;Capture capture;Display display;Inputs inputs;Aux aux;
        VkResult actual=VK_SUCCESS;
        switch(mode){
        case 0:actual=layers.initialize(1,2,{16,16},16,true,&health);break;
        case 1:actual=layers.initializeSprite(1,2,{16,16},&health);break;
        case 2:actual=layers.initializeDisplay(1,2,{16,16},&health);break;
        case 3:actual=draw.initialize(2,1,1,spec,states,3,&health);break;
        case 4:actual=capture.initialize(1,2,1,1,spec,spec,UINT64_MAX,&health);break;
        case 5:actual=display.initialize(1,2,1,1,spec,&health);break;
        case 6:actual=inputs.initialize(1,2,0,&health);break;
        case 7:actual=aux.initialize(1,2,&health);break;
        }
        const unsigned total=totals[mode];
        const unsigned l=loss&&loss<=total?loss:total+1,f=fail&&fail<=total?fail:total+1;
        const auto expected=l<=total&&l<=f?VK_ERROR_DEVICE_LOST:f<=total?failure:VK_SUCCESS;
        const unsigned stop=l<f?l:f;
        assert(actual==expected&&health.lost()==(expected==VK_ERROR_DEVICE_LOST));
        assert(d.calls==(stop<=total?stop:total));
        if(expected!=VK_SUCCESS)assert(!d.live);
        layers.reset();draw.reset();capture.reset();display.reset();inputs.reset();aux.reset();assert(!d.live);++cases;
      }
    // A format rejection may try another representation, but shared loss
    // is terminal even when the rejected format would normally fall back.
    for(unsigned unsupported=0;unsupported<=3;++unsupported)for(unsigned loss=0;loss<=8;++loss){
        d={};VulkanQueueHealth health;d.health=&health;d.unsupported=unsupported;d.lose=loss;
        Inputs in;const unsigned total=3+unsupported+(unsupported<3?2:0);
        const auto expected=loss&&loss<=total?VK_ERROR_DEVICE_LOST:unsupported==3?VK_ERROR_FORMAT_NOT_SUPPORTED:VK_SUCCESS;
        assert(in.initialize(1,2,1,&health)==expected);
        assert(d.calls==(loss&&loss<=total?loss:total));in.reset();assert(!d.live);++cases;
    }
    // Cache hits cannot bypass device loss, including a loss discovered
    // during the lookup. The accepted cached handle stays owned for reset.
    for(bool cached:{false,true})for(bool lost:{false,true})for(bool during:{false,true}){
        d={};VulkanQueueHealth health;d.health=&health;Scene scene;scene.health_=&health;
        RasterProgram program;assert(program.initialize(2,spec,&health)==VK_SUCCESS);
        if(cached){VkPipeline first=0;assert(scene.getPipeline(program,{},0,first)==VK_SUCCESS&&first);}
        const unsigned before=d.calls;scene.pipelines_.loseOnHit=during;
        if(lost)health.observe(VK_ERROR_DEVICE_LOST);
        VkPipeline result=0;
        assert(scene.getPipeline(program,{},0,result)==(lost||during?VK_ERROR_DEVICE_LOST:VK_SUCCESS));
        assert(d.calls==before+unsigned(!lost&&!cached));
        d.drop(scene.pipelines_.handle);program.reset();assert(!d.live);++cases;
    }
    std::printf("PASS %u nested renderer allocation, format fallback and cached pipeline cases\n",cases);
}
