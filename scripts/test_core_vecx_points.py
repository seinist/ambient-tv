"""Vectrex software points: exact visible pixel coverage and safe edges."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

HEADER = r"""#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <limits.h>
#define INLINE inline
static int WIDTH, HEIGHT;
static unsigned char point_size;
static uint16_t *framebuffer;
"""
CASES = r"""static void reference(uint16_t *out, int x, int y, uint16_t color)
{
   for (int dy = -1; dy <= 2; ++dy)
      for (int dx = -1; dx <= 2; ++dx)
      {
         int paint = point_size == 1 ? dx == 0 && dy == 0 :
                     point_size == 2 ? abs(dx) + abs(dy) <= 1 :
                     !((dx == -1 || dx == 2) && (dy == -1 || dy == 2));
         int64_t xx = (int64_t)x + dx, yy = (int64_t)y + dy;
         if (paint && xx >= 0 && xx < WIDTH && yy >= 0 && yy < HEIGHT)
            out[(size_t)yy * WIDTH + (size_t)xx] = color;
      }
}
int main(void)
{
   size_t checks = 0;
   const int sizes[] = {1, 2, 3, 5, 17, 33};
   for (size_t w = 0; w < sizeof(sizes)/sizeof(sizes[0]); ++w)
      for (size_t h = 0; h < sizeof(sizes)/sizeof(sizes[0]); ++h)
      {
         WIDTH = sizes[w]; HEIGHT = sizes[h];
         size_t n = (size_t)WIDTH * HEIGHT;
         framebuffer = malloc(n * sizeof(*framebuffer));
         uint16_t *expected = malloc(n * sizeof(*expected));
         assert(framebuffer && expected);
         for (point_size = 1; point_size <= 3; ++point_size)
            for (int y = -4; y <= HEIGHT + 4; ++y)
               for (int x = -4; x <= WIDTH + 4; ++x)
               {
                  memset(framebuffer, 0x5a, n * sizeof(*framebuffer));
                  memset(expected, 0x5a, n * sizeof(*expected));
                  draw_point(x, y, 0x1234); reference(expected, x, y, 0x1234);
                  assert(!memcmp(framebuffer, expected, n * sizeof(*expected))); checks += n;
               }
         const int extremes[] = {INT_MIN, INT_MIN + 1, -3, 0, 1, INT_MAX - 1, INT_MAX};
         for (point_size = 1; point_size <= 3; ++point_size)
            for (size_t x = 0; x < sizeof(extremes)/sizeof(extremes[0]); ++x)
               for (size_t y = 0; y < sizeof(extremes)/sizeof(extremes[0]); ++y)
               {
                  memset(framebuffer, 0x5a, n * sizeof(*framebuffer));
                  memset(expected, 0x5a, n * sizeof(*expected));
                  draw_point(extremes[x], extremes[y], 0xffff);
                  reference(expected, extremes[x], extremes[y], 0xffff);
                  assert(!memcmp(framebuffer, expected, n * sizeof(*expected))); checks += n;
               }
         free(framebuffer); free(expected);
      }
   printf("%zu pixel comparisons passed\n", checks);
   return 0;
}
"""


class VecxPointsTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        path, old, helper = next(p for p in PATCHES["vecx"]
                                 if p[1].startswith("static INLINE void draw_point("))
        self.assertTrue(remaining_compatibility_patch("vecx", path, old))
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "points.c"
            path.write_text(HEADER + helper + "\n" + CASES)
            binary = path.with_suffix("")
            subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                            "-no-pie", str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=120)


if __name__ == "__main__":
    unittest.main()
