// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>

namespace ambient::melonds::vk {

// Each texture array has at most 64 layers. Pending writes stay in
// TRANSFER_DST until the decode batch ends or its staging slot rolls over.
class TextureLayerWrites {
public:
    bool empty() const noexcept {return !mask_;}
    bool contains(unsigned layer) const noexcept {
        return layer<64 && (mask_&(uint64_t(1)<<layer));
    }
    bool mark(unsigned layer) noexcept {
        if(layer>=64)return false;
        mask_|=uint64_t(1)<<layer;
        return true;
    }
    // Consume a pending initialization/write bit without affecting any
    // other layer. Used to skip a clear when a full upload replaces it.
    bool remove(unsigned layer) noexcept {
        if(!contains(layer))return false;
        mask_&=~(uint64_t(1)<<layer);
        return true;
    }
    bool markAll(unsigned layers) noexcept {
        if(!layers||layers>64)return false;
        mask_|=layers==64?UINT64_MAX:(uint64_t(1)<<layers)-1;
        return true;
    }
    template<class Emit>
    void drain(Emit&& emit) noexcept {
        // Jump directly to each occupied run, without scanning empty layers.
        // ctz is only defined for nonzero operands; a full-width run must
        // not shift by 64. Keep the published mask intact until drain ends.
        uint64_t remaining=mask_;
        while(remaining){
            const unsigned first=unsigned(__builtin_ctzll(remaining));
            const uint64_t gaps=~(remaining>>first);
            const unsigned count=gaps?unsigned(__builtin_ctzll(gaps)):64u;
            const unsigned end=first+count;
            emit(first,count);
            remaining=end==64?0:remaining&(UINT64_MAX<<end);
        }
        mask_=0;
    }
private:
    uint64_t mask_=0;
};

} // namespace ambient::melonds::vk
