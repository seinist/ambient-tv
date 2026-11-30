// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdlib>
#include <cstdint>
#include <cstdio>
#include <initializer_list>
#include <array>
#include <memory>
#include <new>
#include "ambient_queue_retirement.h"

enum VkResult {
    VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,
    VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_OUT_OF_DEVICE_MEMORY=-2,VK_NOT_READY=1,VK_TIMEOUT=2
};
using ambient::melonds::vk::allocateWithIdleReclaim;
using ambient::melonds::vk::reassignIdleSyncSlots;
using ambient::melonds::vk::releaseProvisionalSyncSlots;
using ambient::melonds::vk::reclaimProvisionalSyncSlots;
using ambient::melonds::vk::hasProvisionalSyncSlots;
using ambient::melonds::vk::exchangeProvisionalSyncSlot;
using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<VkResult,VK_ERROR_DEVICE_LOST,
    VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY>;
struct Driver {
    unsigned locks=0,unlocks=0,waits=0,failures=0,resets=0,frameWaits=0,probes=0;
    bool locked=false;
    unsigned allocationCalls=0,requirementProbes=0;
    uint64_t allocationLimit=0,requiredOutput=0;
    VkResult requirementResult=VK_SUCCESS;
    VkResult allocationResult=VK_SUCCESS;
    VulkanQueueHealth* loseOnReset=nullptr;
    VkResult failure=VK_SUCCESS,final=VK_SUCCESS,proof=VK_NOT_READY;
} driver;
void lock(void*){assert(!driver.locked);driver.locked=true;++driver.locks;}
void unlock(void*){assert(driver.locked);driver.locked=false;++driver.unlocks;}
VkResult vkQueueWaitIdle(unsigned queue){
    assert(queue&&driver.locked);++driver.waits;
    if(driver.failures){--driver.failures;return driver.failure;}
    return driver.final;
}
struct Interface {void* handle=nullptr;unsigned queue=1;void(*lock_queue)(void*)=lock;void(*unlock_queue)(void*)=unlock;};
struct EmulatorQueue {
    unsigned queue=1;void* handle=nullptr;
    bool available=true;
    std::shared_ptr<VulkanQueueHealth> health;
    bool valid() const noexcept{return available;}
#include "ambient_emulator_queue_idle_hook.inc"
};
using VkDeviceSize=uint64_t;
struct FrameBudget {VkDeviceSize ringBytes=256ull*1024*1024,uploadBytes=16;};
struct Frame {
    bool accepted;
    VkResult result;
    unsigned waits=0,discards=0;
    VkDeviceSize bytes=0;
    VkDeviceSize allocationBytes() const{return bytes;}
    bool submissionAccepted() const{return accepted;}
    bool idleProof=false;
    void noteDeviceIdle(){if(accepted)idleProof=true;}
    bool retirementKnown() const{return !accepted||idleProof;}
    VkResult wait(uint64_t timeout=UINT64_MAX,VulkanQueueHealth* =nullptr){
        if(idleProof)return VK_SUCCESS;
        ++waits;++driver.frameWaits;driver.probes+=timeout==0;
        if(result==VK_SUCCESS&&accepted)idleProof=true;
        return result;
    }
    VkResult discard(VulkanQueueHealth* =nullptr){++discards;return result;}
    void reset(VkResult proof){
        assert(!driver.locked);++driver.resets;driver.proof=proof;
        if(driver.loseOnReset)driver.loseOnReset->observe(VK_ERROR_DEVICE_LOST);
    }
};
struct VkExtent2D {unsigned width,height;};
struct Image {VkExtent2D size{256,384};VkDeviceSize bytes=0;
    VkExtent2D extent() const{return size;}
    VkDeviceSize allocationBytes() const{return bytes;}};
