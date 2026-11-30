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
    unsigned ringResets=0,presentationResets=0,captureTransfers=0,warnings=0,ringTrims=0;
    unsigned firstTrimPrepares=0,firstTrimSyncs=0;
    bool queueRetired=false,allowLost=false;
} evidence;
namespace retro {void set_warn_message(const char*){++evidence.warnings;}}
namespace melonDS {
using u16=unsigned short;
using u32=unsigned;
struct NDS;
struct Renderer {
    virtual ~Renderer()=default;
    virtual bool PrepareRendererRelease(bool) noexcept{return true;}
    virtual bool PrepareCaptureTransfer(bool,bool,bool& discarded) noexcept{discarded=false;return true;}
};
struct SoftRenderer final:Renderer {
    explicit SoftRenderer(NDS&){}
    ~SoftRenderer() override{++evidence.softDestroyed;}
};
struct GPU {
    std::unique_ptr<Renderer> Rend;
    u16 VRAMCaptureBlockFlags[16]{};
    void SyncAllVRAMCaptures(){
        ++evidence.syncs;evidence.queueRetired=false;
        for(auto& flags:VRAMCaptureBlockFlags)flags=0;
    }
    void InstallAmbientRenderer(std::unique_ptr<Renderer>&& renderer){
        ++evidence.installs;Rend=std::move(renderer);
    }
    bool TrySetRenderer(std::unique_ptr<Renderer>&& renderer,bool allowLostDevice,bool allowCaptureDiscard=false,bool* discardedCapture=nullptr) noexcept;
};
struct NDS {
    struct GPU GPU;
    Renderer& GetRenderer(){return *GPU.Rend;}
};
#include "ambient_engine_try_replace_hook.inc"
}
namespace avk {
struct EmulatorRenderer final:melonDS::Renderer {
    bool admit=true,admitAfterSync=true,requireProof=true,capturesReady=true;
    ~EmulatorRenderer() override{
        assert(!requireProof||evidence.queueRetired);
        ++evidence.nativeDestroyed;
    }
    bool PrepareCaptureTransfer(bool allowLost,bool allowCaptureDiscard,bool& discarded) noexcept override{
        assert(evidence.queueRetired&&!evidence.installs);
        ++evidence.captureTransfers;evidence.allowLost=allowLost;
        discarded=!capturesReady&&allowCaptureDiscard;
        return capturesReady||allowCaptureDiscard;
    }
    bool PrepareRendererRelease(bool allowLost) noexcept override{
        ++evidence.prepares;evidence.allowLost=allowLost;
        const bool ok=admit&&(!evidence.syncs||admitAfterSync);
        if(ok)evidence.queueRetired=true;
        return ok;
    }
};
}
struct Ring {
    bool active=false;
    VkResult result=VK_SUCCESS;
    void* frame(){return active?this:nullptr;}
    unsigned reclaimRetiredForTeardown(){
        assert(!active);
        if(!evidence.ringTrims){evidence.firstTrimPrepares=evidence.prepares;evidence.firstTrimSyncs=evidence.syncs;}
        ++evidence.ringTrims;return 0;
    }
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
        assert(evidence.syncs==unsigned(hasNew&&(!hasOld||admit)));
        assert(evidence.prepares==(hasNew&&hasOld?(admit?2u:1u):0u));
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
    // Capture transfer failure must not clear metadata or replace either owner.
    for(bool allowLost:{false,true}){
        evidence={};melonDS::NDS nds;
        auto native=std::make_unique<avk::EmulatorRenderer>();
        native->capturesReady=false;auto* old=native.get();
        nds.GPU.Rend=std::move(native);
        for(unsigned b=0;b<16;++b)nds.GPU.VRAMCaptureBlockFlags[b]=static_cast<melonDS::u16>(0x8000u+b);
        VulkanRenderState wrapper;
        assert(!wrapper.TryReleaseEngine(&nds,allowLost));
        assert(nds.GPU.Rend.get()==old&&evidence.captureTransfers==1&&evidence.prepares==1);
        assert(!evidence.syncs&&!evidence.installs&&!evidence.nativeDestroyed&&!evidence.ringResets);
        for(unsigned b=0;b<16;++b)assert(nds.GPU.VRAMCaptureBlockFlags[b]==0x8000u+b);
        old->capturesReady=true;
        assert(wrapper.TryReleaseEngine(&nds,allowLost));
        assert(evidence.captureTransfers==2&&evidence.prepares==3&&evidence.syncs==1&&evidence.installs==1);
        assert(evidence.nativeDestroyed==1&&!evidence.ringResets&&wrapper.interface_);
        for(auto flags:nds.GPU.VRAMCaptureBlockFlags)assert(!flags);
        ++count;
    }
    // Forced teardown may explicitly discard unresolved capture data, but
    // only after the second retirement gate commits the ownership change.
    for(bool retirement:{false,true}){
        evidence={};melonDS::NDS nds;
        auto native=std::make_unique<avk::EmulatorRenderer>();
        native->capturesReady=false;native->admitAfterSync=retirement;
        auto* old=native.get();nds.GPU.Rend=std::move(native);
        for(unsigned b=0;b<16;++b)nds.GPU.VRAMCaptureBlockFlags[b]=static_cast<melonDS::u16>(0x8000u+b);
        VulkanRenderState wrapper;
        assert(wrapper.ForceRelease(&nds)==retirement);
        assert(evidence.captureTransfers==2&&evidence.syncs==1);
        assert(evidence.warnings==unsigned(retirement)&&evidence.nativeDestroyed==unsigned(retirement));
        assert(evidence.ringTrims==2&&!evidence.firstTrimPrepares&&!evidence.firstTrimSyncs);
        assert(evidence.ringResets==unsigned(retirement)&&evidence.presentationResets==unsigned(retirement));
        if(!retirement){
            assert(nds.GPU.Rend.get()==old);
            for(unsigned b=0;b<16;++b)assert(nds.GPU.VRAMCaptureBlockFlags[b]==0x8000u+b);
            old->admitAfterSync=true;old->capturesReady=true;
            assert(wrapper.TryRelease(&nds));
            assert(!evidence.warnings&&evidence.nativeDestroyed==1);
        }
        ++count;
    }
    // New capture work invalidates the first proof. Retain the renderer
    // when the second wait fails; the next attempt can complete safely.
    {
        evidence={};melonDS::NDS nds;
        auto native=std::make_unique<avk::EmulatorRenderer>();
        native->admitAfterSync=false;auto* old=native.get();
        for(unsigned b=0;b<16;++b)nds.GPU.VRAMCaptureBlockFlags[b]=static_cast<melonDS::u16>(0x8000u+b);
        nds.GPU.Rend=std::move(native);
        assert(!nds.GPU.TrySetRenderer(std::make_unique<melonDS::SoftRenderer>(nds),true));
        assert(nds.GPU.Rend.get()==old&&evidence.prepares==2&&evidence.syncs==1);
        assert(!evidence.queueRetired&&!evidence.nativeDestroyed&&!evidence.installs);
        for(unsigned b=0;b<16;++b)assert(nds.GPU.VRAMCaptureBlockFlags[b]==0x8000u+b);
        old->admitAfterSync=true;
        assert(nds.GPU.TrySetRenderer(std::make_unique<melonDS::SoftRenderer>(nds),true));
        assert(evidence.queueRetired&&evidence.nativeDestroyed==1&&evidence.installs==1);
        for(auto flags:nds.GPU.VRAMCaptureBlockFlags)assert(!flags);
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
        assert(evidence.syncs==unsigned(!active&&hasNative&&admit));
        assert(evidence.prepares==(!active&&hasNative?(admit?2u:1u):0u));
        assert(evidence.installs==unsigned(engineReady&&hasNative));
        assert(evidence.ringTrims==unsigned(!active)&&!evidence.firstTrimPrepares&&!evidence.firstTrimSyncs);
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
    // Console reset retires the engine, but preserves a live Vulkan
    // context and output ring for the new console's renderer.
    for(bool active:{false,true})for(bool admit:{false,true})
      for(bool allowLost:{false,true})for(bool native:{false,true}){
        evidence={};melonDS::NDS nds;
        if(native){
            auto old=std::make_unique<avk::EmulatorRenderer>();
            old->admit=admit;nds.GPU.Rend=std::move(old);
        }else nds.GPU.Rend=std::make_unique<melonDS::SoftRenderer>(nds);
        VulkanRenderState wrapper;wrapper.ring_.active=active;
        auto* before=nds.GPU.Rend.get();
        const bool ok=!active&&(!native||admit);
        assert(wrapper.TryReleaseEngine(&nds,allowLost)==ok);
        if(!ok||!native)assert(nds.GPU.Rend.get()==before);
        else assert(dynamic_cast<melonDS::SoftRenderer*>(nds.GPU.Rend.get()));
        assert(evidence.nativeDestroyed==unsigned(ok&&native));
        if(!active&&native)assert(evidence.allowLost==allowLost);
        assert(!evidence.ringTrims&&!evidence.ringResets&&!evidence.presentationResets);
        assert(wrapper.interface_&&wrapper.presentationReady_&&wrapper.health_&&!wrapper.failed_);
        if(!ok){
            wrapper.ring_.active=false;
            if(auto* old=dynamic_cast<avk::EmulatorRenderer*>(nds.GPU.Rend.get()))old->admit=true;
            assert(wrapper.TryReleaseEngine(&nds,allowLost));
        }
        assert(evidence.nativeDestroyed==unsigned(native));
        assert(!evidence.ringResets&&!evidence.presentationResets&&wrapper.health_);
        ++count;
      }
    std::printf("PASS %u renderer ownership and wrapper retry cases\n",count);
}
