// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <cassert>
#include <cstdio>
#include <initializer_list>
#include <memory>

enum VkResult {VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,
    VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2};
using Health=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
constexpr unsigned VK_QUEUE_FAMILY_IGNORED=~0u;
struct Frame {
    std::shared_ptr<Health> health;
    unsigned loseAt=0,submits=0,waits=0,begins=0;
    VkResult submission=VK_SUCCESS,waiting=VK_SUCCESS,beginning=VK_SUCCESS;
    bool accepted=false,recording=true;
    unsigned command() const noexcept{return recording?1u:0u;}
    VkResult recordingStatus() const noexcept{return recording?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;}
    bool submissionAccepted() const noexcept{return accepted;}
    VkResult submit(){
        ++submits;accepted=submission==VK_SUCCESS;recording=false;
        if(loseAt==1)health->observe(VK_ERROR_DEVICE_LOST);
        return submission;
    }
    VkResult wait(uint64_t=UINT64_MAX,Health* =nullptr){
        assert(accepted);++waits;
        if(loseAt==2)health->observe(VK_ERROR_DEVICE_LOST);
        return waiting;
    }
    VkResult begin(uint64_t=UINT64_MAX,Health* =nullptr){
        ++begins;recording=beginning==VK_SUCCESS;
        if(loseAt==3)health->observe(VK_ERROR_DEVICE_LOST);
        return beginning;
    }
};
struct Queue {
    std::shared_ptr<Health> health;
#include "ambient_queue_run_hook.inc"
    VkResult submit(Frame& frame){return run([&]{return frame.submit();});}
};
struct Engine {
    Queue queue_;
    Frame* frame_;
    VkResult error=VK_SUCCESS;
    unsigned checkpoints=0;
    VkResult status() const noexcept{return queue_.health->lost()?VK_ERROR_DEVICE_LOST:error;}
    void fail(VkResult r){error=r;}
    void captureSubmissionAccepted(){++checkpoints;}
#include "ambient_partial_engine_hook.inc"
};
struct Slot {
    Frame frame;
    unsigned metadata=1;
    bool defined=false,frontendLease=false;
};
struct Frontend {
    unsigned images=0;
    std::shared_ptr<Health> health;
    bool loseOnImage=false;
    void* handle=this;
    void (*set_image)(void*,const unsigned*,unsigned,const void*,unsigned)=
        [](void* handle,const unsigned* metadata,unsigned count,const void* semaphores,unsigned family){
            auto& self=*static_cast<Frontend*>(handle);
            assert(metadata&&*metadata==1&&!count&&!semaphores&&family==VK_QUEUE_FAMILY_IGNORED);
            ++self.images;
            if(self.loseOnImage)self.health->observe(VK_ERROR_DEVICE_LOST);
        };
};
struct Ring {
    std::shared_ptr<Health> health_;
    Slot* active_;
    Frontend* interface_;
    bool inside_=false,finished_=false,poisoned_=false;
    bool deviceLost() const noexcept{return health_->lost();}
    VkResult noteResult(VkResult r){r=health_->observe(r);if(r==VK_ERROR_DEVICE_LOST)poisoned_=true;return r;}
    VkResult recordingStatus(){return active_?active_->frame.recordingStatus():VK_ERROR_INITIALIZATION_FAILED;}
    // Deliberately return the raw submit result to model loss between
    // submission acceptance and the next owner observing device health.
    VkResult submit(){return active_->frame.submit();}
#include "ambient_partial_ring_hook.inc"
};
int main(){
    unsigned count=0;
    for(unsigned mode=0;mode<4;++mode)
      for(unsigned loss=0;loss<5;++loss)
      for(bool initialLoss:{false,true})
      for(auto submission:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST})
      for(auto waiting:{VK_SUCCESS,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST})
      for(auto beginning:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST}){
        auto health=std::make_shared<Health>();
        if(initialLoss)health->observe(VK_ERROR_DEVICE_LOST);
        Slot slot{};auto& frame=slot.frame;
        frame.health=health;frame.loseAt=loss;frame.submission=submission;frame.waiting=waiting;frame.beginning=beginning;
        Engine engine{{health},&frame};Frontend frontend;frontend.health=health;frontend.loseOnImage=loss==4;
        Ring ring{health,&slot,&frontend};
        ring.finished_=mode==2;
        const auto result=mode==0?engine.retireRecording():mode==1?ring.submitPartial():
            mode==2?ring.publish():ring.submitWithoutPresentation();
        const bool submitted=!initialLoss;
        const bool accepted=submitted&&submission==VK_SUCCESS;
        const bool wait=accepted&&loss!=1&&mode!=2;
        const bool begin=wait&&waiting==VK_SUCCESS&&loss!=2&&mode<2;
        VkResult expected=initialLoss?VK_ERROR_DEVICE_LOST:loss==1?VK_ERROR_DEVICE_LOST:submission;
        if(wait)expected=loss==2?VK_ERROR_DEVICE_LOST:waiting;
        if(begin)expected=loss==3?VK_ERROR_DEVICE_LOST:beginning;
        const bool image=mode==2&&expected==VK_SUCCESS;
        if(image&&loss==4)expected=VK_ERROR_DEVICE_LOST;
        assert(result==expected);
        assert(frame.submits==unsigned(submitted)&&frame.waits==unsigned(wait)&&frame.begins==unsigned(begin));
        assert(frame.accepted==accepted);
        assert(engine.checkpoints==unsigned(mode==0&&accepted));
        assert(frontend.images==unsigned(image));
        assert(slot.defined==(frontend.images!=0)&&slot.frontendLease==slot.defined);
        if(mode==0&&submitted&&expected!=VK_SUCCESS)assert(engine.error==expected);
        if(mode!=0){
            assert((ring.active_==nullptr)==(mode>=2&&expected==VK_SUCCESS));
            if(submitted&&expected!=VK_SUCCESS)assert(ring.poisoned_);
        }
        ++count;
      }
    std::printf("PASS %u partial submission and frontend publication health cases\n",count);
}
