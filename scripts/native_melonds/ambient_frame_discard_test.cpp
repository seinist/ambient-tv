// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdio>
#include <initializer_list>

enum VkResult {
    VK_SUCCESS=0,VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4,
    VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_TIMEOUT=2
};
struct Frame {
    bool accepted;
    VkResult result;
    unsigned waits=0,discards=0;
    bool submissionAccepted() const{return accepted;}
    VkResult wait(){++waits;return result;}
    VkResult discard(){++discards;return result;}
};
struct Slot {Frame frame;};
struct Ring {
    Slot* active_;
    bool inside_,finished_,poisoned_;
#include "ambient_frame_discard_hook.inc"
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
    std::printf("PASS %u injected ring discard states\n",count);
}
