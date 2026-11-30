// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <stdint.h>

namespace ambient::melonds::vk {

struct DescriptorCounts {
    uint64_t sets=0,uniforms=0,images=0;
};

// Explicitly account for all three independent pool limits. Counters
// change only after a successful driver allocation or pool reset.
class DescriptorBudget {
public:
    void initialize(DescriptorCounts capacity) noexcept {capacity_=capacity;used_={};}
    void recycle() noexcept {used_={};}
    const DescriptorCounts& used() const noexcept {return used_;}
    bool fits(DescriptorCounts request) const noexcept {
        return request.sets<=capacity_.sets-used_.sets&&
               request.uniforms<=capacity_.uniforms-used_.uniforms&&
               request.images<=capacity_.images-used_.images;
    }
    bool record(DescriptorCounts request) noexcept {
        if(!fits(request))return false;
        used_.sets+=request.sets;used_.uniforms+=request.uniforms;used_.images+=request.images;
        return true;
    }
    bool pressured() const noexcept {
        return half(used_.sets,capacity_.sets)||half(used_.uniforms,capacity_.uniforms)||
               half(used_.images,capacity_.images);
    }
private:
    static constexpr bool half(uint64_t used,uint64_t capacity) noexcept {
        return used&&used>=capacity-capacity/2;
    }
    DescriptorCounts capacity_{},used_{};
};

} // namespace ambient::melonds::vk
