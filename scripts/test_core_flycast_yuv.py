"""Flycast planar YUV422: exact signed truncation, saturating colors, RGBA/BGRA."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

HEADER = r"""#include <stdint.h>
#include <stddef.h>
#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif
using u8=uint8_t;using u32=uint32_t;
struct RGBAPacker {static u32 pack(u8 r,u8 g,u8 b,u8 a){return u32(r)|(u32(g)<<8)|(u32(b)<<16)|(u32(a)<<24);}};
struct BGRAPacker {static u32 pack(u8 r,u8 g,u8 b,u8 a){return u32(b)|(u32(g)<<8)|(u32(r)<<16)|(u32(a)<<24);}};
static int clamp8(int a){return a<0?0:a>255?255:a;}
template<typename P> static u32 YUV422(int y,int u,int v){u-=128;v-=128;return P::pack(clamp8(y+v*11/8),clamp8(y-(u*11+v*22)/32),clamp8(y+u*110/64),255);}
template<typename T> struct PixelBuffer {T* p;u32 pitch;u32 y=0;void amove(u32,u32 v){y=v;}T* data(u32 x,u32 row){return p+row*pitch+x;}void rmovey(u32 n){y+=n;}};
"""
CASES = r"""#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
static uint32_t state=42;
static uint32_t rng(){return state=state*1664525u+1013904223u;}
static int model_div(int value,int shift){int adjusted=value+(value<0?(1<<shift)-1:0);return adjusted>=0?adjusted/(1<<shift):-((-adjusted+(1<<shift)-1)/(1<<shift));}
template<typename P,bool B> static size_t test(){
 size_t checks=0;
 u8 src[32];u32 dst[16];
 for(unsigned u=0;u<256;u++)for(unsigned v=0;v<256;v++)for(unsigned base=0;base<256;base+=16){
  for(unsigned i=0;i<8;i++){src[4*i]=u;src[4*i+1]=base+2*i;src[4*i+2]=v;src[4*i+3]=base+2*i+1;}
  ambient_yuv422_row<P,B>(dst,src,16);
  for(unsigned i=0;i<16;i++){
   unsigned y=base+i;int du=int(u)-128,dv=int(v)-128;
   int r=clamp8(int(y)+model_div(dv*11,3)),g=clamp8(int(y)-model_div(du*11+dv*22,5)),b=clamp8(int(y)+model_div(du*110,6));
   assert(dst[i]==YUV422<P>(y,u,v));assert(dst[i]==P::pack(r,g,b,255));++checks;
  }
 }
 for(unsigned n=0;n<=257;n++)for(unsigned off=0;off<8;off++)for(unsigned pad=0;pad<4;pad++){
  const unsigned height=3,pitch=n+pad+1,count=n&~3u;
  u8 *s=(u8*)malloc(count*height*2+off+1);u32 *d=(u32*)malloc((pitch*height+2)*sizeof(u32));assert(s&&d);
  for(unsigned i=0;i<count*height*2;i++)s[off+i]=rng()>>24;
  for(unsigned i=0;i<pitch*height+2;i++)d[i]=0x12345678;
  PixelBuffer<u32> pb{d+1,pitch};ambient_planar_yuv422<P,B>(&pb,s+off,n,height);assert(pb.y==height);
  for(unsigned y=0;y<height;y++)for(unsigned x=0;x<pitch;x++){unsigned i=(y*count+(x&~1u))*2;u32 exp=x<count?YUV422<P>(s[off+i+1+2*(x&1)],s[off+i],s[off+i+2]):0x12345678;assert(d[1+y*pitch+x]==exp);checks++;}
  assert(d[0]==0x12345678&&d[pitch*height+1]==0x12345678);free(s);free(d);
 }
 return checks;
}
int main(){size_t n=test<RGBAPacker,false>()+test<BGRAPacker,true>();printf("%zu checks passed\n",n);}
"""
WRAPPERS = r"""
extern "C" void runrgba(u32*d,const u8*s,u32 n){ambient_yuv422_row<RGBAPacker,false>(d,s,n);}
extern "C" void runbgra(u32*d,const u8*s,u32 n){ambient_yuv422_row<BGRAPacker,true>(d,s,n);}
"""

def kernel():
    patch = next(p[2] for p in PATCHES["flycast"] if p[1].startswith("template<typename PixelConvertor>") and "texture_PLVQ(" in p[1])
    patch = patch.replace("\r\n","\n")
    return "// YUV422 stores U,Y0,V,Y1." + patch.split("// YUV422 stores U,Y0,V,Y1.",1)[1].split("template<>\nvoid texture_PL<",1)[0]

class FlycastYuvTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "yuv.cpp"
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
        for flags, patterns in [
            (["--target=aarch64-none-elf"],("ld4","st4")),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],("vld4.8","vst4.8"))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "yuv.cpp"
                path.write_text(HEADER + kernel() + WRAPPERS)
                asm = path.with_suffix(".s")
                subprocess.run([compiler,*flags,"-std=c++17","-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertGreaterEqual(asm.read_text().count(pattern),2)

if __name__ == "__main__":
    unittest.main()
