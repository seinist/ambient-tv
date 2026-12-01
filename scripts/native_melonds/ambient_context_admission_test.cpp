// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <cassert>
#include <cstdio>
#include <memory>
#include <initializer_list>

enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,
    VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4};
constexpr unsigned RETRO_HW_RENDER_INTERFACE_VULKAN=1,RETRO_HW_RENDER_INTERFACE_VULKAN_VERSION=5,
    RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE=10;
void vkGetInstanceProcAddr(){} void otherLoader(){}
struct retro_hw_render_interface {unsigned interface_type=1,interface_version=5;};
struct Interface:retro_hw_render_interface {
    unsigned gpu=2,device=3,queue=4,queue_index=1;
    void (*get_instance_proc_addr)()=vkGetInstanceProcAddr;
    void* handle=nullptr;void (*lock_queue)(void*)=nullptr;void (*unlock_queue)(void*)=nullptr;
};
namespace retro {
Interface source;
bool available=true,provide=true;
bool environment(unsigned command,const retro_hw_render_interface** out){
    assert(command==RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE);
    *out=provide?&source:nullptr;return available;
}
}
namespace melonDS {struct NDS;struct Renderer {virtual ~Renderer()=default;};}
namespace avk {
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
struct RetroDeviceNegotiation {
    static bool accepts(unsigned gpu,unsigned device,unsigned queue,unsigned family){return gpu==2&&device==3&&queue==4&&family==1;}
};
struct EmulatorQueue {
    unsigned gpu,device,queue,family;void* handle;void(*lock)(void*);void(*unlock)(void*);
    std::shared_ptr<VulkanQueueHealth> health;
};
struct EmulatorRenderer:melonDS::Renderer {
    EmulatorQueue queue;VkResult result=VK_SUCCESS;
    EmulatorRenderer(melonDS::NDS&,EmulatorQueue q,unsigned,bool):queue(q){}
    VkResult status() const{return queue.health->lost()?VK_ERROR_DEVICE_LOST:result;}
};
}
namespace melonDS {
struct GPU {
    std::unique_ptr<Renderer> rend=std::make_unique<Renderer>();
    unsigned calls=0,mode=0;
    bool TrySetRenderer(std::unique_ptr<avk::EmulatorRenderer> candidate,bool allowLost){
        assert(!allowLost&&candidate->queue.health);++calls;
        if(mode==1)return false;
        if(mode==2){rend=std::make_unique<Renderer>();return true;}
        if(mode==3)candidate->result=VK_ERROR_INITIALIZATION_FAILED;
        if(mode==4)candidate->queue.health->observe(VK_ERROR_DEVICE_LOST);
        rend=std::move(candidate);return true;
    }
};
struct NDS {struct GPU GPU;Renderer& GetRenderer(){return *GPU.rend;}};
}
struct CoreConfig {unsigned scale=1;bool better=false;unsigned ScaleFactor() const{return scale;}bool BetterPolygonSplitting() const{return better;}};
struct Ring {
    struct Budget {};
    unsigned calls=0;bool active=false,lose=false;
    VkResult result=VK_SUCCESS;
    VkResult initialize(const Interface&,Budget,std::shared_ptr<avk::VulkanQueueHealth> health){
        ++calls;if(lose)health->observe(VK_ERROR_DEVICE_LOST);return result;
    }
    bool frame() const{return active;}
};
struct Wrapper {
    const Interface* interface_=nullptr;
    std::shared_ptr<avk::VulkanQueueHealth> health_;
    Ring ring_;
    unsigned scale_=0,destroys=0;bool better_=false,failed_=false;
    void ContextDestroyed(){++destroys;interface_=nullptr;health_.reset();scale_=0;failed_=false;}
    bool fail(){failed_=true;return false;}
    bool Ready() const{return interface_&&!failed_&&health_&&!health_->lost();}
#include "ambient_context_admission_hook.inc"
};
int main(){
    unsigned count=0;
    for(unsigned invalid=0;invalid<10;++invalid)for(unsigned mode=0;mode<5;++mode)
      for(bool ringError:{false,true})for(bool ringLost:{false,true})for(unsigned scale:{0u,1u,16u,17u}){
        retro::source={};retro::available=retro::provide=true;
        if(invalid==1)retro::available=false;
        if(invalid==2)retro::provide=false;
        if(invalid==3)retro::source.interface_type=0;
        if(invalid==4)retro::source.interface_version=4;
        if(invalid==5)retro::source.get_instance_proc_addr=otherLoader;
        if(invalid==6)retro::source.gpu=9;
        if(invalid==7)retro::source.device=9;
        if(invalid==8)retro::source.queue=9;
        if(invalid==9)retro::source.queue_index=9;
        Wrapper w;melonDS::NDS nds;nds.GPU.mode=mode;w.ring_.lose=ringLost;
        w.ring_.result=ringError?VK_ERROR_OUT_OF_HOST_MEMORY:VK_SUCCESS;
        const bool ringAdmitted=!invalid&&!ringError&&!ringLost;
        const bool engineAdmitted=ringAdmitted&&scale&&scale<=16;
        const bool ok=engineAdmitted&&!mode;
        assert(w.ContextReset(nds,{scale,true})==ok);
        assert(w.destroys==1&&w.ring_.calls==unsigned(!invalid)&&nds.GPU.calls==unsigned(engineAdmitted));
        assert(bool(w.health_)==!invalid&&bool(w.interface_)==ringAdmitted);
        assert(w.failed_==!ok&&w.scale_==(ok?scale:0u));
        if(ok)assert(w.Ready()&&w.better_);
        ++count;
      }
    for(unsigned mode=0;mode<5;++mode)for(bool active:{false,true})
      for(bool same:{false,true})for(bool failed:{false,true})for(bool lost:{false,true}){
        retro::source={};retro::available=retro::provide=true;
        Wrapper w;melonDS::NDS nds;assert(w.ContextReset(nds,{1,false}));
        auto* old=nds.GPU.rend.get();
        if(failed)static_cast<avk::EmulatorRenderer*>(old)->result=VK_ERROR_INITIALIZATION_FAILED;
        if(lost)w.health_->observe(VK_ERROR_DEVICE_LOST);
        w.ring_.active=active;nds.GPU.mode=mode;
        const bool replace=!failed&&!lost&&!same&&!active;
        const bool ok=!failed&&!lost&&(same||(!active&&!mode));
        assert(w.Update(nds,{same?1u:2u,false})==ok);
        assert(nds.GPU.calls==1+unsigned(replace));
        if(!replace||mode==1)assert(nds.GPU.rend.get()==old);
        assert(w.scale_==(replace&&ok?2u:1u));++count;
      }
    std::printf("PASS %u context admission and renderer replacement configurations\n",count);
}
