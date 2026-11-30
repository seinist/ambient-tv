"""SwanStation RGB24: exact VRAM edge wrapping, four output formats, SIMD tails."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch
from core_hotpath_patches import patched_sources

HEADER = r"""#include <stdint.h>
#include <stddef.h>
#if defined(CPU_AARCH64) || defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif
namespace std {using ::size_t; static inline void* memcpy(void* d,const void* s,size_t n){return __builtin_memcpy(d,s,n);}}
enum class HostDisplayPixelFormat {RGBA8,BGRA8,RGB565,RGBA5551};
"""
WRAPPERS = r"""
using F=HostDisplayPixelFormat;
extern "C" void row_rgba(const uint8_t* s,uint8_t* d,uint32_t n,uint32_t o){ambient_copy24_row<F::RGBA8>(s,d,n,o,2048);}
extern "C" void row_bgra(const uint8_t* s,uint8_t* d,uint32_t n,uint32_t o){ambient_copy24_row<F::BGRA8>(s,d,n,o,2048);}
extern "C" void row_565(const uint8_t* s,uint8_t* d,uint32_t n,uint32_t o){ambient_copy24_row<F::RGB565>(s,d,n,o,2048);}
extern "C" void row_555(const uint8_t* s,uint8_t* d,uint32_t n,uint32_t o){ambient_copy24_row<F::RGBA5551>(s,d,n,o,2048);}
"""
CASES = r"""
#include <assert.h>
#include <stdio.h>
using Fn=void(*)(const uint8_t*,uint8_t*,uint32_t,uint32_t);
static uint32_t state=42;
static uint32_t rng(){return state=state*1664525u+1013904223u;}
int main(){
 uint8_t src[2048],out[4*2049+16];
 Fn funcs[]={row_rgba,row_bgra,row_565,row_555};
 size_t checks=0;
 for(auto& c:src)c=(uint8_t)(rng()>>24);
 const uint32_t widths[]={0,1,2,7,8,9,15,16,17,255,320,640,682,683,1024,2049};
 for(unsigned fmt=0;fmt<4;++fmt)for(uint32_t offset=0;offset<2048;++offset)for(uint32_t n:widths){
  const unsigned pad=offset%8, bpp=fmt<2?4:2;
  __builtin_memset(out,0x55,sizeof out);funcs[fmt](src,out+pad,n,offset);
  for(uint32_t col=0;col<n;++col){
   unsigned pos=(offset+col*3)%2048;
   unsigned r=src[pos],g=src[(pos+1)%2048],b=src[(pos+2)%2048];
   const uint8_t* d=out+pad+col*bpp;
   if(fmt<2){assert(d[0]==(fmt?b:r)&&d[1]==g&&d[2]==(fmt?r:b)&&d[3]==255);}
   else {uint16_t actual;__builtin_memcpy(&actual,d,2);unsigned expected=fmt==2?((r/8)*2048+(g/4)*32+b/8):((r/8)*1024+(g/8)*32+b/8);assert(actual==expected);}
   ++checks;
  }
  for(unsigned j=0;j<pad;++j)assert(out[j]==0x55);
  for(unsigned j=0;j<8;++j)assert(out[pad+n*bpp+j]==0x55);
 }
 printf("%zu pixel comparisons passed\n",checks);
}
"""

def kernel():
    patch = next(p[2] for p in PATCHES["swanstation"]
                 if p[1].startswith("template<HostDisplayPixelFormat display_format>\nvoid GPU_SW::CopyOut24Bit(uint32_t"))
    return HEADER + patch.split("template<HostDisplayPixelFormat display_format>\nvoid GPU_SW::CopyOut24Bit(uint32_t", 1)[0] + WRAPPERS

class SwanStationRgb24Test(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        for flags in ([], ["-DAMBIENT_SWAN_24_NEON=1"]):
            with self.subTest(flags=flags), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "rgb24.cpp"
                path.write_text(kernel() + CASES)
                binary = path.with_suffix("")
                subprocess.run([compiler,*flags,"-std=c++17","-O2","-Wall","-Wextra","-Werror",
                                "-fsanitize=address,undefined","-fno-sanitize-recover=all","-no-pie",
                                str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True,timeout=120)

    def test_arm_codegen(self):
        compiler = shutil.which("clang++")
        if not compiler:
            self.skipTest("Clang unavailable")
        for flags, patterns in [
            (["--target=aarch64-none-elf","-DCPU_AARCH64"],("ld3","st4")),
            (["--target=armv7a-none-eabi","-mfpu=neon"],("vld3.8","vst4.8"))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "rgb24.cpp"
                path.write_text(kernel())
                asm = path.with_suffix(".s")
                subprocess.run([compiler,*flags,"-std=c++17","-ffreestanding","-DAMBIENT_SWAN_24_NEON=1",
                                "-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertIn(pattern,asm.read_text())

    def test_profiles(self):
        compatible = [p for p in PATCHES["swanstation"] if remaining_compatibility_patch("swanstation",p[0],p[1])]
        self.assertEqual(len(compatible),1)
        self.assertIn("ambient_copy24_row<display_format>",compatible[0][2])
        for profile in ("baseline","optimized","optimized-a57"):
            self.assertIn("src/core/gpu_sw.cpp",patched_sources("swanstation","arm64-v8a",profile))

if __name__ == "__main__":
    unittest.main()
