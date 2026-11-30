"""Differential checks for Genesis Plus GX's packed Mode 4/5 pattern cache."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES


def helper():
    replacement = next(new for path, old, new in PATCHES["genesis_plus_gx"]
                       if path == "core/vdp_render.c" and old == "void update_bg_pattern_cache_m4(int index)")
    return replacement.replace("\r\n", "\n").split("\nvoid update_bg_pattern_cache_m4", 1)[0]


PREAMBLE = "#include <stdint.h>\n#include <string.h>\ntypedef uint8_t uint8;\ntypedef uint32_t uint32;\n"
SCENARIOS = r"""
#include <assert.h>
#include <stdio.h>
static void ref(uint8 *dst, uint32 bp,unsigned y,unsigned bank,unsigned order) {
 for (unsigned x=0;x<8;x++) {
   uint8 c=bp&15;
   dst[(y<<3)|(x^order)]=c;
   dst[bank| (y<<3)|(x^order^7)]=c;
   dst[2*bank|((y^7)<<3)|(x^order)]=c;
   dst[3*bank|((y^7)<<3)|(x^order^7)]=c;
   bp>>=4;
 }
}
static uint32 seed=1;
static uint32 rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
#define N (3*128+64+16)
int main(void){
 uint8 a[N],b[N];unsigned cases=0;
 for(unsigned mode=0;mode<3;mode++)for(unsigned y=0;y<8;y++)for(unsigned off=0;off<8;off++)for(unsigned i=0;i<4096;i++){
   unsigned order=mode==0?0:mode==1?3:7;
   unsigned bank=mode==0?64:128;
   uint32 bp=rnd(); if(i<256)bp=0x01010101u*i;
   memset(a,0x55,sizeof a);memcpy(b,a,sizeof a);
   ref(a+off,bp,y,bank,order);ambient_genesis_pattern_row(b+off,bp,y,bank,order);
   assert(!memcmp(a,b,sizeof a));cases++;
 }
 printf("%u pattern row comparisons passed\n",cases);
}
"""


class GenesisPatternTest(unittest.TestCase):
    def test_native(self):
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "pattern.c"
            path.write_text(PREAMBLE + helper() + SCENARIOS)
            binary = path.with_suffix("")
            for flags in ([], ["-DAMBIENT_GENESIS_PATTERN_SCALAR"]):
                subprocess.run([cc, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined",
                                "-fno-sanitize-recover=all", *flags, str(path), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=30)

    def test_arm_codegen(self):
        clang = shutil.which("clang")
        if not clang:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "pattern.c"
            path.write_text(PREAMBLE.replace("#include <string.h>", "#define memcpy __builtin_memcpy") + helper() + r"""
void mode4(uint8 *dst,uint32 bp,unsigned y) {ambient_genesis_pattern_row(dst,bp,y,0x8000,0);}
void mode5(uint8 *dst,uint32 bp,unsigned y) {ambient_genesis_pattern_row(dst,bp,y,0x20000,3);}
""")
            for target in ("aarch64-none-elf", "armv7a-none-eabi"):
                asm = path.with_suffix(".s")
                subprocess.run([clang, "--target=" + target, "-ffreestanding", "-std=c99", "-O2", "-S",
                                str(path), "-o", str(asm)], check=True)
                self.assertIn("rev", asm.read_text())


if __name__ == "__main__":
    unittest.main()
