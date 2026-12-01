"""Check both NEON table lookup variants and scalar monochrome scanout."""
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (WSWAN_MONO_HEAD_NEW, WSWAN_MONO_SCAN_OLD, WSWAN_MONO_SCAN_NEW)

MODEL = "#include <stdint.h>\n#include <stdbool.h>\n#include <string.h>\n#include <stdio.h>\n#include <assert.h>\ntypedef uint32_t uint32;\ntypedef uint16_t uint16;\ntypedef uint8_t uint8;\n#if defined(AMBIENT_TEST_REQUIRE_NATIVE_NEON) && (!defined(__ARM_NEON) && !defined(__ARM_NEON__))\n#error Native NEON required by ARM64 CI\n#endif\n#if defined(AMBIENT_TEST_REQUIRE_NATIVE_NEON) && (!defined(__BYTE_ORDER__) || __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__)\n#error Little-endian NEON required by ARM64 CI\n#endif\n#ifdef AMBIENT_TEST_NEON_MODEL\n#define AMBIENT_WS_MONO_NEON 1\n#if AMBIENT_TEST_NEON_MODEL == 64\n#define AMBIENT_WS_MONO_TBL64 1\n#endif\ntypedef struct {uint8 v[16];} uint8x16_t;\ntypedef struct {uint8x16_t val[2];} uint8x16x2_t;\ntypedef struct {uint8x16_t val[4];} uint8x16x4_t;\nstatic inline uint8x16_t vld1q_u8(const uint8 *p){uint8x16_t a;memcpy(a.v,p,16);return a;}\nstatic inline uint8x16x4_t vld4q_u8(const uint8 *p){uint8x16x4_t a;for(unsigned i=0;i<16;i++)for(unsigned j=0;j<4;j++)a.val[j].v[i]=p[4*i+j];return a;}\nstatic inline void vst2q_u8(uint8 *p,uint8x16x2_t a){for(unsigned i=0;i<16;i++)for(unsigned j=0;j<2;j++)p[2*i+j]=a.val[j].v[i];}\nstatic inline void vst4q_u8(uint8 *p,uint8x16x4_t a){for(unsigned i=0;i<16;i++)for(unsigned j=0;j<4;j++)p[4*i+j]=a.val[j].v[i];}\nstatic inline uint8x16_t vdupq_n_u8(uint8 x){uint8x16_t a;memset(a.v,x,16);return a;}\nstatic inline uint8x16_t vandq_u8(uint8x16_t a,uint8x16_t b){for(unsigned i=0;i<16;i++)a.v[i]&=b.v[i];return a;}\n#ifdef AMBIENT_WS_MONO_TBL64\nstatic inline uint8x16_t vqtbl1q_u8(uint8x16_t t,uint8x16_t x){for(unsigned i=0;i<16;i++)x.v[i]=x.v[i]<16?t.v[x.v[i]]:0;return x;}\n#else\ntypedef struct {uint8 v[8];} uint8x8_t;\ntypedef struct {uint8x8_t val[2];} uint8x8x2_t;\nstatic inline uint8x8_t vget_low_u8(uint8x16_t a){uint8x8_t b;memcpy(b.v,a.v,8);return b;}\nstatic inline uint8x8_t vget_high_u8(uint8x16_t a){uint8x8_t b;memcpy(b.v,a.v+8,8);return b;}\nstatic inline uint8x16_t vcombine_u8(uint8x8_t a,uint8x8_t b){uint8x16_t c;memcpy(c.v,a.v,8);memcpy(c.v+8,b.v,8);return c;}\nstatic inline uint8x8_t vtbl2_u8(uint8x8x2_t t,uint8x8_t x){for(unsigned i=0;i<8;i++){uint8 k=x.v[i];x.v[i]=k<16?t.val[k>>3].v[k&7]:0;}return x;}\n#endif\n#endif\n"
WRAPPER = "static void NAME(uint16 *target,int depth,const uint8 *b_bg)\n{\n    unsigned l=0;\n    (void)l;\nBLOCK}\n"
HARNESS = "static uint32 seed=0x9e3779b9u;\nstatic uint32 rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}\nstatic union {uint32 align;uint16 u16[456];uint32 u32[228];} a,b;\nint main(void){\n    const int depths[]={15,16,24,17};\n    unsigned count=0;\n    for(unsigned iteration=0;iteration<4096;iteration++){\n        uint8 pixels[256];\n        for(unsigned i=0;i<16;i++)ColorMapG[i]=rnd();\n        for(unsigned i=0;i<256;i++)pixels[i]=(uint8)(iteration+i);\n        for(unsigned d=0;d<4;d++){\n            memset(&a,0xa5,sizeof a);memset(&b,0xa5,sizeof b);\n            OldScan(a.u16+2,depths[d],pixels);NewScan(b.u16+2,depths[d],pixels);\n            assert(!memcmp(&a,&b,sizeof a));++count;\n        }\n        /* Also exercise a random row, rather than only sequential colors. */\n        for(unsigned i=0;i<256;i++)pixels[i]=rnd();\n        for(unsigned d=0;d<4;d++){\n            memset(&a,0x5a,sizeof a);memset(&b,0x5a,sizeof b);\n            OldScan(a.u16+2,depths[d],pixels);NewScan(b.u16+2,depths[d],pixels);\n            assert(!memcmp(&a,&b,sizeof a));++count;\n        }\n    }\n    printf(\"%u scanlines, full palette/guard comparison\\n\",count);\n    return 0;\n}\n"


class WonderSwanMonoTest(unittest.TestCase):
    def test_exact_mono_scanout(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        source = (MODEL + WSWAN_MONO_HEAD_NEW +
                  WRAPPER.replace("NAME", "OldScan").replace("BLOCK", WSWAN_MONO_SCAN_OLD) +
                  WRAPPER.replace("NAME", "NewScan").replace("BLOCK", WSWAN_MONO_SCAN_NEW) +
                  HARNESS)
        required = os.environ.get("AMBIENT_REQUIRE_NATIVE_NEON") == "1"
        variants = [["-DAMBIENT_TEST_REQUIRE_NATIVE_NEON=1"]] if required else [[]]
        if not required and platform.machine().lower() not in ("aarch64", "arm64", "armv7l", "armv8l"):
            variants.extend([["-DAMBIENT_TEST_NEON_MODEL=64"], ["-DAMBIENT_TEST_NEON_MODEL=32"]])
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "mono.c"
            exe = path.with_suffix("")
            path.write_text(source)
            for flags in variants:
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                                    "-fsanitize=undefined", "-fno-sanitize-recover=all",
                                    *flags, str(path), "-o", str(exe)], check=True)
                    subprocess.run([str(exe)], check=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
