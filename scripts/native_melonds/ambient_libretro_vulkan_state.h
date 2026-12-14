// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "render/render.hpp"
#include "config/config.hpp"
#include "screenlayout.hpp"
#include "libretro.hpp"
#include "environment.hpp"
#include <GPU_Soft.h>
#include <ambient_vulkan_candidate/ambient_melonds_renderer.h>
#include <ambient_vulkan_candidate/ambient_vulkan_presentation.h>
#include <ambient_vulkan_candidate/ambient_vulkan_retro_negotiation.h>
#include <algorithm>
#include <glm/common.hpp>

namespace MelonDsDs {
namespace avk=ambient::melonds::vk;

// Experimental, unpublished Vulkan mode. No GL context or GLES fallback
// inside this state. Unsupported frontend/device contracts fail closed.
class VulkanRenderState final : public RenderState {
public:
    using Interface=retro_hw_render_interface_vulkan;
    using Ring=avk::RetroFrameRing<Interface,retro_vulkan_image>;
    static std::unique_ptr<VulkanRenderState> New() noexcept {
        try {
            auto state=std::make_unique<VulkanRenderState>();
            retro_hw_render_context_negotiation_interface support{};
            support.interface_type=RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN;
            support.interface_version=2;
            if(!retro::environment(RETRO_ENVIRONMENT_GET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_SUPPORT,
                                    &support)||support.interface_version<2)return nullptr;
            if(!retro::environment(RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE,
                                    &avk::RetroDeviceNegotiation::interface()))return nullptr;
            state->hardware_.context_type=RETRO_HW_CONTEXT_VULKAN;
            state->hardware_.version_major=1;state->hardware_.version_minor=1;
            state->hardware_.context_reset=HardwareContextReset;
            state->hardware_.context_destroy=HardwareContextDestroyed;
            state->hardware_.bottom_left_origin=false;
            if(!retro::set_hw_render(state->hardware_)){
                avk::RetroDeviceNegotiation::destroy();return nullptr;
            }
            state->requested_=true;
            return state;
        }catch(...){return nullptr;}
    }
    ~VulkanRenderState() noexcept override {
        ContextDestroyed();
        if(requested_){
            retro_hw_render_callback none{};none.context_type=RETRO_HW_CONTEXT_NONE;
            retro::set_hw_render(none);
        }
    }
    bool Ready() const noexcept override{return interface_&&!failed_&&health_&&!health_->lost();}
    // The shared device may be lost between retro_run calls without this
    // wrapper having received a direct Vulkan error yet.
    bool Failed() const noexcept{return failed_||(health_&&health_->lost());}
    bool ContextReset(melonDS::NDS& nds,const CoreConfig& config) noexcept {
        ContextDestroyed();
        const retro_hw_render_interface* raw=nullptr;
        if(!retro::environment(RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE,&raw)||!raw||
           raw->interface_type!=RETRO_HW_RENDER_INTERFACE_VULKAN||
           raw->interface_version!=RETRO_HW_RENDER_INTERFACE_VULKAN_VERSION)return fail();
        auto* i=reinterpret_cast<const Interface*>(raw);
        // Reject unrelated handles before allocating or initializing a
        // new ring. Feature admission belongs to the negotiated tuple.
        if(i->get_instance_proc_addr!=vkGetInstanceProcAddr||
           !avk::RetroDeviceNegotiation::accepts(i->gpu,i->device,i->queue,i->queue_index))return fail();
        try{health_=std::make_shared<avk::VulkanQueueHealth>();}catch(...){return fail();}
        const auto result=health_->run([&]{return ring_.initialize(*i,{},health_);});
        if(result!=VK_SUCCESS)return fail();
        interface_=i;
        return Update(nds,config);
    }
    bool Update(melonDS::NDS& nds,const CoreConfig& config) noexcept {
        if(!interface_)return !failed_;
        if(!Ready())return false;
        const unsigned scale=config.ScaleFactor();
        const bool better=config.BetterPolygonSplitting();
        // Reject an invalid configuration before retiring a working engine.
        if(!scale||scale>16)return fail();
        auto* renderer=dynamic_cast<avk::EmulatorRenderer*>(&nds.GetRenderer());
        if(renderer&&renderer->status()!=VK_SUCCESS)return fail();
        if(renderer&&scale_==scale&&better_==better)return Ready();
        if(ring_.frame())return fail();
        // NDS::SetRenderer synchronizes the previous renderer's captures
        // before teardown; never replace it in the middle of retro_run.
        try{
            const auto& i=*interface_;
            avk::EmulatorQueue queue{i.gpu,i.device,i.queue,i.queue_index,i.handle,i.lock_queue,i.unlock_queue,health_};
            if(!nds.GPU.TrySetRenderer(std::make_unique<avk::EmulatorRenderer>(nds,queue,scale,better),false))
                return fail();
        }catch(...){return fail();}
        // The engine installer may select its software fallback if Init
        // failed. Device loss may also be reported while replacement runs.
        renderer=dynamic_cast<avk::EmulatorRenderer*>(&nds.GetRenderer());
        if(!Ready()||!renderer||renderer->status()!=VK_SUCCESS)return fail();
        scale_=scale;better_=better;
        return true;
    }
    bool BeginFrame(melonDS::NDS& nds,const ScreenLayoutData& layout) noexcept {
        if(!Ready())return false;
        auto* renderer=dynamic_cast<avk::EmulatorRenderer*>(&nds.GetRenderer());
        if(!renderer)return fail();
        const auto begin=ring_.begin({layout.BufferWidth(),layout.BufferHeight()});
        if(begin!=VK_SUCCESS){
            Abort(nds,begin);return fail();
        }
        if(!presentationReady_){
            const auto result=health_->run([&]{
                return presentation_.initialize(interface_->gpu,interface_->device,ring_.outputPass(),health_.get());
            });
            if(result!=VK_SUCCESS){
                Abort(nds,result);return fail();
            }
            presentationReady_=true;
        }
        const auto admitted=health_->run([&]{
            if(renderer->beginFrame(*ring_.frame()))return VK_SUCCESS;
            const auto status=renderer->status();
            return status==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:status;
        });
        if(admitted!=VK_SUCCESS){Abort(nds,admitted);return fail();}
        return true;
    }
    void Render(melonDS::NDS& nds,const InputState& input,const CoreConfig& config,
                const ScreenLayoutData& layout) noexcept override {
        auto* renderer=dynamic_cast<avk::EmulatorRenderer*>(&nds.GetRenderer());
        if(!renderer||!ring_.frame()||!renderer->finishFrame()){
            Abort(nds,renderer?renderer->status():VK_ERROR_INITIALIZATION_FAILED);fail();return;
        }
        VkResult result=VK_SUCCESS;
        if(nds.IsLidClosed()){
            VkClearColorValue clear{};clear.float32[3]=1;
            result=health_->run([&]{return ring_.beginOutput(clear)?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;});
            if(result==VK_SUCCESS)result=health_->run([&]{return ring_.endOutput()?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;});
        }else{
            std::array<avk::ScreenVertex,18> vertices{};
            const auto count=BuildVertices(layout,vertices);
            avk::ScreenUniform uniform{float(layout.BufferWidth()),float(layout.BufferHeight()),
                layout.Scale(),config.ScreenFilter()==ScreenFilter::Linear?1u:0u,{},0,{}};
            if(input.CursorVisible()){
                const float size=config.CursorSize();
                const auto touch=glm::clamp(input.ConsoleTouchPosition(),glm::ivec2(0),
                    glm::ivec2(NDS_SCREEN_WIDTH-1,NDS_SCREEN_HEIGHT-1));
                const auto mode=layout.Layout();
                const auto pos=input.TouchPosition();
                const bool inBounds=pos.x>=0&&pos.x<NDS_SCREEN_WIDTH&&pos.y>=0&&pos.y<NDS_SCREEN_HEIGHT;
                const bool hybrid=(mode==ScreenLayout::HybridBottom||mode==ScreenLayout::FlippedHybridBottom)&&
                    (layout.HybridSmallScreenLayout()==HybridSideScreenDisplay::One||!inBounds);
                const auto& matrix=hybrid?layout.GetHybridScreenMatrix():layout.GetBottomScreenMatrix();
                const auto p0=matrix*glm::vec3(glm::vec2(touch)-glm::vec2(size),1.f);
                const auto p1=matrix*glm::vec3(glm::vec2(touch)+glm::vec2(size),1.f);
                uniform.cursor={std::min(p0.x,p1.x),std::min(p0.y,p1.y),
                                std::max(p0.x,p1.x),std::max(p0.y,p1.y)};
                uniform.cursorVisible=1;
            }
            result=presentation_.record(ring_,renderer->outputView(),vertices.data(),count,uniform,health_.get());
        }
        if(result!=VK_SUCCESS){
            // The engine's command buffer has completed recording. Even
            // if presentation failed, retire its valid capture writes
            // before software fallback synchronizes the VRAM mappings.
            if(ring_.noteResult(result)==VK_ERROR_DEVICE_LOST){Abort(nds,VK_ERROR_DEVICE_LOST);fail();return;}
            const auto submitted=ring_.submitWithoutPresentation();
            if(submitted!=VK_SUCCESS)Abort(nds,submitted);
            else renderer->captureSubmissionAccepted();
            fail();return;
        }
        PublishFrame(nds,*renderer,layout.BufferWidth(),layout.BufferHeight());
    }
    void PublishFrame(melonDS::NDS& nds,avk::EmulatorRenderer& renderer,unsigned width,unsigned height) noexcept {
        const auto submitted=ring_.publish();
        if(submitted!=VK_SUCCESS){Abort(nds,submitted);fail();return;}
        renderer.captureSubmissionAccepted();
        // set_image success and raw submission acceptance are separate
        // from the last admission check before the frontend video call.
        const auto admission=ring_.noteResult(VK_SUCCESS);
        if(admission!=VK_SUCCESS){Abort(nds,admission);fail();return;}
        retro::video_refresh(RETRO_HW_FRAME_BUFFER_VALID,width,height,0);
    }
    void Abort(melonDS::NDS& nds,VkResult cause=VK_ERROR_INITIALIZATION_FAILED) noexcept {
        auto* frame=ring_.frame();
        auto* r=dynamic_cast<avk::EmulatorRenderer*>(&nds.GetRenderer());
        if(r&&r->status()==VK_ERROR_DEVICE_LOST)cause=VK_ERROR_DEVICE_LOST;
        // Observe engine/presentation loss before any ring discard can call the driver.
        cause=ring_.noteResult(cause);
        const bool discarded=frame!=nullptr;
        // A queue submission may have succeeded before bookkeeping or
        // the subsequent wait reported an error. Preserve that distinction.
        if(r&&frame&&frame->submissionAccepted())
            r->captureSubmissionAccepted();
        if(discarded){
            const auto retirement=ring_.discard();
            if(retirement==VK_ERROR_DEVICE_LOST)cause=retirement;
        }
        if(r){
            if(discarded||cause==VK_ERROR_DEVICE_LOST)
                r->abortFrame(cause==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:cause);
            else r->unbindFrame();
        }
    }
    // Ordinary settings changes and software fallback can be retried on
    // the next retro_run. Retain the old context on failed retirement.
    bool TryReleaseEngine(melonDS::NDS* nds,bool allowLostDevice,bool allowCaptureDiscard=false) noexcept {
        if(ring_.frame())return false;
        bool discarded=false;
        try {
            if(nds&&dynamic_cast<avk::EmulatorRenderer*>(&nds->GetRenderer())&&
               !nds->GPU.TrySetRenderer(std::make_unique<melonDS::SoftRenderer>(*nds),
                                       allowLostDevice,allowCaptureDiscard,&discarded))
                return false;
        }catch(...){return false;}
        if(discarded){
            try{retro::set_warn_message("Vulkan capture data could not be fully recovered; some graphics state may be lost.");}
            catch(...){}
        }
        return true;
    }
    bool TryRelease(melonDS::NDS* nds,bool allowCaptureDiscard=false) noexcept {
        if(ring_.frame())return fail();
        // Full fallback/context teardown can release independently retired
        // output arenas before the engine's first queue-idle preflight.
        // Console reset uses TryReleaseEngine directly and keeps its ring.
        ring_.reclaimRetiredForTeardown();
        if(!TryReleaseEngine(nds,true,allowCaptureDiscard))return fail();
        if(ring_.tryReset()!=VK_SUCCESS)return fail();
        presentation_.reset();interface_=nullptr;presentationReady_=false;health_.reset();
        failed_=false;scale_=0;
        return true;
    }
    // Forced frontend context destruction cannot be deferred. Retry once
    // with an explicit data-loss policy, never a weaker GPU retirement proof.
    bool ForceRelease(melonDS::NDS* nds) noexcept {
        return TryRelease(nds)||TryRelease(nds,true);
    }
    // Called after the engine renderer has been replaced, while its
    // frontend VkDevice and queue are still alive.
    void ContextDestroyed() noexcept {
        ring_.reset();presentation_.reset();interface_=nullptr;presentationReady_=false;health_.reset();
        failed_=false;scale_=0;
    }
private:
    // Same corner order and texture-layer mapping as OpenGLRenderState.
    // The points already contain all layout rotations and hybrid scaling.
    static unsigned BuildVertices(const ScreenLayoutData& layout,std::array<avk::ScreenVertex,18>& out) noexcept {
        const auto& points=layout.TransformedScreenPoints();
        unsigned count=0;
        auto screen=[&](unsigned base,float layer){
            constexpr unsigned index[]{0,3,2,0,1,2};
            constexpr float u[]{0,0,1,0,1,1},v[]{0,1,1,0,0,1};
            for(unsigned i=0;i<6;++i){
                const auto& p=points[base+index[i]];
                out[count++]={p.x,p.y,u[i],v[i],layer};
            }
        };
        switch(layout.Layout()){
            case ScreenLayout::TopOnly:screen(0,0);break;
            case ScreenLayout::BottomOnly:screen(4,1);break;
            case ScreenLayout::BottomTop:case ScreenLayout::RightLeft:
            case ScreenLayout::LargescreenBottom:case ScreenLayout::FlippedLargescreenTop:
                screen(4,1);screen(0,0);break;
            case ScreenLayout::HybridTop:case ScreenLayout::FlippedHybridTop:
                screen(8,0);screen(4,1);
                if(layout.HybridSmallScreenLayout()==HybridSideScreenDisplay::Both)screen(0,0);
                break;
            case ScreenLayout::HybridBottom:case ScreenLayout::FlippedHybridBottom:
                screen(8,1);screen(0,0);
                if(layout.HybridSmallScreenLayout()==HybridSideScreenDisplay::Both)screen(4,1);
                break;
            default:screen(0,0);screen(4,1);break;
        }
        return count;
    }
    bool fail() noexcept{failed_=true;return false;}
    retro_hw_render_callback hardware_{};
    const Interface* interface_=nullptr;
    std::shared_ptr<avk::VulkanQueueHealth> health_;
    Ring ring_;
    avk::ScreenPresentation presentation_;
    unsigned scale_=0;
    bool better_=false,requested_=false,presentationReady_=false,failed_=false;
};
} // namespace MelonDsDs
