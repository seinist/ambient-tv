// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <cassert>
#include <cstdio>
#include <initializer_list>
enum VkResult {VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,
    VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2};
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
using VkQueue=unsigned;
constexpr unsigned VK_STRUCTURE_TYPE_SUBMIT_INFO=1;
struct VkSubmitInfo {unsigned sType=0,commandBufferCount=0;const unsigned* pCommandBuffers=nullptr;};
struct Evidence {
    VulkanQueueHealth* health=nullptr;
    unsigned locks=0,unlocks=0,submits=0,flushes=0,ends=0,resets=0,bookkeeping=0;
    bool locked=false,lossAtLock=false,lossAtUnlock=false,bookkeepingOk=true;
    unsigned lossAtPreparation=0;
    void preparation(unsigned stage){if(lossAtPreparation==stage)health->observe(VK_ERROR_DEVICE_LOST);}
    VkResult flush=VK_SUCCESS,end=VK_SUCCESS,reset=VK_SUCCESS,submit=VK_SUCCESS;
} e;
void lock(void*){
    assert(!e.locked);e.locked=true;++e.locks;
    if(e.lossAtLock)e.health->observe(VK_ERROR_DEVICE_LOST);
}
void unlock(void*){
    assert(e.locked);
    if(e.submit==VK_ERROR_DEVICE_LOST&&e.submits)assert(!e.health||e.health->lost());
    if(e.lossAtUnlock)e.health->observe(VK_ERROR_DEVICE_LOST);
    e.locked=false;++e.unlocks;
}
VkResult vkEndCommandBuffer(unsigned){++e.ends;e.preparation(2);return e.end;}
VkResult vkResetFences(unsigned,unsigned,const unsigned*){++e.resets;e.preparation(3);return e.reset;}
VkResult vkQueueSubmit(unsigned,unsigned count,const VkSubmitInfo* info,unsigned fence){
    assert(count==1&&info->commandBufferCount==1&&*info->pCommandBuffers==3&&fence==7);
    ++e.submits;return e.submit;
}
struct Uploads {
    VkResult flush(){++e.flushes;e.preparation(1);return e.flush;}
    bool submitted(unsigned fence){assert(fence==7);++e.bookkeeping;return e.bookkeepingOk;}
};
struct Slot {
    using QueueLock=void(*)(void*);
    enum class State {Recording,Failed,Submitted};
    State state_=State::Recording;
    bool deviceLost_=false,abandoned_=false,retired_=false;
    unsigned device_=1,cmd_=3,fence_=7;
    Uploads uploads_;
    VulkanQueueHealth* owner=nullptr;
    VulkanQueueHealth* queueHealth() const noexcept{return owner;}
#include "ambient_frame_submit_hook.inc"
};
int main(){
    unsigned count=0;
    for(bool bound:{false,true})
    for(bool initial:{false,true})for(bool duringLock:{false,true})for(bool duringUnlock:{false,true})
      for(bool bookkeeping:{false,true})
      for(auto result:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY}){
        VulkanQueueHealth health;e={};e.health=&health;e.lossAtLock=duringLock;e.lossAtUnlock=duringUnlock;
        e.bookkeepingOk=bookkeeping;e.submit=result;Slot s;s.owner=bound?&health:nullptr;
        if(initial)health.observe(VK_ERROR_DEVICE_LOST);
        const auto actual=s.submit(1,nullptr,lock,unlock,bound?nullptr:&health);
        const bool submitted=!initial&&!duringLock;
        const bool accepted=submitted&&result==VK_SUCCESS;
        const bool lost=initial||duringLock||duringUnlock||result==VK_ERROR_DEVICE_LOST;
        assert(e.submits==unsigned(submitted)&&e.bookkeeping==unsigned(accepted));
        assert(e.locks==unsigned(!initial)&&e.unlocks==e.locks&&!e.locked);
        assert(e.flushes==unsigned(!initial)&&e.ends==e.flushes&&e.resets==e.flushes);
        assert((s.state_==Slot::State::Submitted)==accepted);
        const auto expected=lost?VK_ERROR_DEVICE_LOST:result!=VK_SUCCESS?result:
            bookkeeping?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
        assert(actual==expected&&health.lost()==lost&&s.deviceLost_==lost);
        if(lost){const auto calls=e.submits;assert(s.submit(1,nullptr,lock,unlock,&health)==VK_ERROR_DEVICE_LOST&&e.submits==calls);}
        ++count;
      }
    for(unsigned stage=0;stage<3;++stage)for(auto result:{VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY}){
        VulkanQueueHealth health;e={};e.health=&health;Slot s;
        if(stage==0)e.flush=result;
        if(stage==1)e.end=result;
        if(stage==2)e.reset=result;
        assert(s.submit(1,nullptr,lock,unlock,&health)==result);
        assert(health.lost()==(result==VK_ERROR_DEVICE_LOST)&&s.state_==Slot::State::Failed);
        assert(!e.locks&&!e.submits&&!e.bookkeeping&&e.flushes==1&&e.ends==unsigned(stage>=1)&&e.resets==unsigned(stage==2));
        ++count;
    }
    // Loss reported by another owner during a successful or failed
    // preparatory call must prevent every subsequent driver operation.
    for(unsigned stage=1;stage<=3;++stage)
      for(auto result:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY}){
        VulkanQueueHealth health;e={};e.health=&health;e.lossAtPreparation=stage;
        if(stage==1)e.flush=result;
        if(stage==2)e.end=result;
        if(stage==3)e.reset=result;
        Slot s;assert(s.submit(1,nullptr,lock,unlock,&health)==VK_ERROR_DEVICE_LOST);
        assert(health.lost()&&s.deviceLost_&&s.state_==Slot::State::Failed);
        assert(e.flushes==1&&e.ends==unsigned(stage>=2)&&e.resets==unsigned(stage>=3));
        assert(!e.locks&&!e.unlocks&&!e.submits&&!e.bookkeeping);
        ++count;
      }
    // A caller cannot accidentally bypass the owning device state.
    {VulkanQueueHealth owner,other;owner.observe(VK_ERROR_DEVICE_LOST);e={};Slot s;s.owner=&owner;
     assert(s.submit(1,nullptr,lock,unlock,&other)==VK_ERROR_DEVICE_LOST&&!e.flushes&&!e.submits&&!other.lost());++count;}
    e={};Slot s;assert(s.submit(1)==VK_SUCCESS&&e.submits==1&&e.bookkeeping==1);++count;
    std::printf("PASS %u shared queue submit and device loss cases\n",count);
}
