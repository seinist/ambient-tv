// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdlib>
#include <cstdint>
#include <cstdio>
#include <initializer_list>
#include "ambient_queue_retirement.h"

using VkFence=unsigned;
enum VkResult {VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,
               VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,VK_NOT_READY=1,VK_TIMEOUT=2};
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
constexpr unsigned VK_NULL_HANDLE=0,VK_TRUE=1;
constexpr unsigned VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO=1;
constexpr unsigned VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT=1;
struct VkCommandBufferBeginInfo {unsigned sType=0,flags=0;};
struct Driver {
    VkResult waitResult=VK_SUCCESS,resetResult=VK_SUCCESS,beginResult=VK_SUCCESS;
    unsigned waits=0,resets=0,begins=0,poolsDestroyed=0,fencesDestroyed=0;
    unsigned transientFailures=0;
    VkResult recoveredResult=VK_SUCCESS,statusResult=VK_NOT_READY;
    unsigned statusQueries=0,lossAt=0,stageMask=0;
    VulkanQueueHealth* health=nullptr;
    void stage(unsigned n){
        stageMask|=1u<<n;
        if(health&&lossAt==n)health->observe(VK_ERROR_DEVICE_LOST);
    }
} driver;
VkResult vkWaitForFences(unsigned device,unsigned count,const VkFence* fence,unsigned all,uint64_t) {
    assert(device&&count==1&&fence&&*fence==7&&all==VK_TRUE);
    ++driver.waits;driver.stage(1);
    if(driver.transientFailures){--driver.transientFailures;return driver.waitResult;}
    return driver.recoveredResult;
}
VkResult vkGetFenceStatus(unsigned device,VkFence fence){
    assert(device&&fence==7);
    ++driver.statusQueries;driver.stage(2);
    return driver.statusResult;
}
VkResult vkResetCommandPool(unsigned device,unsigned pool,unsigned flags){
    assert(device&&pool&&!flags);++driver.resets;driver.stage(4);return driver.resetResult;
}
VkResult vkBeginCommandBuffer(unsigned command,const VkCommandBufferBeginInfo* begin){
    assert(command&&begin&&begin->sType==VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO&&
           begin->flags==VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
    ++driver.begins;driver.stage(6);return driver.beginResult;
}
void vkDestroyCommandPool(unsigned device,unsigned pool,void*){
    assert(device&&pool);++driver.poolsDestroyed;
}
void vkDestroyFence(unsigned device,unsigned fence,void*){
    assert(device&&fence);++driver.fencesDestroyed;
}
struct Uploads {
    unsigned buffer_=1,fence_=7,used_=32,initialBegins=0;
    uint64_t quadOffsets_[2]{0,48};
    bool recording_=false;
    unsigned destroyed=0;
    VulkanQueueHealth* health_=nullptr;
    void reset(){++destroyed;buffer_=fence_=used_=0;recording_=false;}
    VkResult begin(){++initialBegins;assert(!fence_);recording_=true;used_=0;driver.stage(5);return VK_SUCCESS;}
    bool discard(){driver.stage(7);recording_=false;return true;}
#include "ambient_upload_retired_hook.inc"
};
struct Descriptors {
    unsigned resets=0,destroyed=0;
    void reset(){++destroyed;}
    VkResult result=VK_SUCCESS;
    VkResult discardUnsubmitted(){++resets;driver.stage(3);return result;}
};
struct Slot {
    enum class State {Idle,Recording,Submitted,Failed};
    unsigned device_=1,pool_=2,cmd_=3,fence_=7;
    State state_=State::Submitted;
    mutable bool retired_=false,deviceLost_=false;
    bool abandoned_=false;
    Uploads uploads_;
    Descriptors descriptors_;
    VulkanQueueHealth* owner=nullptr;
    VulkanQueueHealth* queueHealth() const noexcept{return owner;}
#include "ambient_frame_begin_hook.inc"
#include "ambient_frame_idle_hook.inc"
#include "ambient_frame_wait_hook.inc"
#include "ambient_frame_slot_discard_hook.inc"
#include "ambient_frame_reset_hook.inc"
};
int main(){
    unsigned count=0;
    // Inject loss after each actual driver/arena boundary, including the
    // OOM fence-status fallback and discard. No later operation may run.
    const unsigned sequences[][5]={{1,3,4,6,0},{4,5,6,0,0},{4,7,3,0,0},{1,2,3,4,6}};
    unsigned sharedCases=0;
    for(bool bound:{false,true})
    for(unsigned mode=0;mode<4;++mode)
      for(unsigned loss=0;loss<=7;++loss)
      for(bool initial:{false,true}){
        driver={};VulkanQueueHealth health;driver.health=&health;driver.lossAt=loss;
        Slot slot;slot.owner=bound?&health:nullptr;
        if(mode==1){slot.state_=Slot::State::Idle;slot.uploads_.fence_=0;}
        if(mode==2){slot.state_=Slot::State::Recording;slot.uploads_.recording_=true;slot.uploads_.fence_=0;}
        if(mode==3){driver.recoveredResult=VK_ERROR_OUT_OF_HOST_MEMORY;driver.statusResult=VK_SUCCESS;}
        if(initial)health.observe(VK_ERROR_DEVICE_LOST);
        unsigned mask=0;bool lost=initial;
        if(!initial)for(unsigned stage:sequences[mode]){
            if(!stage)break;
            mask|=1u<<stage;
            if(stage==loss){lost=true;break;}
        }
        auto* argument=bound?nullptr:&health;
        const auto result=mode==2?slot.discard(argument):slot.begin(UINT64_MAX,argument);
        assert(result==(lost?VK_ERROR_DEVICE_LOST:VK_SUCCESS));
        assert(driver.stageMask==mask&&health.lost()==lost&&slot.deviceLost_==lost);
        if(lost){
            assert(slot.wait(UINT64_MAX,argument)==VK_ERROR_DEVICE_LOST);
            assert(slot.begin(UINT64_MAX,argument)==VK_ERROR_DEVICE_LOST);
            assert(slot.discard(argument)==VK_ERROR_DEVICE_LOST);
            assert(driver.stageMask==mask);
        }
        ++sharedCases;
      }
    // Teardown uses the same bound state via its implicit wait. Device loss
    // is destruction proof, not successful readable retirement.
    for(bool cached:{false,true})for(bool explicitOther:{false,true})
      for(bool lost:{false,true}){
        driver={};VulkanQueueHealth owner,other;Slot slot;
        slot.owner=&owner;slot.retired_=cached;
        if(lost)owner.observe(VK_ERROR_DEVICE_LOST);
        slot.noteDeviceIdle();
        assert(slot.retired_==(cached||!lost));
        if(explicitOther)assert(slot.wait(UINT64_MAX,&other)==
            (lost?VK_ERROR_DEVICE_LOST:VK_SUCCESS));
        assert(slot.tryReset()==VK_SUCCESS&&!driver.waits&&!driver.statusQueries);
        assert(driver.poolsDestroyed==1&&driver.fencesDestroyed==1&&!other.lost());
        ++sharedCases;
      }
    std::printf("PASS %u shared frame recycle, wait and discard health cases\n",sharedCases);
    // Retryable failed waits are never cached. A later successful wait proves
    // retirement, and both begin and repeated waits reuse that proof.
    for(auto failure:{VK_TIMEOUT,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY})
      for(unsigned failed=1;failed<=8;++failed){
        driver={};driver.waitResult=failure;driver.transientFailures=failed;Slot slot;
        for(unsigned i=0;i<failed;++i)assert(slot.begin(0)==failure&&!slot.retired_);
        assert(driver.waits==failed&&driver.resets==0&&slot.descriptors_.resets==0);
        driver.waitResult=VK_SUCCESS;
        assert(slot.wait()==VK_SUCCESS&&slot.wait(0)==VK_SUCCESS&&slot.retired_);
        assert(slot.begin()==VK_SUCCESS&&driver.waits==failed+1&&driver.resets==1&&driver.begins==1);
        assert(slot.state_==Slot::State::Recording&&!slot.retired_&&slot.uploads_.recording_&&
               !slot.uploads_.fence_&&!slot.uploads_.used_&&slot.descriptors_.resets==1);
        ++count;
      }
    // A failed wait is recoverable only with actual signaled-fence proof;
    // an explicit DEVICE_LOST must not be cached as successful retirement.
    for(auto wait:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,
                   VK_TIMEOUT,VK_ERROR_DEVICE_LOST,VK_SUCCESS})
      for(auto status:{VK_SUCCESS,VK_NOT_READY,VK_ERROR_DEVICE_LOST,
                       VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY})
      for(bool cached:{false,true}){
        driver={};driver.waitResult=wait;driver.transientFailures=1;
        driver.statusResult=status;Slot slot;slot.retired_=cached;
        const bool query=!cached&&(wait==VK_ERROR_OUT_OF_HOST_MEMORY||wait==VK_ERROR_OUT_OF_DEVICE_MEMORY);
        const auto expected=cached?VK_SUCCESS:
            query&&(status==VK_SUCCESS||status==VK_ERROR_DEVICE_LOST)?status:wait;
        assert(slot.wait()==expected&&slot.retired_==(expected==VK_SUCCESS));
        assert(driver.waits==unsigned(!cached)&&driver.statusQueries==unsigned(query));
        if(expected==VK_SUCCESS)
            assert(slot.wait()==VK_SUCCESS&&driver.waits==unsigned(!cached)&&
                   driver.statusQueries==unsigned(query));
        if(expected==VK_ERROR_DEVICE_LOST){
            // Even a driver which subsequently returns success cannot
            // revive a frame from the lost device.
            driver.recoveredResult=VK_SUCCESS;driver.statusResult=VK_SUCCESS;
            for(unsigned retry=0;retry<8;++retry){
                assert(slot.wait()==VK_ERROR_DEVICE_LOST&&!slot.retired_);
                assert(slot.begin()==VK_ERROR_DEVICE_LOST&&!slot.retired_);
            }
            assert(slot.deviceLost_&&driver.waits==1&&driver.statusQueries==unsigned(query));
            assert(!driver.resets&&!driver.begins&&!slot.descriptors_.resets);
            slot.reset();
            assert(driver.waits==1&&driver.poolsDestroyed==1&&driver.fencesDestroyed==1);
            assert(!slot.deviceLost_&&!slot.retired_&&slot.wait()==VK_ERROR_INITIALIZATION_FAILED);
        }
        ++count;
      }
    for(unsigned stage=0;stage<4;++stage){
        driver={};Slot slot;
        if(stage==0)slot.descriptors_.result=VK_ERROR_OUT_OF_HOST_MEMORY;
        if(stage==1)driver.resetResult=VK_ERROR_DEVICE_LOST;
        if(stage==2)slot.uploads_.fence_=8;
        if(stage==3)driver.beginResult=VK_ERROR_OUT_OF_HOST_MEMORY;
        assert(slot.begin()!=VK_SUCCESS&&driver.waits==1&&slot.retired_);
        assert(slot.state_==(stage==0?Slot::State::Submitted:Slot::State::Failed));
        assert(driver.resets==unsigned(stage!=0)&&driver.begins==unsigned(stage==3));
        ++count;
    }
    // Device loss from descriptor recycling, command-pool reset or command
    // recording is terminal even when the previous submission retired.
    for(unsigned stage=0;stage<3;++stage){
        driver={};Slot slot;
        if(stage==0)slot.descriptors_.result=VK_ERROR_DEVICE_LOST;
        if(stage==1)driver.resetResult=VK_ERROR_DEVICE_LOST;
        if(stage==2)driver.beginResult=VK_ERROR_DEVICE_LOST;
        assert(slot.begin()==VK_ERROR_DEVICE_LOST&&slot.deviceLost_);
        const auto waits=driver.waits,resets=driver.resets,begins=driver.begins;
        for(unsigned retry=0;retry<8;++retry){
            assert(slot.begin()==VK_ERROR_DEVICE_LOST);
            assert(slot.wait()==VK_ERROR_DEVICE_LOST);
        }
        assert(driver.waits==waits&&driver.resets==resets&&driver.begins==begins);
        slot.reset(VK_ERROR_DEVICE_LOST);
        assert(!slot.deviceLost_&&driver.poolsDestroyed==1&&driver.fencesDestroyed==1);
        ++count;
    }
    // A retired fence does not permit reuse after a subsequent device loss.
    for(unsigned stage=0;stage<3;++stage)
      for(bool cached:{false,true}){
        driver={};Slot slot;slot.retired_=cached;
        if(stage==0)slot.descriptors_.result=VK_ERROR_DEVICE_LOST;
        if(stage==1)driver.resetResult=VK_ERROR_DEVICE_LOST;
        if(stage==2)driver.beginResult=VK_ERROR_DEVICE_LOST;
        assert(slot.begin()==VK_ERROR_DEVICE_LOST&&slot.deviceLost_);
        const auto waits=driver.waits,resets=driver.resets,begins=driver.begins;
        const auto descriptorResets=slot.descriptors_.resets;
        driver.resetResult=driver.beginResult=slot.descriptors_.result=VK_SUCCESS;
        for(unsigned retry=0;retry<8;++retry){
            assert(slot.begin()==VK_ERROR_DEVICE_LOST);
            assert(slot.wait()==VK_ERROR_DEVICE_LOST);
        }
        assert(driver.waits==waits&&driver.resets==resets&&driver.begins==begins&&
               slot.descriptors_.resets==descriptorResets);
        slot.reset();
        assert(!slot.deviceLost_&&slot.wait()==VK_ERROR_INITIALIZATION_FAILED);
        ++count;
      }
    // A first frame has no prior fence retirement to fall back on.
    for(unsigned stage=0;stage<2;++stage){
        driver={};Slot slot;slot.state_=Slot::State::Idle;slot.uploads_.fence_=0;
        if(stage==0)driver.resetResult=VK_ERROR_DEVICE_LOST;
        else driver.beginResult=VK_ERROR_DEVICE_LOST;
        assert(slot.begin()==VK_ERROR_DEVICE_LOST&&slot.deviceLost_);
        assert(slot.state_==Slot::State::Failed&&!slot.retired_&&!driver.waits);
        assert(driver.resets==1&&driver.begins==stage&&slot.uploads_.initialBegins==stage);
        driver.resetResult=driver.beginResult=VK_SUCCESS;
        for(unsigned retry=0;retry<8;++retry){
            assert(slot.begin()==VK_ERROR_DEVICE_LOST&&slot.wait()==VK_ERROR_DEVICE_LOST);
        }
        assert(!driver.waits&&driver.resets==1&&driver.begins==stage&&
               slot.uploads_.initialBegins==stage&&!slot.descriptors_.resets);
        slot.reset();
        assert(driver.poolsDestroyed==1&&driver.fencesDestroyed==1&&!slot.deviceLost_);
        ++count;
    }
    // A descriptor allocation failure is retryable without querying a
    // previously retired fence, but only until a real device loss occurs.
    for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY})
      for(unsigned failed=1;failed<=8;++failed){
        driver={};Slot slot;slot.descriptors_.result=failure;
        for(unsigned retry=0;retry<failed;++retry)
            assert(slot.begin()==failure&&slot.retired_&&!slot.deviceLost_);
        assert(driver.waits==1&&!driver.resets&&!driver.begins&&slot.descriptors_.resets==failed);
        slot.descriptors_.result=VK_ERROR_DEVICE_LOST;
        assert(slot.begin()==VK_ERROR_DEVICE_LOST&&slot.deviceLost_);
        slot.descriptors_.result=VK_SUCCESS;
        assert(slot.begin()==VK_ERROR_DEVICE_LOST&&slot.wait()==VK_ERROR_DEVICE_LOST);
        assert(driver.waits==1&&!driver.resets&&!driver.begins&&slot.descriptors_.resets==failed+1);
        slot.reset();
        assert(driver.poolsDestroyed==1&&driver.fencesDestroyed==1&&!slot.deviceLost_);
        ++count;
      }
    driver={};Slot idle;idle.state_=Slot::State::Idle;idle.uploads_.fence_=0;
    assert(idle.begin()==VK_SUCCESS&&driver.waits==0&&idle.uploads_.initialBegins==1);
    assert(idle.begin()==VK_ERROR_INITIALIZATION_FAILED&&idle.wait()==VK_ERROR_INITIALIZATION_FAILED);
    ++count;
    for(unsigned fence=0;fence<9;++fence)for(bool recording:{false,true})for(bool buffer:{false,true}){
        Uploads upload;upload.fence_=fence;upload.recording_=recording;upload.buffer_=unsigned(buffer);
        const bool ok=fence==7&&!recording&&buffer;
        assert((upload.beginAfterRetirement(7)==VK_SUCCESS)==ok);
        assert(upload.fence_==(ok?0:fence)&&upload.used_==(ok?0u:32u)&&upload.recording_==(ok||recording));
        assert(upload.quadOffsets_[0]==(ok?UINT64_MAX:0)&&upload.quadOffsets_[1]==(ok?UINT64_MAX:48));
        ++count;
    }
    {driver={};VulkanQueueHealth owner;owner.observe(VK_ERROR_DEVICE_LOST);
     Uploads upload;upload.health_=&owner;
     assert(upload.beginAfterRetirement(7)==VK_ERROR_DEVICE_LOST&&upload.fence_==7&&!upload.recording_&&upload.used_==32);++count;}
    // A real v5 idle event retires the current accepted submission,
    // not the next one. Never turn a lost device into readable proof.
    for(auto state:{Slot::State::Idle,Slot::State::Recording,Slot::State::Submitted,Slot::State::Failed})
      for(bool lost:{false,true})for(bool cached:{false,true}){
        driver={};driver.recoveredResult=VK_ERROR_OUT_OF_HOST_MEMORY;
        Slot slot;slot.state_=state;slot.deviceLost_=lost;slot.retired_=cached;
        slot.noteDeviceIdle();
        const bool proof=cached||(state==Slot::State::Submitted&&!lost);
        assert(slot.retired_==proof);
        assert(slot.retirementKnown()==(state!=Slot::State::Submitted||proof));
        assert(driver.waits==0&&driver.statusQueries==0);
        if(state==Slot::State::Submitted&&!lost){
            assert(slot.wait()==VK_SUCCESS&&driver.waits==0);
            assert(slot.begin()==VK_SUCCESS&&driver.waits==0&&!slot.retired_);
            // The next accepted submission must not inherit the old proof.
            slot.state_=Slot::State::Submitted;
            assert(!slot.retirementKnown()&&slot.wait()==VK_ERROR_OUT_OF_HOST_MEMORY);
            assert(driver.waits==1&&!slot.retired_);
        }else if(lost)assert(slot.wait()==VK_ERROR_DEVICE_LOST&&driver.waits==0);
        ++count;
      }
    // The proof belongs only to teardown. A lost device must not be
    // exposed as successful frame/readback retirement.
    for(auto state:{Slot::State::Idle,Slot::State::Recording,Slot::State::Submitted,Slot::State::Failed})
      for(auto proof:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_NOT_READY,VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT})
      for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST,VK_TIMEOUT})
      for(unsigned transient=0;transient<4;++transient)
      for(bool retired:{false,true}){
        driver={};driver.waitResult=failure;driver.transientFailures=transient;
        Slot slot;slot.state_=state;slot.retired_=retired;
        const auto resetResult=slot.tryReset(proof);
        unsigned expected=0;
        if(state==Slot::State::Submitted&&proof!=VK_SUCCESS&&proof!=VK_ERROR_DEVICE_LOST&&!retired){
            expected=1;
            if(failure==VK_ERROR_OUT_OF_HOST_MEMORY||failure==VK_ERROR_OUT_OF_DEVICE_MEMORY)
                expected=transient<2?transient+1:3;
        }
        const bool unknown=state==Slot::State::Submitted&&proof!=VK_SUCCESS&&
            proof!=VK_ERROR_DEVICE_LOST&&!retired&&
            ((failure==VK_TIMEOUT&&transient!=0)||
             ((failure==VK_ERROR_OUT_OF_HOST_MEMORY||failure==VK_ERROR_OUT_OF_DEVICE_MEMORY)&&transient>=3));
        assert(driver.waits==expected);
        if(unknown){
            assert(resetResult==failure&&slot.device_&&slot.pool_&&slot.fence_);
            assert(!driver.poolsDestroyed&&!driver.fencesDestroyed&&!slot.uploads_.destroyed&&!slot.descriptors_.destroyed);
            driver.transientFailures=0;
            assert(slot.tryReset()==VK_SUCCESS);
        }else assert(resetResult==VK_SUCCESS);
        assert(driver.poolsDestroyed==1&&driver.fencesDestroyed==1);
        assert(slot.uploads_.destroyed==1&&slot.descriptors_.destroyed==1);
        assert(!slot.device_&&!slot.pool_&&!slot.cmd_&&!slot.fence_&&!slot.retired_&&!slot.deviceLost_&&!slot.abandoned_);
        assert(slot.state_==Slot::State::Idle&&slot.wait()==VK_ERROR_INITIALIZATION_FAILED);
        ++count;
      }
    // The slot's bound owner health must apply to implicit reset, even
    // when the caller provides no explicit health pointer or queue proof.
    unsigned teardownCases=0;
    for(auto proof:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_NOT_READY,VK_TIMEOUT})
      for(bool initial:{false,true})for(unsigned loss:{0u,1u,2u})
      for(bool retired:{false,true})
      for(auto result:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT}){
        driver={};VulkanQueueHealth health;driver.health=&health;driver.lossAt=loss;
        driver.recoveredResult=result;driver.statusResult=VK_SUCCESS;
        Slot slot;slot.owner=&health;slot.retired_=retired;
        if(initial)health.observe(VK_ERROR_DEVICE_LOST);
        const bool wait=!initial&&!retired&&proof!=VK_SUCCESS&&proof!=VK_ERROR_DEVICE_LOST;
        const bool query=wait&&loss!=1&&result==VK_ERROR_OUT_OF_HOST_MEMORY;
        const bool lost=initial||(wait&&(loss==1||result==VK_ERROR_DEVICE_LOST||(query&&loss==2)));
        const bool unresolved=wait&&!lost&&result==VK_TIMEOUT;
        assert(slot.tryReset(proof)==(unresolved?VK_TIMEOUT:VK_SUCCESS));
        assert(driver.waits==unsigned(wait)&&driver.statusQueries==unsigned(query)&&health.lost()==lost);
        if(unresolved){
            assert(slot.device_&&slot.owner==&health&&!driver.poolsDestroyed);
            health.observe(VK_ERROR_DEVICE_LOST);
            assert(slot.tryReset()==VK_SUCCESS&&driver.waits==1);
        }
        assert(driver.poolsDestroyed==1&&driver.fencesDestroyed==1);
        ++teardownCases;
      }
    std::printf("PASS %u negotiated device health teardown cases\n",teardownCases);
    std::printf("PASS %u frame retirement and upload fence identity cases\n",count);
}
