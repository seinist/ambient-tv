// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <atomic>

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

} // namespace ambient::melonds::vk
