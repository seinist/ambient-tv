"""Run the FCEUmm delay ring's actual NEON source patch against a scalar reference."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

def kernel():
    patch = next(p[2] for p in PATCHES["fceumm"] if "STEREO_PACK_PAIR(cur, dly)" in p[1])
    return r"""
#include <stdint.h>
#include <stddef.h>
#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif
#ifdef MSB_FIRST
#define STEREO_PACK_PAIR(cur, dly) ((int32_t)(((uint32_t)(dly) << 16) | ((uint32_t)(cur) & 0xFFFFu)))
#else
#define STEREO_PACK_PAIR(cur, dly) ((int32_t)(((uint32_t)(cur) << 16) | ((uint32_t)(dly) & 0xFFFFu)))
#endif
void run_delay(int32_t *sound_buffer, uint16_t *ring, size_t i, uint32_t pos, size_t run)
{
    size_t k;
""" + patch + "\n}\n"
CASES = r"""
#include <assert.h>
#include <string.h>
static uint32_t seed=0x94b2cd;
static uint32_t rng(void) {seed=seed*1664525u+1013904223u;return seed;}
static int32_t pack(int32_t cur,uint16_t dly){
#ifdef MSB_FIRST
return (int32_t)(((uint32_t)dly<<16)|((uint32_t)cur&65535));
#else
return (int32_t)(((uint32_t)cur<<16)|dly);
#endif
}
int main(void){
 int32_t a[280],b[280],model[280];uint16_t r[280],s[280],t[280];
 for(size_t n=0;n<=257;n++)for(size_t off=0;off<8;off++)for(uint32_t pos=0;pos<8;pos++){
  for(size_t k=0;k<280;k++){a[k]=(int32_t)rng();r[k]=(uint16_t)rng();}memcpy(b,a,sizeof a);memcpy(model,a,sizeof a);memcpy(s,r,sizeof r);memcpy(t,r,sizeof r);
  for(size_t k=0;k<n;k++){b[off+k]=pack(a[off+k],r[pos+k]);s[pos+k]=(uint16_t)a[off+k];}
  run_delay(a,r,off,pos,n);
  for(size_t k=0;k<280;k++){assert(a[k]==b[k]);assert(r[k]==s[k]);}
  for(size_t k=0;k<n;k+=8){size_t run=n-k<8?n-k:8;uint16_t cur[8],dly[8];for(size_t j=0;j<run;j++){cur[j]=(uint16_t)model[off+k+j];dly[j]=t[pos+k+j];}for(size_t j=0;j<run;j++){t[pos+k+j]=cur[j];model[off+k+j]=pack(cur[j],dly[j]);}}
  for(size_t k=0;k<280;k++){assert(model[k]==b[k]);assert(t[k]==s[k]);}
 }
 return 0;
}
"""
class FceummDelayTest(unittest.TestCase):
    def test_native(self):
        cc=shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        for flags in ([],["-DMSB_FIRST"]):
            with self.subTest(flags=flags), tempfile.TemporaryDirectory() as temp:
                path=Path(temp)/"delay.c"
                path.write_text(kernel()+CASES)
                binary=path.with_suffix("")
                subprocess.run([cc,*flags,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                                "-fsanitize=undefined",str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True)
    def test_arm_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("Clang unavailable")
        for target,pattern in [
            (["--target=aarch64-none-elf"],"ushll"),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],"vmovn.i32")]:
            for endian in ([],["-DMSB_FIRST"]):
                with self.subTest(target=target,endian=endian), tempfile.TemporaryDirectory() as temp:
                    path=Path(temp)/"delay.c"
                    path.write_text(kernel())
                    asm=path.with_suffix(".s")
                    subprocess.run([clang,*target,*endian,"-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                    self.assertIn(pattern,asm.read_text())
if __name__=="__main__":
    unittest.main()
