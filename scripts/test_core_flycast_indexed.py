"""Flycast PAL4/PAL8 GPU index textures: exact row order and pitch."""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

HEADER = r"""#include <cstdint>
#include <cstring>
#include <cstdio>
#include <cassert>
#include <vector>
#include <chrono>
#include <algorithm>
using u8=uint8_t;using u16=uint16_t;using u32=uint32_t;
u32 detwiddle[2][11][1024];
static u32 twiddle_slow(u32 x,u32 y,u32 xs,u32 ys){u32 rv=0,sh=0;xs>>=1;ys>>=1;while(xs||ys){if(ys){rv|=(y&1)<<sh++;ys>>=1;y>>=1;}if(xs){rv|=(x&1)<<sh++;xs>>=1;x>>=1;}}return rv;}
static void init_twiddle(){for(u32 s=0;s<11;s++)for(u32 i=0;i<1024;i++){detwiddle[0][s][i]=twiddle_slow(i,0,1024,1u<<s);detwiddle[1][s][i]=twiddle_slow(0,i,1u<<s,1024);}}
static u32 bitscanrev(u32 n){return 31-__builtin_clz(n);}
template<typename P> struct PixelBuffer{P* mip;u32 pitch;P* line=nullptr;P* pixel=nullptr;P* data(u32 x,u32 y){return mip+y*pitch+x;}void amove(u32 x,u32 y){line=mip+y*pitch;pixel=line+x;}void prel(u32 x,u32 y,P v){pixel[y*pitch+x]=v;}void rmovex(u32 n){pixel+=n;}void rmovey(u32 n){line+=pitch*n;pixel=line;}};
template<typename P>struct UnpackerNop{using unpacked_type=P;static P unpack(P x){return x;}};
template<typename U>struct ConvertTwiddlePal4{using unpacked_type=typename U::unpacked_type;static constexpr u32 xpp=4,ypp=4;static void Convert(PixelBuffer<unpacked_type>*pb,const u8*d){for(unsigned x=0;x<4;x+=2)for(unsigned y=0;y<4;y+=2)for(unsigned i=0;i<2;i++){u8 p=*d++;pb->prel(x+i,y,U::unpack(p&15));pb->prel(x+i,y+1,U::unpack(p>>4));}}};
template<typename U>struct ConvertTwiddlePal8{using unpacked_type=typename U::unpacked_type;static constexpr u32 xpp=2,ypp=4;static void Convert(PixelBuffer<unpacked_type>*pb,const u8*d){for(unsigned y=0;y<4;y+=2)for(unsigned x=0;x<2;x++){pb->prel(x,y,U::unpack(*d++));pb->prel(x,y+1,U::unpack(*d++));}}};
template<typename C>void texture_TW(PixelBuffer<typename C::unpacked_type>*pb,const u8*in,u32 width,u32 height){pb->amove(0,0);const u32 divider=C::xpp*C::ypp,bcx=bitscanrev(width),bcy=bitscanrev(height);for(u32 y=0;y<height;y+=C::ypp){for(u32 x=0;x<width;x+=C::xpp){C::Convert(pb,in+((detwiddle[0][bcy][x]+detwiddle[1][bcx][y])/divider)*8);pb->rmovex(C::xpp);}pb->rmovey(C::ypp);}}
"""
CASES = r"""static u32 state=12;static u32 rng(){state=state*1664525u+1013904223u;return state;}
template<bool Four>void baseline(PixelBuffer<u8>*pb,const u8*p,u32 w,u32 h){if constexpr(Four)texture_TW<ConvertTwiddlePal4<UnpackerNop<u8>>>(pb,p,w,h);else texture_TW<ConvertTwiddlePal8<UnpackerNop<u8>>>(pb,p,w,h);}
template<bool Four>size_t test(){size_t checks=0;for(unsigned w=Four?4:2;w<=1024;w*=2)for(unsigned h=4;h<=1024;h*=2)for(unsigned n=0;n<8;n++){unsigned pitch=w+n+1;std::vector<u8> in(w*h/(Four?2:1)+n),a(pitch*h+2,0xa5),b=a;for(auto& x:in)x=rng()>>24;PixelBuffer<u8> pa{a.data()+1,pitch},pb{b.data()+1,pitch};baseline<Four>(&pa,in.data()+n,w,h);ambient_texture_indexed<Four>(&pb,in.data()+n,w,h);assert(a==b);assert(pa.line==a.data()+1+pitch*h&&pb.line==b.data()+1+pitch*h);checks+=a.size();}return checks;}
static volatile unsigned sink;
template<bool Four,bool Cached>__attribute__((noinline)) double bench(unsigned w,unsigned h,const std::vector<u8>& in,std::vector<u8>& out){auto start=std::chrono::steady_clock::now();for(unsigned i=0;i<256u*256u*128/(w*h);i++){PixelBuffer<u8> pb{out.data(),w};if constexpr(Cached)ambient_texture_indexed<Four>(&pb,in.data(),w,h);else baseline<Four>(&pb,in.data(),w,h);sink=out[i%(w*h)];}return std::chrono::duration<double>(std::chrono::steady_clock::now()-start).count();}
template<bool Four>void runbench(){for(unsigned w:{32u,64u,128u,256u,512u}){std::vector<u8> in(w*w/(Four?2:1)),out(w*w);for(auto& x:in)x=rng()>>24;double a[5],b[5];for(unsigned i=0;i<5;i++){a[i]=bench<Four,false>(w,w,in,out);b[i]=bench<Four,true>(w,w,in,out);}std::sort(a,a+5);std::sort(b,b+5);printf("PAL%d %u %.3fx\n",Four?4:8,w,a[2]/b[2]);}}
int main(int argc,char**){init_twiddle();if(argc==1)printf("%zu checks passed\n",test<true>()+test<false>());else{runbench<true>();runbench<false>();}}
"""

def kernel():
    entry = next(new for _, old, new in PATCHES["flycast"]
                 if old == "// Palette\nconst TexConvFP texPAL4_TW")
    return entry.split("// Palette\nconst TexConvFP texPAL4_TW", 1)[0]


class FlycastIndexedTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("c++")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "indexed.cpp"
            path.write_text(HEADER + kernel() + CASES)
            binary = path.with_suffix("")
            subprocess.run([compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                            "-no-pie", str(path), "-o", str(binary)], check=True)
            env = dict(os.environ)
            env.setdefault("ASAN_OPTIONS", "quarantine_size_mb=16")
            subprocess.run([str(binary)], env=env, check=True, timeout=120)


if __name__ == "__main__":
    unittest.main()
