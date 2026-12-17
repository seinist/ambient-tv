"""Beetle PC-FX: the run-based RAINBOW raster fetch equals the upstream wrapped-index loops bit for bit."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PRELUDE = r"""
#include <cassert>
#include <cstdint>
#include <cstring>
typedef uint8_t uint8; typedef uint16_t uint16; typedef uint32_t uint32;
static uint8 *DecodeBuffer[2];
static uint32 DecodeBufferWhichRead;
static int RasterReadPos;
static uint16 Control, HScroll;
static uint32 seed = 0x0D15EA5Eu;
static uint32 rnd() { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

FUNC = r"""
static void NAME(uint32 *linebuffer, uint32 layer_or) {
BLOCK
}
"""

HARNESS = r"""
int main() {
  static uint32 storage[2][16 * 256];
  DecodeBuffer[0] = (uint8 *)storage[0]; DecodeBuffer[1] = (uint8 *)storage[1];
  for (int round = 0; round < 200000; ++round) {
    for (int i = 0; i < 16 * 256; i += 97) storage[round & 1][i] = rnd();
    DecodeBufferWhichRead = round & 1; RasterReadPos = rnd() % 16;
    Control = rnd(); HScroll = rnd();
    if (round % 7 == 0) HScroll = (uint16)(round % 3 == 0 ? 0 : round % 3 == 1 ? 256 : 511);
    uint32 layer = rnd() & 0xF0000000u;
    uint32 a[256], b[256];
    memset(a, 0x77, sizeof a); memset(b, 0x77, sizeof b);
    old_fetch(a, layer); new_fetch(b, layer);
    assert(memcmp(a, b, sizeof a) == 0);
  }
  return 0;
}
"""


class PcfxRasterTest(unittest.TestCase):
    def test_exact_yuv_raster(self):
        compiler = shutil.which("clang++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        ((path, old, new),) = PATCHES["mednafen_pcfx"]
        self.assertEqual(path, "mednafen/pcfx/rainbow.cpp")
        source = PRELUDE + FUNC.replace("NAME", "old_fetch").replace("BLOCK", old)
        source += FUNC.replace("NAME", "new_fetch").replace("BLOCK", new) + HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "raster.cpp"
            binary = Path(directory) / "raster"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c++17", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
