"""Exhaustive packed-colour differential for Beetle NGP's pinned scanline."""
from pathlib import Path
import os
import platform
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import NGP_SCANLINE_NEW, NGP_SCANLINE_OLD, NGP_DRAW_NEW, patched_sources

PREAMBLE = "#include <stdint.h>\n#include <stdbool.h>\n"
MODEL = r"""
#include <stdint.h>
#include <string.h>
typedef uint16_t uint16x8_t __attribute__((vector_size(16)));
static inline uint16x8_t vdupq_n_u16(uint16_t n) {return (uint16x8_t){n,n,n,n,n,n,n,n};}
static inline uint16x8_t vld1q_u16(const uint16_t *p) {uint16x8_t v;memcpy(&v,p,16);return v;}
static inline void vst1q_u16(uint16_t *p,uint16x8_t v) {memcpy(p,&v,16);}
#define vshlq_n_u16(a,b) ((a)<<(b))
#define vshrq_n_u16(a,b) ((a)>>(b))
#define vorrq_u16(a,b) ((a)|(b))
#define vandq_u16(a,b) ((a)&(b))
"""
HARNESS = r"""
#include <assert.h>
#include <stdio.h>
#include <string.h>
static uint32_t palette[4096];
static uint16_t src[65536+16],dst[65536+16];
static void run(bool rgb565) {
   for(unsigned p=0;p<4096;++p) {
      unsigned r=(p&15)*17,g=((p>>4)&15)*17,b=((p>>8)&15)*17;
      palette[p]=rgb565?((r>>3)<<11)|((g>>2)<<5)|(b>>3):((r>>3)<<10)|((g>>3)<<5)|(b>>3);
   }
   for(unsigned i=0;i<65536;++i)src[i+4]=(uint16_t)i;
   memset(dst,0xaa,sizeof dst);
   ambient_ngp_scanline(dst+4,src+4,65536,palette,rgb565);
   for(unsigned i=0;i<65536;++i)assert(dst[i+4]==palette[i&4095]);
   assert(dst[3]==0xaaaa && dst[65540]==0xaaaa);
   for(unsigned n=0;n<=257;++n)
      for(unsigned off=0;off<8;++off) {
         memset(dst,0xaa,300*sizeof(*dst));
         ambient_ngp_scanline(dst+off,src+4+off,n,palette,rgb565);
         for(unsigned i=0;i<n;++i)assert(dst[i+off]==palette[src[i+4+off]&4095]);
         for(unsigned i=0;i<off;++i)assert(dst[i]==0xaaaa);
         assert(dst[n+off]==0xaaaa);
      }
}
int main(void) {run(false);run(true);puts("all 65536 values x 2 formats; 4128 lengths/offsets");return 0;}
"""

class NgpScanlineTest(unittest.TestCase):
    def test_exact_packed_values_and_tails(self):
        compiler = os.environ.get("CC") or shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        code = NGP_SCANLINE_NEW.removesuffix("\n\n" + NGP_SCANLINE_OLD)
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "ngp.c"
            exe = Path(tmp) / "ngp"
            src.write_text(PREAMBLE + code + "\n" + HARNESS)
            args = []
            if platform.machine().lower() not in ("aarch64", "arm64", "armv7l"):
                (Path(tmp) / "arm_neon.h").write_text(MODEL)
                args = ["-D__ARM_NEON=1", "-I", tmp]
            subprocess.run([compiler, "-std=c99", "-O3", "-Wall", "-Wextra", "-Werror",
                            *args, str(src), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True)

    def test_link_evidence_and_arm64_codegen(self):
        self.assertIn("mednafen/ngp/gfx.c", patched_sources("mednafen_ngp", "arm64-v8a", "optimized"))
        self.assertNotIn("mednafen/ngp/gfx.c", patched_sources("mednafen_ngp", "arm64-v8a", "baseline"))
        self.assertIn("gfx->ColorMap[15]", NGP_DRAW_NEW)
        clang = shutil.which("clang")
        if not clang:
            self.skipTest("Clang unavailable")
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "ngp.c"
            asm = Path(tmp) / "ngp.s"
            src.write_text(PREAMBLE + NGP_SCANLINE_NEW.removesuffix("\n\n" + NGP_SCANLINE_OLD) + """
void test(uint16_t *d,const uint16_t *s,const uint32_t *p,bool f) {
 ambient_ngp_scanline(d,s,160,p,f);
}
""")
            subprocess.run([clang, "--target=aarch64-linux-gnu", "-ffreestanding",
                            "-std=c99", "-O3", "-S", str(src), "-o", str(asm)], check=True)
            self.assertRegex(asm.read_text(), r"\b(?:shl|ushr|sli|usra)\b")

if __name__ == "__main__":
    unittest.main()
