"""WASM-4: the local-palette compositor equals the upstream 2bpp expansion at 16 and 32 bpp."""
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
static uint32_t captured[160 * 160];
static size_t captured_bytes;
static void video_cb(const void *data, unsigned w, unsigned h, size_t pitch) { captured_bytes = pitch * h; memcpy(captured, data, captured_bytes); }
static uint32_t seed = 0xC2B2AE35u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

FUNCS = r"""
static void NAME_32(const uint32_t *palette, const uint8_t *framebuffer) { static uint32_t dest[160*160]; do_composite(uint32_t, palette); }
static void NAME_16(const uint32_t *palette, const uint8_t *framebuffer) {
    static uint32_t dest[160*160]; uint16_t transform_palette[4];
    for (int i = 0; i < 4; i++) { uint32_t c = palette[i]; transform_palette[i] = ((c >> 3) & 0x001f) | ((c >> 5) & 0x07e0) | ((c >> 8) & 0xf800); }
    do_composite(uint16_t, transform_palette);
}
#undef do_composite
"""

HARNESS = r"""
int main(void) {
  static uint8_t fb[160 * 160 / 4]; static uint32_t expected[160 * 160];
  for (int round = 0; round < 3000; ++round) {
    uint32_t palette[4]; for (int i = 0; i < 4; ++i) palette[i] = rnd();
    for (int i = 0; i < 160 * 160 / 4; ++i) fb[i] = rnd();
    if (round & 1) { old_32(palette, fb); memcpy(expected, captured, captured_bytes); new_32(palette, fb); }
    else { old_16(palette, fb); memcpy(expected, captured, captured_bytes); new_16(palette, fb); }
    assert(memcmp(expected, captured, captured_bytes) == 0);
  }
  return 0;
}
"""


class Wasm4CompositeTest(unittest.TestCase):
    def test_exact_composite(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        ((path, old, new),) = PATCHES["wasm4"]
        self.assertEqual(path, "runtimes/native/src/backend/main_libretro.c")
        source = PRELUDE + old + FUNCS.replace("NAME", "old") + new + FUNCS.replace("NAME", "new") + HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "composite.c"
            binary = Path(directory) / "composite"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
