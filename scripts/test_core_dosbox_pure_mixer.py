"""DOSBox Pure: the run-based mixer drain equals the upstream per-sample ring loop bit for bit."""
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
#include <vector>
typedef int16_t Bit16s; typedef int32_t Bit32s; typedef uintptr_t Bitu; typedef intptr_t Bits;
#define MIXER_VOLSHIFT 13
#define MIXER_BUFSIZE (16*1024)
#define MIXER_BUFMASK (MIXER_BUFSIZE-1)
#define MAX_AUDIO ((1<<(16-1))-1)
#define MIN_AUDIO -(1<<(16-1))
static inline Bit16s MIXER_CLIP(Bits SAMP) {
  if (SAMP < MAX_AUDIO) { if (SAMP > MIN_AUDIO) return SAMP; else return MIN_AUDIO; } else return MAX_AUDIO;
}
static uint32_t seed = 0x0badf00du;
static uint32_t rnd() { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
struct Mixer { Bit32s work[MIXER_BUFSIZE][2]; };
"""

FUNC = r"""
static void NAME(Mixer& mixer, Bit16s* output, Bitu pos, Bitu reduce) {
  Bits sample; (void)sample;
  if (false) {
BLOCK
}
"""

HARNESS = r"""
int main() {
  static Mixer a, b;
  for (int round = 0; round < 400; ++round) {
    for (int i = 0; i < MIXER_BUFSIZE; ++i)
      for (int c = 0; c < 2; ++c) a.work[i][c] = (Bit32s)(rnd() >> (rnd() % 8)) * ((rnd() & 1) ? 1 : -1);
    std::memcpy(&b, &a, sizeof a);
    const Bitu pos = rnd() % (2 * MIXER_BUFSIZE), reduce = rnd() % (MIXER_BUFSIZE + 1);
    std::vector<Bit16s> oa(2 * reduce + 4, 0x55), ob(oa);
    old_drain(a, oa.data(), pos, reduce);
    new_drain(b, ob.data(), pos, reduce);
    assert(oa == ob);
    assert(std::memcmp(&a, &b, sizeof a) == 0);
  }
  return 0;
}
"""


class DosboxPureMixerTest(unittest.TestCase):
    def test_exact_drain(self):
        compiler = shutil.which("clang++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        ((path, old, new),) = PATCHES["dosbox_pure"]
        self.assertEqual(path, "src/hardware/mixer.cpp")
        source = PRELUDE
        source += FUNC.replace("NAME", "old_drain").replace("BLOCK", old)
        source += FUNC.replace("NAME", "new_drain").replace("BLOCK", new)
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "mixer.cpp"
            binary = Path(directory) / "mixer"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c++17", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
