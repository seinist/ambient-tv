"""Differential host checks for the three second-cohort hotpath patches.

The production replacement strings are compiled, not copied into a test-only
optimized algorithm. Portable NEON lane semantics test the vector branch on x86;
this is not a hardware NEON benchmark. The AArch64 compile is independent.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES


class SecondCohortEvidence(unittest.TestCase):
    def compile_run(self, source, cpp=False):
        compiler = shutil.which("c++" if cpp else "cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / ("test.cpp" if cpp else "test.c")
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([compiler, "-std=c++17" if cpp else "-std=c99",
                            "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)

    def test_vecx_mask_and_scalar_paths(self):
        _, old, new = PATCHES["vecx"][0]
        self.compile_run(r"""
#include <stdint.h>
#include <stdbool.h>
#include <assert.h>
#include <stddef.h>
#include <string.h>
enum { RETRO_DEVICE_JOYPAD=1, RETRO_DEVICE_ANALOG=5,
       RETRO_DEVICE_INDEX_ANALOG_LEFT=0, RETRO_DEVICE_ID_ANALOG_X=0,
       RETRO_DEVICE_ID_ANALOG_Y=1, RETRO_DEVICE_ID_JOYPAD_LEFT=0,
       RETRO_DEVICE_ID_JOYPAD_RIGHT, RETRO_DEVICE_ID_JOYPAD_UP,
       RETRO_DEVICE_ID_JOYPAD_DOWN, RETRO_DEVICE_ID_JOYPAD_A,
       RETRO_DEVICE_ID_JOYPAD_B, RETRO_DEVICE_ID_JOYPAD_X,
       RETRO_DEVICE_ID_JOYPAD_Y, RETRO_DEVICE_ID_JOYPAD_MASK=256,
       RETRO_ENVIRONMENT_GET_INPUT_BITMASKS=51 };
static uint16_t pads[2];
static int16_t analog[2][2];
static unsigned mask_calls, scalar_calls, analog_calls, polls;
static bool masks;
static bool env(unsigned cmd, void *data) {
    assert(cmd==RETRO_ENVIRONMENT_GET_INPUT_BITMASKS && !data);
    return masks;
}
static bool (*environ_cb)(unsigned,void*)=env;
static void poll_cb(void) { ++polls; }
static int16_t input_state_cb(int port,int device,int index,int id) {
    assert(port>=0 && port<2 && index==0);
    if(device==RETRO_DEVICE_ANALOG) { ++analog_calls; return analog[port][id]; }
    assert(device==RETRO_DEVICE_JOYPAD);
    if(id==RETRO_DEVICE_ID_JOYPAD_MASK) { ++mask_calls; return (int16_t)pads[port]; }
    ++scalar_calls;
    return (pads[port]>>id)&1u;
}
struct state { unsigned axes[4]; unsigned buttons; };
""" + self.vecx_function("baseline", old) + self.vecx_function("candidate", new) + r"""
int main(void) {
    static const int16_t values[]={-32768,-256,0,256,32767};
    for(unsigned a=0;a<256;++a)
        for(unsigned b=0;b<256;++b) {
            pads[0]=(uint16_t)a; pads[1]=(uint16_t)b;
            analog[0][0]=values[a%5]; analog[0][1]=values[b%5];
            analog[1][0]=values[b%5]; analog[1][1]=values[a%5];
            mask_calls=scalar_calls=analog_calls=polls=0;
            struct state expected=baseline();
            unsigned old_scalar=scalar_calls, old_analog=analog_calls;
            assert(polls==1 && mask_calls==0);
            for(unsigned mode=0;mode<2;++mode) {
                masks=mode!=0;
                mask_calls=scalar_calls=analog_calls=polls=0;
                struct state actual=candidate();
                assert(!memcmp(expected.axes,actual.axes,sizeof expected.axes));
                assert(expected.buttons==actual.buttons);
                assert(polls==1 && analog_calls==old_analog);
                assert(mask_calls==(mode?2u:0u));
                assert(scalar_calls==(mode?0u:old_scalar));
            }
        }
}
""")

    @staticmethod
    def vecx_function(name, body):
        return ("static struct state "+name+"(void) {\n"
                "unsigned alg_jch0=0,alg_jch1=0,alg_jch2=0,alg_jch3=0,buttons=255;\n"
                +body+"\nreturn (struct state){{alg_jch0,alg_jch1,alg_jch2,alg_jch3},buttons};\n}\n")

    @staticmethod
    def blend_source():
        _, old, new = PATCHES["o2em"][1]
        # Remaining production loop body, from the pinned blend_frames_mix.
        tail = r"""
        uint16_t a=*curr, b=*prev;
        *(prev++)=a;
