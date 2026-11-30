"""Vectrex cartridge lifecycle, exact copy/zero-fill and bank-state reset."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

HEADER = r"""#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#define BS_0 0
static unsigned char cart[65536];
static unsigned newbankswitchOffset, bankswitchOffset, bankswitchstate;
static char big;
"""
CASES = r"""static unsigned char source[65537];
static uint32_t rng = 42;
static unsigned char next_byte(void) { rng = rng * 1664525u + 1013904223u; return (unsigned char)(rng >> 24); }
int main(void)
{
   const size_t sizes[] = {1, 2, 255, 256, 8192, 32767, 32768, 32769, 65535, 65536};
   size_t checks = 0;
   for (unsigned round = 0; round < 64; ++round) {
      for (size_t i = 0; i < sizeof(source); ++i) source[i] = next_byte();
      source[32768] = (unsigned char)(round & 1 ? 0 : 255);
      for (size_t n = 0; n < sizeof(sizes) / sizeof(sizes[0]); ++n) {
         size_t size = sizes[(n + round) % (sizeof(sizes) / sizeof(sizes[0]))];
         memset(cart, 0xa5, sizeof(cart));
         big = 1; bankswitchOffset = newbankswitchOffset = 32768; bankswitchstate = 5;
         assert(vecx_load_cart(source, size));
         assert(big == (size > 32768 && source[32768] != 0));
         assert(!bankswitchOffset && !newbankswitchOffset && bankswitchstate == BS_0);
         for (size_t i = 0; i < sizeof(cart); ++i) {
            assert(cart[i] == (i < size ? source[i] : 0)); ++checks;
         }
         bankswitchOffset = newbankswitchOffset = 32768; bankswitchstate = 3;
         assert(!vecx_load_cart(NULL, size)); assert(!vecx_load_cart(source, 0));
         assert(!vecx_load_cart(source, sizeof(source)));
         assert(bankswitchOffset == 32768 && newbankswitchOffset == 32768 && bankswitchstate == 3);
         assert(big == (size > 32768 && source[32768] != 0));
         for (size_t i = 0; i < sizeof(cart); ++i) {
            assert(cart[i] == (i < size ? source[i] : 0)); ++checks;
         }
         vecx_clear_cart();
         assert(!big && !bankswitchOffset && !newbankswitchOffset && bankswitchstate == BS_0);
         for (size_t i = 0; i < sizeof(cart); ++i) { assert(cart[i] == 0); ++checks; }
      }
   }
   /* Overlapping sources must be copied before clearing the old tail. */
   memcpy(cart, source, sizeof(cart));
   assert(vecx_load_cart(cart + 1, sizeof(cart) - 1));
   assert(!memcmp(cart, source + 1, sizeof(cart) - 1)); assert(cart[sizeof(cart)-1] == 0);
   printf("%zu byte comparisons passed\n", checks);
   return 0;
}
"""


class VecxCartTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        helper = next(new for path, old, new in PATCHES["vecx"]
                      if path == "vecx.c" and old.startswith("void set_cart("))
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "cart.c"
            path.write_text(HEADER + helper + "\n" + CASES)
            binary = path.with_suffix("")
            subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                            "-no-pie", str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=120)

    def test_compatibility_routing(self):
        selected = [(path, old, new) for path, old, new in PATCHES["vecx"]
                    if remaining_compatibility_patch("vecx", path, old) and (
                        path == "vecx.h" or (path == "vecx.c" and old.startswith("void set_cart(")) or old.startswith((
                            "static unsigned char cart[65536];",
                            "   if (!info)\n      return false;\n\n   /* Frontends",
                            "   /* just memcpy buffer, ROMs are so tiny")))]
        self.assertEqual(len(selected), 6)
        self.assertEqual({path for path, _, _ in selected}, {"vecx.c", "vecx.h", "libretro.c"})
        self.assertTrue(any("vecx_load_cart(info->data, info->size)" in new for _, _, new in selected))
        self.assertTrue(any("vecx_clear_cart();" in new for _, _, new in selected))


if __name__ == "__main__":
    unittest.main()