struct Slot {
    Frame frame;Image image{};bool frontendLease=true,provisional=false;
    unsigned resizes=0;VkResult resizeResult=VK_SUCCESS;
    VkDeviceSize resizeLimit=0;
    VkResult resizeOutput(const Interface&,VkExtent2D extent,VkDeviceSize limit,VkDeviceSize* required=nullptr,VulkanQueueHealth* =nullptr){
        if(required)*required=0;
        resizeLimit=limit;
        assert(!frontendLease);++resizes;
        if(resizeResult!=VK_SUCCESS)return resizeResult;
        if(driver.requiredOutput>limit){
            if(required)*required=driver.requiredOutput;
            return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        }
        image.size=extent;image.bytes=driver.requiredOutput;
        return VK_SUCCESS;
    }
    static VkResult probeRequired(const Interface&,VkExtent2D,const FrameBudget& budget,VkDeviceSize& required,VulkanQueueHealth* =nullptr){
        ++driver.requirementProbes;required=0;
        if(driver.requirementResult!=VK_SUCCESS)return driver.requirementResult;
        if(driver.requiredOutput>UINT64_MAX-budget.uploadBytes)return VK_ERROR_INITIALIZATION_FAILED;
        required=budget.uploadBytes+driver.requiredOutput;return VK_SUCCESS;
    }
    VkResult initialize(const Interface&,VkExtent2D extent,const FrameBudget& budget,VkDeviceSize limit,VkDeviceSize* required=nullptr,VulkanQueueHealth* =nullptr){
        if(required)*required=0;
        ++driver.allocationCalls;driver.allocationLimit=limit;
        if(driver.allocationResult!=VK_SUCCESS)return driver.allocationResult;
        if(budget.uploadBytes>limit)return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        if(driver.requiredOutput>limit-budget.uploadBytes){
            if(driver.requiredOutput>UINT64_MAX-budget.uploadBytes)return VK_ERROR_INITIALIZATION_FAILED;
            if(required)*required=driver.requiredOutput+budget.uploadBytes;
            return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        }
        frame={false,VK_SUCCESS};frame.bytes=budget.uploadBytes;
        image.size=extent;image.bytes=driver.requiredOutput;frontendLease=false;
        return VK_SUCCESS;
    }
};
struct Ring {
    Slot* active_;
    bool inside_,finished_,poisoned_;
    std::shared_ptr<VulkanQueueHealth> health_=std::make_shared<VulkanQueueHealth>();
    bool deviceLost() const noexcept{return health_&&health_->lost();}
    VkResult noteResult(VkResult r) noexcept {
        if(health_)r=health_->observe(r);
        if(r==VK_ERROR_DEVICE_LOST)poisoned_=true;
        return r;
    }
#include "ambient_frame_discard_hook.inc"
    Interface* interface_=nullptr;
    std::array<std::unique_ptr<Slot>,32> slots_{};
    unsigned mask_=0;
    FrameBudget budget_{};
#include "ambient_ring_allocation_hook.inc"
#include "ambient_ring_reset_hook.inc"
    void reconfigure(uint32_t mask,unsigned index,VkExtent2D extent={256,384}){
#include "ambient_ring_mask_hook.inc"
    }
    void acquire(unsigned index,VkExtent2D extent){
        auto& slot=slots_[index];
#include "ambient_ring_acquire_hook.inc"
    }
    VkResult resize(std::unique_ptr<Slot>& slot,VkExtent2D extent,unsigned index=0){
#include "ambient_ring_resize_hook.inc"
        return VK_SUCCESS;
    }
    VkResult allocate(unsigned index,VkExtent2D extent){
        auto& slot=slots_[index];
#include "ambient_ring_new_slot_hook.inc"
        return VK_SUCCESS;
    }
};

