// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdio>
#include <cstdint>
#include <initializer_list>
#include "ambient_queue_retirement.h"

enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,
               VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2};
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
constexpr VkResult results[]{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,
                             VK_ERROR_INITIALIZATION_FAILED,VK_ERROR_DEVICE_LOST};
struct Frame {
    enum class State {Idle,Recording,Submitted,Failed};
    State state_=State::Recording;
    unsigned cmd_=1;
    bool deviceLost_=false,abandoned_=false;
    struct Descriptors {
        bool lost=false;
        bool deviceLost() const noexcept{return lost;}
        VulkanQueueHealth* queueHealth() const noexcept{return nullptr;}
    } descriptors_;
    explicit Frame(unsigned mode=2):state_(mode==1?State::Idle:mode==5?State::Submitted:
        mode==6?State::Failed:State::Recording),cmd_(mode==7?0u:1u),
        deviceLost_(mode==4),abandoned_(mode==3){}
    unsigned command() const noexcept{return state_==State::Recording?cmd_:0;}
#include "slot_recording_admission.inc"
};
VkResult expectedAdmission(unsigned mode){
    return mode==2?VK_SUCCESS:mode==4?VK_ERROR_DEVICE_LOST:VK_ERROR_INITIALIZATION_FAILED;
}
struct Resource {
    unsigned resets=0,invalidations=0;
    void reset(){++resets;}
    void invalidateRecording(){++invalidations;}
};
struct ChildBase {
    virtual ~ChildBase()=default;
    virtual void Reset()=0;
    virtual void VBlank(){}
    virtual void VBlankEnd(){}
};
struct Child2D : ChildBase {
    VkResult status_=VK_SUCCESS,spriteResult=VK_SUCCESS,screenResult=VK_SUCCESS;
    Frame* frame_=nullptr;
    Resource targets_,inputs_;
    bool initialized_=true,used_=false;
    int lastLine_=8,lastSpriteLine_=8;
    unsigned unbinds=0,clears=0,inits=0,sprites=0,screens=0;
    void unbindFrame(){frame_=nullptr;++unbinds;}
    void clearRegisters(){++clears;}
    bool Init(){++inits;initialized_=true;return true;}
    VkResult flushSprites(int end){assert(frame_&&frame_->recordingStatus()==VK_SUCCESS);++sprites;if(spriteResult==VK_SUCCESS)lastSpriteLine_=end;return spriteResult;}
    VkResult flushScreen(int end){assert(frame_&&frame_->recordingStatus()==VK_SUCCESS);++screens;if(screenResult==VK_SUCCESS)lastLine_=end;return screenResult;}
#include "child_2d_reset.inc"
#include "child_2d_flush.inc"
#include "child_2d_admission.inc"
};
struct Child3D : ChildBase {
    VkResult status_=VK_SUCCESS;
    bool used_=false,force_=false;
    unsigned bitmapDirty_=0,unbinds=0;
    void unbindFrame(){++unbinds;}
#include "child_3d_reset.inc"
};
struct Child {VkResult result=VK_SUCCESS;VkResult status() const{return result;}};
struct Parent {
    struct Queue {bool lost_=false;bool lost() const noexcept{return lost_;}} queue_;
    VkResult status_=VK_SUCCESS,recoveryStatus=VK_SUCCESS;
    Frame* frame_=nullptr;
    Child* Rend2D_A=nullptr;Child* Rend2D_B=nullptr;Child* Rend3D=nullptr;
    Resource captures_,display_;
    unsigned unbinds=0,recoveries=0;
    Child& main(){return *Rend2D_A;}
    Child& sub(){return *Rend2D_B;}
    Child& scene(){return *Rend3D;}
    void fail(VkResult r){if(status_==VK_SUCCESS||r==VK_ERROR_DEVICE_LOST)status_=r==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:r;}
    void unbindFrame(){++unbinds;}
    void recoverSubmittedCaptures(){assert(unbinds==1);++recoveries;recoveryStatus=status_;}
#include "parent_recording_admission.inc"
#include "child_check_children.inc"
#include "child_abort.inc"
};
using VkCommandBuffer=unsigned;
using VkDeviceSize=uint64_t;
constexpr unsigned VK_NULL_HANDLE=0;
struct TextureUploadArena {bool available=true;bool recording() const{return available;}};
struct TexturePool {
    unsigned device_=1,cmd_=0,flushes=0;
    VkResult failure_=VK_SUCCESS;
    TextureUploadArena* arena_=nullptr;
    void* context_=nullptr;void* admissionContext_=nullptr;
    VkDeviceSize reserve_=0;
    VulkanQueueHealth* health_=nullptr;
    void flushWrites(){++flushes;}
#include "texture_admission_lifecycle.inc"
    Rollover rollover_=nullptr;
    Admission admission_=nullptr;
#include "texture_admission_gate.inc"
};
struct AdmissionEvidence {VkResult result=VK_SUCCESS;unsigned calls=0;};
VkResult admitTexture(void* opaque) noexcept {
    auto& e=*static_cast<AdmissionEvidence*>(opaque);++e.calls;return e.result;
}
int main(){
    unsigned count=0;
    for(auto status:results)for(bool used:{false,true}){
        Child2D a;a.status_=status;a.used_=used;Frame frame;a.frame_=&frame;
        Child3D b;b.status_=status;b.used_=used;
        a.Reset();b.Reset();
        const auto expected=status!=VK_SUCCESS?status:used?VK_ERROR_INITIALIZATION_FAILED:VK_SUCCESS;
        assert(a.status_==expected&&b.status_==expected);
        assert(a.unbinds==1&&b.unbinds==1&&!a.frame_);
        assert(a.clears==unsigned(expected==VK_SUCCESS));
        assert(b.force_==(expected==VK_SUCCESS)&&b.bitmapDirty_==(expected==VK_SUCCESS?3u:0u));
        if(status==VK_ERROR_DEVICE_LOST){
            assert(!a.resetAfterRetirement()&&!a.inits&&!a.targets_.resets&&!a.inputs_.resets);
            assert(a.status_==status&&a.unbinds==1);
        }else{
            assert(a.resetAfterRetirement()&&a.status_==VK_SUCCESS&&a.inits==1);
            assert(a.targets_.resets==1&&a.inputs_.resets==1&&a.unbinds==2&&!a.used_);
        }
        ++count;
    }
    for(auto status:results)for(auto sprite:results)for(auto screen:results)
      for(unsigned frameMode=0;frameMode<8;++frameMode)for(int end:{-1,0,8,9,192,193}){
        Frame frame{frameMode};Child2D child;
        child.status_=status;child.spriteResult=sprite;child.screenResult=screen;
        child.frame_=frameMode?&frame:nullptr;
        const auto expected=status!=VK_SUCCESS?status:
            expectedAdmission(frameMode)!=VK_SUCCESS?expectedAdmission(frameMode):
            end<0||end>192?VK_ERROR_INITIALIZATION_FAILED:
            end<=8?VK_SUCCESS:sprite!=VK_SUCCESS?sprite:screen;
        assert(child.flushThrough(end)==expected&&child.status_==expected);
        assert(child.sprites==unsigned(status==VK_SUCCESS&&frameMode==2&&end>8&&end<=192));
        assert(child.screens==unsigned(child.sprites&&sprite==VK_SUCCESS));
        const auto sprites=child.sprites,screens=child.screens;
        if(expected!=VK_SUCCESS){child.VBlank();assert(child.flushThrough(192)==expected);assert(child.sprites==sprites&&child.screens==screens);}
        ++count;
      }
    for(auto status:results)for(auto sprite:results)for(auto screen:results)for(unsigned mode=0;mode<8;++mode){
        Frame frame{mode};Child2D child;child.status_=status;
        child.spriteResult=sprite;child.screenResult=screen;child.frame_=mode?&frame:nullptr;
        child.VBlank();
        const auto expected=status!=VK_SUCCESS?status:expectedAdmission(mode)!=VK_SUCCESS?expectedAdmission(mode):sprite!=VK_SUCCESS?sprite:screen;
        assert(child.status_==expected);
        assert(child.sprites==unsigned(status==VK_SUCCESS&&mode==2));
        assert(child.screens==unsigned(child.sprites&&sprite==VK_SUCCESS));
        if(expected==VK_SUCCESS)assert(child.lastLine_==0&&child.lastSpriteLine_==0);
        ++count;
    }
    for(auto state:{Frame::State::Idle,Frame::State::Recording,Frame::State::Submitted,Frame::State::Failed})
      for(bool lost:{false,true})for(bool sharedLost:{false,true})
      for(bool abandoned:{false,true})for(unsigned command:{0u,1u}){
        Frame frame;frame.state_=state;frame.cmd_=command;frame.deviceLost_=lost;frame.abandoned_=abandoned;
        frame.descriptors_.lost=sharedLost;
        const auto expected=lost||sharedLost?VK_ERROR_DEVICE_LOST:
            state==Frame::State::Recording&&!abandoned&&command?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
        assert(frame.recordingStatus()==expected);
        assert(frame.command()==(state==Frame::State::Recording?command:0u));
        ++count;
      }
    for(auto status:results)for(unsigned mode=0;mode<8;++mode)for(bool lost:{false,true}){
        Frame frame{mode};Parent p;p.status_=status;p.frame_=mode?&frame:nullptr;p.queue_.lost_=lost;
        const auto expected=lost?VK_ERROR_DEVICE_LOST:status!=VK_SUCCESS?status:expectedAdmission(mode);
        assert(p.active()==(expected==VK_SUCCESS)&&p.status_==expected);
        ++count;
    }
    for(auto initial:results)for(auto cause:results)for(auto a:results)for(auto b:results)for(auto c:results)
      for(unsigned mask=0;mask<8;++mask)for(bool lost:{false,true}){
        Child children[]{Child{a},Child{b},Child{c}};Parent p;p.status_=initial;p.queue_.lost_=lost;
        p.Rend2D_A=mask&1?&children[0]:nullptr;p.Rend2D_B=mask&2?&children[1]:nullptr;p.Rend3D=mask&4?&children[2]:nullptr;
        auto expected=initial;
        auto accept=[&](VkResult r){if(expected==VK_SUCCESS||r==VK_ERROR_DEVICE_LOST)expected=r==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:r;};
        accept(cause);
        if(lost)accept(VK_ERROR_DEVICE_LOST);
        else for(unsigned i=0;i<3;++i)if((mask&(1u<<i))&&children[i].result!=VK_SUCCESS)accept(children[i].result);
        p.abortFrame(cause);
        assert(p.status_==expected&&p.recoveryStatus==expected&&p.unbinds==1&&p.recoveries==1);
        assert(p.captures_.invalidations==1&&p.display_.invalidations==1);
        assert(p.checkChildren()==(expected==VK_SUCCESS));
        ++count;
      }
    for(auto initial:results)for(auto later:results)for(bool complete:{false,true})
      for(bool explicitGate:{false,true})for(unsigned pair=0;pair<4;++pair){
        TextureUploadArena arena;TexturePool pool;AdmissionEvidence evidence{initial};
        const bool pairValid=pair==0||pair==3;
        const bool accepted=pairValid&&(pair==0||initial==VK_SUCCESS);
        assert(pool.beginFrame(1,arena,nullptr,nullptr,0,pair&1?admitTexture:nullptr,
                               pair&2?&evidence:nullptr)==accepted);
        assert(evidence.calls==unsigned(pair==3));
        assert(pool.failure_==(pair==3?initial:VK_SUCCESS));
        evidence.result=later;
        if(accepted&&explicitGate)assert(pool.admitRecording()==(pair==0||later==VK_SUCCESS));
        pool.endFrame(complete);
        const auto expected=pair==3?(initial!=VK_SUCCESS?initial:
            (explicitGate||complete)?later:VK_SUCCESS):VK_SUCCESS;
        assert(pool.failure_==expected);
        assert(pool.flushes==unsigned(accepted&&complete&&expected==VK_SUCCESS));
        assert(!pool.cmd_&&!pool.arena_&&!pool.admission_&&!pool.admissionContext_&&
               !pool.rollover_&&!pool.context_&&!pool.reserve_);
        const auto calls=evidence.calls;evidence.result=VK_SUCCESS;
        assert(pool.admitRecording()==(expected==VK_SUCCESS)&&evidence.calls==calls);
        ++count;
      }
    // Loss at entry or after a previously successful admission is
    // terminal even when the child callback still reports success.
    for(bool initial:{false,true})for(bool explicitGate:{false,true})for(bool complete:{false,true}){
        VulkanQueueHealth health;TextureUploadArena arena;TexturePool pool;AdmissionEvidence evidence{};
        if(initial)health.observe(VK_ERROR_DEVICE_LOST);
        assert(pool.beginFrame(1,arena,nullptr,nullptr,0,admitTexture,&evidence,&health)==!initial);
        assert(evidence.calls==unsigned(!initial));
        health.observe(VK_ERROR_DEVICE_LOST);
        if(explicitGate)assert(!pool.admitRecording());
        pool.endFrame(complete);
        assert(pool.failure_==VK_ERROR_DEVICE_LOST&&!pool.flushes&&!pool.health_);
        ++count;
    }
    for(auto status:results){
        VulkanQueueHealth health;TextureUploadArena arena;TexturePool pool;AdmissionEvidence evidence{status};
        assert(pool.beginFrame(1,arena,nullptr,nullptr,0,admitTexture,&evidence,&health)==(status==VK_SUCCESS));
        assert(health.lost()==(status==VK_ERROR_DEVICE_LOST));
        pool.endFrame(false);
        assert(!pool.health_);++count;
    }
    std::printf("PASS %u native child lifecycle and abort cases\n",count);
}
