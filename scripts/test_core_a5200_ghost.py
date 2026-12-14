"""Exact RGB565 persistence regression for a5200's production ghosting helper."""
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES


def helper():
    replacement = next(new for path, old, new in PATCHES["a5200"] if old.startswith("#define BLEND_FRAMES_GHOST(persistence)"))
    return replacement.split("\n#define BLEND_FRAMES_GHOST(persistence)", 1)[0]


MODEL = r"""
typedef struct { uint16_t v[8]; } uint16x8_t;
static uint16x8_t vdupq_n_u16(uint16_t x){uint16x8_t a;for(unsigned i=0;i<8;i++)a.v[i]=x;return a;}
static uint16x8_t vld1q_u16(const uint16_t *p){uint16x8_t a;for(unsigned i=0;i<8;i++)a.v[i]=p[i];return a;}
static void vst1q_u16(uint16_t *p,uint16x8_t a){for(unsigned i=0;i<8;i++)p[i]=a.v[i];}
#define BOP(name,op) static uint16x8_t name(uint16x8_t a,uint16x8_t b){for(unsigned i=0;i<8;i++)a.v[i]=(uint16_t)(op);return a;}
BOP(vandq_u16,a.v[i]&b.v[i])
BOP(vaddq_u16,a.v[i]+b.v[i])
BOP(vorrq_u16,a.v[i]|b.v[i])
BOP(vmaxq_u16,a.v[i]>b.v[i]?a.v[i]:b.v[i])
#define SOP(name,op) static uint16x8_t name(uint16x8_t a,unsigned n){for(unsigned i=0;i<8;i++)a.v[i]=(uint16_t)(op);return a;}
SOP(vshrq_n_u16,a.v[i]>>n)
SOP(vshlq_n_u16,(unsigned)a.v[i]<<n)
SOP(vmulq_n_u16,(unsigned)a.v[i]*n)
"""
SCENARIOS = r"""
#include <assert.h>
#include <stdio.h>
#include <string.h>
static uint16_t ref(uint16_t a,uint16_t b,unsigned p){
 unsigned ar=(a>>11)&31,ag=(a>>5)&63,ab=a&31,br=(b>>11)&31,bg=(b>>5)&63,bb=b&31;
 unsigned r=(ar*(128-p)+br*p)>>7,g=(ag*(128-p)+bg*p)>>7,blue=(ab*(128-p)+bb*p)>>7;
 return (uint16_t)(((r>ar?r:ar)<<11)|((g>ag?g:ag)<<5)|(blue>ab?blue:ab));
}
static uint32_t seed=1;static uint16_t rnd(void){seed=seed*1664525u+1013904223u;return (uint16_t)(seed>>16);}
int main(void){
 unsigned cases=0;uint16_t a[280],b[280],x[280],y[280];const unsigned ps[]={83,95,109,122};
 for(unsigned k=0;k<4;k++)for(unsigned n=0;n<=257;n++)for(unsigned off=0;off<8;off++){
   for(unsigned i=0;i<280;i++){a[i]=x[i]=rnd();b[i]=y[i]=rnd();}
   for(unsigned frame=0;frame<4;frame++){
     for(unsigned i=off;i<off+n;i++)x[i]=y[i]=ref(x[i],y[i],ps[k]);
     size_t i=ambient_a5200_ghost(a+off,b+off,n,ps[k]);assert(i<=n);
     for(;i<n;i++)a[off+i]=b[off+i]=ref(a[off+i],b[off+i],ps[k]);
     assert(!memcmp(a,x,sizeof a));assert(!memcmp(b,y,sizeof b));cases++;
     for(unsigned i=0;i<280;i++)a[i]=x[i]=rnd();
   }
 }
 for(unsigned k=0;k<4;k++)for(unsigned a0=0;a0<64;a0++)for(unsigned b0=0;b0<64;b0++){
   for(unsigned i=0;i<8;i++){a[i]=(uint16_t)(((a0&31)<<11)|(a0<<5)|(a0&31));b[i]=(uint16_t)(((b0&31)<<11)|(b0<<5)|(b0&31));x[i]=ref(a[i],b[i],ps[k]);}
   size_t i=ambient_a5200_ghost(a,b,8,ps[k]);for(;i<8;i++)a[i]=b[i]=ref(a[i],b[i],ps[k]);
   assert(!memcmp(a,x,16));assert(!memcmp(b,x,16));cases++;
 }
 printf("%u frame/channel comparisons passed\n",cases);
}
"""
PREAMBLE="#include <stdint.h>\n#include <stddef.h>\n"


class A5200GhostTest(unittest.TestCase):
    def test_differential(self):
        cc=shutil.which("cc")
        self.assertIsNotNone(cc)
        native=platform.machine().lower() in {"aarch64","arm64"}
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"ghost.c"
            for vector in (False,True):
                body=helper()
                if not vector or not native:
                    body=body.replace("#if defined(__ARM_NEON) || defined(__aarch64__)","#if "+str(int(vector)))
                path.write_text(PREAMBLE+(("#include <arm_neon.h>\n" if native else MODEL) if vector else "")+body+SCENARIOS)
                binary=path.with_suffix("")
                subprocess.run([cc,"-std=c99","-O2","-fsanitize=undefined","-fno-sanitize-recover=all",str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True)

    def test_arm_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"ghost.c"
            path.write_text(PREAMBLE+"#include <arm_neon.h>\n"+helper()+r"""
size_t ghost(uint16_t *a,uint16_t *b,size_t n){return ambient_a5200_ghost(a,b,n,109);}
""")
            for target,flags,expected in (("aarch64-none-elf",[],"umax"),("armv7a-none-eabi",["-mfpu=neon", "-mfloat-abi=softfp"],"vmax.u16")):
                asm=path.with_suffix(".s")
                subprocess.run([clang,"--target="+target,*flags,"-ffreestanding","-std=c99","-O2","-S",str(path),"-o",str(asm)],check=True)
                self.assertIn(expected,asm.read_text())


if __name__ == "__main__":
    unittest.main()
