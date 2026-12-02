"""PCSX-ReARMed XRGB8888 conversion and scalar overflow compatibility."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch
from core_hotpath_patches import patched_sources

def kernel():
    patches = PATCHES["pcsx_rearmed"]
    scalar = next(p[2] for p in patches if p[1].startswith("static inline uint32_t bgr555_to_xrgb8888_one("))
    vector = next(p[2] for p in patches if p[1].startswith("void bgr555_to_xrgb8888("))
    return "#include <stdint.h>\n" + scalar + vector

CASES = r"""#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
static uint32_t seed=123;
static uint32_t rng(void){return seed=1664525u*seed+1013904223u;}
static unsigned expand(unsigned x){x&=31;return (x<<3)|(x>>2);}
int main(void){
 size_t checks=0;
 uint16_t *all=malloc(65536*sizeof(*all));uint32_t *out=malloc(65536*sizeof(*out));assert(all&&out);
 for(unsigned i=0;i<65536;i++)all[i]=(uint16_t)i;
 bgr555_to_xrgb8888(out,all,65536);
 for(unsigned i=0;i<65536;i++){uint32_t model=(expand(i)<<16)|(expand(i>>5)<<8)|expand(i>>10);assert(out[i]==model);checks++;}
 free(all);free(out);
 for(int n=0;n<=1024;n++)for(int pad=0;pad<8;pad++){
  uint16_t *a=malloc((n+pad+1)*sizeof(*a));uint8_t *b=malloc(n*3+pad+1);uint32_t *d=malloc((n+3)*sizeof(*d));assert(a&&b&&d);
  for(int j=0;j<n;j++){a[j+pad]=(uint16_t)(rng()>>16);b[j*3+pad]=(uint8_t)(rng()>>24);b[j*3+pad+1]=(uint8_t)(rng()>>24);b[j*3+pad+2]=(uint8_t)(rng()>>24);}
  memset(d,0x55,(n+3)*sizeof(*d));bgr555_to_xrgb8888(d+1,a+pad,n);
  for(int j=0;j<n;j++){unsigned p=a[j+pad];assert(d[j+1]==((expand(p)<<16)|(expand(p>>5)<<8)|expand(p>>10)));checks++;}
  assert(d[0]==0x55555555&&d[n+1]==0x55555555&&d[n+2]==0x55555555);
  memset(d,0x55,(n+3)*sizeof(*d));bgr888_to_xrgb8888(d+1,b+pad,n);
  for(int j=0;j<n;j++){uint8_t *p=b+pad+j*3;assert(d[j+1]==(((uint32_t)p[0]<<16)|((uint32_t)p[1]<<8)|p[2]));checks++;}
  assert(d[0]==0x55555555&&d[n+1]==0x55555555&&d[n+2]==0x55555555);
  free(a);free(b);free(d);
 }
 printf("%zu pixel comparisons passed\n",checks);return 0;
}
"""

class PcsxCspaceTest(unittest.TestCase):
    def test_native(self):
        cc = shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "cspace.c"
            path.write_text(kernel() + CASES)
            binary = path.with_suffix("")
            subprocess.run([cc,"-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all","-no-pie",
                            str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True,timeout=60)

    def test_arm_codegen(self):
        clang = shutil.which("clang")
        if not clang:
            self.skipTest("Clang unavailable")
        for flags, patterns in [
            (["--target=aarch64-none-elf"],("ld3","st4")),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],("vld3.8","vst4.8"))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "cspace.c"
                path.write_text(kernel())
                asm = path.with_suffix(".s")
                subprocess.run([clang,*flags,"-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertIn(pattern,asm.read_text())

    def test_compatibility_and_source_evidence(self):
        compatible = [p for p in PATCHES["pcsx_rearmed"] if remaining_compatibility_patch("pcsx_rearmed",p[0],p[1])]
        self.assertEqual(len(compatible),3)
        self.assertIn("(uint32_t)p << 19",compatible[0][2])
        for profile in ("baseline","optimized","optimized-a57"):
            self.assertIn("frontend/cspace.c",patched_sources("pcsx_rearmed","arm64-v8a",profile))

if __name__ == "__main__":
    unittest.main()
