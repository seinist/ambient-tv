// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <initializer_list>

using VkFence=unsigned;
enum VkResult {VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,
               VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_TIMEOUT=2};
constexpr unsigned VK_NULL_HANDLE=0,VK_TRUE=1;
constexpr unsigned VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO=1;
constexpr unsigned VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT=1;
struct VkCommandBufferBeginInfo {unsigned sType=0,flags=0;};
struct Driver {
    VkResult waitResult=VK_SUCCESS,resetResult=VK_SUCCESS,beginResult=VK_SUCCESS;
    unsigned waits=0,resets=0,begins=0;
} driver;
VkResult vkWaitForFences(unsigned device,unsigned count,const VkFence* fence,unsigned all,uint64_t) {
    assert(device&&count==1&&fence&&*fence==7&&all==VK_TRUE);
    ++driver.waits;return driver.waitResult;
}
VkResult vkResetCommandPool(unsigned device,unsigned pool,unsigned flags){
    assert(device&&pool&&!flags);++driver.resets;return driver.resetResult;
}
VkResult vkBeginCommandBuffer(unsigned command,const VkCommandBufferBeginInfo* begin){
    assert(command&&begin&&begin->sType==VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO&&
           begin->flags==VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
    ++driver.begins;return driver.beginResult;
}
struct Uploads {
    unsigned buffer_=1,fence_=7,used_=32,initialBegins=0;
    bool recording_=false;
    VkResult begin(){++initialBegins;assert(!fence_);recording_=true;used_=0;return VK_SUCCESS;}
#include "ambient_upload_retired_hook.inc"
};
struct Descriptors {
    unsigned resets=0;
    VkResult result=VK_SUCCESS;
    VkResult discardUnsubmitted(){++resets;return result;}
};
struct Slot {
    enum class State {Idle,Recording,Submitted,Failed};
    unsigned device_=1,pool_=2,cmd_=3,fence_=7;
    State state_=State::Submitted;
    mutable bool retired_=false;
    bool abandoned_=false;
    Uploads uploads_;
    Descriptors descriptors_;
#include "ambient_frame_begin_hook.inc"
#include "ambient_frame_wait_hook.inc"
};
int main(){
    unsigned count=0;
    // Failed waits are never cached. A later successful wait proves
    // retirement, and both begin and repeated waits reuse that proof.
    for(auto failure:{VK_TIMEOUT,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY})
      for(unsigned failed=1;failed<=8;++failed){
        driver={};driver.waitResult=failure;Slot slot;
        for(unsigned i=0;i<failed;++i)assert(slot.begin(0)==failure&&!slot.retired_);
        assert(driver.waits==failed&&driver.resets==0&&slot.descriptors_.resets==0);
        driver.waitResult=VK_SUCCESS;
        assert(slot.wait()==VK_SUCCESS&&slot.wait(0)==VK_SUCCESS&&slot.retired_);
        assert(slot.begin()==VK_SUCCESS&&driver.waits==failed+1&&driver.resets==1&&driver.begins==1);
        assert(slot.state_==Slot::State::Recording&&!slot.retired_&&slot.uploads_.recording_&&
               !slot.uploads_.fence_&&!slot.uploads_.used_&&slot.descriptors_.resets==1);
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
    driver={};Slot idle;idle.state_=Slot::State::Idle;idle.uploads_.fence_=0;
    assert(idle.begin()==VK_SUCCESS&&driver.waits==0&&idle.uploads_.initialBegins==1);
    assert(idle.begin()==VK_ERROR_INITIALIZATION_FAILED&&idle.wait()==VK_ERROR_INITIALIZATION_FAILED);
    ++count;
    for(unsigned fence=0;fence<9;++fence)for(bool recording:{false,true})for(bool buffer:{false,true}){
        Uploads upload;upload.fence_=fence;upload.recording_=recording;upload.buffer_=unsigned(buffer);
        const bool ok=fence==7&&!recording&&buffer;
        assert((upload.beginAfterRetirement(7)==VK_SUCCESS)==ok);
        assert(upload.fence_==(ok?0:fence)&&upload.used_==(ok?0u:32u)&&upload.recording_==(ok||recording));
        ++count;
    }
    std::printf("PASS %u frame retirement and upload fence identity cases\n",count);
}
