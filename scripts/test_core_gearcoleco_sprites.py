"""Exercise the actual Gearcoleco sprite mask and original/patched collision loops."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PREAMBLE = r"""#include <assert.h>
#include <stdint.h>
#include <string.h>
#include <stdio.h>
#include <initializer_list>
typedef uint8_t u8;
typedef uint16_t u16;
typedef uint32_t u32;
#define GC_RESOLUTION_WIDTH 256
#define IsSetBit(value, bit) ((value) & (1u << (bit)))
#define SetBit(value, bit) ((value) | (1u << (bit)))
#define TRACE_VDP_SPRITE_COLLISION 1
struct State { u16 frame[288]; u8 info[288],status; int traces,sprite,x; };
"""
WRAPPER = r"""static void NAME(State& state, const u8* m_pVdpVRAM, int sprite_line_addr, int sprite_size,
                 bool sprite_zoom, int sprite_x, int sprite_color, int sprite_count,
                 int sprite_limit, bool m_bNoSpriteLimit, int sprite) {
    u16* m_pFrameBuffer = state.frame;
    u8* m_pInfoBuffer = state.info;
    u8& m_VdpStatus = state.status;
    const int line_width = 16;
    const bool hardware_sprite = sprite_count < 5;
    (void)hardware_sprite; (void)sprite_limit;
    auto TraceVDPEvent = [&](int, int, int, int sp, int px) {
        ++state.traces; state.sprite = sp; state.x = px;
    };
BLOCK
}
"""
HARNESS = r"""
static unsigned seed = 0x2d0b983du;
static unsigned rnd() { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
int main() {
    u8 vram[17] = {};
    unsigned long long cases = 0;
    for (unsigned pattern = 0; pattern < 65536; ++pattern) {
        vram[0] = pattern >> 8; vram[16] = pattern;
        for (int wide = 0; wide < 2; ++wide)
            for (int zoom = 0; zoom < 2; ++zoom) {
                int size = (wide ? 16 : 8) << zoom;
                for (int x = -32; x < 32; ++x) {
                    const int x2 = x < 0 ? x : x + 224;
                    for (int pos : {x2, 0}) {
                        u32 expected = 0;
                        for (int tile_x = 0; tile_x < size; ++tile_x) {
                            int px = pos + tile_x;
                            if (px >= 256) break;
                            if (px < 0) continue;
                            int p = tile_x >> zoom;
                            bool opaque = p < 8 ? (vram[0] & (1u << (7-p))) : (vram[16] & (1u << (15-p)));
                            if (opaque) expected |= 0x80000000u >> tile_x;
                        }
                        u32 bits = ambient_gearcoleco_sprite_mask(vram, 0, size, zoom, pos);
                        assert(bits == expected);
                        ++cases;
                    }
                }
                u32 bits = ambient_gearcoleco_sprite_mask(vram,0,size,zoom,0);
                int prev = -1;
                while(bits) { int p = ambient_gearcoleco_pop_sprite(bits); assert(p > prev && p < size); prev=p; }
            }
    }
    printf("%llu clipped sprite mask comparisons\n", cases);
    unsigned loop_cases = 0;
    for (unsigned pattern = 0; pattern < 65536; ++pattern) {
        vram[0] = pattern >> 8; vram[16] = pattern;
        for (int wide = 0; wide < 2; ++wide)
            for (int zoom = 0; zoom < 2; ++zoom) {
                const int size = (wide ? 16 : 8) << zoom;
                for (int pos : {-32 + int(pattern % 33), 224 + int(pattern % 32), 0, 100}) {
                    State initial = {};
                    for (int j = 0; j < 288; ++j) {
                        initial.frame[j] = rnd();
                        initial.info[j] = rnd();
                    }
                    initial.status = rnd();
                    initial.sprite = -1; initial.x = -1;
                    const int color = rnd() & 15, count = 1 + rnd() % 32, limit = rnd() % 32;
                    const bool no_limit = rnd() & 1;
                    const int sprite = rnd() & 31;
                    for (int f18 = 0; f18 < 2; ++f18) {
                        State a = initial, b = initial;
                        auto old_fn = f18 ? old_f18 : old_tms;
                        auto new_fn = f18 ? new_f18 : new_tms;
                        old_fn(a,vram,0,size,zoom,pos,color,count,limit,no_limit,sprite);
                        new_fn(b,vram,0,size,zoom,pos,color,count,limit,no_limit,sprite);
                        assert(memcmp(a.frame,b.frame,sizeof a.frame)==0);
                        assert(memcmp(a.info,b.info,sizeof a.info)==0);
                        assert(a.status==b.status && a.traces==b.traces && a.sprite==b.sprite && a.x==b.x);
                        ++loop_cases;
                    }
                }
            }
    }
    printf("%u sprite loop and collision comparisons\n", loop_cases);
}
"""

class GearcolecoSpriteTest(unittest.TestCase):
    def test_exact_sprite_loops(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        source = PREAMBLE
        for path, name in (("src/TMS9918A.cpp", "tms"), ("src/F18A.cpp", "f18")):
            pairs = [(old, new) for file, old, new in PATCHES["gearcoleco"]
                     if file == path and "ambient_gearcoleco_sprite_mask" in new]
            self.assertEqual(len(pairs), 2)
            anchor, replacement = pairs[0]
            self.assertTrue(replacement.endswith(anchor))
            helper = replacement[:-len(anchor)]
            if name == "tms":
                source += helper
                tms_helper = helper
            else:
                self.assertEqual(helper, tms_helper)
            for label, block in zip(("old_" + name, "new_" + name), pairs[1]):
                source += WRAPPER.replace("NAME", label).replace("BLOCK", block)
        source += HARNESS
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "sprites.cpp"
            exe = path.with_suffix("")
            path.write_text(source)
            subprocess.run([compiler, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)

if __name__ == "__main__":
    unittest.main()
