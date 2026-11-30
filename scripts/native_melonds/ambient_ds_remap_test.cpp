// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_vram.h"
#include <cassert>
#include <cstdio>
#include <initializer_list>
using namespace ambient::melonds;
using u32=uint32_t;
using u16=uint16_t;
// Same flag ABI as the pinned GPU.cpp; use the actual injected hook body.
constexpr u16 CBFlag_IsCapture=1u<<15,CBFlag_Complete=1u<<14,CBFlag_Synced=1u<<13;
struct Renderer {
    CaptureCoverage coverage;
    bool opt=true,order=false;
    unsigned prepared=0,sync=0,retired=0;
    bool PrepareCaptureBankRemap(u32 bank) noexcept {assert(bank<4);++prepared;return opt;}
    bool CaptureFullyCovered(u32 b,u32 s,u32 z) const noexcept{return coverage.fullyCovered(b,s,z);}
    bool CaptureSyncPending(u32 b,u32 s,u32 z) const noexcept{return coverage.pending(b,s,z);}
    void SyncVRAMCapture(u32 b,u32 s,u32 z,bool) noexcept {
        assert(!order&&prepared);++sync;order=true;coverage.synchronized(b,s,z);
    }
    void RetireCapture(u32 b,u32 s,u32 z) noexcept {
        assert(order);++retired;order=false;coverage.invalidate(b,s,z);
    }
};
struct GPU {
    Renderer* Rend=nullptr;
    u16 VRAMCaptureBlockFlags[16]{};
    void VRAMCBFlagsOr(u32 bank,u32 start,u16 value){
        const auto flags=VRAMCaptureBlockFlags[bank*4+start];
        for(u32 i=0;i<((flags>>4)&3);++i)VRAMCaptureBlockFlags[bank*4+((start+i)&3)]|=value;
        Rend->order=false;
    }
    void VRAMCBFlagsClear(u32 bank,u32 start){
        const auto flags=VRAMCaptureBlockFlags[bank*4+start];
        const u32 len=(flags>>4)&3;
        for(u32 i=0;i<len;++i)VRAMCaptureBlockFlags[bank*4+((start+i)&3)]=0;
    }
    void PrepareAmbientCaptureBankRemap(u32 bank,bool cpuOnly) noexcept;
    void set(u32 b,u32 s,u32 z,u16 extra){
        const u32 n=z?z:1;
        const u16 v=CBFlag_IsCapture|extra|s|(b<<2)|(n<<4)|(z<<6);
        for(u32 i=0;i<n;++i)VRAMCaptureBlockFlags[b*4+((s+i)&3)]=v;
    }
};
#include "ambient_capture_remap_hook.inc"
int main(){
    unsigned tests=0;
    for(u32 b=0;b<4;++b)for(u32 s=0;s<4;++s)for(u32 z=0;z<4;++z)
      for(bool full:{false,true})for(bool cpuOnly:{false,true})for(bool opt:{false,true})
      for(bool synced:{false,true}){
        GPU g;Renderer r;g.Rend=&r;r.opt=opt;
        const u16 extra=(full?CBFlag_Complete:0)|(synced?CBFlag_Synced:0);
        g.set(b,s,z,extra);g.set((b+1)%4,s,z,extra);
        assert(r.coverage.allocate(b,s,z,false));
        assert(r.coverage.record(b,s,z,0,CaptureCoverage::height(z)-(full?0:1)));
        if(synced)r.coverage.synchronized(b,s,z);
        g.PrepareAmbientCaptureBankRemap(b,cpuOnly);
        const bool retire=opt&&(cpuOnly||!full);
        const unsigned sync=unsigned(retire||(opt&&full&&!synced));
        assert(r.prepared==1&&r.sync==sync&&r.retired==unsigned(retire));
        for(u32 i=0;i<(z?z:1);++i){
            assert(bool(g.VRAMCaptureBlockFlags[b*4+((s+i)&3)])==!retire);
            assert(g.VRAMCaptureBlockFlags[((b+1)%4)*4+((s+i)&3)]);
        }
        g.PrepareAmbientCaptureBankRemap(b,cpuOnly);
        assert(r.sync==sync);++tests;
    }
    // Multiple non-overlapping owners in a bank: preserve the complete
    // capture while retiring a partial one, then retire it on CPU remap.
    GPU g;Renderer r;g.Rend=&r;g.set(2,3,2,CBFlag_Complete);g.set(2,1,1,0);
    assert(r.coverage.allocate(2,3,2,false)&&r.coverage.record(2,3,2,0,128));
    assert(r.coverage.allocate(2,1,1,false)&&r.coverage.record(2,1,1,0,17));
    g.PrepareAmbientCaptureBankRemap(2,false);
    assert(r.sync==2&&r.retired==1&&g.VRAMCaptureBlockFlags[11]&&g.VRAMCaptureBlockFlags[8]);
    assert(!g.VRAMCaptureBlockFlags[9]);
    g.PrepareAmbientCaptureBankRemap(2,true);
    assert(r.sync==3&&r.retired==2&&!g.VRAMCaptureBlockFlags[11]&&!g.VRAMCaptureBlockFlags[8]);
    GPU null;null.PrepareAmbientCaptureBankRemap(0,true);
    std::printf("PASS %u remap callback/ownership/order configurations plus mixed owners and null renderer\n",tests);
}
