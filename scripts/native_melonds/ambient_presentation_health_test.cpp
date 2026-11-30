// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <array>
#include <cassert>
#include <cmath>
#include <cstdio>
#include <initializer_list>
#include <cstddef>

enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,
    VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4};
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
    bool partial=false,nullPipeline=false;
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
    unsigned descriptors_=0,layout_=0,vertex_=0,fragment_=0;
    void reset(){destroy(fragment_);destroy(vertex_);destroy(layout_);destroy(descriptors_);device_=0;spec_=nullptr;}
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
    bool writeUniform(const RasterProgram&,unsigned,unsigned,const VkDescriptorBufferInfo&){return e.step()==VK_SUCCESS;}
    bool writeImages(const RasterProgram&,unsigned,unsigned,const VkDescriptorImageInfo*,unsigned){return e.step()==VK_SUCCESS;}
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
        for(unsigned i=0;i<8;++i){
            ++calls;if(i==7)++ends;
            if(shared&&loss==i){expected=VK_ERROR_DEVICE_LOST;break;}
            if(failed==i){expected=i<3?failure:VK_ERROR_INITIALIZATION_FAILED;
                if(i==6){++calls;++ends;if(shared&&loss==7)expected=VK_ERROR_DEVICE_LOST;}
                break;}
        }
        assert(p.record(ring,1,v,3,config,e.health)==expected&&e.calls==calls&&ring.ends==ends);++record;
      }
    std::printf("PASS %u shader/presentation initialization, %u pipeline ownership, %u presentation recording cases\n",init,pipeline,record);
}
