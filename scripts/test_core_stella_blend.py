"""Differential checks for Stella2014 mix and all phosphor persistence levels."""
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES
from test_core_handy_blend import MODEL


def helper():
    replacement = next(new for path, old, new in PATCHES["stella2014"]
                       if path == "libretro.cxx" and old == "#include <libretro.h>")
    return replacement[replacement.index("/* Resolve the palette"):]


EXTRA = r"""
#define EXTRA_OPS(T,V,S,N) \
static V vorrq_##S(V a,V b){for(unsigned i=0;i<N;i++)a.v[i]|=b.v[i];return a;} \
static V vmaxq_##S(V a,V b){for(unsigned i=0;i<N;i++)if(b.v[i]>a.v[i])a.v[i]=b.v[i];return a;} \
static V vmulq_n_##S(V a,T n){for(unsigned i=0;i<N;i++)a.v[i]=(T)(a.v[i]*n);return a;} \
static V vshlq_n_##S(V a,int n){for(unsigned i=0;i<N;i++)a.v[i]=(T)(a.v[i]<<n);return a;}
EXTRA_OPS(uint16_t,uint16x8_t,u16,8)
EXTRA_OPS(uint32_t,uint32x4_t,u32,4)
"""
SCENARIOS = r"""
#include <cassert>
#include <cstring>
#include <cstdio>
static uint32_t seed=1;
static uint32_t rnd(){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
template<unsigned P,typename T> static T reference(T a,T &b){
    T out;
    if(P==0){const T lsb=sizeof(T)==2?0x821:0x1010101;out=(a+b+((a^b)&lsb))>>1;b=a;return out;}
    const unsigned shift[3]={sizeof(T)==2?11u:16u,sizeof(T)==2?6u:8u,0};
    const unsigned mask=sizeof(T)==2?31:255;out=0;
    for(int c=0;c<3;c++){unsigned x=(a>>shift[c])&mask,y=(b>>shift[c])&mask;
        unsigned mixed=((x*(128-P))>>7)+((y*P)>>7);
        out|=(T)((mixed>x?mixed:x)<<shift[c]);}
    b=out;return out;
}
template<unsigned P> static int candidate(const uint8_t *in,const uint16_t *pal,uint16_t *prev,uint16_t *out,int n){
    return ambient_stella_blend16<P>(in,pal,prev,out,n);
}
template<unsigned P> static int candidate(const uint8_t *in,const uint32_t *pal,uint32_t *prev,uint32_t *out,int n){
    return ambient_stella_blend32<P>(in,pal,prev,out,n);
}
static unsigned cases;
template<unsigned P,typename T> static void run(){
    uint8_t in[300];T pal[256],prev[300],expected[300],out[300],referenceOut[300];
    for(int n=0;n<=257;n++)for(int offset=0;offset<8;offset++){
        for(int i=0;i<256;i++)pal[i]=(T)rnd();
        for(int i=0;i<300;i++){in[i]=(uint8_t)rnd();prev[i]=expected[i]=(T)rnd();out[i]=referenceOut[i]=(T)rnd();}
        for(int frame=0;frame<4;frame++){
            for(int i=offset;i<offset+n;i++)referenceOut[i]=reference<P>(pal[in[i]],expected[i]);
            int i=candidate<P>(in+offset,pal,prev+offset,out+offset,n);
            assert(i>=0 && i<=n);
            for(;i<n;i++)out[offset+i]=reference<P>(pal[in[offset+i]],prev[offset+i]);
            assert(!memcmp(prev,expected,sizeof prev));assert(!memcmp(out,referenceOut,sizeof out));++cases;
            for(int j=0;j<300;j++)in[j]=(uint8_t)rnd();
        }
    }
}
int main(){
    run<0,uint16_t>();run<83,uint16_t>();run<95,uint16_t>();run<109,uint16_t>();run<122,uint16_t>();
    run<0,uint32_t>();run<83,uint32_t>();run<95,uint32_t>();run<109,uint32_t>();run<122,uint32_t>();
    printf("%u frame comparisons passed\n",cases);
}
"""
PREAMBLE = "#include <stdint.h>\n"


class StellaBlendTest(unittest.TestCase):
    def test_differential(self):
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        native=platform.machine().lower() in {"aarch64","arm64"}
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"stella.cpp"
            for vector in (False,True):
                intrinsics=("#define AMBIENT_STELLA_NEON 1\n"+("#include <arm_neon.h>\n" if native else MODEL+EXTRA)) if vector else ""
                path.write_text(PREAMBLE+intrinsics+helper()+SCENARIOS)
                binary=path.with_suffix("")
                subprocess.run([cxx,"-std=c++11","-O2","-fsanitize=undefined","-fno-sanitize-recover=all",str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True)

    def test_arm_codegen(self):
        clang=shutil.which("clang++")
        if not clang:
            self.skipTest("clang++ unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"stella.cpp"
            path.write_text(PREAMBLE+"#define AMBIENT_STELLA_NEON 1\n#include <arm_neon.h>\n"+helper()+r"""
extern "C" int blend16(const uint8_t *in,const uint16_t *pal,uint16_t *prev,uint16_t *out,int n){return ambient_stella_blend16<83>(in,pal,prev,out,n);}
extern "C" int blend32(const uint8_t *in,const uint32_t *pal,uint32_t *prev,uint32_t *out,int n){return ambient_stella_blend32<122>(in,pal,prev,out,n);}
""")
            for target,flags,expected in (("aarch64-none-elf",[],("umax", ".8h", ".4s")),
                    ("armv7a-none-eabi",["-mfpu=neon", "-mfloat-abi=softfp"],("vmax.u16","vmax.u32"))):
                asm=path.with_suffix(".s")
                subprocess.run([clang,"--target="+target,*flags,"-ffreestanding","-std=c++11","-O2","-S",str(path),"-o",str(asm)],check=True)
                for token in expected:
                    self.assertIn(token,asm.read_text())


if __name__ == "__main__":
    unittest.main()
