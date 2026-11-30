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
    std::printf("PASS %u shared device-loss and bounded queue retirement cases\n",cases);
}
