"""Execute the Gearcoleco palette kernels and exact scalar remainder."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

OVERSCAN_WRAPPER = "static void NAME(const u16* srcFrameBuffer, u16* dst16, const u16* pal, int size,\n    int overscan_total_width, int overscan_total_height, int overscan_h_l,\n    int overscan_v, int overscan_content_h, int overscan_content_v, int overscan_color, size_t output_pitch = 0) {\n    (void)output_pitch;\n    u8* dstFrameBuffer = reinterpret_cast<u8*>(dst16);\n    int x = 0, y = 0;\n    const bool overscan_enabled = true;\n    const int buffer_size = size * 2;\n    (void)overscan_enabled;\nBLOCK\n}\n"

TILE_WRAPPER = "static void NAME(u16* m_pFrameBuffer, u8* m_pInfoBuffer, int screen_offset, u8 pattern_line, u16 fg_color, u16 bg_color) {\n    const u16 left_color = fg_color, right_color = bg_color;\n    (void)left_color; (void)right_color; (void)pattern_line;\nBLOCK\n}\n"

HARNESS = r"""
static uint32_t seed = 0x4ab1c293u;
static uint32_t rnd() { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
typedef void (*convert_t)(const u16*, u16*, const u16*, int);
typedef int (*prefix_t)(const u16*, u16*, const u16*, int);
static void compare(convert_t convert, prefix_t prefix, int count, int width, int alignment)
{
    u16 src[1032], pal[64], dst[1032], expected[1032];
    for (int i = 0; i < count; ++i) pal[i] = (u16)rnd();
    for (int i = 0; i < 1032; ++i) {
        src[i] = (u16)(rnd() % count);
        dst[i] = expected[i] = (u16)rnd();
    }
    for (int i = 0; i < width; ++i)
        expected[alignment+i] = pal[src[alignment+i]];
    convert(src+alignment, dst+alignment, pal, width);
    assert(memcmp(dst, expected, sizeof(dst)) == 0);
    int processed = prefix(src+alignment, dst+alignment, pal, width);
#if defined(__aarch64__) && (defined(__ARM_NEON) || defined(__ARM_NEON__))
    assert(processed == width / 16 * 16);
#elif defined(__ARM_NEON) || defined(__ARM_NEON__)
    assert(processed == width / 8 * 8);
#else
    assert(processed == 0);
#endif
}

static void compare_overscan(int total_w, int total_h, int left, int top,
                             int content_w, int content_h, int pixels)
{
    std::vector<u16> src(pixels + 1), a(pixels + 2, 0x1234), b(a);
    u16 pal[16];
    for (int i = 0; i < 16; ++i) pal[i] = (u16)rnd();
    for (int i = 0; i <= pixels; ++i) src[i] = (u16)(rnd() % 16);
    const int border = rnd() % 16;
    old_overscan(src.data(), a.data()+1, pal, pixels, total_w, total_h, left, top, content_w, content_h, border);
    new_overscan(src.data(), b.data()+1, pal, pixels, total_w, total_h, left, top, content_w, content_h, border);
    assert(a == b);
}
static void overscan_cases()
{
    for (int w = 1; w <= 9; ++w)
        for (int h = 1; h <= 5; ++h)
            for (int l = 0; l < w; ++l)
                for (int t = 0; t <= (h-1)/2; ++t)
                    for (int cw = 1; cw <= w-l; ++cw)
                        for (int n = 0; n <= 2*w*h+1; ++n)
                            compare_overscan(w,h,l,t,cw,h-2*t,n);
    for (int w : {256,284,320})
        for (int top : {0, 8, 24, 48})
            for (int n : {0, 1, w-1, w, w+1, w*(192+2*top)-1,
                          w*(192+2*top), w*(192+2*top)+1})
                compare_overscan(w,192+2*top,(w-256)/2,top,256,192,n);
    puts("overscan span comparisons passed");
}


static void tile_cases()
{
    unsigned count = 0;
    for (unsigned fg = 0; fg < 64; ++fg)
        for (unsigned bg = 0; bg < 64; ++bg)
            for (unsigned pattern = 0; pattern < 256; ++pattern) {
                u16 dst[16], ref[16];
                u8 info[16], expected[16];
                for (unsigned p = 0; p < 16; ++p) {
                    dst[p] = ref[p] = 0xace1u;
                    info[p] = expected[p] = 0xa5;
                }
                const unsigned offset = (fg + bg + pattern) & 7;
                old_tile(ref, expected, offset, pattern, fg, bg);
                new_tile(dst, info, offset, pattern, fg, bg);
                assert(!memcmp(dst, ref, sizeof dst));
                assert(!memcmp(info, expected, sizeof info));
                if (pattern == 0xf0) {
                    old_multi(ref, expected, offset, pattern, bg, fg);
                    new_multi(dst, info, offset, pattern, bg, fg);
                    assert(!memcmp(dst, ref, sizeof dst));
                    assert(!memcmp(info, expected, sizeof info));
                }
                ++count;
            }
    printf("%u tile row and 4096 multicolor comparisons passed\n", count);
}

static void pitched_cases()
{
    unsigned cases = 0;
    for (int w : {1,7,8,15,16,17,256,284,320,512})
        for (int h : {1,3,192})
            for (int pad : {1,7,32,63}) {
                const int stride = w + pad;
                std::vector<u16> src(w*h), ref(stride*h+2, 0xace1), dst(ref);
                u16 pal[64];
                for (auto& color : pal) color = (u16)rnd();
                for (int count : {16,64}) {
                    for (int y=0;y<h;++y) for (int x=0;x<w;++x) {
                        src[y*w+x] = (u16)(rnd()%count);
                        ref[1+y*stride+x] = pal[src[y*w+x]];
                    }
                    auto convert = count == 16 ? tms_pitched : f18a_pitched;
                    convert(src.data(),reinterpret_cast<u8*>(dst.data()+1),pal,w*h,w,stride*2);
                    assert(dst == ref);
                    ++cases;
                }
            }
    for (int w : {256,284,320})
        for (int top : {0,8,24,48})
            for (int pad : {1,7,32,63}) {
                const int h=192+2*top, stride=w+pad;
                std::vector<u16> src(256*192), tight(w*h), dst(stride*h+2,0xace1), ref(dst);
                u16 pal[16];
                for (auto& color: pal) color=(u16)rnd();
                for (auto& idx: src) idx=(u16)(rnd()%16);
                old_overscan(src.data(),tight.data(),pal,w*h,w,h,(w-256)/2,top,256,192,3);
                for (int y=0;y<h;++y) for(int x=0;x<w;++x) ref[1+y*stride+x]=tight[y*w+x];
                new_overscan(src.data(),dst.data()+1,pal,w*h,w,h,(w-256)/2,top,256,192,3,stride*2);
                assert(dst==ref);
                ++cases;
            }
    printf("%u pitched palette/overscan comparisons passed\n",cases);
}

int main()
{
    pitched_cases();
    tile_cases();
    overscan_cases();
    for (int n = 0; n <= 1024; ++n)
        for (int a = 0; a < 4; ++a) {
            compare(tms, ambient_tms_palette16, 16, n, a);
            compare(f18a, ambient_f18a_palette16, 64, n, a);
        }
    puts("8200 palette conversions passed");
}
"""

class GearcolecoPaletteTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        source = "#include <stdint.h>\n#include <assert.h>\n#include <string.h>\n#include <stdio.h>\ntypedef uint16_t u16;\ntypedef uint8_t u8;\n#include <vector>\n"
        source += "#if defined(AMBIENT_REQUIRE_NATIVE_NEON) && !defined(__ARM_NEON) && !defined(__ARM_NEON__)\n#error NEON required\n#endif\n"
        for path, name in (("src/TMS9918A.cpp", "tms"), ("src/F18A.cpp", "f18a")):
            pairs = [(old, new) for file, old, new in PATCHES["gearcoleco"]
                     if file == path and "ambient_gearcoleco_sprite_mask" not in new
                     and not old.startswith("void " + ("TMS9918A" if name == "tms" else "F18A") + "::Render16bit(")]
            tile_pairs = [(old, new) for old, new in pairs if "ambient_gearcoleco_tile8" in new]
            pairs = [(old, new) for old, new in pairs if "ambient_gearcoleco_tile8" not in new]
            self.assertEqual(len(tile_pairs), 3)
            self.assertEqual(len(pairs), 3 if name == "tms" else 2)
            old, new = pairs[0]
            self.assertTrue(new.startswith(old))
            source += new[len(old):]
            pitched = pairs[1][1].split("    // A hardware buffer", 1)[1].split("    // The usual no-overscan path", 1)[0]
            pitched = pitched[pitched.index("    if (!overscan_enabled"):]
            source += "static void " + name + "_pitched(const u16* srcFrameBuffer, u8* dstFrameBuffer, const u16* pal, int size, int output_width, size_t output_pitch) {\n    const bool overscan_enabled = false;\n" + pitched + "}\n"
            block = pairs[1][1].split("    // The usual no-overscan path", 1)[1]
            block = block[block.index("        int i = "):block.index("        return;")]
            source += "static void " + name + "(const u16* srcFrameBuffer, u16* dst, const u16* pal, int size) {\n" + block + "}\n"
            if name == "tms":
                tile_anchor, tile_definition = tile_pairs[0]
                self.assertTrue(tile_definition.endswith(tile_anchor))
                source += tile_definition[:-len(tile_anchor)]
                source += "#define IsSetBit(value, bit) ((value) & (1u << (bit)))\n"
                for labels, blocks in zip((("old_tile", "new_tile"), ("old_multi", "new_multi")), tile_pairs[1:]):
                    for label, block in zip(labels, blocks):
                        source += TILE_WRAPPER.replace("NAME", label).replace("BLOCK", block)
                tms_tile_pairs = tile_pairs
                for label, block in zip(("old_overscan", "new_overscan"), pairs[2]):
                    source += OVERSCAN_WRAPPER.replace("NAME", label).replace("BLOCK", block)
            else:
                self.assertEqual(tile_pairs[0][1].split(tile_pairs[0][0])[0], tms_tile_pairs[0][1].split(tms_tile_pairs[0][0])[0])
                self.assertEqual(tile_pairs[1:], tms_tile_pairs[1:])
        source += HARNESS
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "palette.cpp"
            exe = path.with_suffix("")
            path.write_text(source)
            require = ["-DAMBIENT_REQUIRE_NATIVE_NEON=1"] if os.environ.get("AMBIENT_REQUIRE_NATIVE_NEON") == "1" else []
            subprocess.run([compiler, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            *require, str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)

if __name__ == "__main__":
    unittest.main()
