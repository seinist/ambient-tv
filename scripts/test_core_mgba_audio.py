"""Differential mGBA 2:1/4:1 audio conversion with arbitrary chunk boundaries."""
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

FIXTURE = r'''#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#include <string.h>
struct LibretroAudioConverter {
    int32_t accLeft, accRight;
    unsigned accCount, factor;
    int16_t prevLeft, prevRight;
    bool havePrev;
    unsigned mode;
};
enum { CONV_DOWNSAMPLE, CONV_UPSAMPLE };
size_t audioConverterProcess(struct LibretroAudioConverter* conv, const int16_t* in, size_t nFrames, int16_t* out) {
	size_t i;
	size_t outFrames = 0;
	switch (conv->mode) {
	case CONV_UPSAMPLE: // 2x linear interpolation
		for (i = 0; i < nFrames; ++i) {
			int16_t left = in[i * 2];
			int16_t right = in[i * 2 + 1];
			if (!conv->havePrev) {
				conv->prevLeft = left;
				conv->prevRight = right;
				conv->havePrev = true;
			}
			out[outFrames * 2] = (int16_t) (((int32_t) conv->prevLeft + left) / 2);
			out[outFrames * 2 + 1] = (int16_t) (((int32_t) conv->prevRight + right) / 2);
			++outFrames;
			out[outFrames * 2] = left;
			out[outFrames * 2 + 1] = right;
			++outFrames;
			conv->prevLeft = left;
			conv->prevRight = right;
		}
		return outFrames;
	case CONV_DOWNSAMPLE: // 2:1 or 4:1 averaging
		for (i = 0; i < nFrames; ++i) {
			conv->accLeft += in[i * 2];
			conv->accRight += in[i * 2 + 1];
			++conv->accCount;
			if (conv->accCount == conv->factor) {
				out[outFrames * 2] = (int16_t) (conv->accLeft / (int32_t) conv->factor);
				out[outFrames * 2 + 1] = (int16_t) (conv->accRight / (int32_t) conv->factor);
				++outFrames;
				conv->accLeft = 0;
				conv->accRight = 0;
				conv->accCount = 0;
			}
		}
		return outFrames;
	}
	return 0;
}
'''
HARNESS = r'''
#include <assert.h>
#include <string.h>
static uint32_t seed=1;
static uint32_t rng(void) { seed=seed*1664525u+1013904223u; return seed; }
int main(void) {
    int16_t in[2*1027], a[2*1027], b[2*1027];
    const int16_t edges[]={-32768,-32767,-5,-3,-1,0,1,3,5,32766,32767};
    for (unsigned factor=2;factor<=4;factor+=2) {
        for (size_t length=0;length<=1027;length++) {
            for (size_t j=0;j<2*length;j++) {
                uint32_t x=rng();
                in[j]=(j%3==0)?edges[x%(sizeof edges/sizeof *edges)]:(int16_t)(x>>16);
            }
            for (size_t chunk=1;chunk<=37;chunk++) {
                struct LibretroAudioConverter ref={.factor=factor}, test=ref;
                size_t offset=0, total=0;
                do {
                    size_t n=length-offset;
                    if (n>chunk) n=chunk;
                    memset(a,0x55,sizeof a); memset(b,0x55,sizeof b);
                    size_t na=baselineProcess(&ref,in+2*offset,n,a);
                    size_t nb=audioConverterProcess(&test,in+2*offset,n,b);
                    assert(na==nb && !memcmp(a,b,sizeof a));
                    assert(ref.accLeft==test.accLeft && ref.accRight==test.accRight && ref.accCount==test.accCount);
                    total+=na; offset+=n;
                } while(offset<length);
                assert(total==length/factor && test.accCount==length%factor);
            }
        }
        /* All possible signed sum values for both factors, independently
         * check the arithmetic used by the NEON divide-toward-zero lanes. */
        for(int32_t sum=-32768*(int32_t)factor;sum<=32767*(int32_t)factor;sum++) {
            int32_t adjusted=sum+(sum<0?(int32_t)factor-1:0);
            int32_t rounded=adjusted>>(factor==2?1:2);
            assert(rounded==sum/(int32_t)factor);
        }
    }
}
'''


