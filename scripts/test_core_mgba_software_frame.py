"""mGBA postprocessing loans only the final output, not emulator/history storage."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_vulkan_frame_contract import prepare_vulkan_frame_contract
from test_core_mgba_blend import ORIGINAL, candidate_source

PREAMBLE = r"""
#include "libretro.h"
#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#define VIDEO_WIDTH_MAX 256
#define VIDEO_HEIGHT_MAX 224
#define COLOR_16_BIT 1
#define COLOR_5_6_5 1
typedef uint16_t mColor;
static mColor src[512], prev1[512], prev2[512], prev3[512], heap[512], loan[40];
static mColor *outputBuffer=src, *outputBufferPrev1=prev1, *outputBufferPrev2=prev2,
              *outputBufferPrev3=prev3, lut[65536], *ccLUT=lut;
static bool colorCorrectionEnabled;
static unsigned mode, calls, probes;
static const void *presented;
static size_t presented_pitch;
static struct retro_framebuffer offered;
static bool environment(unsigned cmd, void *data) {
    struct retro_framebuffer *fb=data;
    assert(cmd==RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER);
    assert(fb->width==13 && fb->height==2 && fb->access_flags==RETRO_MEMORY_ACCESS_WRITE);
    ++probes;
    if(!mode)return false;
    *fb=offered;
    return true;
}
static bool (*environCallback)(unsigned,void*)=environment;
static void videoCallback(const void *p,unsigned width,unsigned height,size_t pitch) {
    assert(width==13 && height==2);
    ++calls; presented=p; presented_pitch=pitch;
}
static mColor* ppOutputBuffer = NULL;

static void (*videoPostProcess)(unsigned width, unsigned height) = NULL;
"""
HEADER = r"""
#include <stdint.h>
#include <stddef.h>
enum { RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER=40,
       RETRO_PIXEL_FORMAT_RGB565=2, RETRO_MEMORY_ACCESS_WRITE=1 };
struct retro_framebuffer { void *data; unsigned width,height; size_t pitch;
                           unsigned format,access_flags; };
