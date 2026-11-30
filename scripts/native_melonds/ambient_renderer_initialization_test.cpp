// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <cassert>
#include <cstdio>
#include <memory>
#include <initializer_list>
#include <cstdint>

enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,
    VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,VK_ERROR_FEATURE_NOT_PRESENT=-8};
using Health=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
using VkDeviceSize=uint64_t;
enum {VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO=1,VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
    VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO,VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
    VK_FILTER_NEAREST,VK_SAMPLER_MIPMAP_MODE_NEAREST,VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
    VK_BUFFER_USAGE_TRANSFER_DST_BIT,VK_SHARING_MODE_EXCLUSIVE,
    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT=1,VK_MEMORY_PROPERTY_HOST_COHERENT_BIT=2};
constexpr uint64_t VK_WHOLE_SIZE=UINT64_MAX;
struct DsScanlineConfig {unsigned words[16];};
struct VkPhysicalDeviceProperties {struct {unsigned maxUniformBufferRange,maxColorAttachments,maxImageDimension2D;uint64_t nonCoherentAtomSize;} limits;};
struct VkPipelineCacheCreateInfo {unsigned sType;};
struct VkSamplerCreateInfo {unsigned sType,magFilter,minFilter,mipmapMode,addressModeU,addressModeV,addressModeW;};
struct VkBufferCreateInfo {unsigned sType;uint64_t size;unsigned usage,sharingMode;};
struct VkMemoryRequirements {uint64_t size;unsigned memoryTypeBits;};
struct VkMemoryAllocateInfo {unsigned sType;uint64_t allocationSize;unsigned memoryTypeIndex;};
struct Evidence {
    Health* health=nullptr;
    unsigned calls=0,failAt=99,loseAt=99,releases=0,clears=0,live=0;
    VkResult failure=VK_ERROR_OUT_OF_HOST_MEMORY;
    bool coherent=true,visible=true,validRequirements=true,validCaps=true;
    unsigned data=0;
    VkResult step(){
        assert(health&&!health->lost());const auto i=calls++;
        if(i==loseAt)health->observe(VK_ERROR_DEVICE_LOST);
        return i==failAt?failure:VK_SUCCESS;
    }
} e;
void vkGetPhysicalDeviceProperties(unsigned,VkPhysicalDeviceProperties* out){
    (void)e.step();out->limits={e.validCaps?65536u:0u,8,8192,64};
}
VkResult handle(unsigned* out){const auto r=e.step();if(r==VK_SUCCESS){*out=1;++e.live;}return r;}
VkResult vkCreatePipelineCache(unsigned,const VkPipelineCacheCreateInfo*,void*,unsigned* out){return handle(out);}
VkResult vkCreateSampler(unsigned,const VkSamplerCreateInfo*,void*,unsigned* out){return handle(out);}
VkResult vkCreateBuffer(unsigned,const VkBufferCreateInfo*,void*,unsigned* out){return handle(out);}
void vkGetBufferMemoryRequirements(unsigned,unsigned,VkMemoryRequirements* out){(void)e.step();*out={e.validRequirements?4096u:1u,1};}
bool memoryType(unsigned,unsigned,unsigned flags,unsigned& index){
    (void)e.step();index=0;return flags==VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT?e.visible:e.coherent;
}
uint64_t mappedPrefixSize(uint64_t bytes,uint64_t allocation,uint64_t atom){return atom&&bytes<=allocation?bytes:0;}
VkResult vkAllocateMemory(unsigned,const VkMemoryAllocateInfo*,void*,unsigned* out){return handle(out);}
VkResult vkBindBufferMemory(unsigned,unsigned,unsigned,unsigned){return e.step();}
VkResult vkMapMemory(unsigned,unsigned,unsigned,uint64_t,unsigned,void** out){
    const auto r=e.step();if(r==VK_SUCCESS){*out=&e.data;++e.live;}return r;
}
template<class Handle,class Create> VkResult acquireHandle(Handle& dst,Create&& create){
    Handle next{};const auto r=create(&next);if(r==VK_SUCCESS)dst=next;return r;
}
struct Queue {
    unsigned physical=1,device=2,family=0;
    std::shared_ptr<Health> health=std::make_shared<Health>();
    bool available=true;
    bool valid() const{return available;}
    bool lost() const{return health->lost();}
    VkResult observe(VkResult r) const{return health->observe(r);}
#include "ambient_queue_run_hook.inc"
};
struct Resource {
    bool live=false;
    template<class... Args> VkResult initialize(Args&&...){const auto r=e.step();if(r==VK_SUCCESS){live=true;++e.live;}return r;}
    void reset(){if(live){live=false;--e.live;}}
};
struct FrameBudget {uint64_t bytes;unsigned sets,uniforms,images;};
struct SyncFrame:Resource {
    VkResult initialize(unsigned p,unsigned d,unsigned f,FrameBudget budget,uint64_t limit,uint64_t* required,Health* health){
        assert(health==e.health&&budget.bytes==1024*1024&&limit==UINT64_MAX&&!required);
        return Resource::initialize(p,d,f);
    }
};
namespace generated {constexpr unsigned capture=0,capture_downscale=1,display=2;}
struct Child:Resource {
    VkResult result=VK_SUCCESS;
    template<class... Args> explicit Child(Args&&...){}
    bool Init(){result=initialize();return result==VK_SUCCESS;}
    VkResult status() const{return result;}
    ~Child(){reset();}
};
using EmulatorRenderer3D=Child;
using EmulatorRenderer2D=Child;
struct Base {virtual bool Init()=0;virtual ~Base()=default;};
struct Renderer:Base {
    Queue queue_;
    VkResult status_=VK_SUCCESS;
    unsigned scale_=1;bool better_=false,initialized_=false;
    unsigned pipelineCache_=0,sampler_=0,readback_=0,readbackMemory_=0;
    void* readbackMap_=nullptr;
    uint64_t readbackAllocationBytes_=0,readbackAtom_=1;
    static constexpr uint64_t readbackBytes_=1024;
    bool readbackCoherent_=false;
    Resource captures_,display_,aux_;
    SyncFrame syncFrame_;
    struct {unsigned GPU3D=0,GPU2D_A=1,GPU2D_B=2;} GPU;
    std::unique_ptr<Child> Rend3D,Rend2D_A,Rend2D_B;
    Child& scene(){return *Rend3D;} Child& main(){return *Rend2D_A;} Child& sub(){return *Rend2D_B;}
    VkResult status() const{return queue_.lost()?VK_ERROR_DEVICE_LOST:status_;}
    void clearRegisters(){++e.clears;}
    void release(){
        ++e.releases;captures_.reset();display_.reset();aux_.reset();syncFrame_.reset();
        Rend3D.reset();Rend2D_A.reset();Rend2D_B.reset();
        for(auto* h:{&pipelineCache_,&sampler_,&readback_,&readbackMemory_})if(*h){*h=0;--e.live;}
        if(readbackMap_){readbackMap_=nullptr;--e.live;}initialized_=false;
    }
#include "ambient_renderer_init_hook.inc"
#include "ambient_renderer_readback_init_hook.inc"
};
int main(){
    unsigned cases=0;
    // Void queries report loss via shared health. Result-returning calls
    // additionally report a direct error. Coherent/noncoherent readback
    // have different stage counts and the same stop-on-first-error rule.
    for(bool coherent:{false,true})for(unsigned loss=0;loss<22;++loss)
      for(unsigned failed=0;failed<22;++failed)
      for(auto result:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST}){
        e={};Renderer r;e.health=r.queue_.health.get();e.coherent=coherent;e.loseAt=loss;e.failAt=failed;e.failure=result;
        const unsigned total=coherent?16:18;
        auto isVoid=[&](unsigned i){return i==0||i==8||i==9||(!coherent&&(i==10||i==11));};
        const unsigned effectiveFail=failed<total&&!isVoid(failed)?failed:99;
        const unsigned stop=loss<effectiveFail?loss:effectiveFail;
        const bool ok=stop>=total;
        assert(r.Init()==ok&&r.initialized_==ok);
        assert(e.calls==(ok?total:stop+1));
        if(ok){assert(r.status()==VK_SUCCESS&&e.clears==1&&!e.releases&&e.live);r.release();}
        else{
            const auto expected=loss<=effectiveFail?VK_ERROR_DEVICE_LOST:result;
            assert(r.status()==expected&&!e.clears&&e.releases==unsigned(stop!=0));
        }
        assert(!e.live);++cases;
    }
    for(unsigned mode=0;mode<7;++mode){
        e={};Renderer r;e.health=r.queue_.health.get();
        if(mode==0)e.health->observe(VK_ERROR_DEVICE_LOST);
        if(mode==1)r.queue_.available=false;
        if(mode==2)r.scale_=0;
        if(mode==3)r.scale_=17;
        if(mode==4)e.validCaps=false;
        if(mode==5)e.validRequirements=false;
        if(mode==6){e.coherent=false;e.visible=false;}
        assert(!r.Init()&&!e.live&&!e.clears);
        assert(e.calls==(mode<4?0u:mode==4?1u:mode==5?9u:11u));
        assert(e.releases==unsigned(mode>=5));
        ++cases;
    }
    std::printf("PASS %u complete renderer initialization/readback failure configurations\n",cases);
}
