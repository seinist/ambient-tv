"""Run exact WonderSwan sprite blend with all window, palette and priority modes."""
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (WSWAN_SPRITE_HEAD_OLD, WSWAN_SPRITE_HEAD_NEW,
                                  WSWAN_SPRITE_OLD, WSWAN_SPRITE_NEW)

MODEL = "#include <stdint.h>\n#include <stdbool.h>\n#include <stddef.h>\n#include <string.h>\n#include <assert.h>\n#include <stdio.h>\ntypedef uint8_t uint8;\ntypedef uint32_t uint32;\n#if defined(AMBIENT_TEST_REQUIRE_NATIVE_NEON) && !defined(__ARM_NEON) && !defined(__ARM_NEON__)\n#error Native NEON required by ARM64 CI\n#endif\n#ifdef AMBIENT_TEST_NEON_MODEL\n#define AMBIENT_WS_SPRITE_NEON 1\ntypedef struct { uint8 v[8]; } uint8x8_t;\nstatic inline uint8x8_t vld1_u8(const uint8 *p){uint8x8_t a;memcpy(a.v,p,8);return a;}\nstatic inline void vst1_u8(uint8 *p,uint8x8_t a){memcpy(p,a.v,8);}\nstatic inline uint8x8_t vdup_n_u8(uint8 x){uint8x8_t a;memset(a.v,x,8);return a;}\nstatic inline uint8x8_t vtst_u8(uint8x8_t a,uint8x8_t b){for(unsigned i=0;i<8;i++)a.v[i]=(a.v[i]&b.v[i])?255:0;return a;}\nstatic inline uint8x8_t vand_u8(uint8x8_t a,uint8x8_t b){for(unsigned i=0;i<8;i++)a.v[i]&=b.v[i];return a;}\nstatic inline uint8x8_t vorr_u8(uint8x8_t a,uint8x8_t b){for(unsigned i=0;i<8;i++)a.v[i]|=b.v[i];return a;}\nstatic inline uint8x8_t vbsl_u8(uint8x8_t m,uint8x8_t a,uint8x8_t b){for(unsigned i=0;i<8;i++)a.v[i]=(m.v[i]&a.v[i])|((uint8)~m.v[i]&b.v[i]);return a;}\nstatic inline uint8x8_t vmvn_u8(uint8x8_t a){for(unsigned i=0;i<8;i++)a.v[i]=(uint8)~a.v[i];return a;}\n#endif\n"
WRAPPER = "static void NAME(uint8 *b_bg,uint8 *b_bg_pal,const uint8 *wsTileRow,\n                 int xs,unsigned palette,int wsVMode,int as,int DispControl,const bool *in_window)\n{\nBLOCK\n}\n"
HARNESS = "static uint32 rng=0x9e3779b9u;\nstatic uint32 rnd(void){rng^=rng<<13;rng^=rng>>17;rng^=rng<<5;return rng;}\nint main(void){\n    unsigned count=0;\n    for(unsigned mask=0;mask<256;++mask)\n      for(unsigned win=0;win<256;++win){\n        uint8 row[8];bool window[256];\n        const int xs=(int)((mask+win)%231)-7;\n        memset(window,0,sizeof window);\n        for(unsigned x=0;x<8;++x){row[x]=(mask&(1u<<x))?(uint8)(1+rnd()%15):0;window[xs+7+x]=!!(win&(1u<<x));}\n        for(unsigned palette=0;palette<8;++palette)\n          for(int mode=1;mode<=7;mode+=6)\n            for(int flags=0;flags<=0x30;flags+=0x10)\n              for(int disp=0;disp<=8;disp+=8){\n                uint8 a[256],b[256],p[256],q[256];\n                memset(a,0x55,sizeof a);memset(p,0xaa,sizeof p);\n                for(int x=0;x<8;++x){a[xs+7+x]=(uint8)rnd();p[xs+7+x]=(uint8)rnd();}\n                memcpy(b,a,sizeof a);memcpy(q,p,sizeof p);\n                OldSPR(a,p,row,xs,palette,mode,flags,disp,window);\n                NewSPR(b,q,row,xs,palette,mode,flags,disp,window);\n                assert(!memcmp(a,b,sizeof a)&&!memcmp(p,q,sizeof p));\n                ++count;\n              }\n      }\n    printf(\"%u sprite blends with complete pixel/palette/guard comparisons\\n\",count);\n    return 0;\n}\n"


class WonderSwanSpriteTest(unittest.TestCase):
    def test_exact_sprite_composition(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        helper = WSWAN_SPRITE_HEAD_NEW[:-len(WSWAN_SPRITE_HEAD_OLD)]
        source = (MODEL + helper +
                  WRAPPER.replace("NAME", "OldSPR").replace("BLOCK", WSWAN_SPRITE_OLD) +
                  WRAPPER.replace("NAME", "NewSPR").replace("BLOCK", WSWAN_SPRITE_NEW) +
                  HARNESS)
        required = os.environ.get("AMBIENT_REQUIRE_NATIVE_NEON") == "1"
        variants = [["-DAMBIENT_TEST_REQUIRE_NATIVE_NEON=1"]] if required else [[]]
        if not required and platform.machine().lower() not in ("aarch64", "arm64", "armv7l", "armv8l"):
            variants.append(["-DAMBIENT_TEST_NEON_MODEL=1"])
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "sprite.c"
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
