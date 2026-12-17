"""Fuse: the table-driven 8-pixel plot equals the upstream per-pixel selects (Spectrum and Timex)."""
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
typedef uint8_t libspectrum_byte;
static uint16_t palette[16];
static uint16_t *image_buffer;
static int hard_width = 640;
static struct { int timex; } current, *machine_current = &current;
static uint32_t seed = 0x9E3779B9u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

HARNESS = r"""
static uint16_t a[640 * 576], b[640 * 576];
int main(void) {
  for (int round = 0; round < 200000; ++round) {
    for (int i = 0; i < 16; ++i) palette[i] = (uint16_t)rnd();
    current.timex = rnd() & 1;
    int x = rnd() % 40, y = rnd() % (current.timex ? 287 : 288);
    libspectrum_byte data = rnd(), ink = rnd() % 16, paper = rnd() % 16;
    image_buffer = a; old_plot(x, y, data, ink, paper);
    image_buffer = b; new_plot(x, y, data, ink, paper);
    if ((round & 1023) == 0) assert(memcmp(a, b, sizeof a) == 0);
  }
  assert(memcmp(a, b, sizeof a) == 0);
  return 0;
}
"""


class FusePlotTest(unittest.TestCase):
    def test_exact_plot8(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        ((path, old, new),) = PATCHES["fuse"]
        self.assertEqual(path, "src/compat/display.c")
        source = PRELUDE + old.replace("uidisplay_plot8", "old_plot") + new.replace("uidisplay_plot8", "new_plot") + HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "plot.c"
            binary = Path(directory) / "plot"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
