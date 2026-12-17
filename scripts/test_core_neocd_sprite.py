"""NeoCD: the full-width sprite line equals the upstream two-word loop bit for bit (both directions)."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

FUNC = r"""
static void NAME(uint32_t zoomX, int increment, uint32_t pixelData, uint32_t pixelDataB,
                 const uint16_t* paletteBase, uint16_t*& frameBufferPtr)
{
    uint16_t* out = frameBufferPtr;
BLOCK
    (void)out;
}
"""

HARNESS = r"""
int main() {
  std::mt19937 rng(7);
  static uint16_t palette[4096];
  for (auto& c : palette) c = (uint16_t)rng();
  for (int round = 0; round < 500000; ++round) {
    uint16_t a[64], b[64];
    for (int i = 0; i < 64; ++i) a[i] = b[i] = (uint16_t)rng();
    int increment = (rng() & 1) ? 1 : -1;
    uint32_t p = rng(), q = rng();
    if (round % 3 == 0) { p &= rng(); q &= rng(); }
    const uint16_t* base = palette + (rng() % 256) * 16;
    uint16_t* pa = a + 24; uint16_t* pb = b + 24;
    old_line(15, increment, p, q, base, pa);
    new_line(15, increment, p, q, base, pb);
    assert(pa - a == pb - b);
    assert(std::memcmp(a, b, sizeof a) == 0);
  }
  return 0;
}
"""


class NeocdSpriteTest(unittest.TestCase):
    def test_exact_full_width_line(self):
        compiler = shutil.which("clang++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        ((path, old, new),) = PATCHES["neocd"]
        self.assertEqual(path, "src/video.cpp")
        source = "#include <cassert>\n#include <cstdint>\n#include <cstring>\n#include <random>\n"
        source += FUNC.replace("NAME", "old_line").replace("BLOCK", old)
        source += FUNC.replace("NAME", "new_line").replace("BLOCK", new) + HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "sprite.cpp"
            binary = Path(directory) / "sprite"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c++17", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