#if defined(SUPPORT_ABGR1555)
        *(curr++)=(a+b+((a^b)&0x521))>>1;
#else
        *(curr++)=(a+b+((a^b)&0x821))>>1;
#endif
      }
      curr += TEX_WIDTH-EMUWIDTH;
      prev += TEX_WIDTH-EMUWIDTH;
    }
}
"""
        signature = "(uint16_t *curr,uint16_t *prev,size_t EMUWIDTH,size_t EMUHEIGHT,size_t TEX_WIDTH) {size_t x,y;\n"
        return ("void baseline"+signature+old+tail+
                "void candidate"+signature+new+tail)

    def test_o2em_vector_arithmetic_stride_and_history(self):
        # Implement the unsigned 16-bit lane semantics of the exact intrinsics
        # used by this patch, so the vector path executes on every CI host.
        model = r"""
#include <stdint.h>
#include <stddef.h>
#include <assert.h>
#include <string.h>
#define AMBIENT_O2EM_NEON 1
typedef struct {uint16_t v[8];} uint16x8_t;
static uint16x8_t vdupq_n_u16(uint16_t a) {
    uint16x8_t r; for(int i=0;i<8;i++)r.v[i]=a; return r;
}
static uint16x8_t vld1q_u16(const uint16_t *p) {
    uint16x8_t r; memcpy(r.v,p,sizeof r.v);return r;
}
static void vst1q_u16(uint16_t *p,uint16x8_t a) { memcpy(p,a.v,sizeof a.v); }
#define BINARY(name,expr) static uint16x8_t name(uint16x8_t a,uint16x8_t b) { \
    uint16x8_t r; for(int i=0;i<8;i++){unsigned x=a.v[i],y=b.v[i];r.v[i]=(uint16_t)(expr);}return r; }
BINARY(vandq_u16,x&y)
BINARY(veorq_u16,x^y)
BINARY(vhaddq_u16,(x+y)>>1)
BINARY(vaddq_u16,x+y)
static uint16x8_t vrshrq_n_u16(uint16x8_t a,int shift) {
    uint16x8_t r; for(int i=0;i<8;i++)r.v[i]=(uint16_t)(((unsigned)a.v[i]+(1u<<(shift-1)))>>shift);return r;
}
"""
        cases = r"""
