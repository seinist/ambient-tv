"""Pinned Snes9x2010 pseudo-hires blur, in-place without a scratch row."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

HEADER = r"""
#include <stdint.h>
#include <stddef.h>
#if defined(__SSE2__) && !defined(AMBIENT_FORCE_SCALAR)
#include <emmintrin.h>
#define HIRES_BLEND_SSE2 1
#elif defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#define HIRES_BLEND_NEON 1
#endif
static uint16_t hires_blend_pix(uint16_t a, uint16_t b) {
 return (uint16_t)(((a & 0xF7DEu) >> 1) + ((b & 0xF7DEu) >> 1) + (a & b & 0x0821u));
}
"""
CASES = r"""
#include <assert.h>
#include <string.h>
#include <stdio.h>
static uint32_t state=42;
static uint32_t rng(void){return state=state*1664525u+1013904223u;}
int main(void){
 uint16_t data[4*530+2],expected[4*530+2];
 unsigned long long assertions=0;
 for(int pass=0;pass<4;pass++)for(int width=0;width<=512;width++)for(int pad=0;pad<4;pad++){
  int pitch=width+pad*3+1;
  for(size_t j=0;j<sizeof data/sizeof *data;j++)data[j]=(uint16_t)(rng()>>16);
  memcpy(expected,data,sizeof data);
  for(int y=0;y<4;y++)for(int x=width-1;x>0;x--){size_t i=1+y*pitch+x;expected[i]=(uint16_t)((expected[i]+expected[i-1]-((expected[i]^expected[i-1])&0x821u))>>1);}
  hires_blend_frame(data+1,width,4,pitch);
  for(size_t j=0;j<sizeof data/sizeof *data;j++){assert(data[j]==expected[j]);assertions++;}
 }
 memcpy(expected,data,sizeof data);hires_blend_frame(data,513,4,530);hires_blend_frame(data,512,4,511);hires_blend_frame(data,-1,4,530);assert(!memcmp(data,expected,sizeof data));
 printf("%llu comparisons passed\n",assertions);
 return 0;
}
"""

def kernel():
    return HEADER + next(p[2] for p in PATCHES["snes9x2010"] if p[1].startswith("/* scratch must hold"))

class Snes2010BlurTest(unittest.TestCase):
    def test_native(self):
        cc=shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        for flags in ([],["-DAMBIENT_FORCE_SCALAR"]):
            with self.subTest(flags=flags), tempfile.TemporaryDirectory() as temp:
                path=Path(temp)/"blur.c"
                path.write_text(kernel()+CASES)
                binary=path.with_suffix("")
                subprocess.run([cc,*flags,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                                "-fsanitize=undefined",str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True)

    def test_arm_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("Clang unavailable")
        for flags, patterns in [
            (["--target=aarch64-none-elf"],("eor","ushr")),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],("veor","vshr.u16"))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path=Path(temp)/"blur.c"
                path.write_text(kernel()+"\nvoid run(uint16_t *p,int w,int h,int pitch){hires_blend_frame(p,w,h,pitch);}\n")
                asm=path.with_suffix(".s")
                subprocess.run([clang,*flags,"-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertIn(pattern,asm.read_text())
if __name__=="__main__":
    unittest.main()
