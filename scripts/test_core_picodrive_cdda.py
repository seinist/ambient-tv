"""Run PicoDrive CDDA mixers from the pinned production patches."""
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
typedef int16_t s16;
typedef int32_t s32;
"""
CASES = r"""
#include <assert.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
static uint32_t seed=42;
static uint32_t rng(void){return seed=1664525u*seed+1013904223u;}
int main(void){
 size_t checks=0;
 for(int stride=1;stride<=4;stride*=2)for(int n=0;n<=257;n++)for(int pad=0;pad<4;pad++){
  int outputs=stride==1?n:(n&~1), need=stride==1?n:(outputs?(outputs/2-1)*stride*2+2:0);
  s16 *buf=malloc((need+pad+1)*sizeof(*buf));assert(buf);s16 *src=buf+pad;
  s32 dst[262],ref[262];for(int i=0;i<need;i++)src[i]=(s16)(rng()>>16);
  for(int i=0;i<262;i++)dst[i]=ref[i]=(s32)(rng()%200000)-100000;
  for(int i=0;i<outputs;i++){int j=stride==1?i:(i/2)*stride*2+(i&1);ref[i+1]+=(src[j]*5)>>3;}
  if(stride==1)mix_16h_to_32(dst+1,src,n);else if(stride==2)mix_16h_to_32_s1(dst+1,src,n);else mix_16h_to_32_s2(dst+1,src,n);
  for(int i=0;i<262;i++){assert(dst[i]==ref[i]);checks++;}free(buf);
 }
 int factors[]={0x8000,0x10000,0x18000,0x20000,0x40000};
 for(size_t f=0;f<sizeof(factors)/sizeof(*factors);f++)for(int n=0;n<=257;n++){
  int factor=factors[f],need=n?2*(((n-1)*factor)>>16)+2:0;
  s16 *src=malloc((need+1)*sizeof(*src));assert(src);s32 dst[262],ref[262];
  for(int i=0;i<need;i++)src[i]=(s16)(rng()>>16);
  for(int i=0;i<262;i++)dst[i]=ref[i]=(s32)(rng()%200000)-100000;
  for(int i=0;i<n;i++){int pos=2*((i*factor)>>16);ref[i+1]+=((src[pos]*5)>>4)+((src[pos+1]*5)>>4);}
  mix_16h_to_32_resample_mono(dst+1,src,n,factor);
  for(int i=0;i<262;i++){assert(dst[i]==ref[i]);checks++;}free(src);
 }
 printf("%zu checks passed\n",checks);return 0;
}
"""
def kernel():
    patches = PATCHES["picodrive"]
    return HEADER + next(p[2] for p in patches if p[1].startswith("void mix_16h_to_32(")) + next(p[2] for p in patches if p[1].startswith("void mix_16h_to_32_resample_mono("))

class PicoDriveCddaTest(unittest.TestCase):
    def test_native(self):
        cc=shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"cdda.c"
            path.write_text(kernel()+CASES)
            binary=path.with_suffix("")
            subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined,address","-no-pie",str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)

    def test_arm_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("Clang unavailable")
        for flags, patterns in [
            (["--target=aarch64-none-elf"],("ld4","smull","ld2")),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],("vld4.16","vmull.s16","vld2.16"))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path=Path(temp)/"cdda.c"
                path.write_text(kernel())
                asm=path.with_suffix(".s")
                subprocess.run([clang,*flags,"-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertIn(pattern,asm.read_text())
if __name__=="__main__":
    unittest.main()
