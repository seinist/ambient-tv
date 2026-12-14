"""PCSX-ReARMed BGR888 to RGB565 C fallback: every 24-bit input and odd tails."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

HEADER = r"""#include <stdint.h>
#define attr_weak
static inline uint32_t bgr888_to_rgb565_pair(const uint8_t * __restrict__ src,
	int o0, int o1)
{
	uint32_t r1, g1, b1, r2, g2, b2;
	r1 = src[o0 + 0] & 0xf8;
	g1 = src[o0 + 1] & 0xfc;
	b1 = src[o0 + 2] & 0xf8;
	r2 = src[o1 + 0] & 0xf8;
	g2 = src[o1 + 1] & 0xfc;
	b2 = src[o1 + 2] & 0xf8;
#if __BYTE_ORDER__ == __ORDER_BIG_ENDIAN__
	return (r1 << 24) | (g1 << 19) | (b1 << 13) |
	       (r2 << 8)  | (g2 << 3)  | (b2 >> 3);
#else
	return (r2 << 24) | (g2 << 19) | (b2 << 13) |
	       (r1 << 8)  | (g1 << 3)  | (b1 >> 3);
#endif
}
"""
CASES = r"""#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
static uint16_t ref(const uint8_t *p){return (uint16_t)(((unsigned)(p[0]>>3)<<11)|((unsigned)(p[1]>>2)<<5)|(p[2]>>3));}
static uint32_t seed=123;
static uint32_t rng(void){return seed=1664525u*seed+1013904223u;}
int main(void){
 size_t checks=0;
 uint8_t src[4096*3];uint16_t dst[4096];
 for(uint32_t base=0;base<0x1000000;base+=4096){
   for(uint32_t i=0;i<4096;i++){uint32_t p=base+i;src[3*i]=(uint8_t)(p>>16);src[3*i+1]=(uint8_t)(p>>8);src[3*i+2]=(uint8_t)p;}
   bgr888_to_rgb565(dst,src,4096);for(int i=0;i<4096;i++){assert(dst[i]==ref(src+3*i));checks++;}
 }
 for(int n=0;n<=640;n++)for(int off=0;off<8;off++)for(int align=0;align<8;align++){
   uint8_t *s=malloc((size_t)n*3+off+1),*d=malloc((size_t)n*2+align+8);assert(s&&d);
   for(int j=0;j<n*3;j++)s[off+j]=(uint8_t)(rng()>>24);
   memset(d,0x55,(size_t)n*2+align+8);bgr888_to_rgb565(d+align,s+off,n);
   for(int j=0;j<n;j++){uint16_t actual;memcpy(&actual,d+align+j*2,2);assert(actual==ref(s+off+j*3));checks++;}
   for(int j=0;j<align;j++)assert(d[j]==0x55);
   for(int j=0;j<8;j++)assert(d[align+n*2+j]==0x55);
   free(s);free(d);
 }
 printf("%zu RGB888->565 pixel checks passed\n",checks);return 0;
}
"""

def kernel():
    return HEADER + next(p[2] for p in PATCHES["pcsx_rearmed"] if p[1].startswith("void attr_weak bgr888_to_rgb565("))

class PcsxRgb888Test(unittest.TestCase):
    def test_native(self):
        cc=shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"rgb888.c"
            path.write_text(kernel()+CASES)
            binary=path.with_suffix("")
            subprocess.run([cc,"-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all","-no-pie",
                            str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True,timeout=60)

    def test_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("Clang unavailable")
        for flags, patterns in [
            (["--target=aarch64-none-elf"],("ld3","ushll")),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],("vld3.8","vshll.u8","vst1.16"))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path=Path(temp)/"rgb888.c"
                path.write_text(kernel())
                asm=path.with_suffix(".s")
                subprocess.run([clang,*flags,"-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertIn(pattern,asm.read_text())

if __name__=="__main__":
    unittest.main()
