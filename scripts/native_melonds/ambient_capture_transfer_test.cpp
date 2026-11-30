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
    unsigned checkpoints=0,invalidations=0;
    bool hasSubmittedCheckpoint() const noexcept{return checkpoint;}
    bool checkpointSubmitted() noexcept{++checkpoints;return checkpoint=checkpointResult;}
    void invalidateSubmittedCheckpoint() noexcept{++invalidations;checkpoint=false;}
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
    unsigned failureBank=4,banks=0,recoveries=0,aborts=0,unbinds=0;
    VkResult abortCause=VK_SUCCESS;
    void abortFrame(VkResult cause){++aborts;abortCause=cause;fail(cause);frame_=nullptr;}
    void unbindFrame(){++unbinds;frame_=nullptr;}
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
namespace avk {using EmulatorRenderer=Renderer;}
namespace melonDS {
struct Other final:Base {bool PrepareCaptureTransfer(bool,bool,bool&) noexcept override{return true;}};
struct NDS {Renderer renderer;Other other;bool native=true;Base& GetRenderer(){return native?static_cast<Base&>(renderer):other;}};
}
struct Frame {bool accepted=false;bool submissionAccepted() const{return accepted;}};
struct Ring {
    Renderer* renderer=nullptr;Frame slot;bool active=true;
    bool loseAfterPublish=false,loseBeforeRefresh=false,published=false;
    VkResult publishResult=VK_SUCCESS;
    VkResult discardResult=VK_SUCCESS;
    unsigned discards=0,observations=0;
    Frame* frame(){return active?&slot:nullptr;}
    VkResult publish(){
        published=true;
        if(loseAfterPublish)renderer->sharedLost=true;
        if(publishResult==VK_SUCCESS&&!loseAfterPublish)active=false;
        return loseAfterPublish?VK_ERROR_DEVICE_LOST:publishResult;
    }
    VkResult noteResult(VkResult result){
        ++observations;
        if(published&&!active&&loseBeforeRefresh)renderer->sharedLost=true;
        if(result==VK_ERROR_DEVICE_LOST)renderer->sharedLost=true;
        return renderer->sharedLost?VK_ERROR_DEVICE_LOST:result;
    }
    VkResult discard(){
        ++discards;active=false;
        if(discardResult==VK_ERROR_DEVICE_LOST)renderer->sharedLost=true;
        return discardResult;
    }
};
constexpr unsigned RETRO_HW_FRAME_BUFFER_VALID=1;
namespace retro {
unsigned refreshes=0;
void video_refresh(unsigned token,unsigned width,unsigned height,unsigned pitch){
    assert(token==RETRO_HW_FRAME_BUFFER_VALID&&width==256&&height==384&&!pitch);
    ++refreshes;
}
}
struct Wrapper {
    Ring ring_;
    bool failed=false;
    bool fail(){failed=true;return false;}
#include "ambient_wrapper_publish_hook.inc"
#include "ambient_wrapper_abort_hook.inc"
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
        const bool admitted=status==VK_SUCCESS;
        assert(r.captures_.checkpoints==unsigned(admitted&&!lost));
        assert(r.captures_.invalidations==unsigned(admitted&&lost));
        assert(r.submittedCoverage_.mask==(admitted?current:accepted));
        if(admitted)assert(r.captures_.checkpoint==(!lost&&checkpoint));
        ++count;
      }
    // Exercise the real wrapper abort, including a loss after raw
    // submission acceptance but before publication or fence retirement.
    unsigned abortCases=0;
    for(bool native:{false,true})for(bool active:{false,true})for(bool accepted:{false,true})
      for(bool lost:{false,true})
      for(auto status:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST})
      for(auto cause:{VK_SUCCESS,VK_ERROR_INITIALIZATION_FAILED,VK_ERROR_DEVICE_LOST})
      for(auto discard:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST})
      for(unsigned previous=0;previous<16;++previous)for(unsigned current=0;current<16;++current){
        melonDS::NDS nds;nds.native=native;auto& r=nds.renderer;
        r.sharedLost=lost;r.status_=status;r.coverage_.mask=current;r.submittedCoverage_.mask=previous;
        Wrapper w;w.ring_.renderer=&r;w.ring_.active=active;w.ring_.slot.accepted=accepted;w.ring_.discardResult=discard;
        const bool lossBefore=lost||cause==VK_ERROR_DEVICE_LOST||(native&&status==VK_ERROR_DEVICE_LOST);
        const bool recorded=native&&active&&accepted&&status==VK_SUCCESS;
        const auto finalCause=lossBefore||(active&&discard==VK_ERROR_DEVICE_LOST)?
            VK_ERROR_DEVICE_LOST:cause;
        w.Abort(nds,cause);
        assert(w.ring_.observations==1&&w.ring_.discards==unsigned(active)&&!w.ring_.active);
        assert(r.submittedCoverage_.mask==(recorded?current:previous));
        assert(r.captures_.checkpoints==unsigned(recorded&&!lossBefore));
        assert(r.captures_.invalidations==unsigned(recorded&&lossBefore));
        const bool abort=native&&(active||finalCause==VK_ERROR_DEVICE_LOST);
        assert(r.aborts==unsigned(abort)&&r.unbinds==unsigned(native&&!abort));
        if(abort)assert(r.abortCause==(finalCause==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:finalCause));
        if(native&&finalCause==VK_ERROR_DEVICE_LOST){
            bool discarded=false;
            assert(r.PrepareCaptureTransfer(true,false,discarded));
            assert(discarded==(r.submittedCoverage_.mask!=0));
        }
        ++abortCases;
      }
    unsigned publishCases=0;
    for(bool accepted:{false,true})for(bool lostAtImage:{false,true})for(bool lostBeforeRefresh:{false,true})
      for(auto result:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST})
      for(unsigned previous=0;previous<16;++previous)for(unsigned current=0;current<16;++current){
        // Successful publication always follows a raw accepted submission.
        if(result==VK_SUCCESS&&!accepted)continue;
        if(lostAtImage&&(result!=VK_SUCCESS||!accepted))continue;
        melonDS::NDS nds;auto& r=nds.renderer;
        r.coverage_.mask=current;r.submittedCoverage_.mask=previous;
        Wrapper w;w.ring_.renderer=&r;w.ring_.slot.accepted=accepted;
        w.ring_.publishResult=result;w.ring_.loseAfterPublish=lostAtImage;w.ring_.loseBeforeRefresh=lostBeforeRefresh;
        retro::refreshes=0;
        w.PublishFrame(nds,r,256,384);
        const bool refresh=result==VK_SUCCESS&&!lostAtImage&&!lostBeforeRefresh;
        const bool terminal=result==VK_ERROR_DEVICE_LOST||lostAtImage||(result==VK_SUCCESS&&lostBeforeRefresh);
        assert(retro::refreshes==unsigned(refresh)&&w.failed==!refresh);
        assert(r.submittedCoverage_.mask==(accepted?current:previous));
        assert(r.aborts==unsigned(!refresh)&&!w.ring_.active);
        if(terminal){
            bool discarded=false;assert(r.PrepareCaptureTransfer(true,false,discarded));
            assert(discarded==(r.submittedCoverage_.mask!=0));
        }
        ++publishCases;
      }
    std::printf("PASS %u capture transfer and accepted-write cases; %u wrapper abort cases; %u publication cases\n",count,abortCases,publishCases);
}
