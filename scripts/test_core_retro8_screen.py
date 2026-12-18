"""Retro8: the per-frame palette table equals the upstream per-pixel palette and colour lookups."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PRELUDE = r"""
#include <array>
#include <cassert>
#include <cstdint>
#include <cstring>
#include <random>
namespace r8 {
  enum color_t : uint8_t { BLACK = 0 };
  namespace gfx {
    static constexpr size_t BYTES_PER_SCREEN = 128 * 128 / 2;
    struct color_byte_t {
      uint8_t value;
      inline color_t low() const { return static_cast<color_t>(value & 0x0F); }
      inline color_t high() const { return static_cast<color_t>((value >> 4) & 0x0F); }
    };
    struct palette_t {
      uint8_t colors[16];
      color_t get(color_t i) const { return color_t(colors[i] & 0x0F); }
    };
    class ColorTable {
    public:
      using pixel_t = uint32_t;
      std::array<pixel_t, 16> table;
      pixel_t get(color_t c) const { return table[c]; }
    };
  }
}
"""

SCREEN = r"""
template <typename pixel_t>
class NAME {
public:
  explicit NAME(pixel_t* out) : buffer(out) {}
DRAW
  r8::gfx::ColorTable colorTable;
private:
  pixel_t *buffer;
};
"""

HARNESS = r"""
template <typename P> static void check(std::mt19937& rng) {
  static P a[128 * 128], b[128 * 128];
  OldScreen<P> o(a); NewScreen<P> n(b);
  for (auto& c : o.colorTable.table) c = rng();
  n.colorTable = o.colorTable;
  r8::gfx::palette_t palette; for (auto& c : palette.colors) c = rng();
  static r8::gfx::color_byte_t data[r8::gfx::BYTES_PER_SCREEN];
  for (auto& d : data) d.value = rng();
  std::memset(a, 0x5a, sizeof a); std::memset(b, 0x5a, sizeof b);
  o.draw(data, &palette); n.draw(data, &palette);
  assert(std::memcmp(a, b, sizeof a) == 0);
}
int main() {
  std::mt19937 rng(11);
  for (int round = 0; round < 2000; ++round) { check<uint16_t>(rng); check<uint32_t>(rng); }
  return 0;
}
"""


class Retro8ScreenTest(unittest.TestCase):
    def test_exact_screen_draw(self):
        compiler = shutil.which("clang++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        ((path, old, new),) = PATCHES["retro8"]
        self.assertEqual(path, "src/libretro/libretro.cpp")
        source = PRELUDE + SCREEN.replace("NAME", "OldScreen").replace("DRAW", old)
        source += SCREEN.replace("NAME", "NewScreen").replace("DRAW", new) + HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "screen.cpp"
            binary = Path(directory) / "screen"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c++17", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
