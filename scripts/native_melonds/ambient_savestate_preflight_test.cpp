// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstddef>
#include <cstdio>
#include <initializer_list>
#include <optional>
#include <array>
#include "ambient_savestate_envelope.h"

enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,VK_ERROR_DEVICE_LOST=-4};
struct Base {
    virtual ~Base()=default;
    virtual bool PrepareAmbientSavestate(bool) noexcept=0;
};
struct Renderer final:Base {
    bool initialized_=true,retired=true,transferred=true,discarded=false;
    void* frame_=nullptr;
    VkResult state=VK_SUCCESS,afterTransfer=VK_SUCCESS;
    unsigned loads=0,saves=0;
    VkResult status() const noexcept{return state;}
    bool PrepareRendererRelease(bool allowLost) noexcept {
        assert(!allowLost);++loads;state=afterTransfer;return retired;
    }
    bool PrepareCaptureTransfer(bool allowLost,bool allowDiscard,bool& lost) noexcept {
        assert(!allowLost&&!allowDiscard);++saves;
        lost=discarded;state=afterTransfer;return transferred;
    }
#include "ambient_savestate_preflight_hook.inc"
};
namespace melonDS {
struct Savestate {
    static inline bool initialError=false;
    bool Error=initialError;
    size_t Length() const noexcept{return 64;}
};
}
struct ConsoleMock {
    Renderer renderer;
    bool succeeds=true,hasError=false;
    unsigned calls=0;
    Renderer& GetRenderer(){return renderer;}
    bool DoSavestate(melonDS::Savestate* state){
        assert(!state->Error);++calls;state->Error=hasError;return succeeds;
    }
};
struct Buffer {
    std::array<unsigned char,96> storage{};
    size_t length=0;
    explicit Buffer(size_t bytes,bool corrupt=false):length(bytes){
        if(bytes<32||bytes>storage.size())return;
        std::memcpy(storage.data(),"MELN",4);
        const auto total=static_cast<std::uint32_t>(bytes);
        const std::uint32_t section=corrupt?0:total-16;
        std::memcpy(storage.data()+8,&total,4);
        std::memcpy(storage.data()+20,&section,4);
    }
    const void* data() const noexcept{return storage.data();}
    size_t size() const noexcept{return length;}
};
struct Wrapper {
    ConsoleMock console;
    ConsoleMock* Console=&console;
    std::optional<size_t> _savestateSize;
    bool _messageScreen=false;
    size_t SerializeSize(){
        if(!_savestateSize){
#include "ambient_savestate_size_hook.inc"
            _savestateSize=length;
        }
        return *_savestateSize;
    }
    bool Serialize(size_t capacity){
        Buffer data(capacity);
#include "ambient_savestate_save_entry.inc"
#include "ambient_savestate_save_hook.inc"
            melonDS::Savestate state;
#include "ambient_savestate_cached_hook.inc"
        }
#include "ambient_savestate_uncached_hook.inc"
        _savestateSize=length;
        return capacity==length;
    }
    bool Unserialize(size_t length,bool corrupt=false){
        Buffer data(length,corrupt);
#include "ambient_savestate_load_entry.inc"
        if(!_savestateSize){
#include "ambient_savestate_load_size_hook.inc"
        }
        if(length!=*_savestateSize)return false;
        melonDS::Savestate savestate;
#include "ambient_savestate_load_hook.inc"
        return true;
    }
};
int main(){
    unsigned count=0;
    for(bool initialized:{false,true})for(bool active:{false,true})
      for(auto status:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST})
      for(bool retired:{false,true})for(bool transferred:{false,true})
      for(bool discarded:{false,true})for(auto after:{VK_SUCCESS,VK_ERROR_DEVICE_LOST})
      for(bool saving:{false,true}){
        Renderer r;r.initialized_=initialized;r.frame_=active?&r:nullptr;
        r.state=status;r.retired=retired;r.transferred=transferred;r.discarded=discarded;
        r.afterTransfer=after;
        const bool admitted=initialized&&!active&&status==VK_SUCCESS;
        assert(r.PrepareAmbientSavestate(saving)==
            (admitted&&(saving?transferred&&!discarded&&after==VK_SUCCESS:retired&&after==VK_SUCCESS)));
        assert(r.loads==unsigned(admitted&&!saving)&&r.saves==unsigned(admitted&&saving));
        ++count;
      }
    for(bool cached:{false,true})for(bool transfer:{false,true})
      for(bool retirement:{false,true})for(bool succeeds:{false,true})
      for(bool error:{false,true})for(bool correctSize:{false,true}){
        const bool successful=succeeds&&!error;
        const auto capacity=correctSize?64u:63u;
        auto configure=[&](Wrapper& w){
            if(cached)w._savestateSize=64;
            w.console.renderer.transferred=transfer;w.console.renderer.retired=retirement;
            w.console.succeeds=succeeds;w.console.hasError=error;
        };
        {
            Wrapper w;configure(w);
            assert(w.SerializeSize()==(cached||(transfer&&successful)?64u:0u));
            assert(w.console.calls==unsigned(!cached&&transfer));
            assert(w._savestateSize.has_value()==(cached||(transfer&&successful)));
            if(!w._savestateSize){
                w.console.renderer.transferred=true;w.console.succeeds=true;w.console.hasError=false;
                assert(w.SerializeSize()==64);
            }
            ++count;
        }
        {
            Wrapper w;configure(w);
            assert(w.Serialize(capacity)==(transfer&&successful&&correctSize));
            assert(w.console.calls==unsigned(transfer&&(!cached||correctSize)));
            assert(w._savestateSize.has_value()==(cached||(transfer&&successful)));
            ++count;
        }
        {
            Wrapper w;configure(w);
            const bool known=cached||(transfer&&successful);
            const bool admitted=known&&correctSize;
            assert(w.Unserialize(capacity)==(admitted&&retirement&&successful));
            assert(w.console.calls==unsigned(!cached&&transfer)+unsigned(admitted&&retirement));
            assert(w.console.renderer.loads==unsigned(admitted));
            assert(w._savestateSize.has_value()==known);
            ++count;
        }
      }
    // Failure to allocate a state must not invoke the engine or cache a
    // length. A malformed load must not even perform a sizing snapshot.
    for(bool cached:{false,true})for(bool allocationFailure:{false,true}){
        Wrapper w;if(cached)w._savestateSize=64;
        melonDS::Savestate::initialError=allocationFailure;
        assert(w.SerializeSize()==(cached||!allocationFailure?64u:0u));
        assert(w.console.calls==unsigned(!cached&&!allocationFailure));
        w.console.calls=0;
        assert(w.Serialize(64)==!allocationFailure);
        assert(w.console.calls==unsigned(!allocationFailure));
        melonDS::Savestate::initialError=false;
        w.console.calls=0;w.console.renderer.saves=0;
        assert(!w.Unserialize(64,true));
        assert(!w.console.calls&&!w.console.renderer.saves&&!w.console.renderer.loads);
        assert(!w.Unserialize(0));
        assert(!w.Serialize(0));
        assert(!w.console.calls&&!w.console.renderer.saves);
        ++count;
    }
    // The full envelope parser must make progress for every possible
    // small first/second section length, including partial headers.
    unsigned envelopes=0;
    for(unsigned size=0;size<=96;++size)for(unsigned first=0;first<=96;++first)
      for(unsigned second=0;second<=96;++second){
        std::array<unsigned char,96> bytes{};
        std::memcpy(bytes.data(),"MELN",4);
        const std::uint32_t total=size,a=first,b=second;
        std::memcpy(bytes.data()+8,&total,4);
        std::memcpy(bytes.data()+20,&a,4);
        if(first>=16&&16u+first+8u<=size)
            std::memcpy(bytes.data()+16+first+4,&b,4);
        const bool valid=size>=32&&first>=16&&first<=size-16&&
            (first==size-16||(second>=16&&second==size-16-first));
        assert(ambient::melonds::validSavestateEnvelope(bytes.data(),size)==valid);
        ++envelopes;
      }
    Buffer valid(64);
    assert(ambient::melonds::validSavestateEnvelope(valid.data(),64));
    valid.storage[0]='X';
    assert(!ambient::melonds::validSavestateEnvelope(valid.data(),64));
    assert(!ambient::melonds::validSavestateEnvelope(nullptr,64));
    if(sizeof(size_t)>4)
        assert(!ambient::melonds::validSavestateEnvelope(valid.data(),static_cast<size_t>(UINT64_C(0x100000000))));
    std::printf("PASS %u native and wrapper save-state preflight cases, %u section envelopes\n",count,envelopes);
}