int main(void) {
    enum { STRIDE=69, HEIGHT=3, SIZE=STRIDE*HEIGHT };
    uint16_t a[SIZE], b[SIZE], c[SIZE], d[SIZE];
    uint32_t seed=1;
    for(unsigned iteration=0;iteration<256;iteration++) {
        for(size_t width=0;width<=STRIDE;width++) {
            for(unsigned i=0;i<SIZE;i++) {
                seed=seed*1664525u+1013904223u; a[i]=b[i]=(uint16_t)(seed>>16);
                seed=seed*1664525u+1013904223u; c[i]=d[i]=(uint16_t)(seed>>16);
            }
            baseline(a,c,width,HEIGHT,STRIDE);
            candidate(b,d,width,HEIGHT,STRIDE);
            assert(!memcmp(a,b,sizeof a) && !memcmp(c,d,sizeof c));
        }
    }
}
"""
        for define in ("", "#define SUPPORT_ABGR1555 1\n"):
            with self.subTest(format=define or "RGB565"):
                self.compile_run(define+model+self.blend_source()+cases)

    def test_o2em_aarch64_neon_codegen(self):
        clang=shutil.which("clang")
        if not clang:
            self.skipTest("clang not installed")
        include=PATCHES["o2em"][0][2].replace("#include <string.h>\n","")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"mix.c"
            asm=path.with_suffix(".s")
            for define in ("", "#define SUPPORT_ABGR1555 1\n"):
                path.write_text(define+"#include <stdint.h>\n#include <stddef.h>\n"+include+self.blend_source())
                subprocess.run([clang,"--target=aarch64-none-elf","-ffreestanding","-O2",
                                "-S",str(path),"-o",str(asm)],check=True)
                self.assertIn("uhadd",asm.read_text())
                # Clang can fuse rounded shift + add into URSRA.
                self.assertRegex(asm.read_text(), r"\b(?:urshr|ursra)\b")

    def test_gearcoleco_palette_and_overscan(self):
        # The registry also contains tile, sprite, loader and frame-loan patches.
        # Assemble only the Render16bit patches in their production order.
        loop_anchor = ("    for (int i = 0, j = 0; j < buffer_size; j += 2)\n"
                       "    {\n        u16 src_color = 0;")
        include_anchor = '#include "Processor.h"\n'
        tms_path = "src/TMS9918A.cpp"
        f18a_path = "src/F18A.cpp"
        full_loops = [(old, new) for path, old, new in PATCHES["gearcoleco"]
                      if path == tms_path and old.startswith(loop_anchor)
                      and old != loop_anchor and "if (overscan_enabled)" in old]
        self.assertEqual(len(full_loops), 1)
        baseline_loop, optimized_overscan = full_loops[0]
        self.assertIn("*(u16*)(&dstFrameBuffer[j]) = pal[src_color];", baseline_loop)
        signature = ("(u16 *srcFrameBuffer,u8 *dstFrameBuffer,const u16 *pal,"
                     "int size,bool overscan_enabled) {\n")
        preamble = r"""
#include <stdint.h>
#include <stddef.h>
#include <cassert>
#include <cstring>
using u16=uint16_t; using u8=uint8_t;
"""
        locals_ = ("int x=0,y=0,overscan_h_l=1,overscan_v=1,overscan_content_h=5,"
                   "overscan_content_v=3,overscan_total_width=7,overscan_total_height=5,"
                   "overscan_color=0,buffer_size=size*2;\n")
        for path, palette_size in ((tms_path, 16), (f18a_path, 64)):
            with self.subTest(source=path):
                helper = [new for file, old, new in PATCHES["gearcoleco"]
                          if file == path and old == include_anchor]
                prefix = [new for file, old, new in PATCHES["gearcoleco"]
                          if file == path and old == loop_anchor]
                self.assertEqual(len(helper), 1)
                self.assertEqual(len(prefix), 1)
                self.assertTrue(helper[0].startswith(include_anchor))
                self.assertTrue(prefix[0].endswith(loop_anchor))
                # Both pinned Render16bit loops have the same baseline tail.
                candidate = baseline_loop.replace(loop_anchor, prefix[0], 1)
                if path == tms_path:
                    self.assertEqual(candidate.count(baseline_loop), 1)
                    candidate = candidate.replace(baseline_loop, optimized_overscan, 1)
                # The dedicated palette test also exercises non-tight row pitches.
                self.compile_run(preamble + helper[0][len(include_anchor):] +
                                 "static void baseline" + signature + locals_ + baseline_loop + "\n}\n" +
                                 "static void candidate" + signature + locals_ +
                                 "const int output_width=0; const size_t output_pitch=0;\n" +
                                 candidate + "\n}\n" +
                                 "constexpr int palette_size = " + str(palette_size) + ";\n" + r"""
int main() {
    u16 src[257], pal[64], a[259], b[259];
    for(int i=0;i<257;i++)src[i]=(u16)(i%palette_size);
    for(int i=0;i<64;i++)pal[i]=(u16)(i*1023u);
    for(int size=0;size<=257;size++)
        for(int mode=0;mode<2;mode++) {
            memset(a,0x55,sizeof a); memset(b,0x55,sizeof b);
            baseline(src,(u8*)(a+1),pal,size,mode!=0);
            candidate(src,(u8*)(b+1),pal,size,mode!=0);
            assert(!memcmp(a,b,sizeof a));
        }
}
""", cpp=True)


if __name__ == "__main__":
    unittest.main()
