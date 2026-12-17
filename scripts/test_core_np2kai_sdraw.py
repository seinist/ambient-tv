"""NP2kai: the hoisted plane renderers equal the upstream per-pixel switch at 16 and 24 bpp, filter on and off."""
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
typedef uint8_t UINT8; typedef uint16_t UINT16; typedef uint32_t UINT32; typedef int BOOL;
#define SCRNCALL
#define SURFACE_WIDTH 640
#define NP2PAL_GRPH 10
#define NP2PAL_TEXT2 3
#define RGB24_R 2
#define RGB24_G 1
#define RGB24_B 0
#define SUPPORT_VIDEOFILTER 1
typedef struct { const UINT8 *src, *src2; UINT8 *dst; int width, xbytes, y, xalign, yalign; UINT8 dirty[402];
                 UINT32 *vfDest; int vfW; } _SDRAW, *SDRAW;
static BOOL bVFEnable, bVFImport;
static UINT16 np2_pal16[64];
static union { UINT32 d; struct { UINT8 b, g, r, e; } p; } np2_pal32[64];
static uint32_t seed = 0xFACEB00Cu;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
#define VFPUTPIXEL_16(ptr, x, y)  do { \
		uint32_t _vp = sdraw->vfDest[(y) * sdraw->vfW + (x)]; \
		*(UINT16 *)(ptr) = (UINT16)((((_vp) & 0xF8) >> 3) | (((_vp) & 0xFC00) >> 5) | (((_vp) & 0xF80000) >> 8)); \
	} while(0)
#define VFPUTPIXEL_24(ptr, x, y)  do { \
		uint32_t _vp = sdraw->vfDest[(y) * sdraw->vfW + (x)]; \
		(ptr)[RGB24_R] = (UINT8)(((_vp) >> 16) & 0xFF); \
		(ptr)[RGB24_G] = (UINT8)(((_vp) >> 8) & 0xFF); \
		(ptr)[RGB24_B] = (UINT8)((_vp) & 0xFF); \
	} while(0)
"""

VARIANT = r"""
#define SDSYM(sym) BPP##_##TAG##sym
#define SDSETPIXEL(ptr, pal) SETTER
#define VFPUTPIXEL(ptr, x, y) VFPUTPIXEL_BPP(ptr, x, y)
static void SCRNCALL SDSYM(p_1)(SDRAW sdraw, int maxy) {
const UINT8	*p;
	UINT8	*q;
	int		y;
	int		x;
P1
static void SCRNCALL SDSYM(p_2)(SDRAW sdraw, int maxy) {
const UINT8	*p;
const UINT8	*q;
	UINT8	*r;
	int		y;
	int		x;
	p = sdraw->src;
	q = sdraw->src2;
P2
		r += sdraw->yalign;
	} while(++y < maxy);
	sdraw->src = p;
	sdraw->src2 = q;
	sdraw->dst = r;
	sdraw->y = y;
}
#undef SDSYM
#undef SDSETPIXEL
#undef VFPUTPIXEL
"""

SETTERS = {
    "16": "*(UINT16 *)(ptr) = np2_pal16[(pal)]",
    "24": "(ptr)[RGB24_R] = np2_pal32[(pal)].p.r; (ptr)[RGB24_G] = np2_pal32[(pal)].p.g; (ptr)[RGB24_B] = np2_pal32[(pal)].p.b",
}

HARNESS = r"""
typedef void (*draw_fn)(SDRAW, int);
static UINT8 plane1[402 * 640], plane2[402 * 640];
static UINT8 outA[402 * 640 * 3 + 64], outB[402 * 640 * 3 + 64];
static UINT32 filtered[402 * 640];
static void run(draw_fn fn, UINT8 *out, _SDRAW *base, int maxy) {
  _SDRAW s = *base; s.dst = out; fn(&s, maxy);
  assert(s.y == maxy || s.y >= maxy);
}
int main(void) {
  draw_fn olds[4] = { b16_old_p_1, b16_old_p_2, b24_old_p_1, b24_old_p_2 };
  draw_fn news[4] = { b16_new_p_1, b16_new_p_2, b24_new_p_1, b24_new_p_2 };
  for (int i = 0; i < 64; ++i) { np2_pal16[i] = rnd(); np2_pal32[i].d = rnd(); }
  for (int round = 0; round < 1500; ++round) {
    for (int i = 0; i < 402 * 640; ++i) { plane1[i] = rnd() % 26; plane2[i] = (rnd() & 3) ? 0 : rnd() % 26; filtered[i] = rnd(); }
    int variant = round % 4, bytes = variant < 2 ? 2 : 3;
    _SDRAW s; memset(&s, 0, sizeof s);
    s.src = plane1; s.src2 = plane2; s.width = 1 + rnd() % 640; s.xalign = bytes; s.xbytes = s.width * bytes;
    s.yalign = 640 * bytes; s.y = rnd() % 8; s.vfDest = filtered; s.vfW = 640;
    for (int i = 0; i < 402; ++i) s.dirty[i] = rnd() & 1;
    bVFEnable = rnd() & 1; bVFImport = rnd() & 1;
    int maxy = s.y + 1 + rnd() % 300;
    memset(outA, 0x3c, sizeof outA); memset(outB, 0x3c, sizeof outB);
    run(olds[variant], outA, &s, maxy); run(news[variant], outB, &s, maxy);
    assert(memcmp(outA, outB, sizeof outA) == 0);
  }
  return 0;
}
"""


class Np2kaiSdrawTest(unittest.TestCase):
    def test_exact_plane_renderers(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        (p1_path, p1_old, p1_new), (p2_path, p2_old, p2_new) = PATCHES["np2kai"]
        # The upstream macro file uses CRLF line endings; the compiled fixture is LF.
        p1_old, p1_new, p2_old, p2_new = (text.replace("\r\n", "\n") for text in (p1_old, p1_new, p2_old, p2_new))
        self.assertEqual((p1_path, p2_path), ("vram/sdraw.mcr", "vram/sdraw.mcr"))
        tail = "}\n\n// text + grph\n"
        self.assertTrue(p1_old.endswith(tail) and p1_new.endswith(tail))
        source = PRELUDE
        for bpp in ("16", "24"):
            for tag, p1, p2 in (("old", p1_old, p2_old), ("new", p1_new, p2_new)):
                p2_body = p2.removesuffix("\t\tp += SURFACE_WIDTH;\n\t\tq += SURFACE_WIDTH;\n")
                p2_body += "\t\tp += SURFACE_WIDTH;\n\t\tq += SURFACE_WIDTH;\n"
                block = (VARIANT.replace("BPP##_##TAG", f"b{bpp}_{tag}_").replace("SETTER", SETTERS[bpp])
                         .replace("VFPUTPIXEL_BPP", f"VFPUTPIXEL_{bpp}")
                         .replace("P1\n", p1.removesuffix("\n// text + grph\n") + "\n")
                         .replace("P2\n", p2_body))
                source += block
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "sdraw.c"
            binary = Path(directory) / "sdraw"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