UPSAMPLE_HARNESS = r'''
#include <assert.h>
#include <string.h>
static uint32_t seed=1;
static uint32_t rng(void) { seed=seed*1664525u+1013904223u; return seed; }
int main(void) {
    int16_t in[2*257], a[4*257], b[4*257];
    const int16_t edges[]={-32768,-32767,-5,-3,-1,0,1,3,5,32766,32767};
    for (size_t length=0;length<=257;length++) {
        for (size_t j=0;j<2*length;j++) {
            uint32_t x=rng();
            in[j]=(j%3==0)?edges[x%(sizeof edges/sizeof *edges)]:(int16_t)(x>>16);
        }
        for (size_t chunk=1;chunk<=37;chunk++) {
            for (unsigned initial=0;initial<2;initial++) {
                struct LibretroAudioConverter ref={.mode=CONV_UPSAMPLE,.havePrev=initial!=0,
                                                   .prevLeft=-32768,.prevRight=32767}, test=ref;
                size_t offset=0;
                do {
                    size_t n=length-offset;
                    if (n>chunk) n=chunk;
                    memset(a,0x55,sizeof a); memset(b,0x55,sizeof b);
                    size_t na=baselineProcess(&ref,in+2*offset,n,a);
                    size_t nb=audioConverterProcess(&test,in+2*offset,n,b);
                    assert(na==2*n && na==nb && !memcmp(a,b,sizeof a));
                    assert(ref.prevLeft==test.prevLeft && ref.prevRight==test.prevRight && ref.havePrev==test.havePrev);
                    offset+=n;
                } while(offset<length);
            }
        }
    }
}
'''


MODEL = r'''
#include <stdint.h>
#include <string.h>
#define AMBIENT_MGBA_AUDIO_NEON 1
typedef int16_t int16x8_t __attribute__((vector_size(16)));
typedef uint16_t uint16x8_t __attribute__((vector_size(16)));
typedef int16_t int16x4_t __attribute__((vector_size(8)));
typedef int32_t int32x4_t __attribute__((vector_size(16)));
typedef int32_t int32x2_t __attribute__((vector_size(8)));
typedef struct { int16x8_t val[2]; } int16x8x2_t;
typedef struct { int16x4_t val[2]; } int16x4x2_t;
typedef struct { int32x4_t val[2]; } int32x4x2_t;
static int16x8x2_t vld2q_s16(const int16_t* p) {
    int16x8x2_t r; for(int i=0;i<8;i++){r.val[0][i]=p[2*i];r.val[1][i]=p[2*i+1];}return r;
}
static int32x4_t vpaddlq_s16(int16x8_t a) {
    int32x4_t r; for(int i=0;i<4;i++)r[i]=(int32_t)a[2*i]+a[2*i+1];return r;
}
static int32x2_t vpadd_s32(int32x2_t a,int32x2_t b) { return (int32x2_t){a[0]+a[1],b[0]+b[1]}; }
static int32x2_t vget_low_s32(int32x4_t a) { return (int32x2_t){a[0],a[1]}; }
static int32x2_t vget_high_s32(int32x4_t a) { return (int32x2_t){a[2],a[3]}; }
static int32x4_t vcombine_s32(int32x2_t a,int32x2_t b) { return (int32x4_t){a[0],a[1],b[0],b[1]}; }
static int16x4_t vmovn_s32(int32x4_t a) { return (int16x4_t){a[0],a[1],a[2],a[3]}; }
static void vst2_s16(int16_t* p,int16x4x2_t a) { for(int i=0;i<4;i++){p[2*i]=a.val[0][i];p[2*i+1]=a.val[1][i];} }
static int32x4_t vshrq_n_s32(int32x4_t a,int n) { return a>>n; }
static int32x4_t vaddq_s32(int32x4_t a,int32x4_t b) { return a+b; }
static int32x4_t vandq_s32(int32x4_t a,int32x4_t b) { return a&b; }
static int32x4_t vdupq_n_s32(int32_t x) { return (int32x4_t){x,x,x,x}; }
static int16x8_t vdupq_n_s16(int16_t x) { return (int16x8_t){x,x,x,x,x,x,x,x}; }
static uint16x8_t vdupq_n_u16(uint16_t x) { return (uint16x8_t){x,x,x,x,x,x,x,x}; }
static int16x8_t vsetq_lane_s16(int16_t x,int16x8_t a,int lane) { a[lane]=x;return a; }
static int16_t vgetq_lane_s16(int16x8_t a,int lane) { return a[lane]; }
static int16x8_t vld1q_s16(const int16_t* p) { int16x8_t r;memcpy(&r,p,sizeof r);return r; }
static void vst1q_s16(int16_t* p,int16x8_t a) { memcpy(p,&a,sizeof a); }
static int16x8_t vextq_s16(int16x8_t a,int16x8_t b,int offset) {
    int16x8_t r;for(int i=0;i<8;i++)r[i]=i+offset<8?a[i+offset]:b[i+offset-8];return r;
}
static int16x8_t vhaddq_s16(int16x8_t a,int16x8_t b) {
    int16x8_t r;for(int i=0;i<8;i++)r[i]=(int16_t)(((int32_t)a[i]+b[i])>>1);return r;
}
static int16x8_t veorq_s16(int16x8_t a,int16x8_t b) { return a^b; }
static uint16x8_t vandq_u16(uint16x8_t a,uint16x8_t b) { return a&b; }
static uint16x8_t vcltq_s16(int16x8_t a,int16x8_t b) { return (uint16x8_t)(a<b); }
static int16x8_t vaddq_s16(int16x8_t a,int16x8_t b) { return a+b; }
static uint16x8_t vreinterpretq_u16_s16(int16x8_t a) { return (uint16x8_t)a; }
static int16x8_t vreinterpretq_s16_u16(uint16x8_t a) { return (int16x8_t)a; }
static int32x4_t vreinterpretq_s32_s16(int16x8_t a) { return (int32x4_t)a; }
static int16x8_t vreinterpretq_s16_s32(int32x4_t a) { return (int16x8_t)a; }
static int32x4x2_t vzipq_s32(int32x4_t a,int32x4_t b) {
    int32x4x2_t r;for(int i=0;i<2;i++)for(int j=0;j<2;j++){r.val[i][2*j]=a[2*i+j];r.val[i][2*j+1]=b[2*i+j];}return r;
}
'''


