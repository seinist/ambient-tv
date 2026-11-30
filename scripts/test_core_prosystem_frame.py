"""Execute the ProSystem palette blit and frame-local target contract."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_vulkan_frame_contract import SOFTWARE_CORE_PATCHES, prepare_vulkan_frame_contract

# The upstream macro's row/pixel operations, with whitespace normalized.
PREAMBLE = r"""
#include <stddef.h>
#include <stdint.h>
#include <stdbool.h>
#include <stdlib.h>
#include <assert.h>
#include <string.h>
enum { RETRO_PIXEL_FORMAT_RGB565=2, RETRO_PIXEL_FORMAT_XRGB8888=1,
       RETRO_MEMORY_ACCESS_WRITE=1, RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER=40 };
struct retro_framebuffer {
    void *data;
    unsigned width,height;
    size_t pitch;
    unsigned format,access_flags;
};
static uint8_t *videoBuffer;
static uint8_t videoPixelBytes;
static int videoWidth,videoHeight;
static uint16_t display_palette16[256];
static uint32_t display_palette32[256];
static struct retro_framebuffer offered;
static bool offer;
static unsigned probes,calls;
static const void *presented;
static size_t presented_pitch;
static bool environment(unsigned cmd,void *data) {
    struct retro_framebuffer *fb=data;
    assert(cmd==RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER);
    assert(fb->width==(unsigned)videoWidth && fb->height==(unsigned)videoHeight);
    assert(fb->access_flags==RETRO_MEMORY_ACCESS_WRITE);
    ++probes;
    if(!offer)return false;
    *fb=offered;
    return true;
}
static bool (*environ_cb)(unsigned,void*)=environment;
static void video_cb(const void *p,unsigned width,unsigned height,size_t pitch) {
    assert(width==(unsigned)videoWidth && height==(unsigned)videoHeight);
    ++calls; presented=p; presented_pitch=pitch;
}
#define BLIT_VIDEO_BUFFER(typename_t, src, palette, width, height, pitch, dst) \
   { \
      typename_t *surface = (typename_t*)dst; \
      uint32_t x, y; \
      for(y = 0; y < (unsigned)(height); y++) \
      { \
         typename_t *surface_ptr = surface; \
         const uint8_t *src_ptr = src; \
         for(x = 0; x < (unsigned)(width); x++) \
            *(surface_ptr++) = *(palette + *(src_ptr++)); \
         surface += pitch; \
         src += width; \
      } \
   }
static void present(const uint8_t *buffer) {
    uint32_t video_pitch=320;
"""
HARNESS = r"""
}
int main(void) {
    uint8_t src[320*292], saved[320*292];
    const size_t capacity=336u*292u*4u;
    uint8_t *heap=malloc(capacity), *loan=malloc(capacity);
    assert(heap && loan);
    videoBuffer=heap;
    for(unsigned i=0;i<256;i++){
        display_palette16[i]=(uint16_t)(i*257u);
        display_palette32[i]=i*65793u;
    }
    for(size_t i=0;i<sizeof src;i++)src[i]=(uint8_t)(i*37u);
    memcpy(saved,src,sizeof src);
    const int widths[]={1,7,319,320}, heights[]={1,2,223,292};
    for(unsigned bytes=2;bytes<=4;bytes+=2) {
        videoPixelBytes=(uint8_t)bytes;
        for(unsigned w=0;w<4;w++)for(unsigned h=0;h<4;h++) {
            videoWidth=widths[w];videoHeight=heights[h];
            size_t tight=(size_t)videoWidth*bytes, padded=tight+16*bytes;
            for(unsigned mode=0;mode<11;mode++) {
                memset(heap,0xa5,capacity);memset(loan,0xa5,capacity);
                offer=mode!=0;
                offered=(struct retro_framebuffer){loan,(unsigned)videoWidth,
                    (unsigned)videoHeight,padded,bytes==2?RETRO_PIXEL_FORMAT_RGB565:
                    RETRO_PIXEL_FORMAT_XRGB8888,RETRO_MEMORY_ACCESS_WRITE};
                switch(mode) {
                    case 2:offered.width++;break;
                    case 3:offered.height++;break;
                    case 4:offered.access_flags=0;break;
                    case 5:offered.pitch=tight-1;break;
                    case 6:offered.pitch=padded+1;break;
                    case 7:offered.data=loan+1;break;
                    case 8:offered.format=0;break;
                    case 9:offered.pitch=SIZE_MAX-(bytes-1);break;
                    case 10:offered.data=NULL;break;
                    default:break;
                }
                present(src);
                const uint8_t *out=mode==1?loan:heap;
                const uint8_t *unused=mode==1?heap:loan;
                size_t pitch=mode==1?padded:tight;
                assert(presented==out && presented_pitch==pitch);
                assert(videoBuffer==heap && !memcmp(src,saved,sizeof src));
                for(int y=0;y<videoHeight;y++){
                    for(int x=0;x<videoWidth;x++){
                        unsigned index=src[y*videoWidth+x];
                        const void *expected=bytes==2?(const void*)&display_palette16[index]:
                                                       (const void*)&display_palette32[index];
                        assert(!memcmp(out+y*pitch+x*bytes,expected,bytes));
                    }
                    for(size_t x=tight;x<pitch;x++)assert(out[y*pitch+x]==0xa5);
                }
                for(size_t i=pitch*(size_t)videoHeight;i<capacity;i++)assert(out[i]==0xa5);
                for(size_t i=0;i<capacity;i++)assert(unused[i]==0xa5);
            }
        }
    }
    assert(calls==352 && probes==352);
    free(heap);free(loan);
}
"""


class ProsystemFrameTest(unittest.TestCase):
    def test_presentation(self):
        cc=shutil.which("cc")
        self.assertIsNotNone(cc)
        patches=SOFTWARE_CORE_PATCHES["prosystem"]
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            source=root/"core/libretro.c"
            source.parent.mkdir()
            fixture=PREAMBLE+patches[1][0]+HARNESS
            source.write_text(fixture)
            prepare_vulkan_frame_contract(root,"prosystem")
            patched=source.read_text()
            self.assertIn(patches[1][1],patched)
            source.write_text(fixture.replace(patches[1][0],"/* drift */"))
            snapshot=source.read_bytes()
            with self.assertRaises(ValueError):
                prepare_vulkan_frame_contract(root,"prosystem")
            self.assertEqual(source.read_bytes(),snapshot)
            source.write_text(patched)
            binary=root/"test"
            subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined,address","-fno-sanitize-recover=all",
                            str(source),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)


if __name__=="__main__":
    unittest.main()