"""
# Minimal stride fixtures for the other three modes. Mix and SmartMix are the
# exact original/patched upstream functions from the differential blend test.
def stride_fixture(name, spaces, advance_spaces):
    return ("static void videoPostProcess"+name+"(unsigned width, unsigned height) {\n"
            "\tmColor *dst"+spaces+"= ppOutputBuffer;\n"
            "\tfor (unsigned y=0;y<height;y++) {\n"
            "\t\tfor(unsigned x=0;x<width;x++)dst[x]=outputBuffer[y*VIDEO_WIDTH_MAX+x];\n"
            "\t\tdst"+advance_spaces+"+= VIDEO_WIDTH_MAX;\n"
            "\t}\n}\n")


END = r"""
static void present(unsigned width, unsigned height) {
    if (videoPostProcess) {
			videoPostProcess(width, height);
			videoCallback(ppOutputBuffer, width, height, VIDEO_WIDTH_MAX * sizeof(mColor));
    } else videoCallback(outputBuffer,width,height,VIDEO_WIDTH_MAX*sizeof(mColor));
}
int main(void) {
    ppOutputBuffer=heap;
    for(unsigned i=0;i<65536;i++)lut[i]=(uint16_t)i;
    for(unsigned i=0;i<512;i++)src[i]=(uint16_t)(i*11u);
    for(unsigned smart=0;smart<5;smart++) {
        switch(smart) {
            case 0:videoPostProcess=videoPostProcessCc;break;
            case 1:videoPostProcess=videoPostProcessMix;break;
            case 2:videoPostProcess=videoPostProcessMixSmart;break;
            case 3:videoPostProcess=videoPostProcessLcdGhost;break;
            default:videoPostProcess=videoPostProcessLcdGhostFast;break;
        }
        mColor expected[512], expected_history[3][512];
        for(unsigned cc=0;cc<2;cc++) {
            colorCorrectionEnabled=cc!=0;
            memset(prev1,0,sizeof prev1);memset(prev2,0,sizeof prev2);memset(prev3,0,sizeof prev3);
            memset(heap,0x55,sizeof heap);
            mode=0;present(13,2);
            assert(presented==heap && presented_pitch==512);
            memcpy(expected,heap,sizeof expected);
            memcpy(expected_history[0],prev1,sizeof prev1);
            memcpy(expected_history[1],prev2,sizeof prev2);
            memcpy(expected_history[2],prev3,sizeof prev3);
            for(unsigned invalid=0;invalid<=8;invalid++) {
                memset(prev1,0,sizeof prev1);memset(prev2,0,sizeof prev2);memset(prev3,0,sizeof prev3);
                memset(heap,0x55,sizeof heap);memset(loan,0x55,sizeof loan);
                mode=1;
                offered=(struct retro_framebuffer){loan,13,2,40,RETRO_PIXEL_FORMAT_RGB565,RETRO_MEMORY_ACCESS_WRITE};
                switch(invalid) {
                    case 1: offered.width=12;break;
                    case 2: offered.height=3;break;
                    case 3: offered.access_flags=0;break;
                    case 4: offered.pitch=24;break;
                    case 5: offered.pitch=27;break;
                    case 6: offered.data=(uint8_t*)loan+1;break;
                    case 7: offered.format=0;break;
                    case 8: offered.pitch=SIZE_MAX-1;break;
                    default:break;
                }
                present(13,2);
                if(!invalid) {
                    assert(presented==loan && presented_pitch==40);
                    assert(!memcmp(loan,expected,26));
                    assert(!memcmp(loan+20,expected+256,26));
                    for(unsigned i=13;i<20;i++)assert(loan[i]==0x5555 && loan[i+20]==0x5555);
                    for(unsigned i=0;i<512;i++)assert(heap[i]==0x5555);
                } else {
                    assert(presented==heap && presented_pitch==512);
                    assert(!memcmp(heap,expected,sizeof heap));
                    for(unsigned i=0;i<40;i++)assert(loan[i]==0x5555);
                }
                assert(!memcmp(prev1,expected_history[0],sizeof prev1));
                assert(!memcmp(prev2,expected_history[1],sizeof prev2));
                assert(!memcmp(prev3,expected_history[2],sizeof prev3));
                assert(ppOutputBuffer==heap && outputBuffer==src);
            }
        }
    }
    unsigned before=probes;
    videoPostProcess=NULL;
    present(13,2);
    assert(probes==before && presented==src && calls==101);
}
"""


class MgbaSoftwareFrameTest(unittest.TestCase):
    def test_baseline_and_optimized_postprocessing(self):
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        for optimized in (False,True):
            with self.subTest(optimized=optimized), tempfile.TemporaryDirectory() as temp:
                root=Path(temp)
                path=root/"src/platform/libretro/libretro.c"
                path.parent.mkdir(parents=True)
                fixture=(PREAMBLE+stride_fixture("Cc"," "," ")+
                         (candidate_source() if optimized else ORIGINAL)+
                         stride_fixture("LcdGhost","      ","      ")+
                         stride_fixture("LcdGhostFast","     ","      ")+END)
                path.write_text(fixture)
                (path.parent/"libretro.h").write_text(HEADER)
                prepare_vulkan_frame_contract(root,"mgba")
                patched=path.read_text()
                self.assertIn("dst += dstStride;",patched)
                self.assertNotIn("dst      += VIDEO_WIDTH_MAX;",patched)
                self.assertNotIn("dst     += VIDEO_WIDTH_MAX;",patched)
                self.assertNotIn("dst += VIDEO_WIDTH_MAX;",patched)
                # Source drift must be atomic, not leave a partially patched file.
                path.write_text(fixture.replace("dst      += VIDEO_WIDTH_MAX;", "dst += width;"))
                drift=path.read_bytes()
                with self.assertRaises(ValueError):
                    prepare_vulkan_frame_contract(root,"mgba")
                self.assertEqual(path.read_bytes(),drift)
                path.write_text(patched)
                binary=path.with_suffix("")
                subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                                "-fsanitize=undefined","-fno-sanitize-recover=all",
                                str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True)


if __name__=="__main__":
    unittest.main()
