"""Geolith: the restrict CD mix and the block copy equal the upstream mixer loops bit for bit."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PRELUDE = r"""
#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
static int16_t *abuf;
static int16_t cddabuf[2048];
static uint32_t seed = 0xB5297A4Du;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

FUNC = r"""
static void NAME_cd(size_t outsamps) {
CD
}
static void NAME_raw(const int16_t *ybuf, size_t in_ym) {
    in_ym <<= 1;
RAW
}
"""

HARNESS = r"""
int main(void) {
  static int16_t a[4096], b[4096], y[4096];
  for (int round = 0; round < 20000; ++round) {
    size_t n = rnd() % 1025;
    for (int i = 0; i < 4096; ++i) { a[i] = b[i] = (int16_t)rnd(); y[i] = (int16_t)rnd(); }
    for (int i = 0; i < 2048; ++i) cddabuf[i] = (int16_t)rnd();
    abuf = a; old_cd(n); abuf = b; new_cd(n);
    assert(memcmp(a, b, sizeof a) == 0);
    abuf = a; old_raw(y, n); abuf = b; new_raw(y, n);
    assert(memcmp(a, b, sizeof a) == 0);
  }
  return 0;
}
"""


class GeolithMixerTest(unittest.TestCase):
    def test_exact_mixer(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        (p0, inc_old, inc_new), (p1, cd_old, cd_new), (p2, raw_old, raw_new) = PATCHES["geolith"]
        self.assertEqual({p0, p1, p2}, {"src/geo_mixer.c"})
        self.assertIn("#include <string.h>", inc_new)
        strip = lambda block: block.replace("        geo_cd_read_cdda(cddabuf, outsamps);\n", "", 1)
        source = PRELUDE
        source += FUNC.replace("NAME", "old").replace("CD", strip(cd_old)).replace("RAW", raw_old)
        source += FUNC.replace("NAME", "new").replace("CD", strip(cd_new)).replace("RAW", raw_new)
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
