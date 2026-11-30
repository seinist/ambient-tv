// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <initializer_list>
#include <memory>

enum VkResult {
    VK_SUCCESS=0,VK_NOT_READY=1,VK_ERROR_INITIALIZATION_FAILED=-3,
    VK_ERROR_DEVICE_LOST=-4,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2
};
namespace MelonDsDs {
struct RenderState {virtual ~RenderState()=default;};
struct Health {bool lost_=false;bool lost() const noexcept{return lost_;}};
struct VulkanRenderState final:RenderState {
    bool failed_=false;
    std::shared_ptr<Health> health_;
#include "ambient_wrapper_failed_hook.inc"
};
struct RenderStateWrapper {
    std::unique_ptr<RenderState> _renderState;
    bool _softwareFallbackRequested=false;
    bool SoftwareFallbackRequested() const noexcept;
};
}
#include "ambient_wrapper_fallback_requested_hook.inc"

struct CaptureCoverage {
    bool pending=true;
    bool anyPending() const noexcept{return pending;}
};
struct CaptureTargets {
    bool checkpoint=true,restored=true;
    unsigned restores=0;
    bool hasSubmittedCheckpoint() const noexcept{return checkpoint;}
    bool restoreSubmitted() noexcept{++restores;return restored;}
};
struct Queue {
    std::shared_ptr<MelonDsDs::Health> health;
    unsigned physical=1,device=2,family=3,waits=0;
    bool lost_=false,loseBeforeInit=false,loseAfterInit=false;
    VkResult idleResult=VK_SUCCESS;
    bool lost() const noexcept{return lost_;}
    VkResult idle() noexcept{++waits;return idleResult;}
    template<class Operation> VkResult run(Operation&& operation) noexcept {
        if(loseBeforeInit)lost_=true;
        if(lost_)return VK_ERROR_DEVICE_LOST;
        const auto result=operation();
        if(loseAfterInit||result==VK_ERROR_DEVICE_LOST)lost_=true;
        return lost_?VK_ERROR_DEVICE_LOST:result;
    }
};
struct FrameBudget {unsigned bytes,sets,uniforms,images;};
struct Frame {
    unsigned resets=0,inits=0;
    VkResult initResult=VK_SUCCESS;
    void reset(VkResult proof){assert(proof==VK_SUCCESS);++resets;}
    VkResult initialize(unsigned physical,unsigned device,unsigned family,FrameBudget budget,uint64_t limit=UINT64_MAX,uint64_t* required=nullptr,MelonDsDs::Health* =nullptr){
        assert(limit==UINT64_MAX&&!required);
        assert(physical==1&&device==2&&family==3&&budget.bytes==1024*1024);
        ++inits;return initResult;
    }
};
struct CaptureReadbackBatch {unsigned count=0;};
struct Recovery {
    Queue queue_;
    Frame syncFrame_;
    CaptureCoverage submittedCoverage_,coverage_;
    CaptureTargets captures_;
    Frame* frame_=&syncFrame_;
    VkResult status_=VK_ERROR_INITIALIZATION_FAILED,readbackResult=VK_SUCCESS;
    bool recoveryAttempted_=false;
    unsigned reads=0,builds=0;
    void fail(VkResult r){if(status_==VK_SUCCESS||r==VK_ERROR_DEVICE_LOST)status_=r;}
    bool buildRecoveryBankBatch(unsigned bank,CaptureReadbackBatch& batch){
        assert(bank<4&&frame_==nullptr&&status_==VK_SUCCESS);
        ++builds;batch.count=1;return true;
    }
    void syncCaptureBatch(const CaptureReadbackBatch& batch){
        assert(batch.count==1&&frame_==nullptr&&recoveryAttempted_);
        ++reads;
        if(readbackResult!=VK_SUCCESS){
            fail(readbackResult);
            // The real readback error path can call recovery recursively.
            recoverSubmittedCaptures();
        }
    }
#include "ambient_capture_recovery_hook.inc"
};
// Compile the actual scanline flush boundaries, injecting local errors and
// shared loss between recording, child flush, readback and ledger mutation.
struct FlushCoverage {
    bool pending_=true;unsigned invalidated=0;
    bool pending(unsigned bank,unsigned start,unsigned size) const {
        assert(bank==2&&start==3&&size==1);return pending_;
    }
    void invalidate(unsigned bank,unsigned start,unsigned size){
        assert(bank==2&&start==3&&size==1);++invalidated;
    }
};
struct FlushFixture {
    int lastCapture_=5,lastLine_=5;
    VkResult local=VK_SUCCESS,recordResult=VK_SUCCESS,syncResult=VK_SUCCESS;
    VkResult childResult=VK_SUCCESS;
    bool lost=false;
    unsigned loseAt=0,records=0,syncs=0,children=0,clearMask=3;
    struct {uint32_t capture=(2u<<16)|(3u<<18)|(1u<<20);bool screensEnabled=true;} registers_;
    struct Cpu {bool enabled=true;bool contains(uint32_t) const{return enabled;}} cpuBackedCaptures_;
    FlushCoverage coverage_,submittedCoverage_;
    VkResult status() const{return lost?VK_ERROR_DEVICE_LOST:local;}
    VkResult recordCapture(int first,int end){
        assert(first==5&&end==9&&lastCapture_==9);++records;
        if(loseAt==1)lost=true;
        return recordResult;
    }
    void SyncVRAMCapture(unsigned bank,unsigned start,unsigned size,bool complete){
        assert(bank==2&&start==3&&size==1&&!complete);++syncs;
        assert(flushCaptureThrough(9)==VK_SUCCESS);
        local=syncResult;if(loseAt==2)lost=true;
        if(local==VK_SUCCESS&&!lost){
            if(clearMask&1)coverage_.pending_=false;
            if(clearMask&2)submittedCoverage_.pending_=false;
        }
    }
    struct Child {FlushFixture& owner;VkResult flushThrough(int end){
        assert(end==9);++owner.children;
        if(owner.loseAt==owner.children)owner.lost=true;
        return owner.childResult;
    }};
    Child main(){return {*this};} Child sub(){return {*this};}
    VkResult recordDisplay(int first,int end,bool enabled){
        assert(first==5&&end==9&&enabled);++records;
        if(loseAt==3)lost=true;
        return recordResult;
    }
#include "ambient_capture_flush_hook.inc"
#include "ambient_display_flush_hook.inc"
};
int main(){
    unsigned flushCases=0;
    for(bool cpu:{false,true})for(bool pending:{false,true})
      for(bool initial:{false,true})for(bool empty:{false,true})
      for(unsigned loss=0;loss<=2;++loss)
      for(auto record:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY})
      for(auto sync:{VK_SUCCESS,VK_ERROR_OUT_OF_DEVICE_MEMORY})
      for(unsigned clear=0;clear<4;++clear){
        FlushFixture f;f.cpuBackedCaptures_.enabled=cpu;f.coverage_.pending_=pending;
        f.lost=initial;f.loseAt=loss;f.recordResult=record;f.syncResult=sync;f.clearMask=clear;
        const bool recorded=!initial&&!empty;
        const bool synced=recorded&&loss!=1&&record==VK_SUCCESS&&cpu&&pending;
        const bool lost=initial||(recorded&&loss==1)||(synced&&loss==2);
        const auto expected=lost?VK_ERROR_DEVICE_LOST:!recorded?VK_SUCCESS:
            record!=VK_SUCCESS?record:synced?(sync!=VK_SUCCESS?sync:
                clear==3?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED):VK_SUCCESS;
        assert(f.flushCaptureThrough(empty?5:9)==expected);
        assert(f.records==unsigned(recorded)&&f.syncs==unsigned(synced));
        assert(f.lastCapture_==(recorded?9:5));
        const unsigned invalidated=synced&&expected==VK_SUCCESS;
        assert(f.coverage_.invalidated==invalidated&&f.submittedCoverage_.invalidated==invalidated);
        ++flushCases;
      }
    for(bool initial:{false,true})for(bool empty:{false,true})
      for(unsigned loss=0;loss<=3;++loss)
      for(auto child:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY})
      for(auto record:{VK_SUCCESS,VK_ERROR_OUT_OF_DEVICE_MEMORY}){
        FlushFixture f;f.lost=initial;f.loseAt=loss;f.childResult=child;f.recordResult=record;
        const bool first=!initial&&!empty,second=first&&loss!=1&&child==VK_SUCCESS;
        const bool draw=second&&loss!=2;
        const bool lost=initial||(first&&loss==1)||(second&&loss==2)||(draw&&loss==3);
        const auto expected=lost?VK_ERROR_DEVICE_LOST:!first?VK_SUCCESS:
            child!=VK_SUCCESS?child:record;
        assert(f.flushDisplayThrough(empty?5:9)==expected);
        assert(f.children==unsigned(first)+unsigned(second)&&f.records==unsigned(draw));
        assert(f.lastLine_==(draw&&expected==VK_SUCCESS?9:5));
        ++flushCases;
      }
    std::printf("PASS %u scanline flush and capture ledger preservation cases\n",flushCases);
    using namespace MelonDsDs;
    unsigned cases=0;
    // A renderer can become unavailable between runs, even without an
    // earlier explicit RequestSoftwareFallback call.
    for(bool requested:{false,true})for(unsigned mode=0;mode<3;++mode)
      for(bool failed:{false,true})for(bool connected:{false,true})for(bool lost:{false,true}){
        RenderStateWrapper wrapper;wrapper._softwareFallbackRequested=requested;
        if(mode==1)wrapper._renderState=std::make_unique<RenderState>();
        if(mode==2){
            auto vk=std::make_unique<VulkanRenderState>();vk->failed_=failed;
            if(connected){vk->health_=std::make_shared<Health>();vk->health_->lost_=lost;}
            wrapper._renderState=std::move(vk);
        }
        assert(wrapper.SoftwareFallbackRequested()==
               (requested||(mode==2&&(failed||(connected&&lost)))));
        ++cases;
      }
    // Before retirement no recovery commands have been recorded. A
    // transient queue failure must not consume the one-shot recovery guard.
    for(auto idle:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,
                   VK_ERROR_INITIALIZATION_FAILED,VK_ERROR_DEVICE_LOST}){
        Recovery r;r.queue_.idleResult=idle;auto* interrupted=r.frame_;
        r.recoverSubmittedCaptures();
        assert(r.queue_.waits==1&&!r.syncFrame_.resets&&!r.reads&&!r.recoveryAttempted_);
        assert(r.frame_==interrupted);
        if(idle==VK_ERROR_DEVICE_LOST)assert(r.status_==VK_ERROR_DEVICE_LOST);
        else {
            r.queue_.idleResult=VK_SUCCESS;
            r.recoverSubmittedCaptures();
            assert(r.recoveryAttempted_&&r.queue_.waits==2&&r.reads==4);
            assert(r.syncFrame_.resets==1&&r.syncFrame_.inits==1&&r.frame_==interrupted);
            assert(r.status_==VK_ERROR_INITIALIZATION_FAILED);
            r.recoverSubmittedCaptures();assert(r.reads==4&&r.queue_.waits==2);
        }
        ++cases;
    }
    for(bool pending:{false,true})for(bool checkpoint:{false,true})
      for(bool restored:{false,true})for(auto status:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_INITIALIZATION_FAILED})
      for(auto readback:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY}){
        Recovery r;r.submittedCoverage_.pending=pending;r.captures_.checkpoint=checkpoint;
        r.captures_.restored=restored;r.status_=status;r.readbackResult=readback;
        auto* interrupted=r.frame_;
        r.recoverSubmittedCaptures();
        const bool admitted=status!=VK_SUCCESS&&status!=VK_ERROR_DEVICE_LOST&&pending&&checkpoint;
        assert(r.queue_.waits==unsigned(admitted)&&r.captures_.restores==unsigned(admitted));
        const bool recording=admitted&&restored;
        assert(r.syncFrame_.resets==unsigned(recording)&&r.syncFrame_.inits==unsigned(recording));
        assert(r.reads==(recording?(readback==VK_SUCCESS?4u:1u):0u));
        assert(r.frame_==interrupted);
        assert(r.status_==(recording&&readback==VK_ERROR_DEVICE_LOST?readback:status));
        ++cases;
      }
    // Device loss after queue retirement must not restart capture work.
    for(bool before:{false,true})for(bool after:{false,true})
      for(auto init:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST}){
        Recovery r;r.queue_.loseBeforeInit=before;r.queue_.loseAfterInit=after;
        r.syncFrame_.initResult=init;auto* interrupted=r.frame_;
        r.recoverSubmittedCaptures();
        const bool lost=before||after||init==VK_ERROR_DEVICE_LOST;
        const bool reads=!lost&&init==VK_SUCCESS;
        assert(r.queue_.waits==1&&r.syncFrame_.resets==1&&r.recoveryAttempted_);
        assert(r.syncFrame_.inits==unsigned(!before)&&r.reads==(reads?4u:0u));
        assert(r.status_==(lost?VK_ERROR_DEVICE_LOST:VK_ERROR_INITIALIZATION_FAILED));
        assert(r.frame_==interrupted);
        if(lost){r.recoverSubmittedCaptures();assert(r.queue_.waits==1&&!r.reads);}
        ++cases;
      }
    Recovery shared;shared.queue_.lost_=true;
    shared.recoverSubmittedCaptures();
    assert(shared.status_==VK_ERROR_DEVICE_LOST&&!shared.queue_.waits&&!shared.reads);
    ++cases;
    std::printf("PASS %u device-loss fallback and capture-recovery cases\n",cases);
}
