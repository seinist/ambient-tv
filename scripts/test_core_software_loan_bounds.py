"""Execute frame-local software loan guards from five actual core patch recipes."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_vulkan_frame_contract import SOFTWARE_CORE_PATCHES, FREEINTV_PRESENT_NEW, TYRQUAKE_FRAME_PATCHES

PREAMBLE = r"""
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <limits.h>
#include <stdlib.h>
#ifdef MODEL_32
#undef PTRDIFF_MAX
#define PTRDIFF_MAX INT32_MAX
#endif
enum { RETRO_PIXEL_FORMAT_RGB565=2, RETRO_PIXEL_FORMAT_XRGB8888=1,
       RETRO_MEMORY_ACCESS_READ=1, RETRO_MEMORY_ACCESS_WRITE=2,
       RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER=40 };
struct retro_framebuffer {
    void *data;
    unsigned width, height;
    size_t pitch;
    unsigned format, access_flags;
};
static struct retro_framebuffer offered;
static unsigned probes, callbacks;
static const void *last;
static size_t last_pitch;
static unsigned last_width, last_height;
static bool provide = true;
static bool loan(unsigned cmd, void *data) {
    assert(cmd == RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER);
    ++probes;
    if (!provide) return false;
    *(struct retro_framebuffer*)data = offered;
    return true;
}
static bool (*environ_cb)(unsigned, void*) = loan;
#define Environ environ_cb
static void video_cb(const void *p, unsigned w, unsigned h, size_t pitch) {
    ++callbacks; last=p; last_width=w; last_height=h; last_pitch=pitch;
}
#define Video video_cb
static uint16_t heap16[64], loan16[64];
static uint32_t heap32[64], loan32[64];
static void *converted;
static size_t converted_stride;
static unsigned video_width=4, video_height=3;
static uint16_t *video_buffer=heap16;
static int pix_pitch=4;
static bool PokeMini_Rumbling;
static struct { int rumblelvl; } CommandLine;
static void PokeMini_VideoBlit(uint16_t *p, int stride) {
    converted=p; converted_stride=(size_t)stride;
}
static int videoWidth=4, videoHeight=3;
static unsigned videoPixelBytes=4;
static uint32_t video_pitch;
static uint8_t *videoBuffer=(uint8_t*)heap32;
#define BLIT_VIDEO_BUFFER(T, b, pal, w, h, stride, target) \
    do { converted=(target); converted_stride=(stride); } while (0)
