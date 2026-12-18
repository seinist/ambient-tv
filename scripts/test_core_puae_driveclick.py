"""PUAE: the stereo drive-click mix equals the upstream per-sample loop bit for bit."""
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
typedef int16_t uae_s16; typedef int32_t uae_s32;
static uae_s16 *clickbuffer;
static inline uae_s16 limit (uae_s32 v) { if (v < -32768) v = -32768; if (v > 32767) v = 32767; return v; }
static uint32_t seed = 0x1234567u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

FUNC = r"""
static void NAME(uae_s16 *sndbuffer, int size, int channelmask) {
	switch (2) {
BLOCK
	}
}
"""

HARNESS = r"""
int main(void) {
	static uae_s16 clicks[4096], a[8192], b[8192];
	clickbuffer = clicks;
	for (int round = 0; round < 2000; ++round) {
		for (int i = 0; i < 4096; ++i) clicks[i] = (uae_s16)rnd();
		for (int i = 0; i < 8192; ++i) a[i] = b[i] = (uae_s16)rnd();
		int size = rnd() % 8193, mask = rnd() & 3;
		old_mix(a, size, mask);
		new_mix(b, size, mask);
		assert(memcmp(a, b, sizeof a) == 0);
	}
	return 0;
}
"""


class PuaeDriveClickTest(unittest.TestCase):
    def test_exact_stereo_mix(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        ((path, old, new),) = PATCHES["puae"]
        self.assertEqual(path, "sources/src/driveclick.c")
        source = PRELUDE
        source += FUNC.replace("NAME", "old_mix").replace("BLOCK", old)
        source += FUNC.replace("NAME", "new_mix").replace("BLOCK", new)
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "mix.c"
            binary = Path(directory) / "mix"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c11", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