def candidate_source():
    # The source patch is applied verbatim, not a second implementation.
    source=FIXTURE
    for path, old, new in PATCHES["mgba"]:
        if path != "src/platform/libretro/libretro-audio.c":
            continue
        if source.count(old)!=1:
            raise AssertionError("mGBA audio fixture drift: "+old[:80])
        source=source.replace(old,new)
    return source


class MgbaAudioTest(unittest.TestCase):
    def run_differential(self, harness):
        cc=shutil.which("cc")
        self.assertIsNotNone(cc)
        baseline=FIXTURE.replace("audioConverterProcess", "baselineProcess")
        # Avoid duplicate declaration when joining baseline and candidate.
        baseline=baseline[baseline.index("size_t baselineProcess"):]
        real_arm=platform.machine().lower() in {"aarch64", "arm64"}
        for vector in (False,True):
            with self.subTest(vector=vector, real_arm=real_arm), tempfile.TemporaryDirectory() as temp:
                path=Path(temp)/"audio.c"
                candidate=candidate_source()
                if not vector:
                    candidate=candidate.replace(
                        "#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)", "#if 0")
                model=MODEL if vector and not real_arm else ""
                path.write_text(model+candidate+baseline+harness)
                binary=path.with_suffix("")
                subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                                "-fsanitize=undefined","-fno-sanitize-recover=all",
                                str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True)

    def test_downsample_chunk_boundaries(self):
        self.run_differential(HARNESS)

    def test_upsample_chunk_boundaries(self):
        self.run_differential(UPSAMPLE_HARNESS)

    def test_arm_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            # The extracted converter does not use any libc functions.
            (root/"string.h").write_text("")
            path=root/"audio.c"
            path.write_text(candidate_source())
            for target,flags in (("aarch64-none-elf",[]),("armv7-none-eabi",["-mfpu=neon", "-mfloat-abi=softfp"])):
                with self.subTest(target=target):
                    asm=root/(target+".s")
                    subprocess.run([clang,"--target="+target,"-ffreestanding","-O2","-I",str(root),
                                    *flags,"-S",str(path),"-o",str(asm)],check=True)
                    self.assertRegex(asm.read_text(),r"\b(?:saddlp|vpaddl\.s16)\b")
                    self.assertRegex(asm.read_text(),r"\b(?:shadd|vhadd\.s16)\b")


if __name__ == "__main__":
    unittest.main()
