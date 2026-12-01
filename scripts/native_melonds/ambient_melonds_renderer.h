// SPDX-License-Identifier: GPL-3.0-or-later
// Native counterpart of GPU_OpenGL.cpp, Copyright 2016-2026 melonDS team.
#pragma once
#include "NDS.h"
#include "ambient_melonds_renderer2d.h"
#include "ambient_vulkan_aux_inputs.h"
#include "ambient_vulkan_display_target.h"

namespace ambient::melonds::vk {

struct EmulatorQueue {
    VkPhysicalDevice physical=VK_NULL_HANDLE;
    VkDevice device=VK_NULL_HANDLE;
    VkQueue queue=VK_NULL_HANDLE;
    uint32_t family=0;
    void* handle=nullptr;
    NativeFrameSlot::QueueLock lock=nullptr,unlock=nullptr;
    std::shared_ptr<VulkanQueueHealth> health{};
    bool valid() const noexcept{return physical&&device&&queue&&lock&&unlock;}
    bool lost() const noexcept{return health&&health->lost();}
    VkResult observe(VkResult r) const noexcept{return health?health->observe(r):r;}
    template<class Operation> VkResult run(Operation&& operation) const noexcept {
        return health?health->run(operation):operation();
    }
    VkResult idle() const noexcept {
        if(!valid())return VK_ERROR_INITIALIZATION_FAILED;
        VulkanQueueHealth local;
        auto& state=health?*health:local;
        return state.idle([&]{lock(handle);},[&]{unlock(handle);},
            [&]{return vkQueueWaitIdle(queue);});
    }
    VkResult submit(NativeFrameSlot& frame) const noexcept {
        if(lost())return VK_ERROR_DEVICE_LOST;
        return observe(frame.submit(queue,handle,lock,unlock,health.get()));
    }
};

// Actual melonDS top-level Renderer implementation. The wrapper supplies
// a recording frame before NDS::RunFrame and submits it after composition.
// All persistent engine targets share that queue. Capture CPU reads are
// the only mandatory mid-frame fence wait.
class EmulatorRenderer final : public ::melonDS::Renderer {
public:
    EmulatorRenderer(::melonDS::NDS& nds,EmulatorQueue queue,unsigned scale,bool better)
        :Renderer(nds.GPU),queue_(queue),scale_(scale),better_(better){}
    ~EmulatorRenderer() override {
        // The wrapper must discard any active recording before destroying.
        // Do not query a lost device again, or idle a queue that this
        // renderer has never submitted work to.
        const auto retirement=status()==VK_ERROR_DEVICE_LOST?VK_ERROR_DEVICE_LOST:
            releaseProof_==VK_SUCCESS?VK_SUCCESS:
            used_&&queue_.valid()?queue_.idle():VK_NOT_READY;
        release(retirement);
    }
    bool Init() override {
        if(status()==VK_ERROR_DEVICE_LOST||initialized_||!queue_.valid()||!scale_||scale_>16)return false;
        const auto device=queue_.device;
        const auto physical=queue_.physical;
        VkPhysicalDeviceProperties properties{};
        status_=queue_.run([&]{
            vkGetPhysicalDeviceProperties(physical,&properties);
            return VK_SUCCESS;
        });
        if(status_!=VK_SUCCESS)return false;
        if(properties.limits.maxUniformBufferRange<sizeof(DsScanlineConfig)||
           properties.limits.maxColorAttachments<2||properties.limits.maxImageDimension2D<256u*scale_){
            status_=VK_ERROR_FEATURE_NOT_PRESENT;return false;
        }
        VkPipelineCacheCreateInfo cache{};
        cache.sType=VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO;
        // A newly constructed renderer shares device health with the
        // existing output ring and any renderer being replaced. Observe
        // each initialization boundary, not just the final result.
        status_=queue_.run([&]{return acquireHandle(pipelineCache_,[&](auto* out){
            return vkCreatePipelineCache(device,&cache,nullptr,out);});});
        if(status_==VK_SUCCESS)status_=queue_.run([&]{return captures_.initialize(physical,device,pipelineCache_,scale_,
            generated::capture,generated::capture_downscale,256ull*1024*1024,queue_.health.get());});
        if(status_==VK_SUCCESS)status_=queue_.run([&]{return display_.initialize(physical,device,pipelineCache_,scale_,generated::display,queue_.health.get());});
        if(status_==VK_SUCCESS)status_=queue_.run([&]{return aux_.initialize(physical,device,queue_.health.get());});
        if(status_==VK_SUCCESS){
            VkSamplerCreateInfo ci{};
            ci.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
            ci.magFilter=ci.minFilter=VK_FILTER_NEAREST;ci.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;
            ci.addressModeU=ci.addressModeV=ci.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
            status_=queue_.run([&]{return acquireHandle(sampler_,[&](auto* out){return vkCreateSampler(device,&ci,nullptr,out);});});
        }
        if(status_==VK_SUCCESS)status_=queue_.run([&]{return syncFrame_.initialize(physical,device,queue_.family,{1024*1024,16,16,64},UINT64_MAX,nullptr,queue_.health.get());});
        if(status_==VK_SUCCESS)status_=queue_.run([&]{return initializeReadback();});
        if(status_==VK_SUCCESS){
            try{
                Rend3D=std::make_unique<EmulatorRenderer3D>(GPU.GPU3D,physical,device,pipelineCache_,scale_,better_,queue_.health);
                Rend2D_A=std::make_unique<EmulatorRenderer2D>(GPU.GPU2D_A,physical,device,pipelineCache_,scale_,queue_.health);
                Rend2D_B=std::make_unique<EmulatorRenderer2D>(GPU.GPU2D_B,physical,device,pipelineCache_,scale_,queue_.health);
            }catch(const std::bad_alloc&){status_=VK_ERROR_OUT_OF_HOST_MEMORY;}
            // Preserve the actual Vulkan result from a failed child instead
            // of turning device loss into a retryable initialization error.
            auto initializeChild=[&](auto& child){
                return queue_.run([&]{
                    if(child.Init())return VK_SUCCESS;
                    const auto result=child.status();
                    return result==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:result;
                });
            };
            if(status_==VK_SUCCESS)status_=initializeChild(scene());
            if(status_==VK_SUCCESS)status_=initializeChild(main());
            if(status_==VK_SUCCESS)status_=initializeChild(sub());
        }
        status_=queue_.observe(status_);
        if(status_!=VK_SUCCESS){release();return false;}
        initialized_=true;clearRegisters();return true;
    }
    void Reset() override {
        if(!initialized_||status()==VK_ERROR_DEVICE_LOST)return;
        if(frame_){fail(VK_ERROR_INITIALIZATION_FAILED);return;}
        if(!used_){clearRegisters();return;}
        // A checked load has already retired the old renderer before
        // changing CPU/GPU memory. No second fallible idle is necessary.
        const auto r=releaseProof_==VK_SUCCESS?VK_SUCCESS:queue_.idle();
        if(r!=VK_SUCCESS){fail(r);return;}
        release(r);status_=VK_SUCCESS;
        if(!Init())fail(VK_ERROR_INITIALIZATION_FAILED);
    }
    // Called after the engine has synchronized and cleared its capture
    // mappings, before ownership of this renderer can change. Normal
    // replacement must be deferred on nonterminal queue failures.
    bool PrepareRendererRelease(bool allowLostDevice) noexcept override {
        if(frame_){fail(VK_ERROR_INITIALIZATION_FAILED);return false;}
        if(status()==VK_ERROR_DEVICE_LOST)return allowLostDevice;
        if(releaseProof_==VK_SUCCESS||!used_)return true;
        const auto r=queue_.idle();
        if(r==VK_SUCCESS){releaseProof_=r;return true;}
        // Transient retirement failures must not poison later capture readback.
        if(r==VK_ERROR_DEVICE_LOST)fail(r);
        return r==VK_ERROR_DEVICE_LOST&&allowLostDevice;
    }
    // Checked ownership changes have a retry boundary outside retro_run.
    // Preserve all GPU owner flags until accepted writes are materialized.
    bool PrepareCaptureTransfer(bool allowLostDevice,bool allowCaptureDiscard,bool& discarded) noexcept override {
        discarded=false;
        if(frame_)return false;
        if(status()==VK_ERROR_DEVICE_LOST){
            discarded=allowLostDevice&&submittedCoverage_.anyPending();
            return allowLostDevice;
        }
        if(!initialized_)return true;
        if(status()==VK_SUCCESS){
            for(unsigned bank=0;bank<4&&status()==VK_SUCCESS;++bank)
                SyncAmbientCaptureBank(bank);
        }else if(submittedCoverage_.anyPending()&&captures_.hasSubmittedCheckpoint()){
            // A previous one-shot recovery may have failed allocating or
            // waiting on the independent readback slot. Only this explicit
            // transfer boundary re-arms it, never a nested CPU callback.
            recoveryAttempted_=false;
            recoverSubmittedCaptures();
        }
        if(status()==VK_ERROR_DEVICE_LOST){
            discarded=allowLostDevice&&submittedCoverage_.anyPending();
            return allowLostDevice;
        }
        // Speculative writes in an abandoned frame are not recoverable.
        const bool ready=!submittedCoverage_.anyPending()&&
            (status()!=VK_SUCCESS||!coverage_.anyPending());
        if(ready||!allowCaptureDiscard)return ready;
        // Only a forced context teardown can discard unresolved data.
        // The engine still owns all mappings, and its second queue gate
        // must independently prove retirement before installing a renderer.
        discarded=true;
        fail(VK_ERROR_INITIALIZATION_FAILED);
        recoveryAttempted_=true;
        return true;
    }
    void PreSavestate() override {
        hadCaptureAtSave_=false;
        for(unsigned block=0;block<16;++block)
            hadCaptureAtSave_|=GPU.GetCaptureBlock_LCDC(block<<15)>=0;
    }
    void PostSavestate() override{Reset();}
    void PostSavestate(bool saving) override {
        if(!saving){Reset();return;}
        // Saving already synchronized capture VRAM and cleared its high-
        // resolution mapping flags. Do not recreate GPU pipelines, images
        // or texture pools on every rewind snapshot. The next 2D/3D work
        // must resolve the now ordinary VRAM sources again.
        if(hadCaptureAtSave_){
            if(Rend2D_A)main().captureChanged();
            if(Rend2D_B)sub().captureChanged();
            if(Rend3D)scene().captureChanged();
        }
        coverage_.reset();submittedCoverage_.reset();hadCaptureAtSave_=false;
    }
    // Wrapper entry points call this before any serialization or load.
    // Legacy renderers use the default no-op hook.
    bool PrepareAmbientSavestate(bool saving) noexcept override {
        if(!initialized_||frame_||status()!=VK_SUCCESS)return false;
        if(!saving)return PrepareRendererRelease(false)&&status()==VK_SUCCESS;
        bool discarded=false;
        return PrepareCaptureTransfer(false,false,discarded)&&
            !discarded&&status()==VK_SUCCESS;
    }
    // Stop can happen from inside NDS::RunFrame. The current frame's
    // resources must survive until the wrapper has submitted/retired it.
    void Stop() override{}
    void SetRenderSettings(::melonDS::RendererSettings& settings) override {
        if(status()==VK_ERROR_DEVICE_LOST)return;
        const auto scale=unsigned(settings.ScaleFactor);
        if(scale==scale_&&settings.BetterPolygons==better_)return;
        // Changing scale loses high-resolution capture history unless the
        // engine synchronizes it first. The wrapper must do that before
        // replacing the renderer; reject a live mutation.
        if(used_||frame_||!scale||scale>16){fail(VK_ERROR_INITIALIZATION_FAILED);return;}
        scale_=scale;better_=settings.BetterPolygons;
        release();if(!Init())fail(VK_ERROR_INITIALIZATION_FAILED);
    }
    bool beginFrame(NativeFrameSlot& frame) {
        if(!initialized_||!checkChildren()||frame_)return false;
        if(const auto admission=frame.recordingStatus();admission!=VK_SUCCESS){fail(admission);return false;}
        releaseProof_=VK_NOT_READY;
        frame_=&frame;used_=true;
        lastLine_=lastCapture_=lastDrawn_=0;auxDirtyRows_={};auxCapture_=-1;
        cpuBackedCaptures_.reset();captureMapped_=false;allocatedCaptureKey_=64;
        if(!display_.beginFrame()||!captures_.prepare(frame.command())||
           !scene().bindFrame(frame,captures_.sampled128(),captures_.sampled256(),
                [](void* context) noexcept {
                    return static_cast<EmulatorRenderer*>(context)->retireRecording();
                },this)||
           !main().bindFrame(frame,captures_,scene())||!sub().bindFrame(frame,captures_,scene())){
            // Preserve a child device-loss result even when bind failed
            // before the remaining children could be attached.
            if(checkChildren())fail(VK_ERROR_INITIALIZATION_FAILED);
            return false;
        }
        if(!aux_.view()){
            auto r=aux_.update(frame.command(),frame.uploads(),0,auxWords_[0].data(),256);
            if(r==VK_SUCCESS)r=aux_.update(frame.command(),frame.uploads(),1,auxWords_[1].data(),192);
            if(r!=VK_SUCCESS){fail(r);return false;}
        }
        if(!scene().view()||restart3D_){scene().RenderFrame();restart3D_=false;}
        return checkChildren();
    }
    // Called after NDS::RunFrame. Handles the emulator's blank-frame path
    // without publishing an incomplete image from the previous frame.
    bool finishFrame() {
        if(!initialized_||!checkChildren()||!active())return false;
        if(!display_.view()){
            const auto r=recordDisplay(lastLine_,192,false);
            if(r!=VK_SUCCESS){fail(r);return false;}
        }
        outputView_=display_.view();
        unbindFrame();
        return outputView_!=VK_NULL_HANDLE;
    }
    // A successful submission is ordered with all earlier submissions
    // on the same queue. Save only CPU-side coverage/layout metadata.
    void captureSubmissionAccepted() noexcept {
        // A raw accepted submission is evidence of pending writes even
        // if shared device loss was reported after queue acceptance.
        // Never overwrite the previous ledger from a locally failed,
        // potentially speculative recording.
        if(status_!=VK_SUCCESS)return;
        submittedCoverage_=coverage_;
        if(status()==VK_SUCCESS)(void)captures_.checkpointSubmitted();
        else captures_.invalidateSubmittedCheckpoint();
    }
    // A discarded command buffer may contain transitions which never
    // executed. Recover only previously submitted rows while the device
    // is still usable. Never claim that unsubmitted writes survived.
    void abortFrame(VkResult cause=VK_ERROR_INITIALIZATION_FAILED) noexcept {
        fail(cause);
        // A nested 2D/3D callback can report device loss after another
        // failure was latched. Observe it before capture recovery.
        (void)checkChildren();
        unbindFrame();
        recoverSubmittedCaptures();
        captures_.invalidateRecording();
        display_.invalidateRecording();
    }
    void unbindFrame() noexcept {
        if(Rend3D)scene().unbindFrame();
        if(Rend2D_A)main().unbindFrame();
        if(Rend2D_B)sub().unbindFrame();
        frame_=nullptr;
    }
    VkResult status() const noexcept{return queue_.lost()?VK_ERROR_DEVICE_LOST:status_;}
    VkImageView outputView() const noexcept{return status()==VK_SUCCESS?outputView_:VK_NULL_HANDLE;}
    bool GetFramebuffers(void** top,void** bottom) override {
        if(top)*top=outputView()?&outputView_:nullptr;
        if(bottom)*bottom=nullptr;
        return false;
    }
    void DrawScanline(uint32_t line) override {
        if(!active()||line>=192)return;
        const DisplayRegisters next{GPU.GPU2D_A.DispCnt,GPU.GPU2D_B.DispCnt,GPU.CaptureCnt,
                                    GPU.MasterBrightnessA,GPU.MasterBrightnessB,bool(GPU.ScreensEnabled)};
        const bool nextMapped=captureDestinationMapped(next.capture,GPU.CaptureEnable,GPU.VRAMMap_LCDC);
        const auto mapping=captureMappingTransition(line,captureMapped_,allocatedCaptureKey_,nextMapped,next.capture);
        // Flush the old destination and its consumers before the engine
        // synchronizes/retires overlaps and publishes the new block flags.
        if(mapping.flush){
            auto r=flushDisplayThrough(int(line));
            if(r==VK_SUCCESS)r=flushCaptureThrough(int(line));
            if(r!=VK_SUCCESS){fail(r);return;}
        }
        if(mapping.refresh){
            GPU.RefreshAmbientCaptureMapping();
            if(status()!=VK_SUCCESS)return;
        }
        // An unmapped destination cannot produce a capture. Display-mode
        // VRAM/FIFO inputs are still required independently of capture.
        const auto inputs=displayLineInputs(next,line,nextMapped,GPU.GPU3D.GetRenderXPos());
        // Before choosing a GPU source or taking a raw VRAM snapshot,
        // materialize any earlier capture rows this scanline will read.
        // Non-overlapping same-bank captures still use the batched path.
        if(captureMapped_&&captureReadDependsOnPendingRows(registers_,inputs,
                unsigned(lastCapture_),line,((next.a>>16)&3u)==2?256u:((next.capture>>20)&3u)?256u:128u)){
            auto r=flushDisplayThrough(int(line));
            if(r==VK_SUCCESS)r=flushCaptureThrough(int(line));
            if(r!=VK_SUCCESS){fail(r);return;}
        }
        const int nextAux=resolveAuxCapture(inputs);
        if(status()!=VK_SUCCESS){recoverSubmittedCaptures();return;}
        auto boundary=displayBoundary(registers_,next,GPU.CaptureEnable);
        if(auxCapture_!=nextAux){
            boundary.render=true;
            boundary.capture|=GPU.CaptureEnable;
        }
        main().setPartialRender(boundary.render);sub().setPartialRender(boundary.render);
        main().DrawScanline(line);
        if(!checkChildren())return;
        sub().DrawScanline(line);
        if(!checkChildren())return;
        if(boundary.render&&int(line)>lastLine_){
            auto r=recordDisplay(lastLine_,int(line),registers_.screensEnabled);
            if(r!=VK_SUCCESS){fail(r);return;}
            lastLine_=line;
        }
        if(boundary.capture&&int(line)>lastCapture_){
            auto r=flushCaptureThrough(int(line));
            if(r!=VK_SUCCESS){fail(r);return;}
        }
        registers_=next;captureMapped_=nextMapped;auxCapture_=nextAux;displayConfig_.uScreenSwap[line]=GPU.ScreenSwap;
        if(inputs.captureA)captureConfig_.uSrcAOffset[line]=inputs.captureX;
        if(inputs.vram&&auxCapture_<0){
            auto* dst=auxWords_[0].data()+inputs.wordOffset;
            if(GPU.VRAMMap_LCDC&(1u<<inputs.bank)){
                // Partial and 128px captures are not a valid large GPU
                // source. Synchronize before taking the raw row snapshot.
                const unsigned flags=GPU.GetAmbientCaptureFlags(inputs.bank,inputs.wordOffset/16384);
                // The raw row can be coherent even when a different row
                // of this capture is dirty. Keep the CPU's general VRAM
                // read/write contract, but avoid a needless GPU fence for
                // a display snapshot of unrelated native bytes.
                const bool pending=pendingCaptureLines(inputs.bank,flags&3u,(flags>>6)&3u)&&
                    captureReadDependsOnPendingRows(registers_,inputs,unsigned(lastCapture_),unsigned(lastDrawn_),256);
                if(pending||captureRawRowNeedsSync(coverage_,inputs.bank,flags,inputs.wordOffset))
                    GPU.SyncVRAM_LCDC((inputs.bank<<17)|inputs.wordOffset*2,false);
                if(status()!=VK_SUCCESS)return;
                std::memcpy(dst,GPU.VRAM[inputs.bank]+inputs.wordOffset*2,512);
            }else std::memset(dst,0,512);
            // A nested SyncVRAMCapture may have uploaded earlier rows.
            // Mark this row only after its new CPU snapshot exists.
            auxDirtyRows_[0].set(inputs.wordOffset/256);
        }
        if(inputs.fifo){
            std::memcpy(auxWords_[1].data()+line*256,GPU.DispFIFOBuffer,512);
            auxDirtyRows_[1].set(line);
        }
        lastDrawn_=line+1;
        if(cpuBackedCaptures_.contains(registers_.capture)&&GPU.CaptureEnable){
            // CPU writes retired the high-resolution mapping. Keep later
            // capture rows visible to CPU reads without resurrecting it.
            auto r=flushDisplayThrough(lastDrawn_);
            if(r==VK_SUCCESS)r=flushCaptureThrough(lastDrawn_);
            if(r!=VK_SUCCESS){fail(r);return;}
        }
        boundUploadPressure();
    }
    void DrawSprites(uint32_t line) override {
        if(!active()||line>=192)return;
        main().DrawSprites(line);
        if(!checkChildren())return;
        sub().DrawSprites(line);
        if(checkChildren())boundUploadPressure();
    }
    void VBlank() override {
        if(!active())return;
        main().VBlank();
        if(!checkChildren())return;
        sub().VBlank();
        if(!checkChildren())return;
        auto r=recordDisplay(lastLine_,192,registers_.screensEnabled);
        if(r==VK_SUCCESS)lastLine_=192;
        if(r==VK_SUCCESS&&GPU.CaptureEnable)r=flushCaptureThrough(192);
        if(r!=VK_SUCCESS){fail(r);return;}
        lastLine_=192;lastCapture_=192;
    }
    void VBlankEnd() override{}
    void Start3DRendering() override {
        if(!active())return;
        // A 3D frame can require one immutable descriptor set per
        // polygon plus clear/final-pass sets. Retire preceding 2D work
        // at the callback boundary before reserving this worst case.
        boundUploadPressure(true);
        if(status()!=VK_SUCCESS)return;
        scene().RenderFrame();if(!checkChildren())return;
        boundUploadPressure();
    }
    void Finish3DRendering() override {}
    void Restart3DRendering() override {
        if(frame_)Start3DRendering();else restart3D_=true;
    }
    void AllocCapture(uint32_t bank,uint32_t start,uint32_t size) override {
        AllocCapture(bank,start,size,false);
    }
    void AllocCapture(uint32_t bank,uint32_t start,uint32_t size,bool preserve) override {
        if(queue_.lost()){fail(VK_ERROR_DEVICE_LOST);return;}
        if(!coverage_.allocate(bank,start,size,preserve)){fail(VK_ERROR_INITIALIZATION_FAILED);return;}
        // CPU mapping changes also constrain which older GPU rows may be recovered.
        (void)submittedCoverage_.allocate(bank,start,size,preserve);
        cpuBackedCaptures_.clear(bank,start,size);
        allocatedCaptureKey_=bank|(start<<2)|(size<<4);
        if(Rend2D_A)main().captureChanged();
        if(Rend2D_B)sub().captureChanged();
        if(Rend3D)scene().captureChanged();
    }
    // LCDC mappings can change between scanlines, including to ARM7
    // memory which does not invoke the normal capture synchronization.
    bool PrepareCaptureBankRemap(uint32_t bank) noexcept override {
        if(status()==VK_SUCCESS&&frame_&&lastDrawn_>0){
            const auto c=registers_.capture;
            if((captureMapped_&&((c>>16)&3u)==bank)||((registers_.a>>18)&3u)==bank){
                auto r=flushDisplayThrough(lastDrawn_);
                if(r==VK_SUCCESS)r=flushCaptureThrough(lastDrawn_);
                if(r!=VK_SUCCESS)fail(r);
            }
        }
        SyncAmbientCaptureBank(bank);
        return true;
    }
    void SyncAmbientCaptureBank(uint32_t bank) noexcept override {
        if(!initialized_||bank>=4)return;
        if(queue_.lost()){fail(VK_ERROR_DEVICE_LOST);return;}
        if(status_==VK_SUCCESS){
            // SyncAll normally runs outside retro_run. If it is invoked
            // during a frame, materialize this bank's pending scanlines.
            const auto c=registers_.capture;
            if(((c>>16)&3u)==bank&&pendingCaptureLines(bank,(c>>18)&3u,(c>>20)&3u)){
                const auto end=std::min(lastDrawn_,int(CaptureCoverage::height((c>>20)&3u)));
                auto r=flushDisplayThrough(end);
                if(r==VK_SUCCESS)r=flushCaptureThrough(end);
                if(r!=VK_SUCCESS)fail(r);
            }
            if(status_==VK_SUCCESS){
                CaptureReadbackBatch batch;
                if(!buildCaptureBankBatch(bank,batch))fail(VK_ERROR_INITIALIZATION_FAILED);
                else if(batch.count)syncCaptureBatch(batch);
            }
        }
        if(status_!=VK_SUCCESS)recoverSubmittedCaptures();
    }
    bool AmbientCaptureMetadata() const noexcept override{return true;}
    bool CaptureFullyCovered(uint32_t bank,uint32_t start,uint32_t size) const noexcept override {
        return status()==VK_SUCCESS&&coverage_.fullyCovered(bank,start,size);
    }
    // Replacement by another capture is not a CPU write. The engine
    // has already synchronized the old rows and is retiring its flags.
    void RetireCapture(uint32_t bank,uint32_t start,uint32_t len) noexcept override {
        if(status()!=VK_SUCCESS)recoverSubmittedCaptures();
        coverage_.invalidate(bank,start,len);submittedCoverage_.invalidate(bank,start,len);
        if(allocatedCaptureKey_==(bank|(start<<2)|(len<<4)))allocatedCaptureKey_=64;
        if(Rend2D_A)main().captureChanged();
        if(Rend2D_B)sub().captureChanged();
        if(Rend3D)scene().captureChanged();
    }
    void InvalidateCapture(uint32_t bank,uint32_t start,uint32_t len) noexcept override {
        // Called before CPU writes change the raw VRAM and before the
        // engine clears the old high-resolution mapping. Finish any
        // consumers of that mapping with the old inputs first.
        if(status()==VK_SUCCESS&&frame_&&lastDrawn_>0&&lastLine_<192){
            auto r=main().flushThrough(lastDrawn_);
            if(r==VK_SUCCESS)r=sub().flushThrough(lastDrawn_);
            if(r==VK_SUCCESS&&lastDrawn_>lastLine_){
                r=recordDisplay(lastLine_,lastDrawn_,registers_.screensEnabled);
                if(r==VK_SUCCESS)lastLine_=lastDrawn_;
            }
            if(r==VK_SUCCESS&&GPU.CaptureEnable)r=flushCaptureThrough(lastDrawn_);
            if(r!=VK_SUCCESS)fail(r);
        }
        // A failed synchronization must attempt recovery before the CPU
        // changes VRAM and invalidates the last accepted capture mapping.
        if(status()!=VK_SUCCESS)recoverSubmittedCaptures();
        coverage_.invalidate(bank,start,len);submittedCoverage_.invalidate(bank,start,len);
        // Also covers writes before DrawScanline(0) has latched CaptureCnt.
        if(GPU.CaptureEnable)cpuBackedCaptures_.mark(bank,start,len);
        if(Rend2D_A)main().captureChanged();
        if(Rend2D_B)sub().captureChanged();
        if(Rend3D)scene().captureChanged();
    }
    bool CaptureSyncPending(uint32_t bank,uint32_t start,uint32_t len) const noexcept override {
        if(!initialized_||status()==VK_ERROR_DEVICE_LOST)return false;
        if(status_!=VK_SUCCESS)
            return submittedCoverage_.pending(bank,start,len);
        return coverage_.pending(bank,start,len)||pendingCaptureLines(bank,start,len);
    }
    void SyncVRAMCapture(uint32_t bank,uint32_t start,uint32_t len,bool complete) override {
        if(!initialized_)return;
        if(queue_.lost()){fail(VK_ERROR_DEVICE_LOST);return;}
        if(status_!=VK_SUCCESS){recoverSubmittedCaptures();return;}
        // The upstream callback can also occur during save-state or
        // renderer switching, outside retro_run. Use a separate slot then.
        // Do not overwrite VRAM with rows that the capture has not produced.
        (void)complete;
        // The CPU can read an LCDC capture before the VBlank batch.
        // Flush only the already emulated scanlines, keeping the rest
        // of the frame's compositor and capture ordering intact.
        if(pendingCaptureLines(bank,start,len)){
            const int end=std::min(lastDrawn_,int(CaptureCoverage::height(len)));
            auto result=flushDisplayThrough(end);
            if(result==VK_SUCCESS)result=flushCaptureThrough(end);
            if(result!=VK_SUCCESS){fail(result);recoverSubmittedCaptures();return;}
        }
        CaptureReadbackBatch batch;
        if((coverage_.pending(bank,start,len)&&!recoverableOwner(bank,start,len))||
           !batch.append(bank,start,len,coverage_)){
            fail(VK_ERROR_INITIALIZATION_FAILED);recoverSubmittedCaptures();return;
        }
        if(batch.count)syncCaptureBatch(batch);
    }

private:
    bool liveCaptureOwner(unsigned bank,unsigned start,unsigned size) const noexcept {
        if(bank>=4||start>=4||size>=4)return false;
        for(unsigned i=0;i<(size?size:1u);++i)
            if(!captureFlagsMatch(GPU.GetAmbientCaptureFlags(bank,(start+i)&3u),bank,start,size))
                return false;
        return true;
    }
    bool recoverableOwner(unsigned bank,unsigned start,unsigned size) const noexcept {
        if(bank>=4)return false;
        unsigned flags[4]{};
        for(unsigned block=0;block<4;++block)flags[block]=GPU.GetAmbientCaptureFlags(bank,block);
        return recoverableCaptureOwner(cpuBackedCaptures_,flags,bank,start,size);
    }
    bool buildRecoveryBankBatch(unsigned bank,CaptureReadbackBatch& batch) const noexcept {
        if(bank>=4)return false;
        unsigned flags[4]{};
        for(unsigned block=0;block<4;++block)flags[block]=GPU.GetAmbientCaptureFlags(bank,block);
        unsigned candidates=0;
        for(unsigned start=0;start<4;++start)
            for(unsigned size=0;size<4;++size)
                if(coverage_.pending(bank,start,size)&&
                   recoverableCaptureOwner(cpuBackedCaptures_,flags,bank,start,size))
                    candidates|=1u<<(start*4+size);
        const auto selected=disjointRecoveryOwners(candidates);
        for(unsigned i=0;i<16;++i)
            if((selected&(1u<<i))&&!batch.append(bank,i/4,i%4,coverage_))return false;
        return true;
    }
    bool buildCaptureBankBatch(unsigned bank,CaptureReadbackBatch& batch) const noexcept {
        if(bank>=4)return false;
        unsigned flags[4]{};
        for(unsigned block=0;block<4;++block)flags[block]=GPU.GetAmbientCaptureFlags(bank,block);
        return planLiveCaptureBank(bank,flags,coverage_,batch);
    }
    // The capture slot owns all upload/descriptor data until retirement.
    // Every request reserves a distinct slice of the existing readback
    // buffer; the persistent downscale image is reused in queue order.
    void syncCaptureBatch(const CaptureReadbackBatch& batch) noexcept {
        if(queue_.lost()){fail(VK_ERROR_DEVICE_LOST);return;}
        if(!batch.count)return;
        // Standalone readback invalidates a previously cached retirement proof.
        releaseProof_=VK_NOT_READY;used_=true;
        auto* slot=frame_?frame_:&syncFrame_;
        const bool standalone=!frame_;
        auto r=queue_.run([&]{return standalone?slot->begin(UINT64_MAX,queue_.health.get()):slot->recordingStatus();});
        VkDeviceSize offset{};
        const bool rawNative=scale_==1;
        if(r==VK_SUCCESS&&!rawNative)r=queue_.run([&]{return slot->uploads().appendUnitQuad(offset);});
        for(unsigned i=0;i<batch.count&&r==VK_SUCCESS;++i){
            const auto& q=batch.requests[i];
            r=queue_.run([&]{return captures_.recordVramSync(slot->command(),q.bank,q.start,q.size,
                slot->uploads().buffer(),offset,slot->descriptors(),readback_,
                q.offset,readbackBytes_,&q.rows,rawNative);});
        }
        if(r==VK_SUCCESS){
            r=queue_.submit(*slot);
            if(slot->submissionAccepted())captureSubmissionAccepted();
        }
        if(r==VK_SUCCESS)r=queue_.run([&]{return slot->wait(UINT64_MAX,queue_.health.get());});
        if(r==VK_SUCCESS&&!readbackCoherent_){
            VkMappedMemoryRange range{};
            range.sType=VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;range.memory=readbackMemory_;
            range.size=mappedPrefixSize(batch.bytes,readbackAllocationBytes_,readbackAtom_);
            r=range.size?queue_.run([&]{return vkInvalidateMappedMemoryRanges(queue_.device,1,&range);}):VK_ERROR_INITIALIZATION_FAILED;
        }
        // Observe shared loss before exposing mapped readback to emulated VRAM.
        r=queue_.observe(r);
        for(unsigned i=0;i<batch.count&&r==VK_SUCCESS;++i){
            const auto& q=batch.requests[i];
            if(queue_.lost()){r=VK_ERROR_DEVICE_LOST;break;}
            if(!applyVramSyncSelected(q.bank,q.start,q.size,q.rows,
                static_cast<const uint8_t*>(readbackMap_)+q.offset,q.bytes,
                GPU.VRAM[q.bank],128*1024,[&](unsigned first,unsigned n){
                    for(unsigned j=first;j<first+n;++j)GPU.VRAMDirty[q.bank][j]=true;
                },rawNative))r=VK_ERROR_INITIALIZATION_FAILED;
            if(r==VK_SUCCESS){
                coverage_.synchronized(q.bank,q.start,q.size);
                submittedCoverage_.synchronized(q.bank,q.start,q.size);
            }
        }
        if(r==VK_SUCCESS&&!standalone)r=queue_.run([&]{return slot->begin(UINT64_MAX,queue_.health.get());});
        r=queue_.observe(r);
        if(r!=VK_SUCCESS){
            // A capture command may fail before the slot itself learns of
            // device loss. Do not reset its pool on a known lost device.
            if(standalone&&r!=VK_ERROR_DEVICE_LOST&&slot->command()){
                const auto discard=queue_.run([&]{return slot->discard(queue_.health.get());});
                if(discard==VK_ERROR_DEVICE_LOST)r=discard;
            }
            fail(r);
            recoverSubmittedCaptures();
        }
    }

