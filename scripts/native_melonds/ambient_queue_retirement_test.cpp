// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_queue_retirement.h"
#include <array>
#include <cassert>
#include <cstdio>
#include <memory>
using namespace ambient::melonds::vk;
namespace {
enum class Result { Success, Lost, HostOom, DeviceOom, Timeout, Invalid };
using Health=QueueRetirementState<Result,Result::Lost,Result::HostOom,Result::DeviceOom>;
constexpr std::array values{Result::Success,Result::Lost,Result::HostOom,Result::DeviceOom,Result::Timeout,Result::Invalid};
bool retry(Result r){return r==Result::HostOom||r==Result::DeviceOom;}
}
int main(){
    unsigned cases=0;
    for(auto first:values)for(auto second:values)for(auto third:values)
      for(bool initialLoss:{false,true})for(bool lossDuringLock:{false,true}){
        auto engine=std::make_shared<Health>();auto ring=engine;
        if(initialLoss)engine->observe(Result::Lost);
        const std::array responses{first,second,third};
        unsigned locks=0,unlocks=0,waits=0;bool locked=false;
        auto lock=[&]{assert(!locked);locked=true;++locks;if(lossDuringLock)engine->observe(Result::Lost);};
        auto unlock=[&]{assert(locked);locked=false;++unlocks;};
        auto wait=[&]{assert(locked&&waits<responses.size());return responses[waits++];};
        unsigned expectedWaits=0;Result expected=Result::Lost;
        if(!initialLoss&&!lossDuringLock){
            do {expected=responses[expectedWaits++];}while(expectedWaits<3&&retry(expected));
        }
        assert(ring->idle(lock,unlock,wait)==expected);
        assert(!locked&&locks==unsigned(!initialLoss)&&unlocks==locks&&waits==expectedWaits);
        assert(engine->lost()==(expected==Result::Lost));
        unsigned calls=0;
        assert(engine->run([&]{++calls;return Result::Success;})==(engine->lost()?Result::Lost:Result::Success));
        assert(calls==unsigned(!engine->lost()));
        engine->observe(Result::Lost);
        const auto oldWaits=waits,oldLocks=locks;
        assert(ring->idle(lock,unlock,wait)==Result::Lost);
        assert(waits==oldWaits&&locks==oldLocks&&unlocks==locks);
        for(auto r:values)assert(ring->observe(r)==Result::Lost);
        auto fresh=std::make_shared<Health>();
        assert(!fresh->lost()&&fresh->run([]{return Result::Success;})==Result::Success);
        ++cases;
      }
    for(auto failure:values){
        Health health;unsigned calls=0;
        assert(health.run([&]{++calls;return failure;})==failure);
        assert(calls==1&&health.lost()==(failure==Result::Lost));
        ++cases;
    }
    // Exhaust all occupancy/mask combinations on sparse indices including
    // bit 31. No surviving identity is replaced, and speculative slots
    // can be evicted without destroying the acquired or surviving arenas.
    struct Slot {unsigned identity;bool provisional=false,frontendLease=true;};
    constexpr unsigned indices[]{0,3,7,31};
    unsigned migrations=0;
    for(unsigned occupied=0;occupied<16;++occupied)
      for(unsigned maskBits=1;maskBits<16;++maskBits)
        for(unsigned a=0;a<4;++a){
            if(!(maskBits&(1u<<a)))continue;
            std::array<std::unique_ptr<Slot>,32> slots{};
            uint32_t mask=0;unsigned retained=0,donors=0,holes=0,released=0;
            for(unsigned n=0;n<4;++n){
                const bool present=occupied&(1u<<n),active=maskBits&(1u<<n);
                if(present)slots[indices[n]]=std::make_unique<Slot>(Slot{n});
                if(active)mask|=uint32_t(1)<<indices[n];
                retained+=present&&active;donors+=present&&!active;holes+=!present&&active;
            }
            const auto reused=donors<holes?donors:holes;
            bool retired[4]{};
            auto retire=[&](Slot& slot){assert(!retired[slot.identity]);retired[slot.identity]=true;++released;};
            reassignIdleSyncSlots(slots,mask,indices[a],retire);
            assert(released==donors-reused);
            unsigned seen=0,moved=0;
            for(unsigned n=0;n<32;++n){
                const auto& slot=slots[n];if(!slot)continue;
                assert((mask&(uint32_t(1)<<n))&&!slot->frontendLease&&!retired[slot->identity]);
                assert(!(seen&(1u<<slot->identity)));seen|=1u<<slot->identity;
                if(slot->provisional)++moved;
                else assert(n==indices[slot->identity]);
            }
            assert(moved==reused);
            if(occupied&(1u<<a))assert(slots[indices[a]]->identity==a);
            else if(donors)assert(slots[indices[a]]&&slots[indices[a]]->provisional);
            // Model actual acquisition, followed by an allocation for
            // that index: only unused transplants may be released.
            if(slots[indices[a]])slots[indices[a]]->provisional=false;
            const auto acquired=slots[indices[a]].get();
            releaseProvisionalSyncSlots(slots,indices[a],retire);
            assert(slots[indices[a]].get()==acquired);
            unsigned remaining=0;
            for(const auto& slot:slots)if(slot){
                assert(!slot->provisional&&!retired[slot->identity]);++remaining;
            }
            assert(remaining==retained+unsigned(!(occupied&(1u<<a))&&donors));
            assert(released+remaining==retained+donors);
            ++migrations;
        }
    // Repeat mask changes before a provisional slot has ever been used.
    // The acquired slot and a leased slot must not be evicted even if
    // a caller has not yet cleared its provisional marker.
    {
        std::array<std::unique_ptr<Slot>,32> slots{};
        slots[0]=std::make_unique<Slot>(Slot{0});
        slots[3]=std::make_unique<Slot>(Slot{1});
        slots[7]=std::make_unique<Slot>(Slot{2});
        unsigned retired=0;
        auto retire=[&](Slot& slot){assert(!(retired&(1u<<slot.identity)));retired|=1u<<slot.identity;};
        reassignIdleSyncSlots(slots,0,0,retire);
        reassignIdleSyncSlots(slots,1,32,retire);
        assert(!retired&&slots[0]->frontendLease&&slots[3]->frontendLease&&slots[7]->frontendLease);
        reassignIdleSyncSlots(slots,0x80000009u,0,retire);
        assert(!retired&&!slots[7]&&slots[31]->identity==2&&slots[31]->provisional);
        reassignIdleSyncSlots(slots,0x80000081u,0,retire);
        assert(!retired&&!slots[3]&&slots[7]->identity==1&&slots[7]->provisional&&
            slots[31]->identity==2&&slots[31]->provisional);
        slots[31]->frontendLease=true;
        releaseProvisionalSyncSlots(slots,7,retire);
        assert(!retired&&slots[7]&&slots[31]);
        slots[31]->frontendLease=false;
        releaseProvisionalSyncSlots(slots,32,retire);
        assert(retired==6&&slots[0]&&!slots[7]&&!slots[31]);
        ++migrations;
    }
    // Exhaust a sparse four-index donor pool. Independent oracle
    // consumes exact-extent donors first, then the first remaining donor.
    unsigned preferred=0;
    for(unsigned occupied=0;occupied<16;++occupied)
      for(unsigned maskBits=1;maskBits<16;++maskBits)
      for(unsigned matches=0;matches<16;++matches)
      for(unsigned a=0;a<4;++a){
        if(!(maskBits&(1u<<a)))continue;
        std::array<std::unique_ptr<Slot>,32> slots{};
        uint32_t mask=0;unsigned donors=occupied&~maskBits;
        unsigned expected[4]{4,4,4,4};
        for(unsigned n=0;n<4;++n){
            if(occupied&(1u<<n))slots[indices[n]]=std::make_unique<Slot>(Slot{n});
            if(maskBits&(1u<<n)){
                mask|=uint32_t(1)<<indices[n];
                if(occupied&(1u<<n))expected[n]=n;
            }
        }
        auto choose=[&](unsigned n){
            if(expected[n]<4||!donors)return;
            const auto eligible=(donors&matches)?donors&matches:donors;
            unsigned d=0;while(!(eligible&(1u<<d)))++d;
            expected[n]=d;donors&=~(1u<<d);
        };
        choose(a);
        for(unsigned n=0;n<4;++n)if(maskBits&(1u<<n))choose(n);
        unsigned retired=0;
        reassignIdleSyncSlots(slots,mask,indices[a],[&](Slot& slot){
            assert(!(retired&(1u<<slot.identity)));retired|=1u<<slot.identity;
        },[&](const Slot& slot){return bool(matches&(1u<<slot.identity));});
        assert(retired==donors);
        for(unsigned n=0;n<4;++n){
            const auto& slot=slots[indices[n]];
            assert(bool(slot)==(expected[n]<4));
            if(slot)assert(slot->identity==expected[n]&&!slot->frontendLease&&
                slot->provisional==(expected[n]!=n));
        }
        ++preferred;
      }
    std::printf("PASS %u extent-preferred sparse slot migration cases\n",preferred);
    std::printf("PASS %u sparse slot migration and provisional eviction cases\n",migrations);
    unsigned retries=0;
    for(auto first:values)for(auto second:values)for(unsigned released=0;released<4;++released){
        unsigned calls=0,reclaims=0;
        const auto result=allocateWithIdleReclaim(Result::DeviceOom,[&]{
            return calls++?second:first;
        },[&]{++reclaims;return released;});
        const bool retrying=first==Result::DeviceOom&&released;
        assert(result==(retrying?second:first));
        assert(calls==1+unsigned(retrying)&&reclaims==unsigned(first==Result::DeviceOom));
        ++retries;
    }
    // Enumerate four sparse reservations with independently varied sizes
    // and eligibility. Brute force the minimum number that can cover a
    // known deficit; never release an active or leased resource.
    unsigned selective=0;
    for(unsigned sizes=0;sizes<256;++sizes)
      for(unsigned eligible=0;eligible<16;++eligible)
      for(unsigned need=1;need<=16;++need){
        std::array<std::unique_ptr<Slot>,32> slots{};
        unsigned weights[4]{},total=0;
        for(unsigned n=0;n<4;++n){
            weights[n]=1+((sizes>>(2*n))&3);
            slots[indices[n]]=std::make_unique<Slot>(Slot{n});
            slots[indices[n]]->provisional=bool(eligible&(1u<<n));
            slots[indices[n]]->frontendLease=false;
            if(eligible&(1u<<n))total+=weights[n];
        }
        unsigned minimum=5;
        for(unsigned subset=0;subset<16;++subset){
            if(subset&~eligible)continue;
            unsigned sum=0,count=0;
            for(unsigned n=0;n<4;++n)if(subset&(1u<<n)){sum+=weights[n];++count;}
            if(sum>=need&&count<minimum)minimum=count;
        }
        unsigned released=0,freed=0;
        const auto count=reclaimProvisionalSyncSlots(slots,32,need,[&](Slot& slot){
            assert(eligible&(1u<<slot.identity));freed+=weights[slot.identity];++released;
        },[&](const Slot& slot){return uint64_t(weights[slot.identity]);},[&]{return uint64_t(freed);});
        assert(count==released);
        if(total>=need)assert(freed>=need&&count==minimum);
        else assert(freed==total);
        for(unsigned n=0;n<4;++n)if(!(eligible&(1u<<n)))assert(slots[indices[n]]);
        ++selective;
      }
    // The owner may report saturated remaining capacity until enough
    // bytes are removed. Recalculate rather than subtracting a nominal
    // estimate. A leased reservation or the acquired index is immutable.
    for(unsigned acquired:{0u,3u,7u,31u,32u})
      for(unsigned leased=0;leased<16;++leased)
      for(unsigned debt:{0u,4u,16u}){
        std::array<std::unique_ptr<Slot>,32> slots{};
        unsigned eligible=0,freed=0;
        for(unsigned n=0;n<4;++n){
            slots[indices[n]]=std::make_unique<Slot>(Slot{n,true,bool(leased&(1u<<n))});
            if(indices[n]!=acquired&&!(leased&(1u<<n)))eligible|=1u<<n;
        }
        const auto retired=reclaimProvisionalSyncSlots(slots,acquired,6,[&](Slot& slot){
            assert(eligible&(1u<<slot.identity));freed+=4;
        },[](const Slot&){return uint64_t(4);},[&]{return uint64_t(freed>debt?freed-debt:0);});
        unsigned count=0;for(unsigned n=0;n<4;++n)if(eligible&(1u<<n))++count;
        const unsigned needed=(debt+6+3)/4;
        assert(retired==(count<needed?count:needed));
        for(unsigned n=0;n<4;++n)if(!(eligible&(1u<<n)))assert(slots[indices[n]]);
        ++selective;
      }
    std::printf("PASS %u selective idle reservation eviction cases\n",selective);
    std::printf("PASS %u bounded allocation/reclaim cases\n",retries);
    std::printf("PASS %u shared device-loss and bounded queue retirement cases\n",cases);
}
