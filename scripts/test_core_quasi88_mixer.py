"""QUASI88: the non-aliasing speaker mix and downmix equal the upstream MAME sound loops bit for bit."""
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
typedef int32_t INT32; typedef int16_t INT16; typedef INT32 stream_sample_t;
static INT32 *leftmix, *rightmix;
static INT16 *finalmix;
static int samples_this_frame;
static uint32_t seed = 0x7F4A7C15u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
struct pos { int x; };
"""

FUNC = r"""
static void NAME(stream_sample_t **bufs, struct pos *speakers, int nspk) {
	int sample;
	for (int spknum = 0; spknum < nspk; spknum++) {
		stream_sample_t *stream_buf = bufs[spknum];
		struct { struct pos *speaker; } spk_storage = { &speakers[spknum] }, *spk = &spk_storage;
		{
@@MIX@@
		}
	}
@@DOWN@@
}
"""

HARNESS = r"""
int main(void) {
  static INT32 la[2000], ra[2000], lb[2000], rb[2000], streams[4][2000];
  static INT16 fa[4000], fb[4000];
  stream_sample_t *bufs[4] = { streams[0], streams[1], streams[2], streams[3] };
  for (int round = 0; round < 5000; ++round) {
    samples_this_frame = rnd() % 2001;
    int nspk = rnd() % 5;
    struct pos speakers[4];
    for (int s = 0; s < 4; ++s) {
      speakers[s].x = (int)(rnd() % 3) - 1;
      for (int i = 0; i < 2000; ++i) streams[s][i] = (INT32)(rnd() % 120001) - 60000;
    }
    for (int i = 0; i < 2000; ++i) { la[i] = lb[i] = (INT32)(rnd() % 4001) - 2000; ra[i] = rb[i] = (INT32)(rnd() % 4001) - 2000; }
    memset(fa, 0x11, sizeof fa); memset(fb, 0x11, sizeof fb);
    leftmix = la; rightmix = ra; finalmix = fa; old_mix(bufs, speakers, nspk);
    leftmix = lb; rightmix = rb; finalmix = fb; new_mix(bufs, speakers, nspk);
    assert(memcmp(la, lb, sizeof la) == 0 && memcmp(ra, rb, sizeof ra) == 0 && memcmp(fa, fb, sizeof fa) == 0);
  }
  return 0;
}
"""


class Quasi88MixerTest(unittest.TestCase):
    def test_exact_mix_and_downmix(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        (p1, mix_old, mix_new), (p2, down_old, down_new) = PATCHES["quasi88"]
        self.assertEqual((p1, p2), ("src/snddrv/src/sound.c", "src/snddrv/src/sound.c"))
        source = PRELUDE
        source += FUNC.replace("NAME", "old_mix").replace("@@MIX@@", mix_old).replace("@@DOWN@@", down_old)
        source += FUNC.replace("NAME", "new_mix").replace("@@MIX@@", mix_new).replace("@@DOWN@@", down_new)
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "mix.c"
            binary = Path(directory) / "mix"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
