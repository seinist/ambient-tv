"""FBNeo: palette transfer rows and the DC filter equal the upstream loops bit for bit."""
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
typedef int32_t INT32; typedef uint32_t UINT32; typedef uint16_t UINT16; typedef uint8_t UINT8; typedef int16_t INT16;
static uint32_t seed = 0x13579bdfu;
static uint32_t rnd() { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
static INT32 nTransWidth, nTransHeight, nBurnPitch, nBurnBpp;
"""

TRANSFER = r"""
namespace NS {
HELPER
static void copy(UINT16* pSrc, UINT8* pDest, UINT32* pPalette) {
  switch (nBurnBpp) {
C2C4  }
}
static void partial(UINT16* pSrc, UINT8* pDest, UINT32* pPalette, INT32 nStart, INT32 nEnd) {
  switch (nBurnBpp) {
P2P4  }
}
}
"""

FILTER = r"""
namespace NS {
static INT16* pBurnSoundOut; static INT32 nBurnSoundLen;
static INT16 dac_lastin_r = 0, dac_lastout_r = 0, dac_lastin_l = 0, dac_lastout_l = 0;
BLOCK
}
"""

HARNESS = r"""
int main() {
  for (int round = 0; round < 500; ++round) {
    nTransWidth = 1 + rnd() % 400; nTransHeight = 1 + rnd() % 20;
    nBurnBpp = (rnd() & 1) ? 2 : 4;
    nBurnPitch = nTransWidth * nBurnBpp + (rnd() % 5) * nBurnBpp;
    std::vector<UINT16> src(nTransWidth * nTransHeight);
    std::vector<UINT32> pal(65536);
    for (auto& p : pal) p = rnd();
    for (auto& p : src) p = (UINT16)rnd();
    std::vector<UINT8> a(nBurnPitch * nTransHeight + 8), b;
    for (auto& p : a) p = (UINT8)rnd();
    b = a;
    oldns::copy(src.data(), a.data(), pal.data());
    newns::copy(src.data(), b.data(), pal.data());
    assert(a == b);
    const INT32 start = rnd() % (nTransHeight + 1), end = start + rnd() % (nTransHeight - start + 1);
    oldns::partial(src.data() + start * nTransWidth, a.data() + start * nBurnPitch, pal.data(), start, end);
    newns::partial(src.data() + start * nTransWidth, b.data() + start * nBurnPitch, pal.data(), start, end);
    assert(a == b);
  }
  for (int frame = 0; frame < 2000; ++frame) {
    const INT32 len = rnd() % 900;
    std::vector<INT16> x(len * 2 + 2);
    for (auto& s : x) s = (INT16)((INT32)(rnd() % 30001) - 15000);
    auto y = x;
    fold::pBurnSoundOut = x.data(); fold::nBurnSoundLen = len;
    fnew::pBurnSoundOut = y.data(); fnew::nBurnSoundLen = len;
    fold::BurnSoundDCFilter(); fnew::BurnSoundDCFilter();
    assert(x == y);
    assert(fold::dac_lastin_r == fnew::dac_lastin_r && fold::dac_lastout_r == fnew::dac_lastout_r);
    assert(fold::dac_lastin_l == fnew::dac_lastin_l && fold::dac_lastout_l == fnew::dac_lastout_l);
  }
  return 0;
}
"""


class FbneoTransferTest(unittest.TestCase):
    def test_exact_transfer_and_filter(self):
        compiler = shutil.which("clang++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        (_, anchor, with_helper), c2, c4, p2, p4, (_, dc_old, dc_new) = PATCHES["fbneo"]
        helper = with_helper[:-len(anchor)]
        source = PRELUDE
        source += (TRANSFER.replace("NS", "oldns").replace("HELPER", "")
                   .replace("C2C4", c2[1] + c4[1]).replace("P2P4", p2[1] + p4[1]))
        source += (TRANSFER.replace("NS", "newns").replace("HELPER", helper)
                   .replace("C2C4", c2[2] + c4[2]).replace("P2P4", p2[2] + p4[2]))
        source += FILTER.replace("NS", "fold").replace("BLOCK", dc_old)
        source += FILTER.replace("NS", "fnew").replace("BLOCK", dc_new)
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "fbneo.cpp"
            binary = Path(directory) / "fbneo"
            path.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c++17", *flags, "-fno-strict-aliasing",
                                    str(path), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