    // The failed renderer will not run another frame. Preserve the last
    // accepted writes still owned by the engine before it clears flags.
    // CPU writes/retired mappings have already invalidated both ledgers.
    void recoverSubmittedCaptures() noexcept {
        if(queue_.lost()){fail(VK_ERROR_DEVICE_LOST);return;}
        if(recoveryAttempted_||status_==VK_SUCCESS)return;
        if(status_==VK_ERROR_DEVICE_LOST||!submittedCoverage_.anyPending()||
           !captures_.hasSubmittedCheckpoint()){recoveryAttempted_=true;return;}
        // A CPU read/write may trigger this before the wrapper's Abort.
        // Keep speculative frame resources alive until callbacks unwind.
        auto* interrupted=frame_;
        // A nested CPU synchronization can fail inside a renderer callback
        // which still holds the recording command buffer. Leave its pool
        // intact until the outer wrapper aborts. The failed frame is never
        // submitted, and the independent recovery slot only uses layouts
        // from the last accepted submission.
        const auto idle=queue_.idle();
        if(idle!=VK_SUCCESS){fail(idle);return;}
        // No recovery recording has started. Transient idle failure is retryable.
        recoveryAttempted_=true;
        if(!captures_.restoreSubmitted())return;
        coverage_=submittedCoverage_;
        const auto failure=status_;
        // The usual readback slot may itself have failed. Queue idle is
        // established before recycling any command/fence resources.
        syncFrame_.reset(idle);
        const auto init=queue_.run([&]{return syncFrame_.initialize(queue_.physical,queue_.device,queue_.family,{1024*1024,16,16,64},UINT64_MAX,nullptr,queue_.health.get());});
        if(init!=VK_SUCCESS){fail(init);return;}
        // Recovery uses the independent sync slot, never the aborted
        // frontend slot. The one-shot guard prevents recursive recovery.
        frame_=nullptr;
        status_=VK_SUCCESS;
        for(unsigned bank=0;bank<4&&status_==VK_SUCCESS;++bank){
            CaptureReadbackBatch batch;
            // Ambiguous physical owners are excluded before admission;
            // other non-overlapping owners remain independently recoverable.
            if(buildRecoveryBankBatch(bank,batch)&&batch.count)syncCaptureBatch(batch);
        }
        if(queue_.lost())status_=VK_ERROR_DEVICE_LOST;
        else if(status_!=VK_ERROR_DEVICE_LOST)status_=failure;
        frame_=interrupted;
    }
    bool pendingCaptureLines(unsigned bank,unsigned start,unsigned size) const noexcept {
        if(!frame_||!frame_->command()||!captureMapped_||
           !coverage_.rows(bank,start,size))return false;
        const auto c=registers_.capture;
        return ((c>>16)&3u)==bank&&((c>>18)&3u)==start&&((c>>20)&3u)==size&&
            lastCapture_<std::min(lastDrawn_,int(CaptureCoverage::height(size)));
    }
    EmulatorRenderer2D& main() noexcept{return static_cast<EmulatorRenderer2D&>(*Rend2D_A);}
    EmulatorRenderer2D& sub() noexcept{return static_cast<EmulatorRenderer2D&>(*Rend2D_B);}
    EmulatorRenderer3D& scene() noexcept{return static_cast<EmulatorRenderer3D&>(*Rend3D);}
    bool active() noexcept {
        if(queue_.lost()){fail(VK_ERROR_DEVICE_LOST);return false;}
        if(status_!=VK_SUCCESS)return false;
        const auto admission=frame_?frame_->recordingStatus():VK_ERROR_INITIALIZATION_FAILED;
        if(admission!=VK_SUCCESS){fail(admission);return false;}
        return true;
    }
    bool checkChildren() noexcept {
        if(queue_.lost()){fail(VK_ERROR_DEVICE_LOST);return false;}
        // Also valid during partial initialization and abort: null owners
        // have no result, but any actual device loss takes precedence.
        for(auto status:{Rend2D_A?main().status():VK_SUCCESS,
                         Rend2D_B?sub().status():VK_SUCCESS,
                         Rend3D?scene().status():VK_SUCCESS})
            if(status!=VK_SUCCESS)fail(status);
        return status_==VK_SUCCESS;
    }
    void fail(VkResult r) noexcept{
        r=queue_.observe(r);
        // Device loss is terminal even if an earlier validation error was
        // recorded. Do not attempt a new recovery submission on that device.
        if(status_==VK_SUCCESS||r==VK_ERROR_DEVICE_LOST)
            status_=r==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:r;
        if(frame_)frame_->abandonRecording();
        outputView_=VK_NULL_HANDLE;
    }
    void clearRegisters() noexcept {
        registers_={};displayConfig_={};captureConfig_={};coverage_.reset();submittedCoverage_.reset();cpuBackedCaptures_.reset();
        captureMapped_=false;allocatedCaptureKey_=64;recoveryAttempted_=false;
        for(auto& words:auxWords_)words.fill(0);
        lastLine_=lastCapture_=lastDrawn_=0;auxDirtyRows_={};auxCapture_=-1;
        outputView_=VK_NULL_HANDLE;restart3D_=true;
    }
    void boundUploadPressure(bool before3D=false) noexcept {
        // Normal frames remain asynchronous; bound pathological scanline
        // churn in staging bytes AND the independent descriptor limits.
        if(!active())return;
        constexpr DescriptorCounts sceneReserve{DsFrameGeometry::maxPolygons+4,
            DsFrameGeometry::maxPolygons+4,DsFrameGeometry::maxPolygons*3+12};
        const bool descriptorPressure=frame_->descriptors().pressured()||
            (before3D&&!frame_->descriptors().hasCapacity(sceneReserve));
        if(frame_->uploads().used()<16ull*1024*1024&&!descriptorPressure)return;
        auto r=retireRecording();
        if(r==VK_SUCCESS&&before3D&&!frame_->descriptors().hasCapacity(sceneReserve))
            fail(VK_ERROR_OUT_OF_POOL_MEMORY);
    }
    // Safe at callback boundaries and during the 3D texture-decode phase:
    // persistent images retain their layout, and no render pass is open.
    // The slot and its command-buffer handle remain the same.
    VkResult retireRecording() noexcept {
        if(status()!=VK_SUCCESS)return status();
        const auto admission=frame_?frame_->recordingStatus():VK_ERROR_INITIALIZATION_FAILED;
        if(admission!=VK_SUCCESS){fail(admission);return admission;}
        const auto command=frame_->command();
        auto r=queue_.submit(*frame_);
        if(frame_->submissionAccepted())captureSubmissionAccepted();
        if(r==VK_SUCCESS)r=queue_.run([&]{return frame_->wait(UINT64_MAX,queue_.health.get());});
        if(r==VK_SUCCESS)r=queue_.run([&]{return frame_->begin(UINT64_MAX,queue_.health.get());});
        if(r==VK_SUCCESS&&frame_->command()!=command)r=VK_ERROR_INITIALIZATION_FAILED;
        if(r!=VK_SUCCESS)fail(r);
        return r;
    }
    int resolveAuxCapture(const DisplayLineInputs& inputs) noexcept {
        if(!inputs.vram||!(GPU.VRAMMap_LCDC&(1u<<inputs.bank)))return -1;
        unsigned flags[4]{};
        for(unsigned block=0;block<4;++block)flags[block]=GPU.GetAmbientCaptureFlags(inputs.bank,block);
        const unsigned block=inputs.wordOffset/16384;
        const auto owner=liveCaptureBlock(inputs.bank,flags,block);
        if(owner==LiveCaptureBlock::Invalid){fail(VK_ERROR_INITIALIZATION_FAILED);return -1;}
        if(owner==LiveCaptureBlock::Unowned)return -1;
        return resolveLargeCaptureRow(coverage_,inputs.bank,flags[block],inputs.wordOffset);
    }
    VkResult flushDisplayThrough(int end) {
        if(status()!=VK_SUCCESS)return status();
        if(end<=lastLine_)return VK_SUCCESS;
        auto r=main().flushThrough(end);
        if(status()!=VK_SUCCESS)return status();
        if(r==VK_SUCCESS)r=sub().flushThrough(end);
        if(status()!=VK_SUCCESS)return status();
        if(r==VK_SUCCESS)r=recordDisplay(lastLine_,end,registers_.screensEnabled);
        if(status()!=VK_SUCCESS)return status();
        if(r==VK_SUCCESS)lastLine_=end;
        return r;
    }
    VkResult updateAux() {
        if(!active())return status_;
        // Source selection belongs to the latched scanline chunk, not
        // the bank mapping at the later time when it is rendered.
        auto r=VK_SUCCESS;
        for(unsigned layer=0;layer<2;++layer){
            if(layer==0&&auxCapture_>=0)continue;
            if(auxDirtyRows_[layer].none())continue;
            r=aux_.updateDirtyRows(frame_->command(),frame_->uploads(),layer,
                auxDirtyRows_[layer],auxWords_[layer].data());
            if(r!=VK_SUCCESS)return r;
            auxDirtyRows_[layer].reset();
        }
        return r;
    }
    VkResult recordDisplay(int first,int last,bool enabled) {
        if(status()!=VK_SUCCESS)return status();
        if(first>=last)return first==last?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
        if(!active())return status_;
        // A disabled screen chunk is an attachment clear, not a sampled
        // draw. Keep dirty auxiliary rows pending for the next actual
        // consumer (recordCapture also calls updateAux independently).
        if(!enabled)return display_.record(frame_->command(),{},false,first,last,
            {},{},{},frame_->uploads(),frame_->descriptors(),0);
        auto r=updateAux();
        if(r!=VK_SUCCESS)return r;
        configureDisplay(displayConfig_,registers_,scale_,auxCapture_);
        const auto aux=displayAux(registers_.a,auxCapture_);
        const VkDescriptorImageInfo raw{sampler_,aux_.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        const auto auxiliary=aux.highres?captures_.sampled256():raw;
        VkDeviceSize offset{};
        r=frame_->uploads().appendClipQuad(offset);
        if(r!=VK_SUCCESS)return r;
        return display_.record(frame_->command(),displayConfig_,enabled,first,last,
            main().sampledOutput(),sub().sampledOutput(),auxiliary,
            frame_->uploads(),frame_->descriptors(),offset);
    }
    VkResult flushCaptureThrough(int end) {
        if(status()!=VK_SUCCESS)return status();
        if(end<=lastCapture_)return VK_SUCCESS;
        const int first=lastCapture_;
        // Advance before synchronization: SyncVRAMCapture must not
        // recursively re-record these same rows.
        lastCapture_=end;
        const auto r=recordCapture(first,end);
        if(status()!=VK_SUCCESS)return status();
        if(r!=VK_SUCCESS)return r;
        if(cpuBackedCaptures_.contains(registers_.capture)){
            const auto c=registers_.capture;
            const unsigned bank=(c>>16)&3u,start=(c>>18)&3u,size=(c>>20)&3u;
            if(coverage_.pending(bank,start,size)){
                SyncVRAMCapture(bank,start,size,false);
                // Failed readback may leave accepted GPU writes pending.
                // Keep both ledgers for recovery until synchronization succeeds.
                if(status()!=VK_SUCCESS)return status();
                // The callback is void; a successful status is not proof
                // that both ledgers were actually synchronized.
                if(coverage_.pending(bank,start,size)||submittedCoverage_.pending(bank,start,size))
                    return VK_ERROR_INITIALIZATION_FAILED;
                // Only newly captured rows may be copied on the next
                // scanline; previous rows can contain intervening CPU writes.
                coverage_.invalidate(bank,start,size);submittedCoverage_.invalidate(bank,start,size);
            }
        }
        return status();
    }
    VkResult recordCapture(int first,int last) {
        if(status()!=VK_SUCCESS)return status();
        if(first>=last)return first==last?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
        if(!captureMapped_)return VK_SUCCESS;
        if(!active())return status_;
        // A 64/128-line capture can finish before the display frame does.
        // Validate its actual interval before staging any auxiliary input.
        DsCapturePlan plan;
        if(!planCapture(registers_.a,registers_.capture,first,last,auxCapture_!=-1,plan))return VK_SUCCESS;
        auto r=updateAux();
        if(r!=VK_SUCCESS)return r;
        const auto a=(registers_.capture&(1u<<24))?scene().view():main().sampledOutput().imageView;
        const bool cpuBacked=cpuBackedCaptures_.contains(registers_.capture);
        if(cpuBacked&&!coverage_.rows(plan.dstBank,plan.dstOffset,plan.size))
            if(!coverage_.allocate(plan.dstBank,plan.dstOffset,plan.size,false))return VK_ERROR_INITIALIZATION_FAILED;
        // Never record a capture that cannot be tracked and synchronized.
        // CPU-backed rows intentionally lack engine GPU-ownership flags.
        if(!coverage_.rows(plan.dstBank,plan.dstOffset,plan.size)||
           (!cpuBacked&&!liveCaptureOwner(plan.dstBank,plan.dstOffset,plan.size)))
            return VK_ERROR_INITIALIZATION_FAILED;
        r=captures_.record(frame_->command(),registers_.a,registers_.capture,first,last,
            auxCapture_!=-1,captureConfig_,a,aux_.view(),frame_->uploads(),frame_->descriptors());
        if(r==VK_SUCCESS&&!coverage_.record(plan.dstBank,plan.dstOffset,plan.size,plan.first,plan.last))
            r=VK_ERROR_INITIALIZATION_FAILED;
        return r;
    }
    VkResult initializeReadback() noexcept {
        VkBufferCreateInfo ci{};ci.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
        ci.size=readbackBytes_;ci.usage=VK_BUFFER_USAGE_TRANSFER_DST_BIT;ci.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
        auto r=queue_.run([&]{return acquireHandle(readback_,[&](auto* out){return vkCreateBuffer(queue_.device,&ci,nullptr,out);});});
        if(r!=VK_SUCCESS)return r;
        VkMemoryRequirements req{};
        r=queue_.run([&]{vkGetBufferMemoryRequirements(queue_.device,readback_,&req);return VK_SUCCESS;});
        if(r!=VK_SUCCESS)return r;
        if(req.size<readbackBytes_||!req.memoryTypeBits)return VK_ERROR_INITIALIZATION_FAILED;
        VkMemoryAllocateInfo ai{};ai.sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;ai.allocationSize=req.size;
        readbackAllocationBytes_=req.size;
        r=queue_.run([&]{
            readbackCoherent_=memoryType(queue_.physical,req.memoryTypeBits,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,ai.memoryTypeIndex);
            return VK_SUCCESS;
        });
        if(r!=VK_SUCCESS)return r;
        if(!readbackCoherent_){
            r=queue_.run([&]{
                return memoryType(queue_.physical,req.memoryTypeBits,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT,
                    ai.memoryTypeIndex)?VK_SUCCESS:VK_ERROR_FEATURE_NOT_PRESENT;
            });
            if(r!=VK_SUCCESS)return r;
            VkPhysicalDeviceProperties props{};
            r=queue_.run([&]{vkGetPhysicalDeviceProperties(queue_.physical,&props);return VK_SUCCESS;});
            if(r!=VK_SUCCESS)return r;
            readbackAtom_=props.limits.nonCoherentAtomSize;
            if(!mappedPrefixSize(readbackBytes_,readbackAllocationBytes_,readbackAtom_))
                return VK_ERROR_INITIALIZATION_FAILED;
        }
        r=queue_.run([&]{return acquireHandle(readbackMemory_,[&](auto* out){return vkAllocateMemory(queue_.device,&ai,nullptr,out);});});
        if(r==VK_SUCCESS)r=queue_.run([&]{return vkBindBufferMemory(queue_.device,readback_,readbackMemory_,0);});
        if(r==VK_SUCCESS)r=queue_.run([&]{return acquireHandle(readbackMap_,[&](auto* out){return vkMapMemory(queue_.device,readbackMemory_,0,VK_WHOLE_SIZE,0,out);});});
        return r;
    }
    void release(VkResult queueRetirement=VK_NOT_READY) noexcept {
        // Shared targets can be referenced by submissions outside syncFrame_.
        if(used_&&queueRetirement!=VK_SUCCESS&&queueRetirement!=VK_ERROR_DEVICE_LOST)
            std::abort();
        unbindFrame();syncFrame_.reset(queueRetirement);
        Rend2D_A.reset();Rend2D_B.reset();Rend3D.reset();
        display_.reset();captures_.reset();aux_.reset();
        if(readbackMap_)vkUnmapMemory(queue_.device,readbackMemory_);
        if(readback_)vkDestroyBuffer(queue_.device,readback_,nullptr);
        if(readbackMemory_)vkFreeMemory(queue_.device,readbackMemory_,nullptr);
        if(sampler_)vkDestroySampler(queue_.device,sampler_,nullptr);
        if(pipelineCache_)vkDestroyPipelineCache(queue_.device,pipelineCache_,nullptr);
        readbackMap_=nullptr;readback_=VK_NULL_HANDLE;readbackMemory_=VK_NULL_HANDLE;
        readbackAllocationBytes_=0;readbackAtom_=1;
        sampler_=VK_NULL_HANDLE;pipelineCache_=VK_NULL_HANDLE;
        initialized_=used_=false;releaseProof_=VK_NOT_READY;outputView_=VK_NULL_HANDLE;
    }

    EmulatorQueue queue_;
    unsigned scale_;bool better_;
    VkResult status_=VK_SUCCESS,releaseProof_=VK_NOT_READY;
    bool initialized_=false,used_=false,restart3D_=true,hadCaptureAtSave_=false;
    NativeFrameSlot* frame_=nullptr;
    NativeFrameSlot syncFrame_;
    VkPipelineCache pipelineCache_=VK_NULL_HANDLE;
    VkSampler sampler_=VK_NULL_HANDLE;
    CaptureTargets captures_;
    DisplayTarget display_;
    DsAuxInputs aux_;
    DisplayRegisters registers_{};
    DsDisplayConfig displayConfig_{};
    DsCaptureConfig captureConfig_{};
    CaptureCoverage coverage_,submittedCoverage_;
    CpuBackedCaptures cpuBackedCaptures_;
    bool captureMapped_=false,recoveryAttempted_=false;
    unsigned allocatedCaptureKey_=64;
    std::array<std::array<uint16_t,256*256>,2> auxWords_{};
    int lastLine_=0,lastCapture_=0,lastDrawn_=0,auxCapture_=-1;
    std::array<std::bitset<256>,2> auxDirtyRows_{};
    VkImageView outputView_=VK_NULL_HANDLE;
    static constexpr VkDeviceSize readbackBytes_=256*256*4;
    VkBuffer readback_=VK_NULL_HANDLE;
    VkDeviceMemory readbackMemory_=VK_NULL_HANDLE;
    void* readbackMap_=nullptr;
    VkDeviceSize readbackAllocationBytes_=0,readbackAtom_=1;
    bool readbackCoherent_=false;
};
} // namespace ambient::melonds::vk
