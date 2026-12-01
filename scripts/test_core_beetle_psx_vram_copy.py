"""Beetle PSX native VRAM copy: original chunk snapshots, wrap, masks and overlap."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES
from core_hotpath_patches import patched_sources

HEADER = r"""#include <stdint.h>
#include <stddef.h>
#if defined(__SSE2__)
#include <emmintrin.h>
#elif defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#define GPU_HAVE_NEON 1
#endif
#define memcpy __builtin_memcpy
"""
CASES = r"""#include <assert.h>
#include <stdio.h>
static uint32_t rng_state=42;
static uint32_t rng(void){return rng_state=rng_state*1664525u+1013904223u;}
static void reference(uint16_t *dst,const uint16_t *src,unsigned dx,unsigned sx,unsigned count,uint16_t eval,uint16_t set){
 uint16_t tmp[128];for(unsigned i=0;i<count;i++)tmp[i]=src[(sx+i)&1023];
 for(unsigned i=0;i<count;i++){unsigned x=(dx+i)&1023;if(!(dst[x]&eval))dst[x]=tmp[i]|set;}
}
int main(void){
 uint16_t a[2][1024],b[2][1024];
 unsigned long long checks=0;
 const unsigned positions[]={0,1,7,8,15,127,128,511,895,896,897,1007,1016,1022,1023};
 const unsigned widths[]={1,7,8,9,15,16,17,127,128,129,255,256,257,511,1023,1024};
 for(unsigned sr=0;sr<2;sr++)for(unsigned dr=0;dr<2;dr++)
 for(unsigned si=0;si<sizeof positions/sizeof *positions;si++)for(unsigned di=0;di<sizeof positions/sizeof *positions;di++)
 for(unsigned wi=0;wi<sizeof widths/sizeof *widths;wi++)for(unsigned mask=0;mask<4;mask++){
  unsigned sx=positions[si],dx=positions[di],width=widths[wi];uint16_t eval=(mask&1)?0x8000:0,set=(mask&2)?0x8000:0;
  for(unsigned y=0;y<2;y++)for(unsigned x=0;x<1024;x++)a[y][x]=b[y][x]=(uint16_t)(rng()>>16);
  for(unsigned x=0;x<width;x+=128){unsigned count=width-x<128?width-x:128;
   reference(b[dr],b[sr],(dx+x)&1023,(sx+x)&1023,count,eval,set);
   ambient_copy_vram_chunk(a[dr],a[sr],(dx+x)&1023,(sx+x)&1023,count,eval,set);
  }
  for(unsigned y=0;y<2;y++)for(unsigned x=0;x<1024;x++){assert(a[y][x]==b[y][x]);checks++;}
 }
 printf("%llu VRAM comparisons passed\n",checks);return 0;
}
"""

def kernel():
    patch = next(p[2] for p in PATCHES["mednafen_psx_hw"]
                 if p[1].startswith("static void Command_FBCopy("))
    return HEADER + patch.split("static void Command_FBCopy(", 1)[0]

class BeetlePsxVramCopyTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        for flags in ([], ["-U__SSE2__", "-U__ARM_NEON", "-U__ARM_NEON__"]):
            with self.subTest(flags=flags), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "copy.c"
                path.write_text(kernel() + CASES)
                binary = path.with_suffix("")
                subprocess.run([compiler,*flags,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                                "-fsanitize=address,undefined","-fno-sanitize-recover=all","-no-pie",
                                str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True,timeout=120)

    def test_arm_codegen(self):
        compiler = shutil.which("clang")
        if not compiler:
            self.skipTest("Clang unavailable")
        for flags, patterns in [
            (["--target=aarch64-none-elf"],("cmeq","bit")),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],("vbit",))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "copy.c"
                path.write_text(kernel() + "\nvoid run(uint16_t*d,const uint16_t*s,unsigned dx,unsigned sx,unsigned n,uint16_t e,uint16_t v){ambient_copy_vram_chunk(d,s,dx,sx,n,e,v);}\n")
                asm = path.with_suffix(".s")
                subprocess.run([compiler,*flags,"-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertIn(pattern,asm.read_text())

    def test_source_evidence(self):
        for profile in ("optimized","optimized-a57"):
            self.assertIn("mednafen/psx/gpu.c",patched_sources("mednafen_psx_hw","arm64-v8a",profile))

if __name__ == "__main__":
    unittest.main()
