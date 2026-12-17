"""TIC-80: the row-hoisted blit equals the upstream per-pixel bank walk bit for bit."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PRELUDE = r"""
#include <assert.h>
#include <stdint.h>
#include <string.h>
typedef uint8_t u8; typedef uint32_t u32; typedef int32_t s32;
#define TIC80_WIDTH 240
#define TIC80_HEIGHT 136
#define TIC80_MARGIN_TOP 4
#define PEEK_N(P,I,A,B,C,D) ( ( ((u8*)(P))[((I) >> (A))] >> ( ((I) & (B)) << (C) ) ) & (D) )
static inline u8 tic_tool_peek4(const void* addr, u32 index) { return PEEK_N(addr, index, 1,1,2,15); }
typedef struct { u32 data[16]; } tic_blitpal;
typedef struct { struct { u8 data[TIC80_WIDTH * TIC80_HEIGHT / 2]; } screen; struct { u8 padding_clear:4; u8 clear:4; } vars; } tic_vram;
typedef struct { struct { struct { int id; tic_vram mem; } vbank; } state; struct { struct { tic_vram vram; } *ram; } memory; } tic_core;
typedef tic_core tic_mem;
static inline tic_vram* vbank0(tic_core* core) { return core->state.vbank.id ? &core->state.vbank.mem : &core->memory.ram->vram; }
static inline tic_vram* vbank1(tic_core* core) { return core->state.vbank.id ? &core->memory.ram->vram : &core->state.vbank.mem; }
static inline u32 blitpix(tic_mem* tic, s32 offset0, s32 offset1, const tic_blitpal* pal0, const tic_blitpal* pal1)
{
    tic_core* core = (tic_core*)tic;
    u32 pix = tic_tool_peek4(vbank1(core)->screen.data, offset1);
    return pix != vbank1(core)->vars.clear
        ? pal1->data[pix]
        : pal0->data[tic_tool_peek4(vbank0(core)->screen.data, offset0)];
}
static uint32_t seed = 0x6C8E9CF5u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

FUNC = r"""
static u32* NAME(tic_mem* tic, s32 row, u32* rowPtr, tic_blitpal pal0, tic_blitpal pal1) {
    tic_core* core = (tic_core*)tic;
    (void)core;
BLOCK
    return rowPtr;
}
"""

HARNESS = r"""
int main(void) {
  static tic_core core; static struct { tic_vram vram; } ram; core.memory.ram = (void*)&ram;
  static u32 a[TIC80_WIDTH + 8], b[TIC80_WIDTH + 8];
  for (int round = 0; round < 20000; ++round) {
    core.state.vbank.id = rnd() & 1;
    for (size_t i = 0; i < sizeof ram.vram.screen.data; ++i) { ram.vram.screen.data[i] = rnd(); core.state.vbank.mem.screen.data[i] = rnd(); }
    ram.vram.vars.clear = rnd(); core.state.vbank.mem.vars.clear = rnd();
    tic_blitpal p0, p1; for (int i = 0; i < 16; ++i) { p0.data[i] = rnd(); p1.data[i] = rnd(); }
    s32 row = TIC80_MARGIN_TOP + rnd() % TIC80_HEIGHT;
    memset(a, 0x33, sizeof a); memset(b, 0x33, sizeof b);
    u32* ea = old_row(&core, row, a + 4, p0, p1);
    u32* eb = new_row(&core, row, b + 4, p0, p1);
    assert(ea - a == eb - b && memcmp(a, b, sizeof a) == 0);
  }
  return 0;
}
"""


class Tic80BlitTest(unittest.TestCase):
    def test_exact_row_blit(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        ((path, old, new),) = PATCHES["tic80"]
        self.assertEqual(path, "src/core/core.c")
        source = PRELUDE + FUNC.replace("NAME", "old_row").replace("BLOCK", old)
        source += FUNC.replace("NAME", "new_row").replace("BLOCK", new) + HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "blit.c"
            binary = Path(directory) / "blit"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
