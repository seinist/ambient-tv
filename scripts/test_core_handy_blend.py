"""Differential and codegen tests for Handy's nine LCD ghosting modes."""
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES


def helper():
    replacement = PATCHES["handy"][0][2]
    return replacement.split("\n\nstatic void lcd_ghosting_apply_2frames_555", 1)[0]


MODEL = r"""
template<typename T, unsigned N> struct lanes { T v[N]; };
typedef lanes<uint16_t,8> uint16x8_t;
typedef lanes<uint32_t,4> uint32x4_t;
#define OPS(T,V,S,N) \
static V vdupq_n_##S(T x) { V r; for(unsigned i=0;i<N;i++)r.v[i]=x;return r;} \
static V vld1q_##S(const T *p) { V r;for(unsigned i=0;i<N;i++)r.v[i]=p[i];return r;} \
static void vst1q_##S(T *p,V x) {for(unsigned i=0;i<N;i++)p[i]=x.v[i];} \
static V vandq_##S(V a,V b) {V r;for(unsigned i=0;i<N;i++)r.v[i]=a.v[i]&b.v[i];return r;} \
static V veorq_##S(V a,V b) {V r;for(unsigned i=0;i<N;i++)r.v[i]=a.v[i]^b.v[i];return r;} \
static V vbicq_##S(V a,V b) {V r;for(unsigned i=0;i<N;i++)r.v[i]=a.v[i]&~b.v[i];return r;} \
static V vaddq_##S(V a,V b) {V r;for(unsigned i=0;i<N;i++)r.v[i]=a.v[i]+b.v[i];return r;} \
static V vsubq_##S(V a,V b) {V r;for(unsigned i=0;i<N;i++)r.v[i]=a.v[i]-b.v[i];return r;} \
static V vshrq_n_##S(V a,int n) {V r;for(unsigned i=0;i<N;i++)r.v[i]=a.v[i]>>n;return r;}
OPS(uint16_t,uint16x8_t,u16,8)
OPS(uint32_t,uint32x4_t,u32,4)
"""

SCENARIOS = r"""
#include <cassert>
#include <cstring>
#include <cstdio>
static uint32_t seed=1;
static uint32_t random32() {seed=seed*1664525u+1013904223u;return seed;}
template<typename T> static T floor_ref(T a,T b,T mask) {return (a+b-((a^b)&mask))>>1;}
template<typename T> static T ceil_ref(T a,T b,T mask) {return (a+b+((a^b)&mask))>>1;}
template<unsigned F, typename T> static void reference(T *a,T *b,T *c,T *d,size_t n,T m) {
  for(size_t i=0;i<n;i++) {
    T va=a[i],vb=b[i],ab=floor_ref(va,vb,m),mix=ab;
    if(F>=3) {T vc=c[i],bc=floor_ref(vb,vc,m);mix=ceil_ref(ab,bc,m);
      if(F==4){mix=ceil_ref(ceil_ref(bc,floor_ref(vc,d[i],m),m),ab,m);d[i]=vc;}c[i]=vb;}
    b[i]=va;a[i]=mix;
  }
}
static unsigned cases=0;
template<unsigned F,typename T> static void run(T mask) {
  T a[4][300],b[4][300];
  for(unsigned n=0;n<=257;n++) for(unsigned offset=0;offset<8;offset++) {
    for(unsigned f=0;f<4;f++) for(unsigned i=0;i<300;i++) a[f][i]=(T)random32();
    memcpy(b,a,sizeof a);
    for(unsigned frame=0;frame<4;frame++) {
      reference<F>(a[0]+offset,a[1]+offset,a[2]+offset,a[3]+offset,n,mask);
      ambient_handy_blend<F>(b[0]+offset,b[1]+offset,F>=3?b[2]+offset:(T*)0,F==4?b[3]+offset:(T*)0,n,mask);
      assert(!memcmp(a,b,sizeof a));++cases;
      for(unsigned i=0;i<300;i++)a[0][i]=b[0][i]=(T)random32();
    }
  }
}
int main() {
  run<2>((uint16_t)0x521);run<3>((uint16_t)0x521);run<4>((uint16_t)0x521);
  run<2>((uint16_t)0x821);run<3>((uint16_t)0x821);run<4>((uint16_t)0x821);
  run<2>((uint32_t)0x10101);run<3>((uint32_t)0x10101);run<4>((uint32_t)0x10101);
  printf("%u frame comparisons passed\n",cases);
}
"""

PREAMBLE = "#include <stdint.h>\n#include <stddef.h>\n#define AMBIENT_HANDY_NEON 1\n"


class HandyBlendTest(unittest.TestCase):
    def test_differential(self):
        cxx = shutil.which("c++")
        self.assertIsNotNone(cxx)
        native = platform.machine().lower() in {"aarch64", "arm64"}
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "handy.cpp"
            path.write_text(PREAMBLE + ("#include <arm_neon.h>\n" if native else MODEL) + helper() + SCENARIOS)
            binary = path.with_suffix("")
            subprocess.run([cxx, "-std=c++11", "-O2", "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)

    def test_arm_codegen(self):
        clang = shutil.which("clang++")
        if not clang:
            self.skipTest("clang++ unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "handy.cpp"
            path.write_text(PREAMBLE + "#include <arm_neon.h>\n" + helper() + r"""
extern "C" void blend16(uint16_t *a,uint16_t *b,uint16_t *c,uint16_t *d,size_t n) {
    ambient_handy_blend<4>(a,b,c,d,n,(uint16_t)0x821);
}
extern "C" void blend32(uint32_t *a,uint32_t *b,uint32_t *c,uint32_t *d,size_t n) {
    ambient_handy_blend<4>(a,b,c,d,n,(uint32_t)0x10101);
}
""")
            for target, flags, expected in (
                ("aarch64-none-elf", [], (".8h", ".4s")),
                ("armv7a-none-eabi", ["-mfpu=neon", "-mfloat-abi=softfp"], ("vld1.16", "vld1.32")),
            ):
                asm = path.with_suffix(".s")
                subprocess.run([clang, "--target=" + target, *flags, "-ffreestanding", "-std=c++11",
                                "-O2", "-S", str(path), "-o", str(asm)], check=True)
                text = asm.read_text()
                for token in expected:
                    self.assertIn(token, text)


if __name__ == "__main__":
    unittest.main()
