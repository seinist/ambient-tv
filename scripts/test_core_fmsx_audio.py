"""fMSX: the register-resident noise/waveform generators and the stereo writer match upstream bit for bit."""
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
#define SND_CHANNELS 4
static struct { int Type, Freq, Volume, Length, Rate, Pos, Count; const signed char *Data; } WaveCH[SND_CHANNELS];
static int NoiseGen, NoiseOut, NoiseXor;
static uint32_t seed = 0x2545F491u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

RENDER = r"""
static void NAME(int *Wave, unsigned int Samples, int J, int K, int V, int L1, int L2, int A1, int noise) {
  unsigned int I;
  if (noise) {
NOISE
  } else {
WAVE
#endif
    WaveCH[J].Pos = L1; WaveCH[J].Count = L2;
  }
}
"""

WRITER = r"""
#define AUDIO_BUFFER_SIZE 1024
static int16_t captured[AUDIO_BUFFER_SIZE * 2];
static unsigned int audio_batch_cb(const int16_t *data, unsigned int frames) { memcpy(captured, data, frames * 4); return frames; }
static unsigned int NAME(int16_t *Data, unsigned int Length) {
   static uint16_t audio_buf[AUDIO_BUFFER_SIZE * 2];
   unsigned int i;
   if (Length > AUDIO_BUFFER_SIZE) Length = AUDIO_BUFFER_SIZE;
BODY
   return audio_batch_cb((const int16_t*)audio_buf, Length);
}
"""

HARNESS = r"""
static signed char table[97];
int main(void) {
  for (int i = 0; i < 97; ++i) table[i] = (signed char)rnd();
  for (int round = 0; round < 3000; ++round) {
    int wa[256], wb[256];
    for (int i = 0; i < 256; ++i) wa[i] = wb[i] = (int)(rnd() % 20001) - 10000;
    unsigned int n = rnd() % 257;
    int noise = round & 1, V = rnd() % 256, J = rnd() % SND_CHANNELS;
    int K = noise ? (int)(rnd() % 0x10001) : (int)(0x8000 + rnd() % 0x80000);
    WaveCH[J].Data = table; WaveCH[J].Length = 1 + rnd() % 97;
    int L1 = noise ? (int)(rnd() & 0xFFFF) : (int)(rnd() % WaveCH[J].Length), L2 = (int)(rnd() % 0x40000);
    int A1 = table[L1 % 97] * V;
    NoiseOut = 8 + rnd() % 9; NoiseXor = rnd() % NoiseOut; int gen = (int)(rnd() & ((2 << NoiseOut) - 1));
    NoiseGen = gen; WaveCH[J].Count = 0; WaveCH[J].Pos = 0;
    old_render(wa, n, J, K, V, L1, L2, A1, noise);
    int genA = NoiseGen, countA = WaveCH[J].Count, posA = WaveCH[J].Pos;
    NoiseGen = gen; WaveCH[J].Count = 0; WaveCH[J].Pos = 0;
    new_render(wb, n, J, K, V, L1, L2, A1, noise);
    assert(memcmp(wa, wb, sizeof wa) == 0);
    assert(genA == NoiseGen && countA == WaveCH[J].Count && posA == WaveCH[J].Pos);
    int16_t mono[1100], outA[2200];
    for (int i = 0; i < 1100; ++i) mono[i] = (int16_t)rnd();
    unsigned int len = rnd() % 1100;
    unsigned int ra = old_write(mono, len); memcpy(outA, captured, sizeof captured);
    unsigned int rb = new_write(mono, len);
    assert(ra == rb && memcmp(outA, captured, ra * 4) == 0);
  }
  return 0;
}
"""


def render(name, wave, noise):
    return RENDER.replace("NAME", name).replace("NOISE", noise).replace("WAVE", wave)


class FmsxAudioTest(unittest.TestCase):
    def test_exact_generators_and_writer(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        (wave_path, wave_old, wave_new), (noise_path, noise_old, noise_new), (lr_path, lr_old, lr_new) = PATCHES["fmsx"]
        self.assertEqual((wave_path, noise_path, lr_path), ("EMULib/Sound.c", "EMULib/Sound.c", "libretro.c"))
        prefix = "          A1 = WaveCH[J].Data[L1]*V;\n#if !defined(WAVE_INTERPOLATION)\n"
        self.assertTrue(wave_old.startswith(prefix) and wave_new.startswith(prefix))
        cut = lambda block: block[len(prefix):].removesuffix("#else")
        strip_count = lambda block: block.replace("          L1=WaveCH[J].Count;\n", "", 1).replace(
            "          WaveCH[J].Count=L1;\n", "", 1)
        source = PRELUDE
        source += render("old_render", "#if 1\n" + cut(wave_old), strip_count(noise_old) + "    NoiseGen = NoiseGen;\n")
        source += render("new_render", "#if 1\n" + cut(wave_new), strip_count(noise_new))
        source += WRITER.replace("NAME", "old_write").replace("BODY", lr_old).replace(
            "static uint16_t audio_buf", "static uint16_t audio_buf", 1)
        source += WRITER.replace("NAME", "new_write").replace("BODY", lr_new).replace(
            "static int16_t captured", "static int16_t captured_unused", 1).replace(
            "static unsigned int audio_batch_cb", "static unsigned int audio_batch_cb_unused", 1)
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "fmsx.c"
            binary = Path(directory) / "fmsx"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
