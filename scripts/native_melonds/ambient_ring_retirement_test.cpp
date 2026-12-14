// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <cassert>
#include <cstdio>
#include <initializer_list>
enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,
    VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,VK_NOT_READY=1,VK_TIMEOUT=2};
using namespace ambient::melonds::vk;
using Health=QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
struct Driver {
    VkResult idle=VK_SUCCESS;
    unsigned locks=0,unlocks=0,idles=0,waits=0,blocking=0,polls=0,resets=0,discarded=0;
    bool locked=false;
} driver;
VkResult vkQueueWaitIdle(unsigned queue){
    assert(queue&&driver.locked);++driver.idles;return driver.idle;
}
struct Frame {
    bool submitted=false,retired=false;
    VkResult result=VK_SUCCESS,recovered=VK_SUCCESS;
    unsigned transientFailures=0;
    bool submissionAccepted() const{return submitted;}
    bool retirementKnown() const{return !submitted||retired;}
    VkResult wait(uint64_t timeout,Health* =nullptr){
        assert(submitted&&!retired&&!driver.locked);++driver.waits;
        assert(timeout==0||timeout==UINT64_MAX);
        driver.blocking+=timeout==UINT64_MAX;driver.polls+=timeout==0;
        auto r=result;
        if(transientFailures&&!--transientFailures)result=recovered;
        if(r==VK_SUCCESS)retired=true;
        return r;
    }
    void reset(VkResult proof){
        assert(proof==VK_SUCCESS||proof==VK_ERROR_DEVICE_LOST||!submitted);
        assert(!driver.locked);
        ++driver.resets;
    }
};
struct Slot {Frame frame;bool frontendLease=false,provisional=false;};
struct Interface {
    unsigned queue=1;void* handle=this;
    void (*lock_queue)(void*)=[](void*){assert(!driver.locked);driver.locked=true;++driver.locks;};
    void (*unlock_queue)(void*)=[](void*){assert(driver.locked);driver.locked=false;++driver.unlocks;};
};
struct Ring {
    std::shared_ptr<Health> health_=std::make_shared<Health>();
    std::array<std::unique_ptr<Slot>,32> slots_{};
    Interface* interface_=nullptr;
    Slot* active_=nullptr;
    uint32_t mask_=0x80000009u;
    bool inside_=false,finished_=false,poisoned_=false;
    bool deviceLost() const{return health_&&health_->lost();}
    VkResult noteResult(VkResult r){r=health_->observe(r);if(r==VK_ERROR_DEVICE_LOST)poisoned_=true;return r;}
    VkResult discard(){++driver.discarded;active_=nullptr;return VK_SUCCESS;}
#include "ambient_ring_reset_hook.inc"
};
int main(){
    // 0 empty, 1 unsubmitted, 2 fence pending, 3 fence retired,
    // 4 leased with pending fence, 5 leased with retired fence,
    // 6 unacquired idle transplant. Exercise sparse indices incl. bit 31.
    unsigned cases=0;
    for(unsigned a=0;a<7;++a)for(unsigned b=0;b<7;++b)for(unsigned c=0;c<7;++c)
      for(bool lost:{false,true})
      for(auto idle:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT,VK_ERROR_DEVICE_LOST})
      for(auto fa:{VK_SUCCESS,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_TIMEOUT,VK_ERROR_DEVICE_LOST})
      for(auto fb:{VK_SUCCESS,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_TIMEOUT,VK_ERROR_DEVICE_LOST})
      for(auto fc:{VK_SUCCESS,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_TIMEOUT,VK_ERROR_DEVICE_LOST}){
        driver={};driver.idle=idle;
        const VkResult fences[]{fa,fb,fc};
        Interface interface;Ring ring;ring.interface_=&interface;
        if(lost)ring.health_->observe(VK_ERROR_DEVICE_LOST);
        unsigned present=0,pending=0;bool leased=false;
        const unsigned states[]{a,b,c},indices[]{0,3,31};
        for(unsigned n=0;n<3;++n){
            const auto s=states[n];if(!s)continue;
            auto slot=std::make_unique<Slot>();
            slot->frame.submitted=s>=2;
            slot->frame.result=fences[n];
            slot->frame.retired=s==3||s==5||s==6;
            slot->frontendLease=s==4||s==5;slot->provisional=s==6;
            present++;pending+=s==2||s==4;leased|=slot->frontendLease;
            ring.slots_[indices[n]]=std::move(slot);
        }
        const bool needQueue=!lost&&(leased||pending);
        const bool fallback=needQueue&&idle!=VK_SUCCESS&&idle!=VK_ERROR_DEVICE_LOST;
        // Independent expected proof: the first unresolved error wins
        // unless any remaining accepted fence reports device loss.
        // Before that first error a lease-free wait may block; after it
        // (or with any lease) only zero-timeout probes are allowed.
        VkResult expected=VK_SUCCESS;
        unsigned waits=0,blocking=0;
        if(fallback){
            if(leased)expected=idle;
            for(unsigned n=0;n<3;++n){
                if(states[n]!=2&&states[n]!=4)continue;
                const unsigned attempts=expected==VK_SUCCESS&&fences[n]==VK_ERROR_OUT_OF_DEVICE_MEMORY?3:1;
                waits+=attempts;blocking+=expected==VK_SUCCESS?attempts:0;
                if(fences[n]==VK_ERROR_DEVICE_LOST){expected=VK_SUCCESS;break;}
                if(expected==VK_SUCCESS&&fences[n]!=VK_SUCCESS)expected=fences[n];
            }
        }
        assert(ring.tryReset()==expected);
        assert(driver.locks==unsigned(needQueue)&&driver.unlocks==driver.locks&&!driver.locked);
        assert(driver.idles==(needQueue?(idle==VK_ERROR_OUT_OF_HOST_MEMORY?3u:1u):0u));
        assert(driver.waits==waits&&driver.blocking==blocking&&driver.polls==waits-blocking);
        if(expected!=VK_SUCCESS){
            assert(ring.interface_==&interface&&ring.health_&&ring.poisoned_);
            unsigned retained=0;
            for(unsigned n=0;n<3;++n){
                const bool unresolved=states[n]==4||states[n]==5||
                    (states[n]==2&&fences[n]!=VK_SUCCESS);
                assert(bool(ring.slots_[indices[n]])==unresolved);
                retained+=unresolved;
            }
            assert(driver.resets==present-retained);
            // Only unresolved owners remain available for a later retry.
            driver.idle=VK_SUCCESS;
            for(auto& slot:ring.slots_)if(slot)slot->frame.result=VK_SUCCESS;
            assert(ring.tryReset()==VK_SUCCESS);
        }
        assert(driver.resets==present&&!ring.interface_&&!ring.health_&&!ring.active_&&!ring.mask_);
        assert(!ring.poisoned_&&!ring.inside_&&!ring.finished_);
        for(auto& slot:ring.slots_)assert(!slot);
        ++cases;
      }
    // Retry transient fence OOM only before the first unresolved error
    // and only if no frontend lease is outstanding. Later successful
    // fence proof is retained, but cannot retire a frontend reader.
    unsigned transientCases=0;
    for(auto oom:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY})
      for(unsigned failures=1;failures<=4;++failures)
      for(auto recovered:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_TIMEOUT})
      for(bool leased:{false,true}){
        driver={};driver.idle=VK_TIMEOUT;Interface interface;Ring ring;ring.interface_=&interface;
        auto slot=std::make_unique<Slot>();slot->frame.submitted=true;slot->frontendLease=leased;
        slot->frame.result=oom;slot->frame.recovered=recovered;slot->frame.transientFailures=failures;
        ring.slots_[31]=std::move(slot);
        const bool reached=!leased&&failures<3;
        const auto expected=leased?VK_TIMEOUT:reached?(recovered==VK_ERROR_DEVICE_LOST?VK_SUCCESS:recovered):oom;
        assert(ring.tryReset()==expected);
        const unsigned attempts=leased?1:reached?failures+1:3;
        assert(driver.waits==attempts&&driver.blocking==(leased?0:attempts));
        if(expected!=VK_SUCCESS){
            assert(ring.slots_[31]&&ring.poisoned_&&!driver.resets);
            driver.idle=VK_SUCCESS;assert(ring.tryReset()==VK_SUCCESS);
        }
        assert(driver.resets==1&&!ring.interface_&&!ring.slots_[31]);
        ++transientCases;
      }
    std::printf("PASS %u transient ring fence OOM recovery cases\n",transientCases);
    // The wrapper's preflight trim must not wait on a driver or disturb
    // any active frame, pending submission or frontend lease.
    for(bool connected:{false,true})for(bool active:{false,true})
      for(bool leased:{false,true})for(bool submitted:{false,true})
      for(bool retired:{false,true}){
        driver={};Interface interface;Ring ring;
        if(connected)ring.interface_=&interface;
        ring.slots_[3]=std::make_unique<Slot>();
        ring.slots_[3]->frontendLease=leased;
        ring.slots_[3]->frame.submitted=submitted;ring.slots_[3]->frame.retired=retired;
        if(active)ring.active_=ring.slots_[3].get();
        const bool released=connected&&!active&&!leased&&(!submitted||retired);
        assert(ring.reclaimRetiredForTeardown()==unsigned(released));
        assert(bool(ring.slots_[3])==!released&&driver.resets==unsigned(released));
        assert(!ring.reclaimRetiredForTeardown()&&!driver.waits&&!driver.locks);
        assert(bool(ring.active_)==active);
        ++cases;
      }
    // Even an active accepted slot can be reclaimed when its own fence
    // retires, but a pending or frontend-leased active slot remains owned.
    for(bool leased:{false,true})for(bool retired:{false,true})
      for(auto fence:{VK_SUCCESS,VK_TIMEOUT}){
        driver={};driver.idle=VK_TIMEOUT;
        Interface interface;Ring ring;ring.interface_=&interface;
        auto slot=std::make_unique<Slot>();slot->frame.submitted=true;
        slot->frame.retired=retired;slot->frame.result=fence;slot->frontendLease=leased;
        ring.active_=slot.get();ring.slots_[3]=std::move(slot);ring.finished_=true;
        auto blocker=std::make_unique<Slot>();blocker->frontendLease=true;
        ring.slots_[31]=std::move(blocker);
        assert(ring.tryReset()==VK_TIMEOUT);
        const bool keep=leased||(!retired&&fence!=VK_SUCCESS);
        assert(bool(ring.slots_[3])==keep&&bool(ring.active_)==keep&&ring.finished_==keep);
        assert(ring.slots_[31]&&driver.resets==unsigned(!keep));
        driver.idle=VK_SUCCESS;assert(ring.tryReset()==VK_SUCCESS);
        assert(!ring.active_&&!ring.finished_&&driver.resets==2);
        ++cases;
      }
    // Abandoned recording has no accepted GPU work, and an initialized
    // empty ring never needs a queue wait (including during device loss).
    for(bool active:{false,true})for(bool lost:{false,true}){
        driver={};driver.idle=VK_ERROR_OUT_OF_HOST_MEMORY;
        Interface interface;Ring ring;ring.interface_=&interface;
        if(active){ring.slots_[0]=std::make_unique<Slot>();ring.active_=ring.slots_[0].get();}
        if(lost)ring.health_->observe(VK_ERROR_DEVICE_LOST);
        assert(ring.tryReset()==VK_SUCCESS);
        assert(driver.discarded==unsigned(active)&&!driver.locks&&!driver.idles&&!driver.waits);
        assert(driver.resets==unsigned(active));
        ++cases;
    }
    std::printf("PASS %u sparse ring retirement proof and retry cases\n",cases);
}
