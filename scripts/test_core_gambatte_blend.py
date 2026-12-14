"""Differential and ARM codegen checks for all Gambatte simple-blend formats."""
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES
from test_core_handy_blend import MODEL

GUARD = "#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)"
PREAMBLE = r"""
#include <stdint.h>
#include <stddef.h>
#if defined(VIDEO_RGB565) || defined(VIDEO_ABGR1555)
namespace gambatte { typedef uint16_t video_pixel_t; }
#else
namespace gambatte { typedef uint32_t video_pixel_t; }
#endif
using gambatte::video_pixel_t;
static video_pixel_t *video_buf, *video_buf_prev_1;
static unsigned width;
#define VIDEO_WIDTH width
#define VIDEO_HEIGHT 3
#define VIDEO_PITCH 269
"""
TAIL = r"""
      {
         gambatte::video_pixel_t rgb_curr = *(curr + x);
         gambatte::video_pixel_t rgb_prev = *(prev + x);
         *(prev + x) = rgb_curr;
#ifdef VIDEO_RGB565
         *(curr + x) = (rgb_curr + rgb_prev + ((rgb_curr ^ rgb_prev) & 0x821)) >> 1;
#elif defined(VIDEO_ABGR1555)
         *(curr + x) = (rgb_curr + rgb_prev + ((rgb_curr ^ rgb_prev) & 0x521)) >> 1;
#else
         *(curr + x) = (rgb_curr + rgb_prev + ((rgb_curr ^ rgb_prev) & 0x10101)) >> 1;
#endif
      }
      curr += VIDEO_PITCH;
      prev += VIDEO_PITCH;
   }
}
"""


def functions(vector):
    _, old, new = PATCHES["gambatte"][0]
    if vector is not None:
        new = new.replace(GUARD, "#if " + str(int(vector)))
    return ("static void reference() {\n" + old + TAIL
            + "static void candidate() {\n" + new + TAIL)


SCENARIOS = r"""
#include <cassert>
#include <cstring>
#include <cstdio>
static uint32_t rng=0x9e3779b9u;
static uint32_t random32() { rng^=rng<<13; rng^=rng>>17; rng^=rng<<5; return rng; }
static unsigned cases;
int main() {
    enum { N=VIDEO_PITCH*VIDEO_HEIGHT+16 };
    video_pixel_t a[2][N], b[2][N];
    for (width=0;width<=257;width++) for(unsigned offset=0;offset<8;offset++) {
        for(unsigned k=0;k<2;k++) for(unsigned i=0;i<N;i++) a[k][i]=(video_pixel_t)random32();
        memcpy(b,a,sizeof a);
        for(unsigned frame=0;frame<4;frame++) {
            video_buf=a[0]+offset;video_buf_prev_1=a[1]+offset;reference();
            video_buf=b[0]+offset;video_buf_prev_1=b[1]+offset;candidate();
            assert(!memcmp(a,b,sizeof a));++cases;
            for(unsigned i=0;i<N;i++)a[0][i]=b[0][i]=(video_pixel_t)random32();
        }
    }
    printf("%u frame comparisons passed\n", cases);
}
"""
FORMATS = ("VIDEO_RGB565", "VIDEO_ABGR1555", "VIDEO_XRGB8888")


class GambatteBlendTest(unittest.TestCase):
    def test_differential(self):
        cxx = shutil.which("c++")
        self.assertIsNotNone(cxx)
        native = platform.machine().lower() in {"aarch64", "arm64"}
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "gambatte.cpp"
            for fmt in FORMATS:
                for vector in (False, True):
                    with self.subTest(format=fmt, vector=vector):
                        intrinsics = ("#include <arm_neon.h>\n" if native else MODEL) if vector else ""
                        path.write_text(PREAMBLE + intrinsics + functions(vector) + SCENARIOS)
                        binary = path.with_suffix("")
                        subprocess.run([cxx,"-std=c++11","-O2","-fsanitize=undefined","-fno-sanitize-recover=all",
                                        "-D"+fmt,str(path),"-o",str(binary)],check=True)
                        subprocess.run([str(binary)],check=True)

    def test_arm_codegen(self):
        clang = shutil.which("clang++")
        if not clang:
            self.skipTest("clang++ unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"gambatte.cpp"
            path.write_text(PREAMBLE+"#include <arm_neon.h>\n"+functions(None)+r"""
extern "C" void blend(video_pixel_t *a,video_pixel_t *b,unsigned n) {
    video_buf=a;video_buf_prev_1=b;width=n;candidate();
}
""")
            for target,flags in (("aarch64-none-elf",[]),("armv7a-none-eabi",["-mfpu=neon", "-mfloat-abi=softfp"])):
                for fmt in FORMATS:
                    asm=path.with_suffix(".s")
                    subprocess.run([clang,"--target="+target,*flags,"-ffreestanding","-std=c++11","-O2","-D"+fmt,
                                    "-S",str(path),"-o",str(asm)],check=True)
                    text=asm.read_text()
                    wide=fmt=="VIDEO_XRGB8888"
                    self.assertIn((".4s" if wide else ".8h") if target.startswith("aarch64") else
                                  ("vld1.32" if wide else "vld1.16"),text)


if __name__ == "__main__":
    unittest.main()
