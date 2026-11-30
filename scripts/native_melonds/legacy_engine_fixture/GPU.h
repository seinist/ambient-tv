#pragma once
#include <memory>
#include <utility>
using u8 = unsigned char;
using u16 = unsigned short;
using u32 = unsigned;
struct Renderer {
    virtual ~Renderer() = default;
    virtual void PostSavestate() {}
    virtual void AllocCapture(u32 bank, u32 start, u32 len) = 0;
    virtual void SyncVRAMCapture(u32 bank, u32 start, u32 len, bool complete) = 0;
};
struct Legacy : Renderer {
    int calls = 0, syncs = 0;
    void PostSavestate() override { ++calls; }
    void AllocCapture(u32,u32,u32) override { ++calls; }
    void SyncVRAMCapture(u32,u32,u32,bool) override { ++syncs; }
};
struct GPU {
    Renderer* Rend;
    std::unique_ptr<Renderer> owned{};
    void SetRenderer(std::unique_ptr<Renderer>&& renderer) noexcept;
    u8 VRAMCNT[4]{};
    u16 VRAMCaptureBlockFlags[16]{};
    void MapVRAM_AB(u32 bank, u8 cnt) noexcept;
    void MapVRAM_CD(u32 bank, u8 cnt) noexcept;
    int GetCaptureBlock_LCDC(u32 offset);
    void CheckCaptureStart();
    void SyncAllVRAMCaptures();
    void VRAMCBFlagsClear(u32 bank, u32 start) {
        VRAMCaptureBlockFlags[bank*4+start] = 0;
    }
    void VRAMCBFlagsOr(u32 bank, u32 start, u16 flags) {
        VRAMCaptureBlockFlags[bank*4+start] |= flags;
    }
    unsigned metadata(u16 flags);
    unsigned metadata2(u16 cbf);
    void retire(u32 dstbank, u32 oldstart, u32 oldsize, u16 oldflags);
};
