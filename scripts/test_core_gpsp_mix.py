"""Run gpSP RGB565/LUT hotpaths from actual pin-checked recipes."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

HEADER = r"""
#include <stdint.h>
#include <stddef.h>
#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif
"""
def kernels():
    mix = next(p[2] for p in PATCHES["gpsp"] if "Mix colours:" in p[1])
    cc = next(p[2] for p in PATCHES["gpsp"] if "Convert colour to RGB555" in p[1])
    return HEADER + """
void mix(const uint16_t *src_curr, const uint16_t *src_prev, uint16_t *dst, const uint16_t *gba_cc_lut, size_t npx)
{
   size_t i;
""" + cc + """
}
void raw_mix(const uint16_t *src_curr, const uint16_t *src_prev, uint16_t *dst, size_t npx)
{
   size_t i;
""" + mix + """
       */
      dst[i] = (rgb_curr + rgb_prev + ((rgb_curr ^ rgb_prev) & 0x821)) >> 1;
   }
}
"""
CASES = r"""
#include <assert.h>
#include <string.h>
static uint32_t seed=0x94b2cd;
static uint32_t rng(void) {seed=seed*1664525u+1013904223u;return seed;}
int main(void) {
 uint16_t a[263],b[263],d[265],lut[32768];
 for(unsigned k=0;k<32768;k++)lut[k]=(uint16_t)rng();
 for(unsigned pass=0;pass<16;pass++) for(size_t n=0;n<=263;n++) {
  for(size_t k=0;k<263;k++){a[k]=(uint16_t)(rng()>>16);b[k]=(uint16_t)(rng()>>16);}
  memset(d,0x55,sizeof d);mix(a,b,d+1,lut,n);
  assert(d[0]==0x5555);
  for(size_t k=0;k<n;k++){uint16_t v=(a[k]+b[k]+((a[k]^b[k])&0x821))>>1;assert(d[k+1]==lut[((v&0xffc0)>>1)|(v&31)]);}
  for(size_t k=n+1;k<265;k++)assert(d[k]==0x5555);
  memset(d,0x55,sizeof d);raw_mix(a,b,d+1,n);
  assert(d[0]==0x5555);
  for(size_t k=0;k<n;k++)assert(d[k+1]==((a[k]+b[k]+((a[k]^b[k])&0x821))>>1));
  for(size_t k=n+1;k<265;k++)assert(d[k]==0x5555);
 }
 for(unsigned a=0;a<65536;a++) for(unsigned j=0;j<8;j++) {
  uint16_t b=(uint16_t)(rng()>>16);unsigned c=(a^b)&0x821;
  assert(((a+b+c)>>1)==((a+b)>>1)+((c+1)>>1));
 }
 return 0;
}
"""
class GpspMixTest(unittest.TestCase):
    def test_native_differential(self):
        cc = shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"mix.c"
            path.write_text(kernels()+CASES)
            binary=path.with_suffix("")
            subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined",str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)
    def test_neon_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("Clang unavailable")
        for flags, patterns in [
            (["--target=aarch64-none-elf"],("uhadd","ursra")),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],("vhadd.u16","vrsra.u16"))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path=Path(temp)/"mix.c"
                path.write_text(kernels())
                asm=path.with_suffix(".s")
                subprocess.run([clang,*flags,"-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertIn(pattern,asm.read_text())
if __name__=="__main__":
    unittest.main()
