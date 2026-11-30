#include "GPU.h"
#include <cassert>
constexpr unsigned CBFlag_Synced=1u<<8, CBFlag_Complete=1u<<9, CBFlag_IsCapture=1u<<15;
struct Save { bool Saving; };
void run(Renderer* Rend, Save* file) {
    Rend->PostSavestate();
}
void alloc(Renderer* Rend) {
    unsigned dstbank=0,dstoff=0,size=0;
    unsigned short cbflags[4]{};
    // mark involved VRAM blocks as being a new capture
    Rend->AllocCapture(dstbank, dstoff, size);
}
unsigned cleared=0;
void VRAMCBFlagsClear(unsigned, unsigned start) { cleared |= 1u<<start; }
void read(Renderer* Rend, unsigned flags, unsigned bank, unsigned start, unsigned len, bool write) {
    if (flags & CBFlag_Synced)
    {
        if (write)
            VRAMCBFlagsClear(bank, start);
        return;
    }
    Rend->SyncVRAMCapture(bank,start,len,true);
    if (write) {
        // the renderer will need to use the emulated VRAM contents
        VRAMCBFlagsClear(bank, start);
    }
}
void GPU::SyncAllVRAMCaptures()
{
    for (u32 b = 0; b < 16; b++)
    {
        unsigned flags=VRAMCaptureBlockFlags[b];
        if (!(flags & CBFlag_IsCapture)) continue;
        if (flags & CBFlag_Synced)
            continue;

        u32 bank = b >> 2;
        u32 start = flags & 0x3;
        u32 len = (flags >> 6) & 0x3;

        Rend->SyncVRAMCapture(bank, start, len, (flags & CBFlag_Complete));
        VRAMCBFlagsClear(bank, start);
    }
}
void GPU::MapVRAM_AB(u32 bank, u8 cnt) noexcept
{
    cnt &= 0x9B;

    u8 oldcnt = VRAMCNT[bank];
    VRAMCNT[bank] = cnt;
    (void)oldcnt;
}
void GPU::MapVRAM_CD(u32 bank, u8 cnt) noexcept
{
    cnt &= 0x9F;

    u8 oldcnt = VRAMCNT[bank];
    VRAMCNT[bank] = cnt;
    (void)oldcnt;
}
void GPU::CheckCaptureStart()
{
}
void GPU::retire(u32 dstbank, u32 oldstart, u32 oldsize, u16 oldflags) {
        Rend->SyncVRAMCapture(dstbank, oldstart, oldsize, (oldflags & CBFlag_Complete));
        VRAMCBFlagsClear(dstbank, oldstart);
}
unsigned GPU::metadata(u16 flags) {
    unsigned info[1]{};
    unsigned b=0;
            info[b] = flags & 0xF;
    return info[0];
}
unsigned GPU::metadata2(u16 cbf) {
    unsigned info[1]{};
    unsigned b=0;
            info[b] = cbf & 0xF;
    return info[0];
}
int main() {
    Legacy old;
    Save save{true},load{false};
    run(&old,&save); run(&old,&load); alloc(&old); assert(old.calls==3);
    auto* renderer=static_cast<Renderer*>(&old);
    assert(!renderer->CaptureSyncPending(0,0,0));
    GPU gpu{&old};
    gpu.VRAMCaptureBlockFlags[0]=CBFlag_IsCapture|CBFlag_Synced;
    gpu.VRAMCaptureBlockFlags[1]=CBFlag_IsCapture|1u;
    gpu.SyncAllVRAMCaptures();
    assert(old.syncs==1 && !gpu.VRAMCaptureBlockFlags[0] && !gpu.VRAMCaptureBlockFlags[1]);
    cleared=0; read(&old,CBFlag_Synced,0,1,0,true);
    assert(old.syncs==1&&cleared==2);
    read(&old,0,0,2,0,true); assert(old.syncs==2&&cleared==6);
    constexpr u16 capture=CBFlag_IsCapture|CBFlag_Complete|1u;
    gpu.VRAMCaptureBlockFlags[1]=capture;
    gpu.VRAMCNT[0]=0x80; gpu.MapVRAM_AB(0,0x81);
    assert(gpu.VRAMCaptureBlockFlags[1]==capture && old.syncs==2);
    gpu.VRAMCaptureBlockFlags[9]=capture;
    gpu.VRAMCNT[2]=0x80; gpu.MapVRAM_CD(2,0x82);
    assert(gpu.VRAMCaptureBlockFlags[9]==capture && old.syncs==2);
    assert(gpu.metadata(capture)==1 && gpu.metadata2(capture)==1);
    gpu.retire(0,1,0,capture);
    assert(gpu.VRAMCaptureBlockFlags[1]==0 && old.syncs==3);
}
