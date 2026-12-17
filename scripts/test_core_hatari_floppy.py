"""Hatari: the counted floppy-sound mix equals the upstream position-driven loop bit for bit."""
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
static int16_t *sample;
static int sample_frames;
static int play_pos[2];
static int volume;
static uint32_t seed = 0xABCDEF01u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

FUNC = r"""
static void NAME(int16_t *buf, int frames) {
	int d, i;
BLOCK
}
"""

HARNESS = r"""
int main(void) {
  static int16_t pcm[2 * 5000], a[2 * 3000], b[2 * 3000];
  sample = pcm;
  for (int round = 0; round < 20000; ++round) {
    for (int i = 0; i < 2 * 5000; ++i) pcm[i] = (int16_t)rnd();
    for (int i = 0; i < 2 * 3000; ++i) a[i] = b[i] = (int16_t)rnd();
    sample_frames = rnd() % 5001; volume = rnd() % 257;
    int frames = (int)(rnd() % 3001) - (round % 17 == 0 ? 5 : 0);
    int p0 = (int)(rnd() % 5600) - 300, p1 = (int)(rnd() % 5600) - 300;
    if (p0 < -1) p0 = -1; if (p1 < -1) p1 = -1;
    play_pos[0] = p0; play_pos[1] = p1; old_mix(a, frames);
    int ra = play_pos[0], rb = play_pos[1];
    play_pos[0] = p0; play_pos[1] = p1; new_mix(b, frames);
    assert(ra == play_pos[0] && rb == play_pos[1]);
    assert(memcmp(a, b, sizeof a) == 0);
  }
  return 0;
}
"""


class HatariFloppyTest(unittest.TestCase):
    def test_exact_floppy_mix(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        ((path, old, new),) = PATCHES["hatari"]
        self.assertEqual(path, "src/retro/floppy_sound.c")
        source = PRELUDE + FUNC.replace("NAME", "old_mix").replace("BLOCK", old)
        source += FUNC.replace("NAME", "new_mix").replace("BLOCK", new) + HARNESS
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
