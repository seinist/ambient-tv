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
    bool markAll(unsigned layers) noexcept {
        if(!layers||layers>64)return false;
        mask_|=layers==64?UINT64_MAX:(uint64_t(1)<<layers)-1;
        return true;
    }
    template<class Emit>
    void drain(Emit&& emit) noexcept {
        // A run describes consecutive layers of the same image/layout.
        // Never shift by 64, even for an entirely occupied array.
        unsigned first=0;
        while(first<64&&mask_){
            if(!contains(first)){++first;continue;}
            unsigned end=first+1;
            while(end<64&&contains(end))++end;
            emit(first,end-first);
            first=end;
        }
        mask_=0;
    }
private:
    uint64_t mask_=0;
};

} // namespace ambient::melonds::vk
