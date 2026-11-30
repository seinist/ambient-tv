"""Run exact WonderSwan BG/FG tile blend replacements including all masks."""
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (WSWAN_COLOR_HEAD_OLD, WSWAN_COLOR_HEAD_NEW,
                                  WSWAN_COLOR_BG_OLD, WSWAN_COLOR_BG_NEW,
                                  WSWAN_COLOR_FG_OLD, WSWAN_COLOR_FG_NEW, patched_sources)

MODEL = "#include <stdint.h>\n#include <stdbool.h>\n#include <stddef.h>\n#include <string.h>\n#include <assert.h>\n#include <stdio.h>\ntypedef uint8_t uint8;\ntypedef uint32_t uint32;\n#if defined(AMBIENT_TEST_REQUIRE_NATIVE_NEON) && !defined(__ARM_NEON) && !defined(__ARM_NEON__)\n#error Native NEON required by ARM64 CI\n#endif\n#ifdef AMBIENT_TEST_NEON_MODEL\n#define AMBIENT_WS_TILE_NEON 1\ntypedef struct { uint8 v[8]; } uint8x8_t;\nstatic inline uint8x8_t vld1_u8(const uint8 *p){uint8x8_t a;memcpy(a.v,p,8);return a;}\nstatic inline void vst1_u8(uint8 *p,uint8x8_t a){memcpy(p,a.v,8);}\nstatic inline uint8x8_t vdup_n_u8(uint8 x){uint8x8_t a;memset(a.v,x,8);return a;}\nstatic inline uint8x8_t vtst_u8(uint8x8_t a,uint8x8_t b){for(unsigned i=0;i<8;i++)a.v[i]=(a.v[i]&b.v[i])?255:0;return a;}\nstatic inline uint8x8_t vand_u8(uint8x8_t a,uint8x8_t b){for(unsigned i=0;i<8;i++)a.v[i]&=b.v[i];return a;}\nstatic inline uint8x8_t vorr_u8(uint8x8_t a,uint8x8_t b){for(unsigned i=0;i<8;i++)a.v[i]|=b.v[i];return a;}\nstatic inline uint8x8_t vbsl_u8(uint8x8_t m,uint8x8_t a,uint8x8_t b){for(unsigned i=0;i<8;i++)a.v[i]=(m.v[i]&a.v[i])|((uint8)~m.v[i]&b.v[i]);return a;}\n#endif\n"
WRAPPER = "static void NAME(uint8 *b_bg,uint8 *b_bg_pal,const uint8 *wsTileRow,\n                 unsigned adrbuf,unsigned palette,int wsVMode,const bool *in_window)\n{\n    (void)in_window;\nBLOCK\n}\n"
HARNESS = "static uint32 rng=0x9e3779b9u;\nstatic uint32 rnd(void){rng^=rng<<13;rng^=rng>>17;rng^=rng<<5;return rng;}\nint main(void){\n    unsigned count=0;\n    for(unsigned mask=0;mask<256;++mask)\n      for(unsigned win=0;win<256;++win){\n        uint8 row[8];bool window[32];\n        const unsigned offset=1+(mask&7);\n        memset(window,0,sizeof window);\n        for(unsigned x=0;x<8;++x){row[x]=(mask&(1u<<x))?(uint8)(1+rnd()%15):0;window[offset+x]=!!(win&(1u<<x));}\n        for(unsigned palette=0;palette<16;++palette){\n          for(int mode=1;mode<=7;mode+=6){\n            uint8 a[32],b[32],p[32],q[32];\n            for(unsigned x=0;x<32;++x){a[x]=b[x]=(uint8)rnd();p[x]=q[x]=(uint8)rnd();}\n            OldBG(a,p,row,offset,palette,mode,window);NewBG(b,q,row,offset,palette,mode,window);\n            assert(!memcmp(a,b,sizeof a)&&!memcmp(p,q,sizeof p));\n            OldFG(a,p,row,offset,palette,mode,window);NewFG(b,q,row,offset,palette,mode,window);\n            assert(!memcmp(a,b,sizeof a)&&!memcmp(p,q,sizeof p));\n            count+=2;\n          }\n        }\n      }\n    printf(\"%u tile blends with complete pixel/palette/guard comparisons\\n\",count);\n    return 0;\n}\n"


class WonderSwanColorTileTest(unittest.TestCase):
    def test_exact_color_tile_composition(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        helper = WSWAN_COLOR_HEAD_NEW[:-len(WSWAN_COLOR_HEAD_OLD)]
        source = MODEL + helper
        for name, block in (("OldBG", WSWAN_COLOR_BG_OLD), ("NewBG", WSWAN_COLOR_BG_NEW),
                            ("OldFG", WSWAN_COLOR_FG_OLD), ("NewFG", WSWAN_COLOR_FG_NEW)):
            source += WRAPPER.replace("NAME", name).replace("BLOCK", block)
        required = os.environ.get("AMBIENT_REQUIRE_NATIVE_NEON") == "1"
        variants = [["-DAMBIENT_TEST_REQUIRE_NATIVE_NEON=1"]] if required else [[]]
        if not required and platform.machine().lower() not in ("aarch64", "arm64", "armv7l", "armv8l"):
            variants.append(["-DAMBIENT_TEST_NEON_MODEL=1"])
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "tile.c"
            exe = path.with_suffix("")
            path.write_text(source + HARNESS)
            for flags in variants:
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                                    "-fsanitize=undefined", "-fno-sanitize-recover=all",
                                    *flags, str(path), "-o", str(exe)], check=True)
                    subprocess.run([str(exe)], check=True, timeout=90)

    def test_source_evidence(self):
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            for profile in ("optimized", "optimized-a57"):
                self.assertIn("mednafen/wswan/gfx.c", patched_sources("mednafen_wswan", abi, profile))
            self.assertNotIn("mednafen/wswan/gfx.c", patched_sources("mednafen_wswan", abi, "baseline"))


if __name__ == "__main__":
    unittest.main()
