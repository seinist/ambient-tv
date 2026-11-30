// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdio>
#include <initializer_list>

enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,
               VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4};
struct Coverage {
    unsigned mask=0;
    bool anyPending() const noexcept{return mask!=0;}
};
struct Targets {
    bool checkpoint=true,checkpointResult=true;
    unsigned checkpoints=0;
    bool hasSubmittedCheckpoint() const noexcept{return checkpoint;}
    bool checkpointSubmitted() noexcept{++checkpoints;return checkpoint=checkpointResult;}
};
struct Base {
    virtual ~Base()=default;
    virtual bool PrepareCaptureTransfer(bool,bool,bool&) noexcept=0;
};
struct Renderer final:Base {
    Coverage coverage_,submittedCoverage_;
    Targets captures_;
    void* frame_=nullptr;
    bool initialized_=true,sharedLost=false,recoveryAttempted_=true,recoverySucceeds=false;
    VkResult status_=VK_SUCCESS,failure=VK_ERROR_OUT_OF_HOST_MEMORY;
    unsigned failureBank=4,banks=0,recoveries=0;
    VkResult status() const noexcept{return sharedLost?VK_ERROR_DEVICE_LOST:status_;}
    void SyncAmbientCaptureBank(unsigned bank) noexcept {
        assert(bank<4&&bank==banks&&!frame_&&status()==VK_SUCCESS);
        ++banks;
        if(bank==failureBank){status_=failure;return;}
        const unsigned bit=1u<<bank;
        coverage_.mask&=~bit;submittedCoverage_.mask&=~bit;
    }
    void fail(VkResult r) noexcept{if(status_==VK_SUCCESS||r==VK_ERROR_DEVICE_LOST)status_=r;}
    void recoverSubmittedCaptures() noexcept {
        assert(!frame_&&!recoveryAttempted_&&status()!=VK_SUCCESS&&status()!=VK_ERROR_DEVICE_LOST);
        assert(submittedCoverage_.anyPending()&&captures_.checkpoint);
        recoveryAttempted_=true;++recoveries;
        if(recoverySucceeds)submittedCoverage_.mask=0;
    }
#include "ambient_capture_transfer_hook.inc"
#include "ambient_capture_accepted_hook.inc"
};
int main(){
    unsigned count=0;
    for(auto status:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_INITIALIZATION_FAILED,VK_ERROR_DEVICE_LOST})
      for(bool initialized:{false,true})for(bool recording:{false,true})
      for(bool lost:{false,true})for(bool allowLost:{false,true})
      for(bool checkpoint:{false,true})for(bool recovered:{false,true})for(bool allowDiscard:{false,true})
      for(unsigned accepted=0;accepted<16;++accepted)for(unsigned speculative=0;speculative<16;++speculative){
        Renderer r;r.status_=status;r.initialized_=initialized;r.frame_=recording?&r:nullptr;
        r.sharedLost=lost;r.captures_.checkpoint=checkpoint;r.recoverySucceeds=recovered;
        r.submittedCoverage_.mask=accepted;r.coverage_.mask=speculative;
        const bool terminal=lost||status==VK_ERROR_DEVICE_LOST;
        const bool live=!recording&&!terminal&&initialized;
        const bool sync=live&&status==VK_SUCCESS;
        const bool recover=live&&status!=VK_SUCCESS&&accepted&&checkpoint;
        const bool expected=!recording&&(terminal?allowLost:!initialized||sync||
                                          !accepted||(recover&&recovered)||allowDiscard);
        const bool expectedDiscard=!recording&&(terminal?(allowLost&&accepted):
            live&&!sync&&accepted&&!(recover&&recovered)&&allowDiscard);
        bool discarded=true;
        assert(r.PrepareCaptureTransfer(allowLost,allowDiscard,discarded)==expected);
        assert(discarded==expectedDiscard);
        assert(r.banks==(sync?4u:0u)&&r.recoveries==unsigned(recover));
        assert(r.submittedCoverage_.mask==((sync||(recover&&recovered))?0u:accepted));
        assert(r.coverage_.mask==(sync?0u:speculative));
        ++count;
      }
    for(unsigned bank=0;bank<4;++bank)for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST})
      for(bool allowLost:{false,true}){
        Renderer r;r.coverage_.mask=r.submittedCoverage_.mask=15;r.failureBank=bank;r.failure=failure;
        bool discarded=false;
        assert(r.PrepareCaptureTransfer(allowLost,false,discarded)==(failure==VK_ERROR_DEVICE_LOST&&allowLost));
        assert(discarded==(failure==VK_ERROR_DEVICE_LOST&&allowLost));
        assert(r.banks==bank+1&&!r.recoveries&&r.submittedCoverage_.mask==(15u&~((1u<<bank)-1u)));
        if(failure!=VK_ERROR_DEVICE_LOST){
            assert(!r.PrepareCaptureTransfer(allowLost,false,discarded)&&r.recoveries==1&&!discarded);
            r.recoverySucceeds=true;
            assert(r.PrepareCaptureTransfer(allowLost,true,discarded)&&r.recoveries==2&&!discarded);
        }
        ++count;
      }
    for(auto status:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY})
      for(bool lost:{false,true})for(bool checkpoint:{false,true})
      for(unsigned accepted=0;accepted<16;++accepted)for(unsigned current=0;current<16;++current){
        Renderer r;r.status_=status;r.sharedLost=lost;r.captures_.checkpointResult=checkpoint;
        r.submittedCoverage_.mask=accepted;r.coverage_.mask=current;
        r.captureSubmissionAccepted();
        const bool admitted=status==VK_SUCCESS&&!lost;
        assert(r.captures_.checkpoints==unsigned(admitted));
        assert(r.submittedCoverage_.mask==(admitted?current:accepted));
        if(admitted)assert(r.captures_.checkpoint==checkpoint);
        ++count;
      }
    std::printf("PASS %u capture transfer and accepted-write cases\n",count);
}
