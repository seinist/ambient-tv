"""Atari800: the frame-local palette blit equals the upstream crop/letterbox renderer bit for bit."""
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
typedef uint8_t UBYTE; typedef uint16_t UWORD;
#define Screen_WIDTH 384
#define Screen_HEIGHT 240
static UBYTE Screen_atari[Screen_WIDTH * Screen_HEIGHT];
static UWORD Retro_Screen[400 * 300];
static UWORD *palette;
static int retrow, retroh;
static uint32_t seed = 0x13572468u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

FUNC = r"""
static void NAME(void)
{
	int x, y;
	UBYTE *src, *src_line;
	UWORD *dst, *dst_line;
	const int sw = Screen_WIDTH;
	const int sh = Screen_HEIGHT;
	const int cw = retrow < sw ? retrow : sw;
	const int ch = retroh < sh ? retroh : sh;
	const int src_xoff = (sw - cw) / 2;
	const int src_yoff = (sh - ch) / 2;
	const int dst_xoff = (retrow - cw) / 2;
	const int dst_yoff = (retroh - ch) / 2;
	if (dst_xoff != 0 || dst_yoff != 0)
		memset(Retro_Screen, 0, (size_t)retrow * retroh * sizeof(UWORD));
BLOCK
"""

HARNESS = r"""
int main(void) {
  static UWORD pal[256], expected[400 * 300];
  palette = pal;
  for (int round = 0; round < 3000; ++round) {
    for (int i = 0; i < 256; ++i) pal[i] = (UWORD)rnd();
    for (int i = 0; i < Screen_WIDTH * Screen_HEIGHT; ++i) Screen_atari[i] = rnd();
    retrow = 200 + rnd() % 201; retroh = 150 + rnd() % 151;
    for (int i = 0; i < 400 * 300; ++i) Retro_Screen[i] = (UWORD)rnd();
    memcpy(expected, Retro_Screen, sizeof expected);
    UWORD *saved = malloc_free_copy();
    (void)saved;
    old_render(); memcpy(expected, Retro_Screen, sizeof expected);
    restore_screen(); new_render();
    assert(memcmp(expected, Retro_Screen, sizeof expected) == 0);
  }
  return 0;
}
"""

SNAPSHOT = r"""
static UWORD snapshot[400 * 300];
static UWORD *malloc_free_copy(void) { memcpy(snapshot, Retro_Screen, sizeof snapshot); return snapshot; }
static void restore_screen(void) { memcpy(Retro_Screen, snapshot, sizeof snapshot); }
"""


class Atari800RenderTest(unittest.TestCase):
    def test_exact_palette_blit(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        ((path, old, new),) = PATCHES["atari800"]
        self.assertEqual(path, "libretro/platform.c")
        source = PRELUDE + FUNC.replace("NAME", "old_render").replace("BLOCK", old)
        source += FUNC.replace("NAME", "new_render").replace("BLOCK", new) + SNAPSHOT + HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "render.c"
            binary = Path(directory) / "render"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
