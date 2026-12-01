"""Flycast planar 16-to-32-bit NEON conversion, six exact format/order combinations."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES
from core_hotpath_patches import patched_sources

HEADER = r"""#include <stdint.h>
#include <stddef.h>
#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif
using u8=uint8_t;using u16=uint16_t;using u32=uint32_t;
struct RGBAPacker {static u32 pack(u8 r,u8 g,u8 b,u8 a){return u32(r)|(u32(g)<<8)|(u32(b)<<16)|(u32(a)<<24);}};
struct BGRAPacker {static u32 pack(u8 r,u8 g,u8 b,u8 a){return u32(b)|(u32(g)<<8)|(u32(r)<<16)|(u32(a)<<24);}};
template<typename P> struct Unpacker1555_32 {static u32 unpack(u16 w){return P::pack(((w>>10)&31)<<3|((w>>12)&7),((w>>5)&31)<<3|((w>>7)&7),(w&31)<<3|((w>>2)&7),(w&0x8000)?255:0);}};
template<typename P> struct Unpacker565_32 {static u32 unpack(u16 w){return P::pack(((w>>11)&31)<<3|((w>>13)&7),((w>>5)&63)<<2|((w>>9)&3),(w&31)<<3|((w>>2)&7),255);}};
template<typename P> struct Unpacker4444_32 {static u32 unpack(u16 w){return P::pack(((w>>8)&15)*17,((w>>4)&15)*17,(w&15)*17,((w>>12)&15)*17);}};
template<typename T> struct PixelBuffer {T* p;u32 pitch;u32 y=0;void amove(u32,u32 v){y=v;}T* data(u32 x,u32 row){return p+row*pitch+x;}void rmovey(u32 n){y+=n;}};
"""
CASES = r"""#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
static uint32_t state=42;
static uint32_t rng(){return state=state*1664525u+1013904223u;}
template<typename U,unsigned F,bool B> static size_t test(){
 size_t checks=0;
 u8 src[65536*2];u32 dst[65536];
 for(unsigned i=0;i<65536;i++){src[2*i]=i&255;src[2*i+1]=i>>8;}
 ambient_planar32_row<U,F,B>(dst,src,65536);
 for(unsigned i=0;i<65536;i++){assert(dst[i]==U::unpack(i));++checks;}
 for(unsigned n=0;n<=257;n++)for(unsigned off=0;off<8;off++)for(unsigned pad=0;pad<4;pad++){
  const unsigned height=3,pitch=n+pad+1,count=n&~3u;
  u8 *s=(u8*)malloc(count*height*2+off+1);u32 *d=(u32*)malloc((pitch*height+2)*sizeof(u32));assert(s&&d);
  for(unsigned i=0;i<count*height*2;i++)s[off+i]=rng()>>24;
  for(unsigned i=0;i<pitch*height+2;i++)d[i]=0x12345678;
  PixelBuffer<u32> pb{d+1,pitch};ambient_planar32<U,F,B>(&pb,s+off,n,height);assert(pb.y==height);
  for(unsigned y=0;y<height;y++)for(unsigned x=0;x<pitch;x++){unsigned i=(y*count+x)*2;u32 exp=x<count?U::unpack(s[off+i]|(u16(s[off+i+1])<<8)):0x12345678;assert(d[1+y*pitch+x]==exp);checks++;}
  assert(d[0]==0x12345678&&d[pitch*height+1]==0x12345678);free(s);free(d);
 }
 return checks;
}
int main(){size_t n=test<Unpacker1555_32<RGBAPacker>,1555,false>()+test<Unpacker565_32<RGBAPacker>,565,false>()+test<Unpacker4444_32<RGBAPacker>,4444,false>()+test<Unpacker1555_32<BGRAPacker>,1555,true>()+test<Unpacker565_32<BGRAPacker>,565,true>()+test<Unpacker4444_32<BGRAPacker>,4444,true>();printf("%zu checks passed\n",n);}
"""
WRAPPERS = r"""
extern "C" void run565(u32*d,const u8*s,u32 n){ambient_planar32_row<Unpacker565_32<RGBAPacker>,565,false>(d,s,n);}
extern "C" void run1555(u32*d,const u8*s,u32 n){ambient_planar32_row<Unpacker1555_32<BGRAPacker>,1555,true>(d,s,n);}
extern "C" void run4444(u32*d,const u8*s,u32 n){ambient_planar32_row<Unpacker4444_32<RGBAPacker>,4444,false>(d,s,n);}
"""

def kernel():
    patch = next(p[2] for p in PATCHES["flycast"] if p[1].startswith("template<typename PixelConvertor>") and "texture_PLVQ(" in p[1])
    patch = patch.replace("\r\n","\n")
    return "// Convert consecutive planar texels" + patch.split("// Convert consecutive planar texels",1)[1].split("template<>\nvoid texture_PL<",1)[0]

class FlycastPlanarTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "planar.cpp"
            path.write_text(HEADER + kernel() + CASES)
            binary = path.with_suffix("")
            subprocess.run([compiler,"-std=c++17","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all","-no-pie",
                            str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True,timeout=120)

    def test_codegen(self):
        compiler = shutil.which("clang++")
        if not compiler:
            self.skipTest("Clang unavailable")
        for flags, pattern in [
            (["--target=aarch64-none-elf"],"st4"),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],"vst4.8")]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "planar.cpp"
                path.write_text(HEADER + kernel() + WRAPPERS)
                asm = path.with_suffix(".s")
                subprocess.run([compiler,*flags,"-std=c++17","-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                self.assertGreaterEqual(asm.read_text().count(pattern),3)

    def test_source_evidence(self):
        for profile in ("optimized","optimized-a57"):
            self.assertIn("core/rend/texconv.cpp",patched_sources("flycast","arm64-v8a",profile))

if __name__ == "__main__":
    unittest.main()
