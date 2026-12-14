// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <initializer_list>
using u32=uint32_t;
using u16=uint16_t;
constexpr u16 CBFlag_IsCapture=1u<<15,CBFlag_Complete=1u<<14,CBFlag_Synced=1u<<13;

struct Renderer {
    bool batchEnabled=false,batchCompletes=false;
    bool pending[4][4]{};
    unsigned batches=0,callbacks=0,transfers=0;
    void SyncAmbientCaptureBank(u32 bank) noexcept {
        assert(bank==batches&&bank<4);++batches;
        if(batchEnabled&&batchCompletes)
            for(auto& dirty:pending[bank])if(dirty){dirty=false;++transfers;}
    }
    bool CaptureSyncPending(u32 bank,u32 start,u32) const noexcept {
        return pending[bank][start];
    }
    void SyncVRAMCapture(u32 bank,u32 start,u32,bool) noexcept {
        assert(batches==4);++callbacks;
        if(pending[bank][start]){pending[bank][start]=false;++transfers;}
    }
};
struct GPU {
    Renderer* Rend=nullptr;
    u16 VRAMCaptureBlockFlags[16]{};
    void VRAMCBFlagsClear(u32 bank,u32 start){
        const unsigned flags=VRAMCaptureBlockFlags[bank*4+start];
        assert(flags&CBFlag_IsCapture);
        const unsigned n=(flags>>4)&3;
        for(unsigned i=0;i<n;++i)VRAMCaptureBlockFlags[bank*4+((start+i)&3u)]=0;
    }
    void set(unsigned bank,unsigned start,unsigned size,bool synced){
        const unsigned n=size?size:1;
        const u16 flags=CBFlag_IsCapture|CBFlag_Complete|(synced?CBFlag_Synced:0)|
            (bank*4+start)|(n<<4)|(size<<6);
        for(unsigned i=0;i<n;++i){
            auto& block=VRAMCaptureBlockFlags[bank*4+((start+i)&3u)];
            assert(!block);block=flags;
        }
    }
    void SyncAllVRAMCaptures();
};
#include "ambient_capture_sync_all_hook.inc"
int main(){
    unsigned count=0;
    for(unsigned bank=0;bank<4;++bank)for(unsigned start=0;start<4;++start)
      for(unsigned size=0;size<4;++size)for(bool enabled:{false,true})
      for(bool completes:{false,true})for(bool synced:{false,true})for(bool dirty:{false,true}){
        Renderer r;GPU g;g.Rend=&r;r.batchEnabled=enabled;r.batchCompletes=completes;
        g.set(bank,start,size,synced);r.pending[bank][start]=dirty;
        g.SyncAllVRAMCaptures();
        const bool batched=enabled&&completes;
        assert(r.batches==4&&r.callbacks==unsigned(!synced||(dirty&&!batched)));
        assert(r.transfers==unsigned(dirty));
        for(auto flags:g.VRAMCaptureBlockFlags)assert(!flags);
        assert(!r.pending[bank][start]);
        ++count;
      }
    // Disjoint mixed owners across all banks. Each must be materialized
    // only once even if its block flags still request a legacy callback.
    Renderer r;GPU g;g.Rend=&r;r.batchEnabled=r.batchCompletes=true;
    for(unsigned b=0;b<4;++b){
        g.set(b,3,3,false);g.set(b,2,0,true);
        r.pending[b][3]=r.pending[b][2]=true;
    }
    g.SyncAllVRAMCaptures();
    assert(r.batches==4&&r.callbacks==4&&r.transfers==8);
    for(auto flags:g.VRAMCaptureBlockFlags)assert(!flags);
    r.batches=0;
    g.SyncAllVRAMCaptures();
    assert(r.batches==4&&r.callbacks==4&&r.transfers==8);
    GPU initial;initial.SyncAllVRAMCaptures();
    std::printf("PASS %u full capture sync cases plus mixed owners, repeat and null renderer\n",count);
}
