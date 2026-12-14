"""Flycast VQ RGB32/YUV422: cached codebook, Morton layout and per-texture lifetime."""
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
u32 detwiddle[2][11][1024];
static u32 bitscanrev(u32 n){return 31-__builtin_clz(n);}
static u32 twiddle_slow(u32 x,u32 y,u32 xs,u32 ys){u32 rv=0,sh=0;xs>>=1;ys>>=1;while(xs||ys){if(ys){rv|=(y&1)<<sh++;ys>>=1;y>>=1;}if(xs){rv|=(x&1)<<sh++;xs>>=1;x>>=1;}}return rv;}
static void init_twiddle(){for(u32 s=0;s<11;s++)for(u32 i=0;i<1024;i++){detwiddle[0][s][i]=twiddle_slow(i,0,1024,1u<<s);detwiddle[1][s][i]=twiddle_slow(0,i,1u<<s,1024);}}
struct RGBAPacker{static u32 pack(u8 r,u8 g,u8 b,u8 a){return u32(r)|(u32(g)<<8)|(u32(b)<<16)|(u32(a)<<24);}};
struct BGRAPacker{static u32 pack(u8 r,u8 g,u8 b,u8 a){return u32(b)|(u32(g)<<8)|(u32(r)<<16)|(u32(a)<<24);}};
template<typename P> struct Unpacker1555_32{using unpacked_type=u32;static u32 unpack(u16 w){return P::pack(((w>>10)&31)<<3|((w>>12)&7),((w>>5)&31)<<3|((w>>7)&7),(w&31)<<3|((w>>2)&7),(w&0x8000)?255:0);}};
template<typename P> struct Unpacker565_32{using unpacked_type=u32;static u32 unpack(u16 w){return P::pack(((w>>11)&31)<<3|((w>>13)&7),((w>>5)&63)<<2|((w>>9)&3),(w&31)<<3|((w>>2)&7),255);}};
template<typename P> struct Unpacker4444_32{using unpacked_type=u32;static u32 unpack(u16 w){return P::pack(((w>>8)&15)*17,((w>>4)&15)*17,(w&15)*17,((w>>12)&15)*17);}};
template<typename T> struct PixelBuffer{T* mip;u32 pitch;T* line=nullptr;T* pixel=nullptr;void amove(u32 x,u32 y){line=mip+pitch*y;pixel=line+x;}void prel(u32 x,u32 y,T value){pixel[y*pitch+x]=value;}void rmovex(u32 n){pixel+=n;}void rmovey(u32 n){line+=pitch*n;pixel=line;}};
template<typename Unpacker> struct ConvertTwiddle{using unpacked_type=typename Unpacker::unpacked_type;static constexpr u32 xpp=2,ypp=2;static void Convert(PixelBuffer<unpacked_type>*pb,const u8*data){const u16*p=(const u16*)data;pb->prel(0,0,Unpacker::unpack(p[0]));pb->prel(0,1,Unpacker::unpack(p[1]));pb->prel(1,0,Unpacker::unpack(p[2]));pb->prel(1,1,Unpacker::unpack(p[3]));}};
template<typename PixelConvertor> void texture_VQ(PixelBuffer<typename PixelConvertor::unpacked_type>*pb,const u8*p_in,u32 width,u32 height){pb->amove(0,0);const u32 divider=PixelConvertor::xpp*PixelConvertor::ypp;const u32 bcx=bitscanrev(width),bcy=bitscanrev(height);for(u32 y=0;y<height;y+=PixelConvertor::ypp){for(u32 x=0;x<width;x+=PixelConvertor::xpp){u8 p=p_in[(detwiddle[0][bcy][x]+detwiddle[1][bcx][y])/divider];PixelConvertor::Convert(pb,&vq_codebook[p*8]);pb->rmovex(PixelConvertor::xpp);}pb->rmovey(PixelConvertor::ypp);}}
static int clamp8(int a){return a<0?0:a>255?255:a;}
template<typename P> static u32 YUV422(int y,int u,int v){u-=128;v-=128;return P::pack(clamp8(y+v*11/8),clamp8(y-(u*11+v*22)/32),clamp8(y+u*110/64),255);}
template<typename Packer> struct ConvertTwiddleYUV{using unpacked_type=u32;static constexpr u32 xpp=2,ypp=2;static void Convert(PixelBuffer<u32>*pb,const u8*data){const u16*p=(const u16*)data;int Y0=p[0]>>8,Yu=p[0]&255,Y1=p[2]>>8,Yv=p[2]&255;pb->prel(0,0,YUV422<Packer>(Y0,Yu,Yv));pb->prel(1,0,YUV422<Packer>(Y1,Yu,Yv));Y0=p[1]>>8;Yu=p[1]&255;Y1=p[3]>>8;Yv=p[3]&255;pb->prel(0,1,YUV422<Packer>(Y0,Yu,Yv));pb->prel(1,1,YUV422<Packer>(Y1,Yu,Yv));}};
"""
CASES = r"""#include <assert.h>
#include <stdio.h>
#include <vector>
#include <chrono>
static uint32_t state=42;
static uint32_t rng(){return state=state*1664525u+1013904223u;}
template<typename Converter, void (*Convert)(PixelBuffer<u32>*,const u8*,u32,u32)> static size_t test(){
 size_t checks=0;
 alignas(16) u16 codebook[1024];
 vq_codebook=(const u8*)codebook;
 for(unsigned w=2;w<=1024;w*=2)for(unsigned h=2;h<=1024;h*=2)for(unsigned pattern=0;pattern<4;pattern++){
  const unsigned pitch=w+pattern+1;
  std::vector<u8> indices(w*h/4);
  for(unsigned i=0;i<1024;i++)codebook[i]=(u16)rng();
  for(unsigned i=0;i<indices.size();i++)indices[i]=pattern==0?0:pattern==1?i%256:pattern==2?(rng()>>24)&7:rng()>>24;
  std::vector<u32> a(pitch*h+2,0xdeadbeef),b=a;
  PixelBuffer<u32> pa{a.data()+1,pitch},pb{b.data()+1,pitch};
  texture_VQ<Converter>(&pa,indices.data(),w,h);
  Convert(&pb,indices.data(),w,h);
  assert(a==b);assert(pa.line==a.data()+1+pitch*h&&pb.line==b.data()+1+pitch*h);
  checks+=a.size();
 }
 return checks;
}
template<typename U> static size_t rgb(){return test<ConvertTwiddle<U>,ambient_texture_vq_rgb32<U>>();}
template<typename P> static size_t yuv(){return test<ConvertTwiddleYUV<P>,ambient_texture_vq_yuv32<P>>();}
int main(){init_twiddle();size_t checks=rgb<Unpacker1555_32<RGBAPacker>>()+rgb<Unpacker565_32<RGBAPacker>>()+rgb<Unpacker4444_32<RGBAPacker>>()+rgb<Unpacker1555_32<BGRAPacker>>()+rgb<Unpacker565_32<BGRAPacker>>()+rgb<Unpacker4444_32<BGRAPacker>>()+yuv<RGBAPacker>()+yuv<BGRAPacker>();printf("%zu checks passed\n",checks);}
"""

def kernel():
    entry = next(new for _, old, new in PATCHES["flycast"]
                 if old == "//Twiddle\nconst TexConvFP tex565_TW")
    return entry.split("//Twiddle\nconst TexConvFP tex565_TW", 1)[0]


class FlycastVqTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("c++")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "vq.cpp"
            path.write_text(HEADER + kernel() + CASES)
            binary = path.with_suffix("")
            subprocess.run([compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                            "-no-pie", str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=120)


if __name__ == "__main__":
    unittest.main()
