"""Run the exact Beetle Lynx Mikie line replacement against pinned upstream."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import LYNX_LINE_OLD, LYNX_LINE_NEW, patched_sources

HEADERS = r"""
#include <stdint.h>
#include <string.h>
#include <assert.h>
#include <stdio.h>
typedef uint8_t uint8;
typedef uint16_t uint16;
typedef uint32_t uint32;
typedef int32_t int32;
#define SCREEN_WIDTH 160
struct TPALETTE { uint32 Index; };
struct Surface { uint16 *pixels; uint32 pitch; };
struct CMikie {
   Surface *mpDisplayCurrent;
   uint32 mpDisplayCurrentLine, mDISPCTL_Flip, mLynxAddr;
   uint8 *mpRamPointer;
   TPALETTE mPalette[16];
   uint32 mColourMap[4096];
   void CopyLineSurface(int32 bpp);
   void OriginalLine(int32 bpp);
};
"""
HARNESS = r"""
static uint8 ram[65536];
static uint32 seed=0x9e3779b9u;
static uint32 rnd() {
   seed ^= seed<<13; seed ^= seed>>17; seed ^= seed<<5; return seed;
}
static CMikie a,b;
template<typename Pixel> void run(int32 bpp) {
   enum { PITCH=173 };
   Pixel x[PITCH*3], y[PITCH*3];
   Surface sa={(uint16*)x,PITCH}, sb={(uint16*)y,PITCH};
   a.mpDisplayCurrent=&sa; b.mpDisplayCurrent=&sb;
   for (unsigned i=0;i<65536;++i) {
      for (unsigned j=0;j<16;++j)
         a.mPalette[j].Index=b.mPalette[j].Index=rnd()&4095;
      for (unsigned flip=0;flip<2;++flip) {
         memset(x,0xa5,sizeof x); memset(y,0xa5,sizeof y);
         a.mpDisplayCurrentLine=b.mpDisplayCurrentLine=i%3;
         a.mDISPCTL_Flip=b.mDISPCTL_Flip=flip;
         a.mLynxAddr=b.mLynxAddr=i|((i&1)?0xffff0000u:0);
         a.OriginalLine(bpp); b.CopyLineSurface(bpp);
         assert(a.mLynxAddr==b.mLynxAddr);
         assert(!memcmp(x,y,sizeof x));
      }
   }
   for (unsigned line=103;line<106;++line) {
      a.mpDisplayCurrentLine=b.mpDisplayCurrentLine=line;
      a.OriginalLine(bpp); b.CopyLineSurface(bpp);
      assert(a.mLynxAddr==b.mLynxAddr && !memcmp(x,y,sizeof x));
   }
   a.mpDisplayCurrentLine=b.mpDisplayCurrentLine=0;
   a.OriginalLine(8); b.CopyLineSurface(8);
   assert(a.mLynxAddr==b.mLynxAddr && !memcmp(x,y,sizeof x));
   // High bits of malformed palette state cannot index outside the table.
   for (unsigned j=0;j<16;++j) b.mPalette[j].Index=a.mPalette[j].Index|0xfffff000u;
   a.OriginalLine(bpp); b.CopyLineSurface(bpp);
   assert(a.mLynxAddr==b.mLynxAddr && !memcmp(x,y,sizeof x));
}
int main() {
   for (unsigned i=0;i<65536;++i) ram[i]=rnd();
   for (unsigned i=0;i<4096;++i) a.mColourMap[i]=b.mColourMap[i]=rnd();
   a.mpRamPointer=b.mpRamPointer=ram;
   run<uint16>(16); run<uint32>(32);
   puts("262144 exact lines plus pitch/unsupported mode/palette guards");
}
"""


class LynxMikieTest(unittest.TestCase):
    def test_native_scanline(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        original = LYNX_LINE_OLD.replace("CMikie::CopyLineSurface(", "CMikie::OriginalLine(", 1)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "mikie.cpp"
            exe = path.with_suffix("")
            path.write_text(HEADERS + original + LYNX_LINE_NEW + HARNESS)
            subprocess.run([compiler, "-std=c++11", "-O2", "-fsanitize=undefined",
                            "-fno-sanitize-recover=all", str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)

    def test_link_evidence(self):
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            for profile in ("optimized", "optimized-a57"):
                self.assertIn("mednafen/lynx/mikie.cpp",
                              patched_sources("mednafen_lynx", abi, profile))
            self.assertNotIn("mednafen/lynx/mikie.cpp",
                             patched_sources("mednafen_lynx", abi, "baseline"))


if __name__ == "__main__":
    unittest.main()
