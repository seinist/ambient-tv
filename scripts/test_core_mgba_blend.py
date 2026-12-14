"""Differential RGB565 mix/smart-mix tests of the pinned mGBA patch.

The fixture is the two original functions from pin 7a12d6d4. The actual
production replacements are applied before compilation. Host vector semantics
are checked separately from real AArch64 instruction generation.
"""
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

GUARD = "/* Video post processing */\n#if defined(COLOR_16_BIT) && defined(COLOR_5_6_5)\n"
ORIGINAL = "static void videoPostProcessMix(unsigned width, unsigned height) {\n\n\tmColor *srcCurr = outputBuffer;\n\tmColor *srcPrev = outputBufferPrev1;\n\tmColor *dst     = ppOutputBuffer;\n\tsize_t x, y;\n\n\tfor (y = 0; y < height; y++) {\n\t\tfor (x = 0; x < width; x++) {\n\n\t\t\t/* Get colours from current + previous frames */\n\t\t\tmColor rgbCurr = *(srcCurr + x);\n\t\t\tmColor rgbPrev = *(srcPrev + x);\n\n\t\t\t/* Store colours for next frame */\n\t\t\t*(srcPrev + x) = rgbCurr;\n\n\t\t\t/* Mix colours\n\t\t\t * > \"Mixing Packed RGB Pixels Efficiently\"\n\t\t\t *   http://blargg.8bitalley.com/info/rgb_mixing.html */\n\t\t\tmColor rgbMix  = (rgbCurr + rgbPrev + ((rgbCurr ^ rgbPrev) & 0x821)) >> 1;\n\n\t\t\t/* Assign colours for current frame */\n\t\t\t*(dst + x)      = colorCorrectionEnabled ?\n\t\t\t\t\t*(ccLUT + rgbMix) : rgbMix;\n\t\t}\n\t\tsrcCurr += VIDEO_WIDTH_MAX;\n\t\tsrcPrev += VIDEO_WIDTH_MAX;\n\t\tdst     += VIDEO_WIDTH_MAX;\n\t}\n}\n\nstatic void videoPostProcessMixSmart(unsigned width, unsigned height) {\n\n\tmColor *srcCurr  = outputBuffer;\n\tmColor *srcPrev1 = outputBufferPrev1;\n\tmColor *srcPrev2 = outputBufferPrev2;\n\tmColor *srcPrev3 = outputBufferPrev3;\n\tmColor *dst      = ppOutputBuffer;\n\tsize_t x, y;\n\n\tfor (y = 0; y < height; y++) {\n\t\tfor (x = 0; x < width; x++) {\n\n\t\t\t/* Get colours from current + previous frames */\n\t\t\tmColor rgbCurr  = *(srcCurr + x);\n\t\t\tmColor rgbPrev1 = *(srcPrev1 + x);\n\t\t\tmColor rgbPrev2 = *(srcPrev2 + x);\n\t\t\tmColor rgbPrev3 = *(srcPrev3 + x);\n\n\t\t\t/* Store colours for next frame */\n\t\t\t*(srcPrev1 + x) = rgbCurr;\n\t\t\t*(srcPrev2 + x) = rgbPrev1;\n\t\t\t*(srcPrev3 + x) = rgbPrev2;\n\n\t\t\t/* Determine whether mixing is required\n\t\t\t * i.e. whether alternate frames have the same pixel colour,\n\t\t\t * but adjacent frames do not */\n\t\t\tif (((rgbCurr == rgbPrev2) || (rgbPrev1 == rgbPrev3)) &&\n\t\t\t\t (rgbCurr != rgbPrev1) &&\n\t\t\t\t (rgbCurr != rgbPrev3) &&\n\t\t\t\t (rgbPrev1 != rgbPrev2)) {\n\n\t\t\t\t/* Mix colours\n\t\t\t\t * > \"Mixing Packed RGB Pixels Efficiently\"\n\t\t\t\t *   http://blargg.8bitalley.com/info/rgb_mixing.html */\n\t\t\t\tmColor rgbMix = (rgbCurr + rgbPrev1 + ((rgbCurr ^ rgbPrev1) & 0x821)) >> 1;\n\n\t\t\t\t/* Assign colours for current frame */\n\t\t\t\t*(dst + x) = colorCorrectionEnabled ?\n\t\t\t\t\t\t*(ccLUT + rgbMix) : rgbMix;\n\n\t\t\t} else {\n\t\t\t\t/* Just use colours for current frame */\n\t\t\t\t*(dst + x) = colorCorrectionEnabled ?\n\t\t\t\t\t\t*(ccLUT + rgbCurr) :\trgbCurr;\n\t\t\t}\n\t\t}\n\t\tsrcCurr  += VIDEO_WIDTH_MAX;\n\t\tsrcPrev1 += VIDEO_WIDTH_MAX;\n\t\tsrcPrev2 += VIDEO_WIDTH_MAX;\n\t\tsrcPrev3 += VIDEO_WIDTH_MAX;\n\t\tdst      += VIDEO_WIDTH_MAX;\n\t}\n}\n\n"
PREAMBLE = r"""
#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#define COLOR_16_BIT 1
#define COLOR_5_6_5 1
#define VIDEO_WIDTH_MAX 256
typedef uint16_t mColor;
mColor *outputBuffer, *outputBufferPrev1, *outputBufferPrev2, *outputBufferPrev3, *ppOutputBuffer, *ccLUT;
bool colorCorrectionEnabled;
"""
MODEL = r"""
#define AMBIENT_MGBA_NEON 1
typedef struct { uint16_t v[8]; } uint16x8_t;
static uint16x8_t vdupq_n_u16(uint16_t x) {
    uint16x8_t r; for(int i=0;i<8;i++)r.v[i]=x;return r;
}
static uint16x8_t vld1q_u16(const uint16_t *p) {
    uint16x8_t r;for(int i=0;i<8;i++)r.v[i]=p[i];return r;
}
static void vst1q_u16(uint16_t *p,uint16x8_t x) {
    for(int i=0;i<8;i++)p[i]=x.v[i];
}
#define OP(name,expr) static uint16x8_t name(uint16x8_t a,uint16x8_t b) { \
    uint16x8_t r; for(int i=0;i<8;i++){unsigned x=a.v[i],y=b.v[i];r.v[i]=(uint16_t)(expr);}return r; }
OP(vandq_u16,x&y)
OP(veorq_u16,x^y)
OP(vorrq_u16,x|y)
OP(vbicq_u16,x&~y)
OP(vceqq_u16,x==y?65535u:0u)
OP(vhaddq_u16,(x+y)>>1)
OP(vaddq_u16,x+y)
static uint16x8_t vrshrq_n_u16(uint16x8_t a,int shift) {
    uint16x8_t r;for(int i=0;i<8;i++)r.v[i]=(uint16_t)(((unsigned)a.v[i]+(1u<<(shift-1)))>>shift);return r;
}
static uint16x8_t vbslq_u16(uint16x8_t mask,uint16x8_t a,uint16x8_t b) {
    uint16x8_t r;for(int i=0;i<8;i++)r.v[i]=(uint16_t)((mask.v[i]&a.v[i])|(~mask.v[i]&b.v[i]));return r;
}
"""
SCENARIOS = r"""
#include <assert.h>
#include <string.h>
enum { HEIGHT=3, N=VIDEO_WIDTH_MAX*HEIGHT };
static mColor a[5][N], b[5][N], lut[65536];
static uint32_t seed=1;
static uint16_t random16(void) { seed=seed*1664525u+1013904223u;return (uint16_t)(seed>>16); }
static void attach(mColor f[5][N]) {
    outputBuffer=f[0]; outputBufferPrev1=f[1]; outputBufferPrev2=f[2];
    outputBufferPrev3=f[3]; ppOutputBuffer=f[4]; ccLUT=lut;
}
int main(void) {
    for(unsigned i=0;i<65536;i++)lut[i]=(uint16_t)(i^0x5a5au);
    for(unsigned width=0;width<=VIDEO_WIDTH_MAX;width++)
        for(unsigned height=0;height<=HEIGHT;height++)
            for(unsigned cc=0;cc<2;cc++)
                for(unsigned smart=0;smart<2;smart++) {
                    colorCorrectionEnabled=cc!=0;
                    for(unsigned i=0;i<N;i++) {
                        /* All 256 equality-pattern combinations, then randomize their
                         * packed colours. Include both temporal matches and mismatches. */
                        uint16_t colors[4]={random16(),random16(),random16(),random16()};
                        for(unsigned frame=0;frame<4;frame++)
                            a[frame][i]=colors[(i>>(frame*2))&3u];
                        a[4][i]=0x55aa;
                    }
                    memcpy(b,a,sizeof a);
                    for(unsigned frame=0;frame<3;frame++) {
                        attach(a);
                        if(smart)baseline_videoPostProcessMixSmart(width,height);
                        else baseline_videoPostProcessMix(width,height);
                        attach(b);
                        if(smart)videoPostProcessMixSmart(width,height);
                        else videoPostProcessMix(width,height);
                        /* Includes untouched row padding, all histories and source. */
                        assert(!memcmp(a,b,sizeof a));
                        for(unsigned i=0;i<N;i++)a[0][i]=b[0][i]=random16();
                    }
                }
}
"""


