#include "GPU.h"
#include <cassert>
#include <initializer_list>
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
void GPU::SetRenderer(std::unique_ptr<Renderer>&& renderer) noexcept
{
    SyncAllVRAMCaptures();

    bool good = false;
    if (renderer) {
        owned = std::move(renderer);
        Rend = owned.get();
        good = true;
    }
    (void)good;
}
void GPU::SyncAllVRAMCaptures()
{
    for (u32 b = 0; b < 16; b++)
    {
        u16 flags = VRAMCaptureBlockFlags[b];
        if (!(flags & CBFlag_IsCapture))
            continue;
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
// A renderer opting in to native capture batching can retain fully covered
// GPU-backed captures across compatible remaps, but must retire CPU-only ones.
struct Native : Legacy {
    bool covered = true, pending = false;
    unsigned bankMask = 0, remaps = 0, retired = 0;
    bool PrepareCaptureBankRemap(u32) noexcept override { ++remaps; return true; }
    bool CaptureFullyCovered(u32,u32,u32) const noexcept override { return covered; }
    bool CaptureSyncPending(u32,u32,u32) const noexcept override { return pending; }
    bool AmbientCaptureMetadata() const noexcept override { return true; }
    void RetireCapture(u32,u32,u32) noexcept override { ++retired; }
    void SyncAmbientCaptureBank(u32 bank) noexcept override {
        assert(bank<4 && !(bankMask & (1u<<bank)));
        bankMask |= 1u<<bank;
    }
};
static void nativeContracts() {
    constexpr u16 capture=CBFlag_IsCapture|CBFlag_Complete|1u;
    for (bool covered : {false,true}) for (bool pending : {false,true}) {
        Native renderer;
        renderer.covered=covered; renderer.pending=pending;
        GPU gpu{&renderer};
        gpu.VRAMCaptureBlockFlags[1]=capture;
        gpu.VRAMCNT[0]=0x80;
        gpu.MapVRAM_AB(0,0x81);
        assert(renderer.remaps==1 && renderer.syncs==1);
        assert(renderer.retired==unsigned(!covered));
        assert(gpu.GetAmbientCaptureFlags(0,1)==(covered ? (capture|CBFlag_Synced) : 0));
        assert(!gpu.GetAmbientCaptureFlags(4,0) && !gpu.GetAmbientCaptureFlags(0,4));
        gpu.MapVRAM_AB(0,0x81);
        assert(renderer.remaps==1 && renderer.syncs==1);
        gpu.VRAMCaptureBlockFlags[9]=capture;
        gpu.VRAMCNT[2]=0x80;
        gpu.MapVRAM_CD(2,0x82);
        assert(renderer.remaps==2 && renderer.syncs==2 && renderer.retired==unsigned(!covered)+1);
        assert(!gpu.GetAmbientCaptureFlags(2,1));
        assert(gpu.metadata(capture)==capture && gpu.metadata2(capture)==capture);
        gpu.SyncAllVRAMCaptures();
        assert(renderer.bankMask==15);
        assert(!gpu.GetAmbientCaptureFlags(0,1));
        assert(renderer.syncs==2+int(covered&&pending));
    }
    GPU missing{nullptr};
    missing.SyncAllVRAMCaptures();
}

int main() {
    nativeContracts();
    GPU ownedGpu{nullptr};
    ownedGpu.SetRenderer(std::make_unique<Legacy>());
    assert(ownedGpu.Rend && ownedGpu.Rend == ownedGpu.owned.get());
    auto replacement = std::make_unique<Legacy>();
    auto* replacementAddress = replacement.get();
    assert(ownedGpu.TrySetRenderer(std::move(replacement), false));
    assert(ownedGpu.Rend == replacementAddress && ownedGpu.Rend == ownedGpu.owned.get());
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
