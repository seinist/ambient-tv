"""PX68k: the in-range fast path of the output limiter equals the upstream soft limiter bit for bit."""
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
static int16_t audio_soft_limit(int32_t sample)
{
   const int64_t threshold = 30000;
   const int64_t knee = 2767;
   int64_t magnitude = (sample < 0) ? -(int64_t)sample : (int64_t)sample;
   int sign = (sample < 0) ? -1 : 1;
   if (magnitude > threshold)
   {
      int64_t excess = magnitude - threshold;
      magnitude = threshold + (excess * knee) / (knee + excess);
   }
   if (magnitude > 32767) magnitude = 32767;
   return (int16_t)(sign * magnitude);
}
static int32_t mixbuffer[4096];
static uint32_t seed = 0x51ED270Bu;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

FUNC = r"""
static void NAME(int16_t *out, int n) {
   int i;
BLOCK
}
"""

HARNESS = r"""
int main(void) {
  static int16_t a[4096], b[4096];
  const int32_t edges[] = { 0, 1, -1, 29999, 30000, 30001, -29999, -30000, -30001, 32767, -32768,
                            INT32_MAX, INT32_MIN, INT32_MIN + 1 };
  for (int round = 0; round < 20000; ++round) {
    int n = rnd() % 2049, mode = round % 4;
    for (int i = 0; i < n * 2; ++i) {
      int32_t v = mode == 0 ? (int32_t)(rnd() % 60001) - 30000 : mode == 1 ? (int32_t)rnd()
                : mode == 2 ? edges[rnd() % 14] : (int32_t)(rnd() % 80001) - 40000;
      mixbuffer[i] = v;
    }
    memset(a, 0x5a, sizeof a); memset(b, 0x5a, sizeof b);
    old_limit(a, n); new_limit(b, n);
    assert(memcmp(a, b, sizeof a) == 0);
  }
  return 0;
}
"""


class Px68kLimiterTest(unittest.TestCase):
    def test_exact_limiter(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        ((path, old, new),) = PATCHES["px68k"]
        self.assertEqual(path, "libretro/dswin.c")
        source = PRELUDE + FUNC.replace("NAME", "old_limit").replace("BLOCK", old)
        source += FUNC.replace("NAME", "new_limit").replace("BLOCK", new) + HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "limit.c"
            binary = Path(directory) / "limit"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
