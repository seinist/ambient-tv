"""Flycast planar VQ: exact RGB/YUV output, pitch and fallback geometry."""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

HEADER = r"""#include <stdint.h>
#include <stddef.h>
using u8=uint8_t;using u16=uint16_t;using u32=uint32_t;
const u8 *vq_codebook;
struct RGBAPacker{static u32 pack(u8 r,u8 g,u8 b,u8 a){return u32(r)|(u32(g)<<8)|(u32(b)<<16)|(u32(a)<<24);}};
struct BGRAPacker{static u32 pack(u8 r,u8 g,u8 b,u8 a){return u32(b)|(u32(g)<<8)|(u32(r)<<16)|(u32(a)<<24);}};
template<typename P> struct Unpacker1555_32{using unpacked_type=u32;static u32 unpack(u16 w){return P::pack(((w>>10)&31)<<3|((w>>12)&7),((w>>5)&31)<<3|((w>>7)&7),(w&31)<<3|((w>>2)&7),(w&0x8000)?255:0);}};
template<typename P> struct Unpacker565_32{using unpacked_type=u32;static u32 unpack(u16 w){return P::pack(((w>>11)&31)<<3|((w>>13)&7),((w>>5)&63)<<2|((w>>9)&3),(w&31)<<3|((w>>2)&7),255);}};
template<typename P> struct Unpacker4444_32{using unpacked_type=u32;static u32 unpack(u16 w){return P::pack(((w>>8)&15)*17,((w>>4)&15)*17,(w&15)*17,((w>>12)&15)*17);}};
template<typename T> struct PixelBuffer{T* mip;u32 pitch;T* line=nullptr;T* pixel=nullptr;void amove(u32 x,u32 y){line=mip+pitch*y;pixel=line+x;}void prel(u32 x,T value){pixel[x]=value;}void rmovex(u32 n){pixel+=n;}void rmovey(u32 n){line+=pitch*n;pixel=line;}};
static int clamp8(int a){return a<0?0:a>255?255:a;}
template<typename P> static u32 YUV422(int y,int u,int v){u-=128;v-=128;return P::pack(clamp8(y+v*11/8),clamp8(y-(u*11+v*22)/32),clamp8(y+u*110/64),255);}
template<typename U> struct ConvertPlanar{using unpacked_type=typename U::unpacked_type;static constexpr u32 xpp=4,ypp=1;static void Convert(PixelBuffer<unpacked_type>*pb,const u8*data){const u16*p=(const u16*)data;for(unsigned i=0;i<4;i++)pb->prel(i,U::unpack(p[i]));}};
template<typename P> struct ConvertPlanarYUV{using unpacked_type=u32;static constexpr u32 xpp=4,ypp=1;static void Convert(PixelBuffer<u32>*pb,const u8*data){for(unsigned i=0;i<4;i+=2){const u8*p=data+i*2;pb->prel(i,YUV422<P>(p[1],p[0],p[2]));pb->prel(i+1,YUV422<P>(p[3],p[0],p[2]));}}};
template<typename C> void texture_PLVQ(PixelBuffer<typename C::unpacked_type>*pb,const u8*p_in,u32 width,u32 height){pb->amove(0,0);height/=C::ypp;width/=C::xpp;for(u32 y=0;y<height;y++){for(u32 x=0;x<width;x++){u8 p=*p_in++;C::Convert(pb,&vq_codebook[p*8]);pb->rmovex(C::xpp);}pb->rmovey(C::ypp);}}
"""
CASES = r"""#include <assert.h>
#include <stdio.h>
#include <vector>
static uint32_t state=42;
static uint32_t rng(){return state=state*1664525u+1013904223u;}
template<typename Converter, void (*Convert)(PixelBuffer<u32>*,const u8*,u32,u32)> static size_t test(){
 size_t checks=0;
 alignas(16) u16 codebook[1024];
 vq_codebook=(const u8*)codebook;
 const unsigned widths[]={0,1,2,3,4,5,7,8,15,16,31,32,63,64,65,68,127,128,255,256,512,1024,1025};
 const unsigned heights[]={0,1,2,3,7,8,15,16,31,32,63,64,65,127,128,255,256,512,1024,1025};
 for(unsigned w:widths)for(unsigned h:heights)for(unsigned pattern=0;pattern<4;pattern++){
  const unsigned pitch=w+pattern+1;
  std::vector<u8> indices(w/4*h+1);
  for(unsigned i=0;i<1024;i++)codebook[i]=(u16)rng();
  for(unsigned i=0;i<indices.size()-1;i++)indices[i]=pattern==0?0:pattern==1?i%256:pattern==2?(rng()>>24)&7:rng()>>24;
  std::vector<u32> a(pitch*h+2,0xdeadbeef),b=a;
  PixelBuffer<u32> pa{a.data()+1,pitch},pb{b.data()+1,pitch};
  texture_PLVQ<Converter>(&pa,indices.data(),w,h);
  Convert(&pb,indices.data(),w,h);
  assert(a==b);assert(pa.line==a.data()+1+pitch*h&&pb.line==b.data()+1+pitch*h);assert(pa.pixel==pa.line&&pb.pixel==pb.line);
  checks+=a.size();
 }
 return checks;
}
template<typename U> static size_t rgb(){return test<ConvertPlanar<U>,ambient_texture_plvq_rgb32<U>>();}
template<typename P> static size_t yuv(){return test<ConvertPlanarYUV<P>,ambient_texture_plvq_yuv32<P>>();}
int main(){size_t checks=rgb<Unpacker1555_32<RGBAPacker>>()+rgb<Unpacker565_32<RGBAPacker>>()+rgb<Unpacker4444_32<RGBAPacker>>()+rgb<Unpacker1555_32<BGRAPacker>>()+rgb<Unpacker565_32<BGRAPacker>>()+rgb<Unpacker4444_32<BGRAPacker>>()+yuv<RGBAPacker>()+yuv<BGRAPacker>();printf("%zu checks passed\n",checks);}
"""

def kernel():
    twiddle = next(new for _, old, new in PATCHES["flycast"]
                   if old == "//Twiddle\nconst TexConvFP tex565_TW")
    decoder = "template<typename Unpacker>\nstruct AmbientVqRgb32" + twiddle.split(
        "template<typename Unpacker>\nstruct AmbientVqRgb32", 1)[1].split(
        "template<typename Packer>\nstruct AmbientVqYuv32", 1)[0]
    planar = next(new for _, old, new in PATCHES["flycast"]
                  if old == "//VQ\nconst TexConvFP tex565_VQ = texture_VQ<ConvertTwiddle<UnpackerNop<u16>>>;")
    return decoder + planar.split("//VQ\nconst TexConvFP tex565_VQ = texture_VQ<ConvertTwiddle<UnpackerNop<u16>>>;", 1)[0]


class FlycastPlvqTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("c++")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "plvq.cpp"
            path.write_text(HEADER + kernel() + CASES)
            binary = path.with_suffix("")
            subprocess.run([compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                            "-no-pie", str(path), "-o", str(binary)], check=True)
            env = dict(os.environ)
            env.setdefault("ASAN_OPTIONS", "quarantine_size_mb=16")
            subprocess.run([str(binary)], env=env, check=True, timeout=180)


if __name__ == "__main__":
    unittest.main()
