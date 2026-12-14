// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <array>
#include <cassert>
#include <cmath>
#include <cstdio>
#include <initializer_list>
#include <cstddef>

enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,
    VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,VK_ERROR_FORMAT_NOT_SUPPORTED=-11};
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
using VkDevice=unsigned;using VkPhysicalDevice=unsigned;using VkRenderPass=unsigned;
using VkPipeline=unsigned;using VkImageView=unsigned;using VkDescriptorSet=unsigned;using VkDeviceSize=uint64_t;
constexpr unsigned VK_NULL_HANDLE=0,VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO=1,
    VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO=2,VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO=3,
    VK_FILTER_LINEAR=1,VK_FILTER_NEAREST=0,VK_SAMPLER_MIPMAP_MODE_NEAREST=0,
    VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE=1,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL=1;
struct Evidence {
    VulkanQueueHealth* health=nullptr;
    unsigned calls=0,lose=99,fail=99,live=0,pipelinesDestroyed=0;
    VkResult failure=VK_ERROR_OUT_OF_HOST_MEMORY;
    bool partial=false,nullPipeline=false,d24=true,d32=true;
    VkResult step(){assert(!health||!health->lost());const auto i=calls++;
        if(i==lose&&health)health->observe(VK_ERROR_DEVICE_LOST);
        return i==fail?failure:VK_SUCCESS;}
} e;
VkResult make(unsigned* out){const auto r=e.step();if(r==VK_SUCCESS){*out=1;++e.live;}return r;}
void destroy(unsigned& h){if(h){assert(e.live);--e.live;h=0;}}
template<class H,class F> VkResult acquireHandle(H& h,F&& f){H next{};const auto r=f(&next);if(r==VK_SUCCESS)h=next;return r;}
struct ShaderWords {const unsigned* data;size_t bytes;};
struct Push {unsigned size=0,stageFlags=0;};
struct RasterSpec {ShaderWords vertex,fragment;unsigned attributeCount,stride,colorCount,bindingCount;const unsigned* attributes;const unsigned* bindings;Push push;};
namespace wrapper_generated {constexpr unsigned data=1;constexpr RasterSpec wrapper_screen{{&data,4},{&data,4},1,20,1,1,&data,&data,{}};}
struct VkDescriptorSetLayoutCreateInfo {unsigned sType,bindingCount;const unsigned* pBindings;};
struct VkPipelineLayoutCreateInfo {unsigned sType,setLayoutCount;const unsigned* pSetLayouts;unsigned pushConstantRangeCount;const Push* pPushConstantRanges;};
VkResult vkCreateDescriptorSetLayout(unsigned,const VkDescriptorSetLayoutCreateInfo*,void*,unsigned* out){return make(out);}
VkResult vkCreatePipelineLayout(unsigned,const VkPipelineLayoutCreateInfo*,void*,unsigned* out){return make(out);}
VkResult vkCreateGraphicsPipelines(unsigned,unsigned,unsigned,const unsigned*,void*,unsigned* out){
    const auto r=e.step();if(!e.nullPipeline&&(r==VK_SUCCESS||e.partial)){*out=1;++e.live;}return r;
}
void vkDestroyPipeline(unsigned,unsigned h,void*){destroy(h);++e.pipelinesDestroyed;}
struct VkPhysicalDeviceProperties {struct {uint64_t minUniformBufferOffsetAlignment;} limits;};
void vkGetPhysicalDeviceProperties(unsigned,VkPhysicalDeviceProperties* out){(void)e.step();out->limits.minUniformBufferOffsetAlignment=64;}
struct VkSamplerCreateInfo {unsigned sType,magFilter,minFilter,mipmapMode,addressModeU,addressModeV,addressModeW;};
VkResult vkCreateSampler(unsigned,const VkSamplerCreateInfo*,void*,unsigned* out){return make(out);}
struct RasterState {};
struct VkExtent2D {unsigned width,height;};
struct VkRect2D {struct {int x,y;} offset;VkExtent2D extent;};
struct VkViewport {float x,y,width,height,minDepth,maxDepth;};
struct VkDescriptorImageInfo {unsigned sampler,imageView,imageLayout;};
struct VkDescriptorBufferInfo {unsigned buffer;VkDeviceSize offset,range;};
struct VkClearColorValue {float float32[4];};
struct ScreenVertex {float x,y,u,v,layer;};
struct ScreenUniform {float width,height;unsigned scale,filter;};
struct RasterProgram {
    VkDevice device_=0;const RasterSpec* spec_=nullptr;
    VulkanQueueHealth* health_=nullptr;
    unsigned descriptors_=0,layout_=0,vertex_=0,fragment_=0;
    void reset(){destroy(fragment_);destroy(vertex_);destroy(layout_);destroy(descriptors_);device_=0;spec_=nullptr;health_=nullptr;}
    VkResult fail(VkResult r){reset();return r;}
    VkResult makeShader(ShaderWords,unsigned& out){return make(&out);}
#include "ambient_raster_init_hook.inc"
    VkResult createPipeline(unsigned,unsigned,const RasterState&,unsigned cache,unsigned& output,VulkanQueueHealth* health){
        unsigned info=0;
#include "ambient_raster_pipeline_tail.inc"
    bool record(unsigned,unsigned,unsigned,unsigned,VkDeviceSize,unsigned,VkDeviceSize,unsigned,const VkViewport&,const VkRect2D&,const void*,unsigned){return e.step()==VK_SUCCESS;}
};
struct Upload {
    VkResult append(const void*,size_t,VkDeviceSize&){return e.step();}
    VkResult appendAligned(const void*,size_t,VkDeviceSize,VkDeviceSize&){return e.step();}
    unsigned buffer(){return 1;}
};
struct Descriptors {
    VkResult allocate(const RasterProgram&,unsigned& set){set=1;return e.step();}
    struct Binding {unsigned binding;VkDescriptorBufferInfo buffer{};const VkDescriptorImageInfo* images=nullptr;unsigned count=0;};
    bool writeBatch(const RasterProgram&,unsigned,std::initializer_list<Binding> bindings){
        assert(bindings.size()==2);return e.step()==VK_SUCCESS;
    }
};
struct Frame {Upload u;Descriptors d;Upload& uploads(){return u;}Descriptors& descriptors(){return d;}unsigned command(){return 1;}};
struct Ring {
    Frame f;bool inside=false;unsigned ends=0;
    VkExtent2D outputExtent(){return {256,384};}Frame* frame(){return &f;}
    VkResult recordingStatus(){return VK_SUCCESS;}
    bool beginOutput(const VkClearColorValue&){assert(!inside);inside=e.step()==VK_SUCCESS;return inside;}
    bool endOutput(){assert(inside);++ends;const bool ok=e.step()==VK_SUCCESS;if(ok)inside=false;return ok;}
};
struct Presentation {
    unsigned device_=0,pipeline_=0;VkDeviceSize alignment_=1;RasterProgram program_;std::array<unsigned,2> samplers_{};
    void reset(){for(auto& s:samplers_)destroy(s);destroy(pipeline_);program_.reset();device_=0;alignment_=1;}
#include "ambient_presentation_hook.inc"
};
using VkPipelineCache=unsigned;using VkFormat=unsigned;
constexpr unsigned VK_FORMAT_R8G8B8A8_UNORM=1,VK_FORMAT_R8G8B8A8_UINT=2,VK_FORMAT_R32_UINT=3,
    VK_FORMAT_D24_UNORM_S8_UINT=4,VK_FORMAT_D32_SFLOAT_S8_UINT=5,
    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT=1,VK_IMAGE_USAGE_SAMPLED_BIT=2,VK_IMAGE_USAGE_TRANSFER_SRC_BIT=4,
    VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT=8,VK_IMAGE_ASPECT_COLOR_BIT=1,VK_IMAGE_ASPECT_DEPTH_BIT=2,
    VK_IMAGE_ASPECT_STENCIL_BIT=4,VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT=1,VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT=2,
    VK_ATTACHMENT_LOAD_OP_CLEAR=1,VK_ATTACHMENT_STORE_OP_STORE=1,VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL=2;
struct VkFormatProperties {unsigned optimalTilingFeatures;};
void vkGetPhysicalDeviceFormatProperties(unsigned,VkFormat format,VkFormatProperties* out){
    (void)e.step();out->optimalTilingFeatures=(format==VK_FORMAT_D24_UNORM_S8_UINT?e.d24:e.d32)?3:0;
}
struct TargetAttachment {unsigned view=0,format=0,load=0,stencilLoad=0,stencilStore=0,initial=0,final=0;};
struct Resource {
    unsigned handle=0;
    VkResult create(VulkanQueueHealth* health){return health?health->run([&]{return make(&handle);}):make(&handle);}
    void reset(){destroy(handle);}
};
struct RasterImage:Resource {
    VkResult initialize(unsigned,unsigned,VkFormat,VkExtent2D,unsigned,unsigned,unsigned,bool,unsigned,uint64_t,uint64_t*,VulkanQueueHealth* health){return create(health);}
    VkResult layerView(unsigned,unsigned,unsigned& out){return make(&out);}
    unsigned view() const{return handle;}
};
struct RasterTarget:Resource {
    VkResult initialize(unsigned,VkExtent2D,const TargetAttachment*,unsigned,const TargetAttachment*,VulkanQueueHealth* health){return create(health);}
    unsigned pass() const{return handle;}
};
struct SceneRaster {
    unsigned device_=0,pass_=0,cache_=0;VulkanQueueHealth* health_=nullptr;
    RasterProgram clear_,z_,w_,bitmap_;
    void reset(){clear_.reset();z_.reset();w_.reset();bitmap_.reset();device_=pass_=cache_=0;health_=nullptr;}
#include "ambient_scene_init_hook.inc"
};
struct SceneFinalPass {
    unsigned device_=0,colorView_=0;VulkanQueueHealth* health_=nullptr;
    VkExtent2D extent_{};RasterTarget target_;RasterProgram edge_,fog_;std::array<unsigned,3> pipelines_{};
    static RasterState edgeState(){return {};}
    static RasterState fogState(bool){return {};}
    void reset(){for(auto& p:pipelines_)destroy(p);edge_.reset();fog_.reset();target_.reset();device_=colorView_=0;health_=nullptr;}
#include "ambient_scene_final_init_hook.inc"
};
struct Scene3DTarget {
    unsigned device_=0,depthView_=0;VkFormat depthFormat_=0;VkExtent2D extent_{};
    VulkanQueueHealth* health_=nullptr;RasterImage color_,attr_,depth_;RasterTarget target_;SceneRaster scene_;SceneFinalPass final_;
    void reset(){final_.reset();scene_.reset();target_.reset();destroy(depthView_);depth_.reset();attr_.reset();color_.reset();device_=depthFormat_=0;health_=nullptr;}
#include "ambient_3d_target_init_hook.inc"
};
namespace generated {
constexpr RasterSpec spec(unsigned stride,unsigned colors,unsigned push){
    return {{&wrapper_generated::data,4},{&wrapper_generated::data,4},1,stride,colors,1,
        &wrapper_generated::data,&wrapper_generated::data,{push,push?1u:0u}};
}
constexpr auto clear=spec(8,2,40),clear_bitmap=spec(8,2,12),zbuffer=spec(28,2,4),wbuffer=zbuffer,edge=spec(8,1,0),fog=edge;
}
struct TexturePool:Resource {
    VkResult result=VK_SUCCESS;
    bool initialize(unsigned,unsigned){result=create(nullptr);return result==VK_SUCCESS;}
    VkResult status() const{return result;}
};
struct DsInputTexture:Resource {
    VkResult initialize(unsigned,unsigned,VkFormat,VkExtent2D,unsigned,unsigned,VulkanQueueHealth* health){return create(health);}
};
struct RendererBase {virtual ~RendererBase()=default;virtual bool Init()=0;};
struct Child3D:RendererBase {
    unsigned physical_=1,device_=2,cacheHandle_=3,scale_=1;
    bool initialized_=false;VkResult status_=VK_SUCCESS;VkDeviceSize uniformAlignment_=1;
    std::shared_ptr<VulkanQueueHealth> health_=std::make_shared<VulkanQueueHealth>();
    Scene3DTarget target_;TexturePool textures_;DsInputTexture bitmapColor_,bitmapDepth_;std::array<unsigned,16> samplers_{};
    VkResult status() const{return health_&&health_->lost()?VK_ERROR_DEVICE_LOST:status_;}
    static unsigned wrap(unsigned,unsigned){return VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;}
    void release(){for(auto& s:samplers_)destroy(s);bitmapColor_.reset();bitmapDepth_.reset();target_.reset();textures_.reset();initialized_=false;}
#include "ambient_3d_renderer_init_hook.inc"
};
int main(){
    unsigned init=0,record=0,pipeline=0;
    // Query, four shader/layout allocations, pipeline, two samplers.
    for(bool shared:{false,true})for(unsigned loss=0;loss<9;++loss)for(unsigned failed=0;failed<9;++failed)
      for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST}){
        VulkanQueueHealth health;e={};e.health=shared?&health:nullptr;e.lose=loss;e.fail=failed;e.failure=failure;
        Presentation p;const auto stopLoss=shared?loss:99u;const auto stopFail=failed?failed:99u;
        const auto stop=stopLoss<stopFail?stopLoss:stopFail;const bool ok=stop>=8;
        const auto expected=ok?VK_SUCCESS:stopLoss<=stopFail?VK_ERROR_DEVICE_LOST:failure;
        assert(p.initialize(1,2,3,e.health)==expected&&e.calls==(ok?8u:stop+1));
        assert(bool(p.device_)==ok);if(ok)assert(e.live==7);else assert(!e.live);
        p.reset();assert(!e.live);++init;
      }
    for(bool shared:{false,true})for(bool lostBefore:{false,true})for(bool lose:{false,true})
      for(bool partial:{false,true})for(bool nullPipeline:{false,true})
      for(auto result:{VK_SUCCESS,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST}){
        VulkanQueueHealth health;e={};e.health=shared?&health:nullptr;e.partial=partial;e.nullPipeline=nullPipeline;
        e.lose=lose?0:99;e.fail=result==VK_SUCCESS?99:0;e.failure=result;
        if(lostBefore)health.observe(VK_ERROR_DEVICE_LOST);
        RasterProgram p;p.device_=1;unsigned output=0;
        const bool called=!shared||!lostBefore;
        const bool handle=called&&!nullPipeline&&(result==VK_SUCCESS||partial);
        const auto expected=shared&&(lostBefore||lose)?VK_ERROR_DEVICE_LOST:result!=VK_SUCCESS?result:handle?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
        // No driver call after a terminal shared loss.
        assert(p.createPipeline(1,0,{},0,output,e.health)==expected&&e.calls==unsigned(called));
        assert(bool(output)==(expected==VK_SUCCESS));
        assert(e.pipelinesDestroyed==unsigned(handle&&expected!=VK_SUCCESS));destroy(output);assert(!e.live);++pipeline;
      }
    for(bool shared:{false,true})for(unsigned loss=0;loss<9;++loss)for(unsigned failed=0;failed<9;++failed)
      for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST}){
        VulkanQueueHealth health;e={};e.health=shared?&health:nullptr;e.lose=loss;e.fail=failed;e.failure=failure;
        Presentation p;p.device_=1;p.pipeline_=1;p.samplers_={1,1};Ring ring;
        ScreenVertex v[3]{};ScreenUniform config{256,384,1,0};
        VkResult expected=VK_SUCCESS;unsigned calls=0,ends=0;
        for(unsigned i=0;i<7;++i){
            ++calls;if(i==6)++ends;
            if(shared&&loss==i){expected=VK_ERROR_DEVICE_LOST;break;}
            if(failed==i){expected=i<3?failure:VK_ERROR_INITIALIZATION_FAILED;
                if(i==5){++calls;++ends;if(shared&&loss==6)expected=VK_ERROR_DEVICE_LOST;}
                break;}
        }
        assert(p.record(ring,1,v,3,config,e.health)==expected&&e.calls==calls&&ring.ends==ends);++record;
      }
    unsigned scene=0;
    // Entire 3D hierarchy: shader layout/module ownership, depth fallback,
    // final pipelines, bitmap uploads and all sixteen sampler allocations.
    for(bool d24:{false,true})for(unsigned loss=0;loss<56;++loss)for(unsigned failed=0;failed<56;++failed)
      for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST}){
        e={};Child3D c;e.health=c.health_.get();e.d24=d24;e.lose=loss;e.fail=failed;e.failure=failure;
        const unsigned total=d24?54:55;
        const bool voidFailure=failed==0||failed==4||(!d24&&failed==5);
        const unsigned stopFail=voidFailure?99u:failed;
        const unsigned stop=loss<stopFail?loss:stopFail;
        const bool ok=stop>=total;
        const auto expected=ok?VK_SUCCESS:loss<=stopFail?VK_ERROR_DEVICE_LOST:failure;
        assert(c.Init()==ok&&c.status()==expected&&c.initialized_==ok);
        assert(e.calls==(ok?total:stop+1));
        if(ok)assert(c.target_.depthFormat_==(d24?VK_FORMAT_D24_UNORM_S8_UINT:VK_FORMAT_D32_SFLOAT_S8_UINT)&&e.live);
        else assert(!e.live);
        c.release();assert(!e.live);++scene;
      }
    for(bool shared:{false,true})for(bool d24:{false,true})for(bool d32:{false,true}){
        e={};Child3D c;if(!shared)c.health_.reset();e.health=c.health_.get();e.d24=d24;e.d32=d32;
        const bool ok=d24||d32;
        assert(c.Init()==ok&&c.status()==(ok?VK_SUCCESS:VK_ERROR_FORMAT_NOT_SUPPORTED));
        assert(e.calls==(ok?(d24?54u:55u):6u));
        if(!ok)assert(!e.live);
        c.release();assert(!e.live);++scene;
      }
    std::printf("PASS %u complete 3D renderer, scene and final-pass initialization cases\n",scene);
    std::printf("PASS %u shader/presentation initialization, %u pipeline ownership, %u presentation recording cases\n",init,pipeline,record);
}
