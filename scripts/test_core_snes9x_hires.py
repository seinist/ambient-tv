"""Run Snes9x in-place HiRes Blur/Merge against scalar pixel references."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

def kernels():
    blur = next(p[2] for p in PATCHES["snes9x"] if "l = 0;" in p[1])
    merge = next(p[2] for p in PATCHES["snes9x"] if "uint16 l, r;" in p[1] and "l = 0;" not in p[1])
    return r"""
#include <stdint.h>
#include <stddef.h>
#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif
using uint16=uint16_t;
#define AVERAGE_565(el0, el1) (((el0) & (el1)) + ((((el0) ^ (el1)) & 0xF7DE) >> 1))
void blur(uint16 *input,uint16 *output,int width) {
""" + blur + """
}
void merge(uint16 *input,uint16 *output,int width) {
""" + merge + """
}
"""
CASES = r"""
#include <assert.h>
#include <string.h>
static uint32_t seed=0x9fe323;
static uint32_t rng(){return seed=1664525u*seed+1013904223u;}
static uint16_t avg(uint16_t a,uint16_t b){return (a+b-((a^b)&0x821))>>1;}
int main(){uint16_t row[529],expected[529],source[529];
for(int pass=0;pass<16;pass++)for(int n=0;n<=512;n+=2){
for(int i=0;i<529;i++)source[i]=(uint16_t)(rng()>>16);
memcpy(row,source,sizeof row);memcpy(expected,source,sizeof row);
uint16_t p=0;for(int i=0;i<n;i++){expected[i+1]=avg(p,source[i+1]);p=source[i+1];}
blur(row+1,row+1,n);for(int i=0;i<529;i++)assert(row[i]==expected[i]);
memcpy(row,source,sizeof row);p=0;for(int i=0;i<n;i+=8){uint16_t orig[8];int count=n-i<8?n-i:8;memcpy(orig,row+i+1,count*sizeof(uint16_t));for(int j=0;j<count;j++){uint16_t a=j?orig[j-1]:p,b=orig[j];row[i+j+1]=(a&b)+(((a^b)&0xf7de)>>1);}p=orig[count-1];}
for(int i=0;i<529;i++)assert(row[i]==expected[i]);
memcpy(row,source,sizeof row);memcpy(expected,source,sizeof row);
for(int i=0;i<n/2;i++)expected[i+1]=avg(source[2*i+1],source[2*i+2]);
merge(row+1,row+1,n);for(int i=0;i<529;i++)assert(row[i]==expected[i]);
}}
"""
class Snes9xHiresTest(unittest.TestCase):
    def test_native_inplace(self):
        cc=shutil.which("c++")
        if not cc:
            self.skipTest("C++ compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"hires.cpp"
            path.write_text(kernels()+CASES)
            binary=path.with_suffix("")
            subprocess.run([cc,"-std=c++11","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined",str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)
    def test_arm_codegen(self):
        clang=shutil.which("clang++")
        if not clang:
            self.skipTest("Clang unavailable")
        for flags, patterns in [
            (["--target=aarch64-none-elf"],("ext","ld2")),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],("vext.16","vld2.16"))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path=Path(temp)/"hires.cpp"
                path.write_text(kernels())
                asm=path.with_suffix(".s")
                subprocess.run([clang,*flags,"-ffreestanding","-std=c++11","-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertIn(pattern,asm.read_text())
if __name__=="__main__":
    unittest.main()