def candidate_source():
    source = GUARD + ORIGINAL
    for path, old, new in PATCHES["mgba"]:
        if path != "src/platform/libretro/libretro.c":
            continue
        if source.count(old) != 1:
            raise AssertionError("mGBA fixture drift: " + old[:80])
        source = source.replace(old, new)
    return source + "\n#endif\n"


class MgbaBlendTest(unittest.TestCase):
    def test_scalar_and_vector_differential(self):
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        baseline = ORIGINAL.replace("videoPostProcessMix", "baseline_videoPostProcessMix")
        real_arm = platform.machine().lower() in {"aarch64", "arm64"}
        for vector in (False, True):
            with self.subTest(vector=vector, real_arm=real_arm):
                model = MODEL if vector and not real_arm else ""
                candidate = candidate_source()
                if not vector:
                    candidate = candidate.replace(
                        "#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)",
                        "#if 0")
                with tempfile.TemporaryDirectory() as temp:
                    path = Path(temp)/"mix.c"
                    path.write_text(PREAMBLE+model+baseline+candidate+SCENARIOS)
                    binary = path.with_suffix("")
                    subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                                    "-fsanitize=undefined","-fno-sanitize-recover=all",
                                    str(path),"-o",str(binary)],check=True)
                    subprocess.run([str(binary)],check=True)

    def test_aarch64_codegen(self):
        clang = shutil.which("clang")
        if not clang:
            self.skipTest("clang not installed")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)/"mix.c"
            asm = path.with_suffix(".s")
            candidate = candidate_source().replace("static void videoPostProcessMix", "void videoPostProcessMix")
            path.write_text(PREAMBLE+candidate)
            subprocess.run([clang,"--target=aarch64-none-elf","-ffreestanding","-O2",
                            "-S",str(path),"-o",str(asm)],check=True)
            assembly = asm.read_text()
            self.assertRegex(assembly,r"\buhadd\b")
            self.assertRegex(assembly,r"\b(?:urshr|ursra)\b")
            self.assertRegex(assembly,r"\bcmeq\b")


if __name__ == "__main__":
    unittest.main()
