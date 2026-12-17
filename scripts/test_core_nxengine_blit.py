"""NXEngine: the branchless colour-key blit equals the upstream Blit2to2Key bit for bit."""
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
static uint32_t seed = 0x2545F491u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

FUNC = r"""
static void NAME(uint16_t *src, uint16_t *dst, int width, int height, int srcskip, int dstskip,
                 uint32_t rgbmask, uint32_t ckey)
{
BODY
"""

HARNESS = r"""
#define CANVAS 8192
static uint16_t a[CANVAS], b[CANVAS], tex[CANVAS];
int main(void) {
  for (int round = 0; round < 30000; ++round) {
    int width = 1 + rnd() % 40, height = 1 + rnd() % 24;
    int srcskip = rnd() % 16, dstskip = rnd() % 16;
    uint32_t rgbmask = (round & 3) ? 0xFFFFFFFFu : ~0x8000u;
    uint32_t ckey = (round & 1) ? (0xF81Fu & rgbmask) : (rnd() & 7) & rgbmask;
    for (int i = 0; i < CANVAS; ++i) {
      uint16_t px = (rnd() & 1) ? (uint16_t)ckey : (uint16_t)(rnd() & 7);
      a[i] = b[i] = (uint16_t)rnd();
      tex[i] = (rnd() & 3) ? px : (uint16_t)rnd();
    }
    int overlap = (round % 5) == 0;
    if (overlap) {
      /* Self blit on one surface, with either direction of overlap. */
      int so = 64 + rnd() % 64, d0 = 64 + rnd() % 64;
      for (int i = 0; i < CANVAS; ++i) a[i] = b[i] = tex[i];
      old_blit(a + so, a + d0, width, height, srcskip, dstskip, rgbmask, ckey);
      new_blit(b + so, b + d0, width, height, srcskip, dstskip, rgbmask, ckey);
    } else {
      old_blit(tex, a, width, height, srcskip, dstskip, rgbmask, ckey);
      new_blit(tex, b, width, height, srcskip, dstskip, rgbmask, ckey);
    }
    assert(memcmp(a, b, sizeof a) == 0);
  }
  return 0;
}
"""


class NxengineBlitTest(unittest.TestCase):
    def test_exact_colour_key_blit(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        ((path, old, new),) = PATCHES["nxengine"]
        self.assertEqual(path, "nxengine/sdl/video/SDL_blit_N.c")
        tail = "\nstatic void BlitNtoNKey(SDL_BlitInfo *info)\n"
        self.assertTrue(old.endswith(tail) and new.endswith(tail))
        source = PRELUDE
        source += FUNC.replace("NAME", "old_blit").replace("BODY", old[: -len(tail)])
        source += FUNC.replace("NAME", "new_blit").replace("BODY", new[: -len(tail)])
        source += HARNESS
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
