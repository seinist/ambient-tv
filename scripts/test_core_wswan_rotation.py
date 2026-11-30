"""Differential test of the actual WonderSwan rotation patch (pin 4b012958)."""
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import WSWAN_ROTATE_OLD, WSWAN_ROTATE_NEW, replace_once

PREAMBLE = "#include <stdint.h>\n#include <stddef.h>\n"
HARNESS = r"""
#include <assert.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>
#define MAX_PIXELS (224 * 144 + 16)
static uint16_t s16[MAX_PIXELS], a16[MAX_PIXELS], b16[MAX_PIXELS];
static uint32_t s32[MAX_PIXELS], a32[MAX_PIXELS], b32[MAX_PIXELS];
static uint32_t rng=1;
static uint32_t next(void) { rng=rng*1664525u+1013904223u;return rng; }
static void check(size_t w,size_t h,size_t off) {
   size_t n=w*h;
   for(size_t i=0;i<n+8;++i) {
      s32[i]=next(); s16[i]=(uint16_t)s32[i];
      a32[i]=b32[i]=0x1234abcd; a16[i]=b16[i]=0x55aa;
   }
   ORIGINAL_ROTATE(uint16_t,s16+off,w,h,a16+off)
   ROTATE_PIXEL_BUF(uint16_t,s16+off,w,h,b16+off)
   ORIGINAL_ROTATE(uint32_t,s32+off,w,h,a32+off)
   ROTATE_PIXEL_BUF(uint32_t,s32+off,w,h,b32+off)
   assert(!memcmp(a16,b16,(n+8)*sizeof(uint16_t)));
   assert(!memcmp(a32,b32,(n+8)*sizeof(uint32_t)));
}
int main(void) {
   unsigned count=0;
   for(size_t w=0;w<=33;++w)
      for(size_t h=0;h<=33;++h)
         for(size_t off=0;off<4;++off) {check(w,h,off);++count;}
   for(size_t w=217;w<=224;++w)
      for(size_t h=137;h<=144;++h)
         for(size_t off=0;off<4;++off) {check(w,h,off);++count;}
   printf("%u rotation cases, both formats\n",count);
   return 0;
}
"""

class WonderSwanRotationTest(unittest.TestCase):
    def test_pinned_scalar_and_optimized_pixels(self):
        compiler = os.environ.get("CC") or shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        original = WSWAN_ROTATE_OLD.replace("ROTATE_PIXEL_BUF", "ORIGINAL_ROTATE", 1)
        production = replace_once(WSWAN_ROTATE_OLD, WSWAN_ROTATE_OLD,
                                  WSWAN_ROTATE_NEW, "WonderSwan rotation")
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "rotation.c"
            exe = Path(tmp) / "rotation"
            src.write_text(PREAMBLE + original + "\n" + production + "\n" + HARNESS)
            subprocess.run([compiler, "-std=c99", "-O3", "-Wall", "-Wextra", "-Werror",
                            str(src), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True)

    def test_arm64_codegen(self):
        clang = shutil.which("clang")
        if not clang:
            self.skipTest("Clang unavailable")
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "rotation.c"
            asm = Path(tmp) / "rotation.s"
            src.write_text(PREAMBLE + WSWAN_ROTATE_NEW + """
void test16(const uint16_t *s, uint16_t *d) { ambient_ws_rotate_uint16_t(s,224,144,d); }
void test32(const uint32_t *s, uint32_t *d) { ambient_ws_rotate_uint32_t(s,224,144,d); }
""")
            subprocess.run([clang, "--target=aarch64-linux-gnu", "-ffreestanding",
                            "-std=c99", "-O3", "-S", str(src), "-o", str(asm)], check=True)
            code = asm.read_text()
            self.assertRegex(code, r"\b(?:trn1|trn2|zip1|zip2)\b")

if __name__ == "__main__":
    unittest.main()