int main(){
    unsigned count=0;
    for(bool accepted:{false,true})for(bool active:{false,true})
      for(bool inside:{false,true})for(bool finished:{false,true})
      for(bool poisoned:{false,true})
      for(auto status:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_INITIALIZATION_FAILED,
                       VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT}){
        Slot slot{{accepted,status}};
        Ring ring{active?&slot:nullptr,inside,finished,poisoned};
        assert(ring.discard()==(active?status:VK_ERROR_INITIALIZATION_FAILED));
        assert(slot.frame.waits==unsigned(active&&accepted));
        assert(slot.frame.discards==unsigned(active&&!accepted));
        assert(!ring.active_);
        assert(ring.inside_==(!active&&inside));
        assert(ring.finished_==(!active&&finished));
        assert(ring.poisoned_==(poisoned||(active&&(accepted||status!=VK_SUCCESS))));
        ++count;
      }
    // Engine and ring share one context health object. Preexisting loss
    // must not touch the frame fence, command pool or frontend queue.
    unsigned sharedLoss=0;
    for(bool active:{false,true})for(bool submitted:{false,true})for(bool discardFirst:{false,true}){
        driver={};Interface interface;
        Ring ring{nullptr,false,false,false};
        ring.interface_=&interface;ring.mask_=1;
        ring.slots_[0]=std::make_unique<Slot>(Slot{{submitted,VK_SUCCESS}});
        if(active)ring.active_=ring.slots_[0].get();
        auto shared=ring.health_;
        EmulatorQueue queue;queue.health=shared;
        shared->observe(VK_ERROR_DEVICE_LOST);
        assert(queue.idle()==VK_ERROR_DEVICE_LOST);
        if(discardFirst&&active)assert(ring.discard()==VK_ERROR_DEVICE_LOST&&!ring.active_);
        assert(ring.tryReset()==VK_SUCCESS&&shared->lost());
        assert(driver.resets==1&&driver.proof==VK_ERROR_DEVICE_LOST);
        assert(!driver.waits&&!driver.locks&&!driver.unlocks&&!driver.frameWaits);
        assert(!ring.active_&&!ring.interface_&&!ring.health_);
        ++sharedLoss;
    }
    std::printf("PASS %u shared-loss teardown states\n",sharedLoss);
    unsigned teardown=0;
    for(bool connected:{false,true})for(bool active:{false,true})for(bool submitted:{false,true})
      for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST,VK_TIMEOUT})
      for(auto final:{VK_SUCCESS,VK_ERROR_DEVICE_LOST})
      for(unsigned failures=0;failures<4;++failures){
        driver={};driver.failure=failure;driver.final=final;driver.failures=failures;
        Interface interface;
        Ring ring{nullptr,true,true,true};
        ring.interface_=connected?&interface:nullptr;
        ring.mask_=5;
        ring.slots_[0]=std::make_unique<Slot>(Slot{{submitted,VK_SUCCESS}});
        ring.slots_[2]=std::make_unique<Slot>(Slot{{false,VK_SUCCESS}});
        if(active)ring.active_=ring.slots_[0].get();
        const auto resetResult=ring.tryReset();
        const bool retry=failure==VK_ERROR_OUT_OF_HOST_MEMORY||failure==VK_ERROR_OUT_OF_DEVICE_MEMORY;
        const unsigned calls=connected?(retry?(failures<2?failures+1:3):1):0;
        const auto proof=!connected?VK_NOT_READY:failures>=calls?failure:final;
        assert(driver.waits==calls&&driver.locks==unsigned(connected)&&driver.unlocks==unsigned(connected));
        const bool unknown=connected&&proof!=VK_SUCCESS&&proof!=VK_ERROR_DEVICE_LOST;
        if(unknown){
            assert(resetResult==proof&&ring.interface_==&interface&&ring.poisoned_);
            assert(ring.slots_[0]&&ring.slots_[2]&&!driver.resets&&!driver.locked);
            driver.failures=0;driver.final=VK_SUCCESS;
            assert(ring.tryReset()==VK_SUCCESS&&driver.proof==VK_SUCCESS);
        }else assert(resetResult==VK_SUCCESS&&driver.proof==proof);
        assert(driver.resets==2&&!driver.locked&&driver.frameWaits==unsigned(unknown&&submitted));
        assert(driver.probes==driver.frameWaits);
        assert(!ring.interface_&&!ring.active_&&!ring.mask_&&!ring.inside_&&!ring.finished_&&!ring.poisoned_);
        for(const auto& slot:ring.slots_)assert(!slot);
        ++teardown;
      }
    // Queue idle is not the only retirement proof for slots that have
    // never been published, or whose frontend sync index was reacquired.
    // A published lease still requires a queue-wide proof.
    unsigned independent=0;
    for(bool leased:{false,true})for(bool submitted:{false,true})
      for(auto result:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT})
      for(auto idle:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT}){
        driver={};driver.final=idle;Interface interface;
        Ring ring{nullptr,false,false,false};ring.interface_=&interface;ring.mask_=1;
        ring.slots_[0]=std::make_unique<Slot>(Slot{{submitted,result},{},leased});
        const bool terminal=submitted&&result==VK_ERROR_DEVICE_LOST;
        const auto expected=terminal?VK_SUCCESS:leased?idle:submitted?result:VK_SUCCESS;
        assert(ring.tryReset()==expected);
        const unsigned expectedWaits=submitted?(!leased&&result==VK_ERROR_OUT_OF_HOST_MEMORY?3u:1u):0u;
        assert(driver.frameWaits==expectedWaits&&driver.probes==unsigned(leased&&submitted));
        assert(driver.locks==unsigned(leased||submitted));
        if(expected==VK_SUCCESS){
            assert(!ring.slots_[0]&&!ring.interface_&&!ring.health_&&driver.resets==1);
            assert(driver.proof==(terminal?VK_ERROR_DEVICE_LOST:VK_SUCCESS));
        }else{
            assert(ring.slots_[0]&&ring.interface_==&interface&&ring.poisoned_&&!driver.resets);
            driver.final=VK_SUCCESS;
            assert(ring.tryReset()==VK_SUCCESS&&driver.resets==1);
        }
        ++independent;
      }
    std::printf("PASS %u independent unleased-slot retirement cases\n",independent);
    // Mixed slot rings: a lease prevents blocking waits but not independent
    // fence probes. Release only individually proven unleased slots.
    unsigned mixed=0;
    for(unsigned present=0;present<8;++present)
      for(unsigned leased=0;leased<8;++leased)
      for(unsigned submitted=0;submitted<8;++submitted)
      for(auto idle:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT})
      for(auto f0:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT})
      for(auto f1:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT})
      for(auto f2:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_TIMEOUT}){
        driver={};driver.final=idle;Interface interface;
        Ring ring{nullptr,false,false,false};ring.interface_=&interface;ring.mask_=present;
        const VkResult fences[]{f0,f1,f2};unsigned occupied=0;
        for(unsigned i=0;i<3;++i)if(present&(1u<<i)){
            ring.slots_[i]=std::make_unique<Slot>(Slot{{bool(submitted&(1u<<i)),fences[i]},
                                                       {},bool(leased&(1u<<i))});
            ++occupied;
        }
        const bool queueNeeded=(present&(leased|submitted))!=0;
        VkResult expected=VK_SUCCESS,proof=queueNeeded?idle:VK_SUCCESS;
        unsigned waits=0,probes=0;
        if(queueNeeded&&idle!=VK_SUCCESS&&idle!=VK_ERROR_DEVICE_LOST){
            expected=(present&leased)?idle:VK_SUCCESS;
            proof=VK_SUCCESS;
            for(unsigned i=0;i<3;++i)if(present&submitted&(1u<<i)){
                const unsigned attempts=expected==VK_SUCCESS&&fences[i]==VK_ERROR_OUT_OF_HOST_MEMORY?3u:1u;
                waits+=attempts;probes+=expected!=VK_SUCCESS;
                if(fences[i]==VK_ERROR_DEVICE_LOST){proof=fences[i];expected=VK_SUCCESS;break;}
                if(expected==VK_SUCCESS&&fences[i]!=VK_SUCCESS)expected=fences[i];
            }
        }
        assert(ring.tryReset()==expected&&driver.frameWaits==waits&&driver.probes==probes);
        assert(driver.locks==unsigned(queueNeeded)&&driver.unlocks==driver.locks&&!driver.locked);
        if(expected==VK_SUCCESS){
            assert(!ring.interface_&&!ring.health_&&driver.resets==occupied);
            if(occupied)assert(driver.proof==proof);
        }else{
            assert(ring.interface_==&interface&&ring.health_&&ring.poisoned_);
            unsigned retained=0;
            for(unsigned i=0;i<3;++i){
                const bool unresolved=(present&(1u<<i))&&
                    ((leased&(1u<<i))||((submitted&(1u<<i))&&fences[i]!=VK_SUCCESS));
                assert(bool(ring.slots_[i])==unresolved);retained+=unresolved;
            }
            assert(driver.resets==occupied-retained);
            driver.final=VK_SUCCESS;
            assert(ring.tryReset()==VK_SUCCESS&&driver.resets==occupied);
        }
        ++mixed;
      }
    std::printf("PASS %u mixed-slot retirement cases\n",mixed);

    unsigned engine=0;
    for(bool valid:{false,true})
      for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST,VK_TIMEOUT})
      for(auto final:{VK_SUCCESS,VK_ERROR_DEVICE_LOST})
      for(unsigned failures=0;failures<4;++failures){
        driver={};driver.failure=failure;driver.final=final;driver.failures=failures;
        EmulatorQueue queue;queue.available=valid;
        const bool retry=failure==VK_ERROR_OUT_OF_HOST_MEMORY||failure==VK_ERROR_OUT_OF_DEVICE_MEMORY;
        const unsigned calls=valid?(retry?(failures<2?failures+1:3):1):0;
        const auto expected=!valid?VK_ERROR_INITIALIZATION_FAILED:failures>=calls?failure:final;
        assert(queue.idle()==expected);
        assert(driver.waits==calls&&driver.locks==unsigned(valid)&&driver.unlocks==unsigned(valid)&&!driver.locked);
        ++engine;
      }
    // Every combination of sparse indices, live slots and frontend leases.
    // Reconfiguration is admitted only by the v5 device-idle contract.
    unsigned masks=0;
    for(uint32_t previous=0;previous<8;++previous)
      for(uint32_t next=1;next<8;++next)
      for(uint32_t leased=0;leased<8;++leased)
      for(unsigned index=0;index<3;++index){
        if(!(next&(1u<<index)))continue;
        driver={};Ring ring{nullptr,false,false,false};ring.mask_=previous;
        std::array<Slot*,3> original{};
        unsigned removed=0;
        for(unsigned n=0;n<3;++n)if(previous&(1u<<n)){
            ring.slots_[n]=std::make_unique<Slot>(Slot{{true,VK_SUCCESS},{},bool(leased&(1u<<n))});
            original[n]=ring.slots_[n].get();
            if(!(next&(1u<<n)))++removed;
        }
        // Independent expected mapping: surviving indices first, then
        // acquired index, then the remaining new indices in numeric order.
        std::array<Slot*,3> expected{};
        std::array<Slot*,3> obsolete{};
        unsigned available=0,consumed=0;
        for(unsigned n=0;n<3;++n){
            if(next&(1u<<n))expected[n]=original[n];
            else if(original[n])obsolete[available++]=original[n];
        }
        if(!expected[index]&&consumed<available)expected[index]=obsolete[consumed++];
        for(unsigned n=0;n<3;++n)
            if((next&(1u<<n))&&!expected[n]&&consumed<available)
                expected[n]=obsolete[consumed++];
        removed-=consumed;
        ring.reconfigure(next,index);
        assert(ring.mask_==next&&driver.resets==removed&&!driver.frameWaits);
        if(removed)assert(driver.proof==VK_SUCCESS);
        for(unsigned n=0;n<3;++n){
            const auto* slot=ring.slots_[n].get();
            assert(slot==expected[n]);
            if(slot){
                assert(slot->frontendLease==(previous==next&&bool(leased&(1u<<n))));
                assert(slot->provisional==(slot!=original[n]));
                assert(slot->frame.idleProof==(previous!=next));
            }
        }
        ++masks;
      }
    // Exercise the unsigned high bit as a real destination, not a sentinel.
    {
        driver={};Ring ring{nullptr,false,false,false};ring.mask_=1;
        ring.slots_[0]=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
        const auto* before=ring.slots_[0].get();
        ring.reconfigure(0x80000000u,31);
        assert(ring.slots_[31].get()==before&&!ring.slots_[0]&&!driver.resets);
        assert(!ring.slots_[31]->frontendLease&&ring.slots_[31]->provisional&&ring.slots_[31]->frame.idleProof);
        ++masks;
    }
    std::printf("PASS %u sparse sync-mask resource reuse cases\n",masks);
    // Exercise actual reset/resize call sites, not just the helper.
    // Provisional reservations have mask-change idle proof; acquired
    // slots require fence proof and leased slots require frontend proof.
    unsigned provisionalCases=0;
    for(unsigned acquired=0;acquired<3;++acquired)
      for(unsigned provisional=0;provisional<8;++provisional)
      for(unsigned leased=0;leased<8;++leased)
      for(auto idle:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST}){
        driver={};Interface interface;
        Ring ring{nullptr,false,false,false};ring.interface_=&interface;ring.mask_=7;
        unsigned removable=0;
        for(unsigned n=0;n<3;++n){
            auto slot=std::make_unique<Slot>(Slot{{true,VK_SUCCESS},{},bool(leased&(1u<<n))});
            slot->provisional=bool(provisional&(1u<<n));
            // A real provisional reservation has already been retired by
            // the mask-change device-idle guarantee. Other unleased slots
            // can be retired by successful independent fence probes.
            if(slot->provisional&&!slot->frontendLease)slot->frame.idleProof=true;
            if(n==acquired||!slot->frontendLease)++removable;
            ring.slots_[n]=std::move(slot);
        }
        auto& current=ring.slots_[acquired];current->frontendLease=false;current->provisional=false;
        auto* identity=current.get();
        assert(ring.resize(current,{512,768},acquired)==VK_SUCCESS);
        assert(current.get()==identity&&!driver.resets);
        for(unsigned n=0;n<3;++n)assert(ring.slots_[n]);
        driver.final=idle;
        const bool outstanding=(leased&~(1u<<acquired))!=0;
        const auto expected=idle==VK_ERROR_OUT_OF_HOST_MEMORY&&outstanding?idle:VK_SUCCESS;
        assert(ring.tryReset()==expected);
        if(expected!=VK_SUCCESS){
            assert(driver.resets==removable);
            for(unsigned n=0;n<3;++n)
                assert(bool(ring.slots_[n])==(n!=acquired&&bool(leased&(1u<<n))));
            assert(ring.interface_==&interface&&ring.poisoned_);
            driver.final=VK_SUCCESS;assert(ring.tryReset()==VK_SUCCESS);
        }
        assert(driver.resets==3&&!ring.interface_);
        ++provisionalCases;
      }
    std::printf("PASS %u integrated provisional resize and teardown cases\n",provisionalCases);
    // Independent arithmetic oracle over live sparse slots, including the
    // old image exclusion for a resize and adversarial overflow values.
    unsigned allocations=0;
    for(unsigned occupied=0;occupied<8;++occupied)
      for(unsigned upload=0;upload<8;++upload)
      for(unsigned output=0;output<8;++output)
      for(unsigned limit=0;limit<40;++limit)
      for(unsigned replacement=0;replacement<4;++replacement){
        Ring ring{nullptr,false,false,false};ring.budget_.ringBytes=limit;
        uint64_t used=0;
        for(unsigned n=0;n<3;++n)if(occupied&(1u<<n)){
            auto slot=std::make_unique<Slot>(Slot{{false,VK_SUCCESS}});
            slot->frame.bytes=upload+n;slot->image.bytes=output+n;
            used+=slot->frame.bytes+(n==replacement?0:slot->image.bytes);
            ring.slots_[n]=std::move(slot);
        }
        const auto* replacing=replacement<3?ring.slots_[replacement].get():nullptr;
        assert(ring.remainingAllocation(replacing)==(used<=limit?limit-used:0));
        ++allocations;
      }
    {
        Ring ring{nullptr,false,false,false};ring.budget_.ringBytes=UINT64_MAX;
        ring.slots_[31]=std::make_unique<Slot>(Slot{{false,VK_SUCCESS}});
        ring.slots_[31]->frame.bytes=UINT64_MAX-1;ring.slots_[31]->image.bytes=2;
        assert(!ring.remainingAllocation());
        assert(ring.remainingAllocation(ring.slots_[31].get())==1);
    }
    std::printf("PASS %u ring allocation admission cases plus overflow controls\n",allocations);
    unsigned resize=0;
    for(bool present:{false,true})for(bool width:{false,true})for(bool height:{false,true})
      for(bool poisoned:{false,true})
      for(auto status:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_TIMEOUT}){
        driver={};Ring ring{nullptr,false,false,poisoned};Interface interface;
        ring.interface_=&interface;
        auto slot=present?std::make_unique<Slot>(Slot{{true,status}}):nullptr;
        if(slot)slot->frontendLease=false;
        const auto* previous=slot.get();
        const bool changed=present&&(width||height);
        assert(ring.resize(slot,{256u+unsigned(width),384u+unsigned(height)})==(changed?status:VK_SUCCESS));
        assert(driver.frameWaits==unsigned(changed));
        assert(!driver.resets&&slot.get()==previous);
        if(slot){
            assert(slot->resizes==unsigned(changed&&status==VK_SUCCESS));
            assert(slot->image.extent().width==256u+unsigned(changed&&status==VK_SUCCESS&&width));
            assert(slot->image.extent().height==384u+unsigned(changed&&status==VK_SUCCESS&&height));
        }
        assert(ring.poisoned_==(poisoned||(changed&&status!=VK_SUCCESS)));
        ++resize;
      }
    // Failed output allocation must not destroy the still-owned frame arena.
    for(auto failure:{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,VK_ERROR_DEVICE_LOST}){
        driver={};Ring ring{nullptr,false,false,false};Interface interface;
        ring.interface_=&interface;
        auto slot=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
        slot->frontendLease=false;slot->resizeResult=failure;
        auto* before=slot.get();
        assert(ring.resize(slot,{512,768})==failure);
        assert(slot.get()==before&&slot->resizes==1&&!driver.resets&&driver.frameWaits==1);
        assert(ring.poisoned_&&ring.deviceLost()==(failure==VK_ERROR_DEVICE_LOST));
        ++resize;
    }
    // Use the exact extracted production methods with independent
    // accounting. No eviction on success, host OOM or device loss;
    // on device OOM only never-acquired unleased reservations may go.
    unsigned pressure=0;
    for(bool newSlot:{false,true})for(bool provisional:{false,true})for(bool leased:{false,true})
      for(unsigned limit:{0u,16u,32u,48u,64u,80u,96u,112u})
      for(auto result:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_DEVICE_MEMORY}){
        driver={};driver.requiredOutput=32;driver.allocationResult=result;
        Interface interface;Ring ring{nullptr,false,false,false};ring.interface_=&interface;
        ring.budget_.ringBytes=limit;
        if(!newSlot){
            ring.slots_[0]=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
            ring.slots_[0]->frontendLease=false;
            ring.slots_[0]->frame.bytes=16;ring.slots_[0]->image.bytes=8;
            ring.slots_[0]->resizeResult=result;
        }
        ring.slots_[3]=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
        ring.slots_[3]->frontendLease=leased;ring.slots_[3]->provisional=provisional;
        ring.slots_[3]->frame.bytes=16;ring.slots_[3]->image.bytes=16;
        const auto* old=ring.slots_[0].get();
        const auto* donor=ring.slots_[3].get();
        const auto required=newSlot?48u:32u;
        const auto occupied=newSlot?32u:48u;
        const auto available=limit>=occupied?limit-occupied:0u;
        const auto status=[&](unsigned free){
            if(newSlot&&free<=16)return VK_ERROR_OUT_OF_DEVICE_MEMORY;
            return result!=VK_SUCCESS?result:free<required?VK_ERROR_OUT_OF_DEVICE_MEMORY:VK_SUCCESS;
        };
        const auto first=status(available);
        const auto nextAvailable=limit>=(occupied-32)?limit-(occupied-32):0u;
        const bool known=(newSlot&&available<=16)||result==VK_SUCCESS;
        const bool reclaim=first==VK_ERROR_OUT_OF_DEVICE_MEMORY&&provisional&&!leased&&
            (!known||nextAvailable>=required);
        const auto expected=reclaim?status(nextAvailable):first;
        const auto actual=newSlot?ring.allocate(0,{512,768}):ring.resize(ring.slots_[0],{512,768});
        assert(actual==expected&&driver.resets==unsigned(reclaim));
        assert(bool(ring.slots_[3])==!reclaim);
        if(!reclaim)assert(ring.slots_[3].get()==donor);
        if(newSlot){
            assert(bool(ring.slots_[0])==(actual==VK_SUCCESS));
            assert(driver.allocationCalls==unsigned(available>16)+unsigned(reclaim&&nextAvailable>16));
        }else{
            assert(ring.slots_[0].get()==old&&old->resizes==1+unsigned(reclaim)&&driver.frameWaits==1);
        }
        assert(ring.deviceLost()==(actual==VK_ERROR_DEVICE_LOST));
        ++pressure;
      }
    // Multiple donors at the actual production call sites. For a known
    // output-stage budget deficit release the smallest sufficient idle
    // reservation, not every reservation. Protected or acquired slots
    // must not be used, even if they alone could satisfy the deficit.
    unsigned selectivePressure=0;
    for(bool newSlot:{false,true})for(unsigned required:{8u,16u,32u,64u,96u})
      for(unsigned room:{1u,8u,16u,32u})for(unsigned leased=0;leased<4;++leased)
      for(unsigned provisional=0;provisional<4;++provisional){
        driver={};driver.requiredOutput=required;
        Interface interface;Ring ring{nullptr,false,false,false};ring.interface_=&interface;
        if(!newSlot){
            ring.slots_[0]=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
            ring.slots_[0]->frontendLease=false;
            ring.slots_[0]->frame.bytes=16;ring.slots_[0]->image.bytes=8;
        }
        for(unsigned n=0;n<2;++n){
            auto donor=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
            donor->frontendLease=bool(leased&(1u<<n));
            donor->provisional=bool(provisional&(1u<<n));
            donor->frame.bytes=16;donor->image.bytes=n?48:8;
            ring.slots_[n+1]=std::move(donor);
        }
        ring.budget_.ringBytes=24+64+(newSlot?0u:16u)+room;
        const auto free=room;
        const auto need=required+(newSlot?16u:0u);
        const unsigned eligible=provisional&~leased;
        const unsigned weights[]{24,64};
        unsigned expectedMask=0,available=free;
        const unsigned reachable=available+((eligible&1)?weights[0]:0)+((eligible&2)?weights[1]:0);
        if(need>available&&need<=reachable){
            // At most two donors: independently choose a sufficient
            // single donor if possible, otherwise take both.
            if((eligible&1)&&weights[0]>=need-available)expectedMask=1;
            else if((eligible&2)&&weights[1]>=need-available)expectedMask=2;
            else expectedMask=eligible;
            for(unsigned n=0;n<2;++n)if(expectedMask&(1u<<n))available+=weights[n];
        }
        const auto actual=newSlot?ring.allocate(0,{512,768}):ring.resize(ring.slots_[0],{512,768});
        assert(actual==(available>=need?VK_SUCCESS:VK_ERROR_OUT_OF_DEVICE_MEMORY));
        for(unsigned n=0;n<2;++n)
            assert(bool(ring.slots_[n+1])==!(expectedMask&(1u<<n)));
        assert(driver.resets==unsigned(bool(expectedMask&1))+unsigned(bool(expectedMask&2)));
        if(newSlot)assert(bool(ring.slots_[0])==(actual==VK_SUCCESS));
        ++selectivePressure;
      }
    // Requirements-only probes are used only for otherwise rejected
    // allocations with eligible donors. An actual probe error is not
    // converted into a successful admission or retried as a host failure.
    unsigned probeCases=0;
    for(bool provisional:{false,true})for(bool leased:{false,true})
      for(auto status:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST,VK_ERROR_INITIALIZATION_FAILED}){
        driver={};driver.requiredOutput=32;driver.requirementResult=status;
        Interface interface;Ring ring{nullptr,false,false,false};ring.interface_=&interface;
        ring.slots_[3]=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
        ring.slots_[3]->frontendLease=leased;ring.slots_[3]->provisional=provisional;
        ring.slots_[3]->frame.bytes=16;ring.slots_[3]->image.bytes=32;
        ring.budget_.ringBytes=48;
        const bool canProbe=provisional&&!leased;
        const auto result=ring.allocate(0,{512,768});
        const auto expected=!canProbe?VK_ERROR_OUT_OF_DEVICE_MEMORY:status;
        assert(result==expected&&driver.requirementProbes==unsigned(canProbe));
        assert(driver.resets==unsigned(canProbe&&status==VK_SUCCESS));
        assert(bool(ring.slots_[0])==(expected==VK_SUCCESS));
        assert(ring.deviceLost()==(expected==VK_ERROR_DEVICE_LOST));
        ++probeCases;
      }
    // Terminal loss can be reported while an independently retired
    // donor is being destroyed. Preserve terminal status and suppress
    // the second allocation even though memory was successfully freed.
    unsigned terminalReclaim=0;
    for(bool newSlot:{false,true})for(bool lost:{false,true}){
        driver={};driver.requiredOutput=32;
        Interface interface;Ring ring{nullptr,false,false,false};ring.interface_=&interface;
        ring.budget_.ringBytes=newSlot?48:64;
        if(!newSlot){
            ring.slots_[0]=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
            ring.slots_[0]->frontendLease=false;
            ring.slots_[0]->frame.bytes=16;ring.slots_[0]->image.bytes=8;
        }
        ring.slots_[3]=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
        ring.slots_[3]->frontendLease=false;ring.slots_[3]->provisional=true;
        ring.slots_[3]->frame.bytes=16;ring.slots_[3]->image.bytes=32;
        if(lost)driver.loseOnReset=ring.health_.get();
        const auto result=newSlot?ring.allocate(0,{512,768}):ring.resize(ring.slots_[0],{512,768});
        assert(result==(lost?VK_ERROR_DEVICE_LOST:VK_SUCCESS));
        assert(driver.resets==1&&!ring.slots_[3]&&ring.deviceLost()==lost);
        if(newSlot)assert(driver.allocationCalls==unsigned(!lost)&&bool(ring.slots_[0])==!lost);
        else assert(ring.slots_[0]->resizes==1+unsigned(!lost));
        driver.loseOnReset=nullptr;++terminalReclaim;
    }
    // A mathematically unrepresentable combined requirement cannot be
    // made allocatable by any amount of provisional eviction.
    for(bool early:{false,true}){
        driver={};driver.requiredOutput=UINT64_MAX;
        Interface interface;Ring ring{nullptr,false,false,false};ring.interface_=&interface;
        ring.slots_[3]=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
        ring.slots_[3]->frontendLease=false;ring.slots_[3]->provisional=true;
        ring.slots_[3]->frame.bytes=16;ring.slots_[3]->image.bytes=32;
        ring.budget_.ringBytes=early?48:80;
        assert(ring.allocate(0,{512,768})==VK_ERROR_INITIALIZATION_FAILED);
        assert(!ring.slots_[0]&&ring.slots_[3]&&!driver.resets);
        ++terminalReclaim;
    }
    std::printf("PASS %u terminal loss and unrepresentable demand cases\n",terminalReclaim);
    // Exhaust exact accounting on sparse rings, including a replacing
    // slot that must never be treated as reclaimable. The reference
    // sums retained bytes independently before deciding if reclaim
    // has any prospect of making the allocation fit.
    unsigned feasibility=0;
    for(unsigned occupied=0;occupied<8;++occupied)
      for(unsigned provisional=0;provisional<8;++provisional)
      for(unsigned leased=0;leased<8;++leased)
      for(unsigned a=0;a<3;++a)
      for(bool resize:{false,true})
      for(unsigned budget:{0u,8u,16u,32u,64u,128u})
      for(unsigned required:{1u,8u,16u,32u,64u,128u}){
        if(resize&&!(occupied&(1u<<a)))continue;
        driver={};Ring ring{nullptr,false,false,false};
        constexpr unsigned ids[]{0,3,31};
        unsigned total=0,retained=0,eligible=0;
        for(unsigned n=0;n<3;++n)if(occupied&(1u<<n)){
            auto slot=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
            slot->frontendLease=bool(leased&(1u<<n));
            slot->provisional=bool(provisional&(1u<<n));
            slot->frame.bytes=8+4*n;slot->image.bytes=4+8*n;
            const auto bytes=unsigned(slot->frame.bytes+(resize&&a==n?0:slot->image.bytes));
            total+=bytes;
            if(n!=a&&slot->provisional&&!slot->frontendLease)eligible|=1u<<n;
            else retained+=bytes;
            ring.slots_[ids[n]]=std::move(slot);
        }
        ring.budget_.ringBytes=budget;
        const auto* replacing=resize?ring.slots_[ids[a]].get():nullptr;
        const unsigned initial=budget>=total?budget-total:0;
        const unsigned reachable=budget>=retained?budget-retained:0;
        assert(ring.remainingAllocation(replacing)==initial);
        assert(ring.remainingAllocation(replacing,ids[a])==reachable);
        const auto count=ring.reclaimAllocation(ids[a],required,replacing);
        assert(count==driver.resets);
        if(required>reachable||required<=initial)assert(!count);
        else assert(count&&ring.remainingAllocation(replacing)>=required);
        for(unsigned n=0;n<3;++n){
            if(!(eligible&(1u<<n))||required>reachable||required<=initial)
                assert(bool(ring.slots_[ids[n]])==bool(occupied&(1u<<n)));
        }
        ++feasibility;
      }
    std::printf("PASS %u sparse exact budget feasibility cases\n",feasibility);
    // Model the completed frontend index wait and execute the real
    // acquisition hook. Unused donors must have a retirement proof; a
    // previously used index is never replaced by another arena.
    unsigned exchanges=0;
    for(unsigned present=0;present<8;++present)
      for(unsigned provisional=0;provisional<8;++provisional)
      for(unsigned leased=0;leased<8;++leased)
      for(unsigned retired=0;retired<8;++retired)
      for(unsigned matching=0;matching<8;++matching)
      for(unsigned a=0;a<3;++a){
        driver={};Ring ring{nullptr,false,false,false};
        constexpr unsigned ids[]{0,3,31};
        std::array<Slot*,3> original{};
        for(unsigned n=0;n<3;++n)if(present&(1u<<n)){
            auto donor=std::make_unique<Slot>(Slot{{true,VK_SUCCESS}});
            donor->provisional=bool(provisional&(1u<<n));
            donor->frontendLease=bool(leased&(1u<<n));
            donor->frame.idleProof=bool(retired&(1u<<n));
            donor->image.size=(matching&(1u<<n))?VkExtent2D{512,768}:VkExtent2D{256,384};
            original[n]=donor.get();ring.slots_[ids[n]]=std::move(donor);
        }
        unsigned selected=a;
        if(original[a]&&(provisional&retired&(1u<<a))&&!(matching&(1u<<a))){
            for(unsigned n=0;n<3;++n)if(n!=a&&
                (present&provisional&retired&matching&~leased&(1u<<n))){
                selected=n;break;
            }
        }
        ring.acquire(ids[a],{512,768});
        for(unsigned n=0;n<3;++n){
            auto* slot=ring.slots_[ids[n]].get();
            const auto source=n==a?selected:n==selected?a:n;
            assert(slot==original[source]);
            if(!slot)continue;
            assert(slot->provisional==(n!=a&&bool(provisional&(1u<<source))));
            assert(slot->frontendLease==(n!=a&&source!=a&&bool(leased&(1u<<source))));
            assert(slot->frame.idleProof==bool(retired&(1u<<source)));
        }
        assert(!driver.resets&&!driver.frameWaits&&!driver.allocationCalls&&!driver.requirementProbes);
        ++exchanges;
      }
    std::printf("PASS %u integrated provisional extent exchange cases\n",exchanges);
    std::printf("PASS %u selective requirement probe fault cases\n",probeCases);
    std::printf("PASS %u integrated selective budget reclaim cases\n",selectivePressure);
    std::printf("PASS %u extracted allocation and resize pressure cases\n",pressure);
    std::printf("PASS %u injected ring discard states, %u teardown states, %u engine queue states and %u resize states\n",count,teardown,engine,resize);
}
