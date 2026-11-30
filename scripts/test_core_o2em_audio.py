"""Differential O2EM audio conversion and ARM code generation."""
import os
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

HEADERS = r"""
#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
"""
HARNESS = r"""
#include <assert.h>
#include <string.h>
static void baseline(const uint8_t *input, int16_t *output, size_t length,
      int16_t volume, bool filtered, int32_t factor_a, int32_t *previous)
{
   int32_t low_pass = *previous;
   const int32_t factor_b = 65536 - factor_a;
   for (size_t i = 0; i < length; i += 3)
   {
      int32_t s[2] = {input[0], (input[1]+input[2]+1)>>1};
      input += 3;
      for (size_t k = 0; k < 2; k++)
      {
         int16_t sample16 = (int16_t)((s[k]*volume*128)/100);
         if (filtered)
         {
            low_pass = (low_pass*factor_a)+(sample16*factor_b);
            low_pass >>= 16;
            sample16 = (int16_t)low_pass;
         }
         *output++ = sample16;
         *output++ = sample16;
      }
   }
   if (filtered) *previous = low_pass;
}
int main(void)
{
   uint32_t state = 42;
   uint8_t in[771];
   int16_t a[1028], b[1028];
   for (int pass=0; pass<2; ++pass)
   for (int v=0; v<=100; ++v)
   for (int f=0; f<=1; ++f)
   for (int k=0; k<=10; ++k)
   for (int n=0; n<=257; n+=(n<10?1:13))
   {
      int volume=pass?100-v:v;
      for (size_t j=0; j<sizeof in; ++j)
      {
         state=state*1664525u+1013904223u;
         in[j]=(uint8_t)(state>>24);
      }
      memset(a,0x55,sizeof a);
      memset(b,0x55,sizeof b);
      int32_t pa=state%32641, pb=pa;
      int32_t factor=(k*65536)/10;
      baseline(in,a,n*3,volume,f,factor,&pa);
      ambient_o2em_convert_audio(in,b,n*3,volume,f,factor,&pb);
      assert(!memcmp(a,b,sizeof a));
      assert(pa==pb);
   }
   return 0;
}
"""

def production_helper():
    replacement = next(p[2] for p in PATCHES["o2em"]
                       if p[1].startswith("static void upate_audio(void)"))
    return replacement.split("\nstatic void upate_audio(void)", 1)[0]

class O2emAudioTest(unittest.TestCase):
    def test_native_scalar_and_neon_when_available(self):
        cc = shutil.which(os.environ.get("CC", "cc"))
        if not cc:
            self.skipTest("C compiler unavailable")
        architectures = [""]
        if platform.machine().lower() in {"aarch64", "arm64"}:
            architectures.append("#include <arm_neon.h>\n#define AMBIENT_O2EM_NEON 1\n")
        for neon in architectures:
            with self.subTest(neon=bool(neon)), tempfile.TemporaryDirectory() as temp:
                src = Path(temp) / "audio.c"
                src.write_text(HEADERS + neon + production_helper() + HARNESS)
                exe = src.with_suffix("")
                subprocess.run([cc, "-O2", "-std=c99", "-Wall", "-Wextra", "-Werror",
                                "-fsanitize=undefined", str(src), "-o", str(exe)], check=True)
                subprocess.run([str(exe)], check=True)

    def test_arm_codegen(self):
        clang = shutil.which("clang")
        if not clang:
            self.skipTest("clang unavailable")
        wrapper = ("\nvoid run(const uint8_t *i,int16_t *o,size_t n,int16_t v,"
                   "bool f,int32_t a,int32_t *p){ambient_o2em_convert_audio(i,o,n,v,f,a,p);}\n")
        for flags, patterns in [
            (["--target=aarch64-none-elf"], ("ld3", "urhadd", "ushll", "st4")),
            (["--target=armv7a-none-eabi", "-mfpu=neon", "-mfloat-abi=softfp"], ("vld3.8", "vrhadd.u8", "vshll.u8", "vst4.16")),
        ]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                src = Path(temp) / "audio.c"
                asm = src.with_suffix(".s")
                src.write_text(HEADERS + "#include <arm_neon.h>\n#define AMBIENT_O2EM_NEON 1\n" +
                               production_helper() + wrapper)
                subprocess.run([clang, *flags, "-ffreestanding", "-O3", "-S", str(src),
                                "-o", str(asm)], check=True)
                for pattern in patterns:
                    self.assertIn(pattern, asm.read_text())

if __name__ == "__main__":
    unittest.main()
