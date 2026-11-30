// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <atomic>
#include <array>
#include <cstdint>
#include <memory>
#include <utility>

namespace ambient::melonds::vk {

// One lifetime per negotiated device, shared by the renderer and frontend
// ring. Loss is terminal, but allocation failures are not retirement proof.
// Calls into the graphics queue remain serialized by the frontend lock.
template<class Result,Result Lost,Result HostOom,Result DeviceOom>
class QueueRetirementState {
public:
    bool lost() const noexcept {return lost_.load(std::memory_order_acquire);}
    Result observe(Result result) noexcept {
        if(result==Lost)lost_.store(true,std::memory_order_release);
        return lost()?Lost:result;
    }
    template<class Operation>
    Result run(Operation&& operation) noexcept {
        return lost()?Lost:observe(operation());
    }
    template<class Lock,class Unlock,class Wait>
    Result idle(Lock&& lock,Unlock&& unlock,Wait&& wait) noexcept {
        if(lost())return Lost;
        lock();
        // A different owner may have reported loss while acquiring the lock.
        Result result=Lost;
        if(!lost()){
            result=observe(wait());
            for(unsigned attempt=0;attempt<2&&(result==HostOom||result==DeviceOom);++attempt){
                if(lost()){result=Lost;break;}
                result=observe(wait());
            }
        }
        unlock();
        return observe(result);
    }
private:
    std::atomic<bool> lost_{false};
};

// Only after the v5 mask-change device-idle guarantee. Preserve stable
// indices and reuse obsolete arenas for new indices even when the first
// acquired index survives. Unacquired transplants are provisional: they
// may be dropped to make room for an actual allocation or resize.
template<class Slot,class Retire,class Prefer>
void reassignIdleSyncSlots(std::array<std::unique_ptr<Slot>,32>& slots,
                           uint32_t mask,unsigned acquired,Retire&& retire,Prefer&& prefer) noexcept {
    if(acquired>=32||!(mask&(uint32_t(1)<<acquired)))return;
    auto moveTo=[&](unsigned index){
        if(slots[index])return;
        unsigned donor=32;
        for(unsigned n=0;n<32;++n){
            if(!slots[n]||(mask&(uint32_t(1)<<n)))continue;
            if(donor==32)donor=n;
            // Exact extent is free to reuse without replacing its output.
            // Retain numeric-order fallback and never steal a survivor.
            if(prefer(*slots[n])){donor=n;break;}
        }
        if(donor<32){
            slots[index]=std::move(slots[donor]);
            slots[index]->provisional=true;
        }
    };
    moveTo(acquired);
    for(unsigned n=0;n<32;++n)
        if(mask&(uint32_t(1)<<n))moveTo(n);
    for(unsigned n=0;n<32;++n){
        auto& slot=slots[n];
        if(!slot)continue;
        if(mask&(uint32_t(1)<<n))slot->frontendLease=false;
        else{retire(*slot);slot.reset();}
    }
}

template<class Slot,class Retire>
void reassignIdleSyncSlots(std::array<std::unique_ptr<Slot>,32>& slots,
                           uint32_t mask,unsigned acquired,Retire&& retire) noexcept {
    reassignIdleSyncSlots(slots,mask,acquired,std::forward<Retire>(retire),
        [](const Slot&){return false;});
}

// Layout can change again before migrated slots are first acquired.
// Exchange only two unused, unleased, independently retired reservations.
// A previously acquired slot keeps its identity; no allocations or copies.
template<class Slot,class Matches,class Retired>
bool exchangeProvisionalSyncSlot(std::array<std::unique_ptr<Slot>,32>& slots,
    unsigned acquired,Matches&& matches,Retired&& retired) noexcept {
    if(acquired>=32)return false;
    auto& current=slots[acquired];
    if(!current||!current->provisional||current->frontendLease||
        matches(*current)||!retired(*current))return false;
    for(unsigned n=0;n<32;++n){
        auto& donor=slots[n];
        if(n!=acquired&&donor&&donor->provisional&&!donor->frontendLease&&
            matches(*donor)&&retired(*donor)){
            current.swap(donor);return true;
        }
    }
    return false;
}

template<class Slot>
bool hasProvisionalSyncSlots(const std::array<std::unique_ptr<Slot>,32>& slots,unsigned acquired) noexcept {
    for(unsigned n=0;n<32;++n)
        if(n!=acquired&&slots[n]&&slots[n]->provisional&&!slots[n]->frontendLease)return true;
    return false;
}

// A provisional slot has had no recording or publication since device
// idle. Retire only those speculative reservations, never a used slot
// or the slot currently being acquired. This preserves existing budget
// admission when the requested frame needs a real allocation.
template<class Slot,class Retire>
unsigned releaseProvisionalSyncSlots(std::array<std::unique_ptr<Slot>,32>& slots,
                                     unsigned acquired,Retire&& retire) noexcept {
    unsigned released=0;
    for(unsigned n=0;n<32;++n){
        auto& slot=slots[n];
        if(n!=acquired&&slot&&slot->provisional&&!slot->frontendLease){
            retire(*slot);slot.reset();++released;
        }
    }
    return released;
}

// Select the smallest single reservation that covers the deficit; if
// none suffices, take the largest and repeat. This minimizes the number
// of released arenas, not necessarily total released bytes. Remaining
// budget is recalculated by the owner after every eviction.
template<class Slot,class Retire,class Bytes,class Remaining>
unsigned reclaimProvisionalSyncSlots(std::array<std::unique_ptr<Slot>,32>& slots,
    unsigned acquired,uint64_t required,Retire&& retire,Bytes&& bytes,Remaining&& remaining) noexcept {
    if(!required)return releaseProvisionalSyncSlots(slots,acquired,retire);
    unsigned released=0;
    for(;;){
        const auto free=remaining();
        if(free>=required)return released;
        const auto deficit=required-free;
        unsigned best=32;
        uint64_t bestBytes=0;
        for(unsigned n=0;n<32;++n){
            const auto& slot=slots[n];
            if(n==acquired||!slot||!slot->provisional||slot->frontendLease)continue;
            const auto size=bytes(*slot);
            if(!size)continue;
            if(best==32||(size>=deficit?(bestBytes<deficit||size<bestBytes):
                                       (bestBytes<deficit&&size>bestBytes))){
                best=n;bestBytes=size;
            }
        }
        if(best==32)return released;
        retire(*slots[best]);slots[best].reset();++released;
    }
}

// Try the requested allocation first. Only explicit device-memory
// exhaustion may evict idle reservations and trigger one retry.
// The operation owns rollback of any partially constructed resource.
template<class Result,class Attempt,class Reclaim>
Result allocateWithIdleReclaim(Result deviceOom,Attempt&& attempt,Reclaim&& reclaim) noexcept {
    const auto first=attempt();
    return first==deviceOom&&reclaim()?attempt():first;
}

} // namespace ambient::melonds::vk
