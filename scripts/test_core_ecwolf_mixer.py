"""ECWolf: the counter-driven fractional upsampler equals the upstream mixer bit for bit."""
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
#define FRACBITS 16
typedef int32_t fixed;
static uint32_t seed = 0x9E3779B9u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
static inline void mix_acc(int16_t *dst, int value)
{
	int sum = (int)*dst + value;
	if (sum > 32767)
		sum = 32767;
	else if (sum < -32768)
		sum = -32768;
	*dst = (int16_t)sum;
}
"""

FUNC = r"""
template <typename T, int bias>
static void
NAME(int16_t *result, int output_rate, const T *input, int input_rate, int num_samples, fixed leftmul, fixed rightmul)
{
	const int shift = FRACBITS - (16 - (int)sizeof(T) * 8);
BODY}
"""

HARNESS = r"""
template <typename T, int bias>
static void check(void) {
  static int16_t a[2 * 4096 + 64], b[2 * 4096 + 64];
  static T in[1024];
  static const int rates[] = {7042, 7000, 11025, 22050, 8000, 6896, 44099, 1};
  for (int round = 0; round < 4000; ++round) {
    int out_rate = 44100;
    int in_rate = rates[rnd() % 8];
    int n = (int)(rnd() % (int)(((long long)630 * in_rate) / out_rate + 2));
    if (n > 1024) n = 1024;
    for (int i = 0; i < 1024; ++i) in[i] = (T)rnd();
    for (size_t i = 0; i < sizeof a / sizeof a[0]; ++i) a[i] = b[i] = (int16_t)rnd();
    fixed lm = (fixed)(rnd() % 0x20000) - (round & 1 ? 0 : 0x8000), rm = (fixed)(rnd() % 0x20000);
    up_old<T, bias>(a, out_rate, in, in_rate, n, lm, rm);
    up_new<T, bias>(b, out_rate, in, in_rate, n, lm, rm);
    assert(memcmp(a, b, sizeof a) == 0);
  }
}
int main(void) {
  check<uint8_t, 0x80>();
  check<int8_t, 0>();
  check<int16_t, 0>();
  return 0;
}
"""


def body(block):
    # The upstream file uses CRLF line endings; the compiled fixture is LF.
    return block.replace("\r\n", "\n")


class EcwolfMixerTest(unittest.TestCase):
    def test_exact_fractional_upscale(self):
        compiler = shutil.which("clang++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        ((path, old, new),) = PATCHES["ecwolf"]
        self.assertEqual(path, "src/libretro/id_sd.cpp")
        source = PRELUDE
        source += FUNC.replace("NAME", "up_old").replace("BODY", body(old))
        source += FUNC.replace("NAME", "up_new").replace("BODY", body(new))
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "mix.cpp"
            binary = Path(directory) / "mix"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu++11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
