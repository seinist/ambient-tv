"""FCEUmm software loan and uncropped NTSC routing regression.

The actual source replacements are applied to an isolated translation unit.
The NTSC stub checks routing/stride, not the upstream filter's pixel algorithm.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_vulkan_frame_contract import SOFTWARE_CORE_PATCHES, prepare_vulkan_frame_contract

PREAMBLE = r"""
#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#include <assert.h>
#include <string.h>
#include <stdlib.h>
#ifdef PIXEL16
typedef uint16_t bpp_t;
#else
typedef uint32_t bpp_t;
#endif
enum { RETRO_PIXEL_FORMAT_0RGB1555=0, RETRO_PIXEL_FORMAT_XRGB8888=1,
       RETRO_PIXEL_FORMAT_RGB565=2, RETRO_PIXEL_FORMAT_UNKNOWN=99,
       RETRO_MEMORY_ACCESS_WRITE=1, RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER=40 };
struct retro_framebuffer {
    void *data;
    unsigned width,height;
    size_t pitch;
    unsigned format,access_flags;
};
#define NES_WIDTH 256
#define NES_HEIGHT 240
#define NES_NTSC_OUT_WIDTH(w) ((((w)-1)/3+1)*7)
#define NES_NTSC_WIDTH (((NES_NTSC_OUT_WIDTH(256)+3)>>2)<<2)
typedef uint8_t NES_NTSC_IN_T;
static uint8_t XDBuf[NES_WIDTH*NES_HEIGHT];
static int nes_ntsc,burst_phase;
static bool use_ntsc;
static int crop_overscan_h_left,crop_overscan_h_right,crop_overscan_v_top,crop_overscan_v_bottom;
static bpp_t *ntsc_video_out,*fceu_video_out;
static unsigned active_pixformat;
static struct retro_framebuffer offered;
static unsigned probes,calls,mode,expected_width,expected_height;
static const bpp_t *presented;
static unsigned presented_pitch, filter_pitch;
static bool environment(unsigned cmd,void *data) {
    struct retro_framebuffer *fb=data;
    assert(cmd==RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER);
    assert(fb->width==expected_width && fb->height==expected_height);
    assert(fb->access_flags==RETRO_MEMORY_ACCESS_WRITE);
    ++probes;
    if(!mode)return false;
    *fb=offered;
    return true;
}
static bool (*environ_cb)(unsigned,void*)=environment;
static void video_cb(const void *p,unsigned width,unsigned height,size_t pitch) {
    assert(width==expected_width && height==expected_height);
    ++calls; presented=p; presented_pitch=(unsigned)pitch;
}
static void nes_ntsc_blit(int *ntsc,const NES_NTSC_IN_T *gfx,NES_NTSC_IN_T *deemp,
        long in_pitch,int phase,int width,int height,void *out,long pitch) {
    assert(ntsc==&nes_ntsc && gfx && deemp==XDBuf && in_pitch==NES_WIDTH &&
           phase==burst_phase && width==NES_WIDTH && height==NES_HEIGHT);
    filter_pitch=(unsigned)pitch;
    for(int y=0;y<height;y++) {
        bpp_t *row=(bpp_t*)((uint8_t*)out+y*pitch);
        for(int x=0;x<NES_NTSC_OUT_WIDTH(width);x++)row[x]=(bpp_t)(x+y*17);
    }
}
"""
START = r"""
    unsigned width=NES_WIDTH,height=NES_HEIGHT,pitch=width*sizeof(bpp_t);
    if(use_ntsc) {
"""
MIDDLE = r"""
    } else {
        width -= crop_overscan_h_left+crop_overscan_h_right;
        height -= crop_overscan_v_top+crop_overscan_v_bottom;
        pitch=width*sizeof(bpp_t);
"""
END = r"""
        for(unsigned y=0;y<height;y++)
            for(unsigned x=0;x<width;x++)
                target[y*target_stride+x]=(bpp_t)(x+y*17);
        video_cb(target,width,height,pitch);
    }
}
static void load_game_fixture(void) {
   /* Attempt to fetch extended game info */
}
void retro_unload_game(void)
{
}
int main(void) {
    enum { CAP=(NES_NTSC_WIDTH+32)*NES_HEIGHT };
    bpp_t *heap=malloc(CAP*sizeof(bpp_t)),*loan=malloc(CAP*sizeof(bpp_t));
    uint8_t gfx[NES_WIDTH*NES_HEIGHT]={0};
    assert(heap && loan);
    ntsc_video_out=fceu_video_out=heap;
#ifdef PIXEL16
    active_pixformat=RETRO_PIXEL_FORMAT_RGB565;
#else
    active_pixformat=RETRO_PIXEL_FORMAT_XRGB8888;
#endif
    for(unsigned ntsc=0;ntsc<2;ntsc++) {
        use_ntsc=ntsc!=0;
        for(unsigned crop=0;crop<2;crop++) {
            crop_overscan_h_left=crop?8:0;crop_overscan_h_right=crop?4:0;
            crop_overscan_v_top=crop?3:0;crop_overscan_v_bottom=crop?5:0;
            unsigned width=NES_WIDTH-(crop?12:0);
            expected_width=ntsc?NES_NTSC_OUT_WIDTH(width):width;
            expected_height=NES_HEIGHT-(crop?8:0);
            unsigned padded=(expected_width+16)*sizeof(bpp_t);
            for(mode=0;mode<12;mode++) {
                memset(heap,0xa5,CAP*sizeof(bpp_t));memset(loan,0xa5,CAP*sizeof(bpp_t));
                offered=(struct retro_framebuffer){loan,expected_width,expected_height,
                    padded,active_pixformat,RETRO_MEMORY_ACCESS_WRITE};
                switch(mode) {
                    case 2:offered.width++;break;
                    case 3:offered.height++;break;
                    case 4:offered.access_flags=0;break;
                    case 5:offered.pitch=(expected_width-1)*sizeof(bpp_t);break;
                    case 6:offered.pitch=padded+1;break;
                    case 7:offered.data=(uint8_t*)loan+1;break;
                    case 8:offered.format=RETRO_PIXEL_FORMAT_UNKNOWN;break;
                    case 9:offered.pitch=SIZE_MAX-(sizeof(bpp_t)-1);break;
                    case 10:offered.data=NULL;break;
                    case 11:offered.pitch=(size_t)UINT32_MAX+1;break;
                    default:break;
                }
                unsigned before=probes;
                retro_run_blit(gfx);
                bool direct=mode==1 && !(ntsc && crop);
                assert(probes-before==(unsigned)!(ntsc && crop));
                unsigned stride=direct?padded/sizeof(bpp_t):
                                   ntsc?NES_NTSC_WIDTH:expected_width;
                unsigned off=ntsc&&crop?NES_NTSC_OUT_WIDTH(8)+3*stride:0;
                bpp_t *out=direct?loan:heap;
                bpp_t *unused=direct?heap:loan;
                assert(presented==out+off && presented_pitch==stride*sizeof(bpp_t));
                if(ntsc)assert(filter_pitch==presented_pitch);
                unsigned rendered_width=ntsc?NES_NTSC_OUT_WIDTH(NES_WIDTH):expected_width;
                unsigned rendered_height=ntsc?NES_HEIGHT:expected_height;
                for(unsigned y=0;y<rendered_height;y++){
                    for(unsigned x=0;x<rendered_width;x++)assert(out[y*stride+x]==(bpp_t)(x+y*17));
                    for(unsigned x=rendered_width;x<stride;x++){
                        const uint8_t *p=(const uint8_t*)(out+y*stride+x);
                        for(size_t j=0;j<sizeof(bpp_t);j++)assert(p[j]==0xa5);
                    }
                }
                for(size_t i=0;i<CAP*sizeof(bpp_t);i++)assert(((uint8_t*)unused)[i]==0xa5);
                assert(ntsc_video_out==heap && fceu_video_out==heap);
            }
        }
    }
    assert(calls==48);
    /* Unnegotiated format must not acquire a framebuffer. */
    unsigned old=probes,pitch=16;
    active_pixformat=RETRO_PIXEL_FORMAT_UNKNOWN;
    assert(ambient_fceumm_target(heap,4,4,&pitch)==heap && pitch==16 && probes==old);
    active_pixformat=RETRO_PIXEL_FORMAT_XRGB8888;
    load_game_fixture();
    assert(active_pixformat==RETRO_PIXEL_FORMAT_UNKNOWN);
    active_pixformat=RETRO_PIXEL_FORMAT_RGB565;
    retro_unload_game();
    assert(active_pixformat==RETRO_PIXEL_FORMAT_UNKNOWN);
    free(heap);free(loan);
}
"""


class FceummFrameTest(unittest.TestCase):
    def test_loans_and_ntsc_routing(self):
        patches=SOFTWARE_CORE_PATCHES["fceumm"]
        cc=shutil.which("cc")
        self.assertIsNotNone(cc)
        fixture=PREAMBLE+patches[1][0]+START+patches[3][0]+MIDDLE+patches[2][0]+END
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            source=root/"src/drivers/libretro/libretro.c"
            source.parent.mkdir(parents=True)
            source.write_text(fixture)
            prepare_vulkan_frame_contract(root,"fceumm")
            patched=source.read_text()
            for _,new in patches:
                self.assertIn(new,patched)
            source.write_text(fixture.replace(patches[2][0],"/* drift */"))
            snapshot=source.read_bytes()
            with self.assertRaises(ValueError):
                prepare_vulkan_frame_contract(root,"fceumm")
            self.assertEqual(source.read_bytes(),snapshot)
            source.write_text(patched)
            for define in ("-DPIXEL16","-DPIXEL32"):
                binary=root/"test"
                subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",define,
                                "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                                str(source),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True)


if __name__=="__main__":
    unittest.main()
