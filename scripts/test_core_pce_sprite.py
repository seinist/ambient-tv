"""Verify the exact PCE Fast NEON sprite helper with a native or portable lane model."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (PCE_SPRITE_HEADER_OLD, PCE_SPRITE_HEADER_NEW,
                                  PCE_SPRITE_LOOP_NEW, patched_sources)

MODEL = "#include <stdint.h>\n#include <stdbool.h>\n#include <string.h>\n#include <assert.h>\n#include <stdio.h>\ntypedef int32_t int32;\ntypedef uint32_t uint32;\ntypedef uint16_t uint16;\ntypedef uint8_t uint8;\n#define INLINE inline\n#if defined(AMBIENT_TEST_REQUIRE_NATIVE_NEON) && !defined(__ARM_NEON) && !defined(__ARM_NEON__)\n#error Native NEON required by ARM64 CI\n#endif\n#if !defined(__ARM_NEON) && !defined(__ARM_NEON__)\n#define AMBIENT_PCE_NEON 1\ntypedef struct {uint8_t v[16];} uint8x16_t;\ntypedef struct {uint8_t v[8];} uint8x8_t;\ntypedef struct {uint16_t v[8];} uint16x8_t;\nstatic inline uint8x16_t vld1q_u8(const uint8_t *p){uint8x16_t r;memcpy(r.v,p,16);return r;}\nstatic inline uint8x16_t vrev64q_u8(uint8x16_t a){uint8x16_t r;for(unsigned i=0;i<16;++i)r.v[i]=a.v[(i&8)+(7-(i&7))];return r;}\nstatic inline uint8x16_t vextq_u8(uint8x16_t a,uint8x16_t b,int n){uint8x16_t r;for(int i=0;i<16;++i)r.v[i]=i+n<16?a.v[i+n]:b.v[i+n-16];return r;}\nstatic inline uint8x8_t vget_low_u8(uint8x16_t a){uint8x8_t r;memcpy(r.v,a.v,8);return r;}\nstatic inline uint8x8_t vget_high_u8(uint8x16_t a){uint8x8_t r;memcpy(r.v,a.v+8,8);return r;}\nstatic inline uint16x8_t vmovl_u8(uint8x8_t a){uint16x8_t r;for(unsigned i=0;i<8;++i)r.v[i]=a.v[i];return r;}\nstatic inline uint16x8_t vdupq_n_u16(uint16_t a){uint16x8_t r;for(unsigned i=0;i<8;++i)r.v[i]=a;return r;}\nstatic inline uint16x8_t vld1q_u16(const uint16_t *p){uint16x8_t r;memcpy(r.v,p,16);return r;}\nstatic inline void vst1q_u16(uint16_t *p,uint16x8_t a){memcpy(p,a.v,16);}\nstatic inline uint16x8_t vceqq_u16(uint16x8_t a,uint16x8_t b){uint16x8_t r;for(unsigned i=0;i<8;++i)r.v[i]=a.v[i]==b.v[i]?65535:0;return r;}\nstatic inline uint16x8_t vorrq_u16(uint16x8_t a,uint16x8_t b){uint16x8_t r;for(unsigned i=0;i<8;++i)r.v[i]=a.v[i]|b.v[i];return r;}\nstatic inline uint16x8_t vbslq_u16(uint16x8_t m,uint16x8_t a,uint16x8_t b){uint16x8_t r;for(unsigned i=0;i<8;++i)r.v[i]=(m.v[i]&a.v[i])|((uint16_t)~m.v[i]&b.v[i]);return r;}\n#endif\n"
HARNESS = "static uint32_t seed=0x9e3779b9u;\nstatic uint32_t rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}\nint main(void){\n    for(int end=-2;end<=520;++end)\n        for(int pos=-32;pos<=540;++pos)\n            assert(ambient_pce_visible_sprite(pos,end)==(pos>=0 && pos+16<=end));\n    for(unsigned mask=0;mask<65536;++mask){\n        uint8_t src[16];\n        for(unsigned i=0;i<16;++i)src[i]=(mask&(1u<<i))?1+rnd()%15:0;\n        for(unsigned flip=0;flip<2;++flip)\n            for(unsigned priority=0;priority<2;++priority){\n                uint16_t a[20],b[20];\n                const unsigned offset=1+(mask&1);\n                const uint32_t prio=0x100u|((rnd()&15)<<4)|(priority?0x8000:0);\n                for(unsigned i=0;i<20;++i)a[i]=b[i]=(uint16_t)rnd();\n                int x_second=flip?0:15,increment=flip?1:-1;\n                for(int x=0;x<16;++x,x_second+=increment){\n                    const uint32_t raw_pixel=src[x_second];\n                    if(raw_pixel)a[offset+x]=(uint16_t)(raw_pixel|prio);\n                }\n                ambient_pce_blend_sprite(b+offset,src,prio,flip);\n                assert(!memcmp(a,b,sizeof a));\n            }\n    }\n    puts(\"262144 sprite cases and 299679 range checks\");return 0;\n}\n"


class PceSpriteTest(unittest.TestCase):
    def test_exact_sprite_blend(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        helper = PCE_SPRITE_HEADER_NEW[len(PCE_SPRITE_HEADER_OLD):].lstrip("\n")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "sprite.c"
            exe = path.with_suffix("")
            path.write_text(MODEL + helper + HARNESS)
            required = ["-DAMBIENT_TEST_REQUIRE_NATIVE_NEON=1"] if os.environ.get(
                "AMBIENT_REQUIRE_NATIVE_NEON") == "1" else []
            subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            *required, "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)

    def test_source_evidence_and_guard(self):
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            for profile in ("optimized", "optimized-a57"):
                self.assertIn("mednafen/pce_fast/vdc.c", patched_sources("mednafen_pce_fast", abi, profile))
            self.assertNotIn("mednafen/pce_fast/vdc.c", patched_sources("mednafen_pce_fast", abi, "baseline"))
        self.assertIn("if(ambient_pce_visible_sprite(pos, end))", PCE_SPRITE_LOOP_NEW)
        self.assertIn("increment == 1", PCE_SPRITE_LOOP_NEW)


if __name__ == "__main__":
    unittest.main()
