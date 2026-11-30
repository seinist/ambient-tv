// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdio>
#include <initializer_list>
#include <memory>
#include <utility>

enum VkResult {
    VK_SUCCESS=0,VK_NOT_READY=1,VK_ERROR_INITIALIZATION_FAILED=-3,
    VK_ERROR_DEVICE_LOST=-4,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_TIMEOUT=2
};
struct Evidence {
    unsigned syncs=0,prepares=0,installs=0,nativeDestroyed=0,softDestroyed=0;
    unsigned ringResets=0,presentationResets=0;
    bool queueRetired=false,allowLost=false;
} evidence;
namespace melonDS {
struct NDS;
struct Renderer {
    virtual ~Renderer()=default;
    virtual bool PrepareRendererRelease(bool) noexcept{return true;}
};
struct SoftRenderer final:Renderer {
    explicit SoftRenderer(NDS&){}
    ~SoftRenderer() override{++evidence.softDestroyed;}
};
struct GPU {
    std::unique_ptr<Renderer> Rend;
    void SyncAllVRAMCaptures(){++evidence.syncs;}
    void InstallAmbientRenderer(std::unique_ptr<Renderer>&& renderer){
        ++evidence.installs;Rend=std::move(renderer);
    }
    bool TrySetRenderer(std::unique_ptr<Renderer>&& renderer,bool allowLostDevice) noexcept;
};
struct NDS {
    struct GPU GPU;
    Renderer& GetRenderer(){return *GPU.Rend;}
};
#include "ambient_engine_try_replace_hook.inc"
}
namespace avk {
struct EmulatorRenderer final:melonDS::Renderer {
    bool admit=true,requireProof=true;
    ~EmulatorRenderer() override{
        assert(!requireProof||evidence.queueRetired);
        ++evidence.nativeDestroyed;
    }
    bool PrepareRendererRelease(bool allowLost) noexcept override{
        ++evidence.prepares;evidence.allowLost=allowLost;
        assert(evidence.syncs>=evidence.prepares);
        if(admit)evidence.queueRetired=true;
        return admit;
    }
};
}
struct Ring {
    bool active=false;
    VkResult result=VK_SUCCESS;
    void* frame(){return active?this:nullptr;}
    VkResult tryReset(){++evidence.ringResets;return result;}
};
struct Presentation {
    void reset(){++evidence.presentationResets;}
};
struct VulkanRenderState {
    Ring ring_;
    Presentation presentation_;
    void* interface_=this;
    std::shared_ptr<int> health_=std::make_shared<int>(1);
    bool presentationReady_=true,failed_=false;
    unsigned scale_=3;
    bool fail(){failed_=true;return false;}
#include "ambient_wrapper_try_release_hook.inc"
};

int main(){
    unsigned count=0;
    // The engine owns the previous renderer until capture sync and the
    // renderer's retirement gate have both completed.
    for(bool allowLost:{false,true})for(bool admit:{false,true})
      for(bool hasNew:{false,true})for(bool hasOld:{false,true}){
        evidence={};
        melonDS::NDS nds;
        if(hasOld){
            auto old=std::make_unique<avk::EmulatorRenderer>();
            old->admit=admit;nds.GPU.Rend=std::move(old);
        }
        auto* before=nds.GPU.Rend.get();
        std::unique_ptr<melonDS::Renderer> next;
        if(hasNew)next=std::make_unique<melonDS::SoftRenderer>(nds);
        auto* incoming=next.get();
        const bool ok=hasNew&&(!hasOld||admit);
        assert(nds.GPU.TrySetRenderer(std::move(next),allowLost)==ok);
        assert(nds.GPU.Rend.get()==(ok?incoming:before));
        assert(evidence.syncs==unsigned(hasNew));
        assert(evidence.prepares==unsigned(hasNew&&hasOld));
        assert(evidence.installs==unsigned(ok));
        assert(evidence.nativeDestroyed==unsigned(ok&&hasOld));
        if(hasNew&&hasOld)assert(evidence.allowLost==allowLost);
        if(!ok&&hasOld){
            // A later successful retry, not early destruction, releases it.
            auto* old=static_cast<avk::EmulatorRenderer*>(nds.GPU.Rend.get());
            old->admit=true;
            assert(nds.GPU.TrySetRenderer(std::make_unique<melonDS::SoftRenderer>(nds),true));
            assert(evidence.nativeDestroyed==1&&evidence.queueRetired);
        }
        ++count;
      }
    for(bool ndsPresent:{false,true})for(bool native:{false,true})
      for(bool active:{false,true})for(bool admit:{false,true})
      for(auto result:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT}){
        evidence={};
        melonDS::NDS nds;
        const bool hasNative=ndsPresent&&native;
        if(hasNative){
            auto old=std::make_unique<avk::EmulatorRenderer>();
            old->admit=admit;nds.GPU.Rend=std::move(old);
        }else if(ndsPresent)nds.GPU.Rend=std::make_unique<melonDS::SoftRenderer>(nds);
        VulkanRenderState wrapper;wrapper.ring_.active=active;wrapper.ring_.result=result;
        const bool engineReady=!active&&(!hasNative||admit);
        const bool ok=engineReady&&result==VK_SUCCESS;
        assert(wrapper.TryRelease(ndsPresent?&nds:nullptr)==ok);
        assert(evidence.syncs==unsigned(!active&&hasNative));
        assert(evidence.prepares==unsigned(!active&&hasNative));
        assert(evidence.installs==unsigned(engineReady&&hasNative));
        assert(evidence.ringResets==unsigned(engineReady));
        assert(evidence.presentationResets==unsigned(ok));
        assert(wrapper.failed_==!ok);
        assert(bool(wrapper.interface_)==!ok&&wrapper.presentationReady_==!ok);
        assert(bool(wrapper.health_)==!ok);
        assert(wrapper.scale_==(ok?0u:3u));
        if(!ok){
            wrapper.ring_.active=false;wrapper.ring_.result=VK_SUCCESS;
            if(auto* old=dynamic_cast<avk::EmulatorRenderer*>(nds.GPU.Rend.get()))old->admit=true;
            assert(wrapper.TryRelease(ndsPresent?&nds:nullptr));
            assert(!wrapper.failed_&&!wrapper.interface_&&!wrapper.presentationReady_&&!wrapper.scale_&&!wrapper.health_);
        }
        assert(evidence.nativeDestroyed==unsigned(hasNative));
        assert(evidence.installs==unsigned(hasNative));
        assert(evidence.presentationResets==1);
        ++count;
      }
    std::printf("PASS %u renderer ownership and wrapper retry cases\n",count);
}