#define WORKSPACE_WIDTH 4
#define WORKSPACE_HEIGHT 3
static bool multi_screen_enabled=true;
static void *multi_screen_buffer=heap32;
static unsigned int *frame=heap32;
static unsigned frameWidth=4, frameHeight=3;
static void render_multi_screen(unsigned int *p, size_t stride) {
    converted=p; converted_stride=stride;
}
static int SCREENWIDTH=4, SCREENHEIGHT=3, SCREENPITCH=8;
static unsigned want_fmt=RETRO_PIXEL_FORMAT_RGB565;
"""

SCENARIOS = r"""
static void reset(unsigned format, unsigned access, size_t pitch) {
    offered=(struct retro_framebuffer){
        format==RETRO_PIXEL_FORMAT_RGB565 ? (void*)loan16 : (void*)loan32,
        4,3,pitch,format,access};
    provide=true; probes=callbacks=0; last=converted=NULL;
    last_pitch=converted_stride=0;
}
static void expect_frame(void (*present)(void), void *target, size_t pitch, unsigned bpp) {
    present();
    assert(callbacks==1 && last==target && last_pitch==pitch);
    assert(last_width==4 && last_height==3);
    assert(converted==target && converted_stride==pitch/bpp);
}
int main(void) {
    const unsigned rw=RETRO_MEMORY_ACCESS_READ|RETRO_MEMORY_ACCESS_WRITE;
    const unsigned wo=RETRO_MEMORY_ACCESS_WRITE;
    const size_t big=(size_t)1 << 30;
    for (unsigned mode=0;mode<7;++mode) {
        reset(RETRO_PIXEL_FORMAT_RGB565,wo,12);
        if(mode==1) offered.width=3;
        if(mode==2) offered.height=2;
        if(mode==3) offered.access_flags=RETRO_MEMORY_ACCESS_READ;
        if(mode==4) offered.data=(char*)loan16+1;
        if(mode==5) offered.pitch=6;
        if(mode==6) provide=false;
        expect_frame(pokemini,mode?heap16:loan16,mode?8:12,2);

        reset(RETRO_PIXEL_FORMAT_XRGB8888,wo,24);
        if(mode==1) offered.width=3;
        if(mode==2) offered.height=2;
        if(mode==3) offered.access_flags=RETRO_MEMORY_ACCESS_READ;
        if(mode==4) offered.data=(char*)loan32+1;
        if(mode==5) offered.pitch=12;
        if(mode==6) provide=false;
        expect_frame(prosystem,mode?heap32:loan32,mode?16:24,4);

        reset(RETRO_PIXEL_FORMAT_XRGB8888,rw,24);
        if(mode==1) offered.width=3;
        if(mode==2) offered.height=2;
        if(mode==3) offered.access_flags=wo;
        if(mode==4) offered.data=(char*)loan32+1;
        if(mode==5) offered.pitch=12;
        if(mode==6) provide=false;
        expect_frame(freeintv,mode?heap32:loan32,mode?16:24,4);
    }

    reset(RETRO_PIXEL_FORMAT_RGB565,wo,12);
    PokeMini_Rumbling=true; CommandLine.rumblelvl=1;
    expect_frame(pokemini,heap16,8,2); assert(probes==0);
    PokeMini_Rumbling=false;
    reset(RETRO_PIXEL_FORMAT_RGB565,wo,12);
    videoPixelBytes=2; videoBuffer=(uint8_t*)heap16;
    expect_frame(prosystem,loan16,12,2);
    videoPixelBytes=4; videoBuffer=(uint8_t*)heap32;

    /* Simulate the 32-bit pointer-difference boundary without dereferencing
       huge fake surfaces; normal valid padded frames remain accepted. */
    reset(RETRO_PIXEL_FORMAT_RGB565,wo,big);
    expect_frame(pokemini,big > (size_t)PTRDIFF_MAX/3?heap16:loan16,
                 big > (size_t)PTRDIFF_MAX/3?8:big,2);
    reset(RETRO_PIXEL_FORMAT_XRGB8888,wo,big);
    expect_frame(prosystem,big > (size_t)PTRDIFF_MAX/3?heap32:loan32,
                 big > (size_t)PTRDIFF_MAX/3?16:big,4);
    reset(RETRO_PIXEL_FORMAT_XRGB8888,rw,big);
    expect_frame(freeintv,big > (size_t)PTRDIFF_MAX/3?heap32:loan32,
                 big > (size_t)PTRDIFF_MAX/3?16:big,4);
#if SIZE_MAX > UINT32_MAX
    reset(RETRO_PIXEL_FORMAT_XRGB8888,wo,((size_t)UINT32_MAX/3+1)*4);
    expect_frame(prosystem,heap32,16,4);
#endif

    reset(RETRO_PIXEL_FORMAT_RGB565,rw,8);
    assert(prboom(offered)); offered.access_flags=wo; assert(!prboom(offered));
    offered.access_flags=rw; offered.width=3; assert(!prboom(offered));
    offered.width=4; offered.height=2; assert(!prboom(offered));
    offered.height=3; offered.data=(char*)loan16+1; assert(!prboom(offered));
    offered.data=loan16; SCREENPITCH=6; offered.pitch=6; assert(!prboom(offered));
    SCREENPITCH=9; offered.pitch=9; assert(!prboom(offered));
    SCREENPITCH=(int)big; offered.pitch=big;
    assert(prboom(offered)==(big <= (size_t)PTRDIFF_MAX/3));
    SCREENPITCH=8; want_fmt=RETRO_PIXEL_FORMAT_XRGB8888;
    reset(want_fmt,rw,16); SCREENPITCH=16; assert(prboom(offered));

    reset(RETRO_PIXEL_FORMAT_RGB565,wo,12);
    assert(tyrquake(offered,8,3));
    offered.access_flags=0; assert(!tyrquake(offered,8,3));
    offered.access_flags=wo; offered.pitch=9; assert(!tyrquake(offered,8,3));
    offered.pitch=6; assert(!tyrquake(offered,8,3));
    offered.pitch=big;
    assert(tyrquake(offered,8,3)==(big <= (size_t)PTRDIFF_MAX/3));
    assert(!tyrquake(offered,8,0));
    return 0;
}
"""


def source():
    def replacement(core, anchor):
        return next(new for old, new in SOFTWARE_CORE_PATCHES[core] if anchor in old)

    poke = replacement("pokemini", "PokeMini_VideoBlit(")
    poke += "\n" + replacement("pokemini", "video_cb(")
    pro = replacement("prosystem", "BLIT_VIDEO_BUFFER(")
    doom = replacement("prboom", "fb.format == want_fmt")
    quake = next(new for old, new in TYRQUAKE_FRAME_PATCHES if "fb.pitch >= pitch" in old)
    return (PREAMBLE + "\nstatic void pokemini(void) {\n" + poke +
            "\n}\nstatic void prosystem(void) {\n" + pro +
            "\n}\nstatic void freeintv(void) {\n" + FREEINTV_PRESENT_NEW +
            "\n}\nstatic bool prboom(struct retro_framebuffer fb) {\n"
            "if (fb.data\n" + doom + " return true;\nreturn false;\n}\n"
            "static bool tyrquake(struct retro_framebuffer fb, size_t pitch, int height) {\n"
            "if (fb.data\n" + quake + " return true;\nreturn false;\n}\n" + SCENARIOS)


class SoftwareLoanBoundsTest(unittest.TestCase):
    def test_native(self):
        compiler = os.environ.get("CC", "cc")
        self.assertIsNotNone(shutil.which(compiler))
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "loan.c"
            path.write_text(source())
            for model in (False, True):
                with self.subTest(model_32=model):
                    binary = path.with_suffix("")
                    subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                                    "-fsanitize=undefined", "-fno-sanitize-recover=all",
                                    *(["-DMODEL_32"] if model else []), str(path), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
