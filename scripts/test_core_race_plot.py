"""Exhaustive full-row sprite/tile checks for the RACE NEON palette path."""
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES


def helper():
    new = next(new for path, old, new in PATCHES["race"]
               if path == "graphics.c" and old == '#include "race-memory.h"')
    return new[new.index("#ifdef AMBIENT_RACE_NEON"):]


MODEL = r"""
typedef struct { uint16_t v[8]; } uint16x8_t;
typedef struct { int16_t v[8]; } int16x8_t;
typedef struct { uint16_t v[4]; } uint16x4_t;
typedef struct { uint8_t v[8]; } uint8x8_t;
typedef struct { uint8_t v[16]; } uint8x16_t;
typedef struct { uint8x8_t val[2]; } uint8x8x2_t;
static uint16x8_t vdupq_n_u16(uint16_t n){uint16x8_t r;for(int i=0;i<8;i++)r.v[i]=n;return r;}
static int16x8_t vld1q_s16(const int16_t *p){int16x8_t r;for(int i=0;i<8;i++)r.v[i]=p[i];return r;}
static uint16x8_t vld1q_u16(const uint16_t *p){uint16x8_t r;for(int i=0;i<8;i++)r.v[i]=p[i];return r;}
static uint16x4_t vld1_u16(const uint16_t *p){uint16x4_t r;for(int i=0;i<4;i++)r.v[i]=p[i];return r;}
static uint16x8_t vshlq_u16(uint16x8_t a,int16x8_t b){for(int i=0;i<8;i++)a.v[i]>>=-b.v[i];return a;}
static uint16x8_t vandq_u16(uint16x8_t a,uint16x8_t b){for(int i=0;i<8;i++)a.v[i]&=b.v[i];return a;}
static uint8x8_t vmovn_u16(uint16x8_t a){uint8x8_t r;for(int i=0;i<8;i++)r.v[i]=(uint8_t)a.v[i];return r;}
static uint8x8_t vshl_n_u8(uint8x8_t a,int n){for(int i=0;i<8;i++)a.v[i]=(uint8_t)(a.v[i]<<n);return a;}
static uint8x8_t vreinterpret_u8_u16(uint16x4_t a){uint8x8_t r;for(int i=0;i<4;i++){r.v[2*i]=(uint8_t)a.v[i];r.v[2*i+1]=(uint8_t)(a.v[i]>>8);}return r;}
static uint8x8_t vtbl1_u8(uint8x8_t a,uint8x8_t b){uint8x8_t r;for(int i=0;i<8;i++)r.v[i]=b.v[i]<8?a.v[b.v[i]]:0;return r;}
static uint8x8_t vdup_n_u8(uint8_t n){uint8x8_t r;for(int i=0;i<8;i++)r.v[i]=n;return r;}
static uint8x8_t vadd_u8(uint8x8_t a,uint8x8_t b){for(int i=0;i<8;i++)a.v[i]=(uint8_t)(a.v[i]+b.v[i]);return a;}
static uint8x8x2_t vzip_u8(uint8x8_t a,uint8x8_t b){uint8x8x2_t r;for(int i=0;i<8;i++){r.val[i/4].v[(i%4)*2]=a.v[i];r.val[i/4].v[(i%4)*2+1]=b.v[i];}return r;}
static uint8x16_t vcombine_u8(uint8x8_t a,uint8x8_t b){uint8x16_t r;for(int i=0;i<8;i++){r.v[i]=a.v[i];r.v[i+8]=b.v[i];}return r;}
static uint16x8_t vreinterpretq_u16_u8(uint8x16_t a){uint16x8_t r;for(int i=0;i<8;i++)r.v[i]=(uint16_t)(a.v[2*i]|(a.v[2*i+1]<<8));return r;}
static uint16x8_t vceqq_u16(uint16x8_t a,uint16x8_t b){for(int i=0;i<8;i++)a.v[i]=a.v[i]==b.v[i]?65535:0;return a;}
static uint16x8_t vbslq_u16(uint16x8_t m,uint16x8_t a,uint16x8_t b){for(int i=0;i<8;i++)a.v[i]=(a.v[i]&m.v[i])|(b.v[i]&~m.v[i]);return a;}
static void vst1q_u16(uint16_t *p,uint16x8_t a){for(int i=0;i<8;i++)p[i]=a.v[i];}
"""
SCENARIOS = r"""
#include <assert.h>
#include <string.h>
#include <stdio.h>
static uint32_t seed=1;
static uint16_t rnd(void){seed=seed*1664525u+1013904223u;return (uint16_t)(seed>>16);}
int main(void){
    unsigned cases=0;
    for(unsigned pattern=0;pattern<65536;pattern++) for(int flip=0;flip<2;flip++) for(unsigned offset=1;offset<=3;offset++){
        uint16_t a[16],b[16],pal[4];
        for(int i=0;i<4;i++)pal[i]=rnd();
        for(int i=0;i<16;i++)a[i]=rnd();
        memcpy(b,a,sizeof a);
        for(unsigned x=0;x<8;x++){
            unsigned shift=flip?2*x:14-2*x;
            unsigned index=(pattern>>shift)&3u;
            if(index)a[offset+x]=pal[index];
        }
        ambient_race_plot8(b+offset,pal,(uint16_t)pattern,flip);
        assert(!memcmp(a,b,sizeof a));++cases;
    }
    printf("%u tile/sprite row comparisons passed\n",cases);
}
"""
PREAMBLE = "#include <stdint.h>\n#define AMBIENT_RACE_NEON 1\n"


class RacePlotTest(unittest.TestCase):
    def test_all_patterns(self):
        cc=shutil.which("cc")
        self.assertIsNotNone(cc)
        native=platform.machine().lower() in {"aarch64","arm64"}
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"race.c"
            path.write_text(PREAMBLE+("#include <arm_neon.h>\n" if native else MODEL)+helper()+SCENARIOS)
            binary=path.with_suffix("")
            subprocess.run([cc,"-std=c99","-O2","-fsanitize=undefined","-fno-sanitize-recover=all",str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)

    def test_arm_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"race.c"
            path.write_text(PREAMBLE+"#include <arm_neon.h>\n"+helper()+r"""
void plot(uint16_t *dst,const uint16_t *pal,uint16_t pattern,int flip){ambient_race_plot8(dst,pal,pattern,flip);}
""")
            for target,flags,expected in (("aarch64-none-elf",[],("tbl","bsl")),
                    ("armv7a-none-eabi",["-mfpu=neon", "-mfloat-abi=softfp"],("vtbl.8","vbsl"))):
                asm=path.with_suffix(".s")
                subprocess.run([clang,"--target="+target,*flags,"-ffreestanding","-std=c99","-O2","-S",str(path),"-o",str(asm)],check=True)
                for token in expected:
                    self.assertIn(token,asm.read_text())


if __name__ == "__main__":
    unittest.main()
