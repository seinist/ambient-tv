"""Host-side execution of the actual vitaQuake II frame presentation contract."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_vulkan_frame_contract import VITAQUAKE2_FRAME_PATCHES


PREAMBLE = r"""
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <limits.h>
#include <stddef.h>
#include <string.h>
enum { RETRO_PIXEL_FORMAT_RGB565=2, RETRO_MEMORY_ACCESS_WRITE=1,
       RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER=40 };
struct retro_framebuffer {
    void *data;
    unsigned width, height;
    size_t pitch;
    unsigned format, access_flags;
};
static bool is_soft_render=true, libretro_can_dupe=true, sw_have_presented;
static int scr_width=3, scr_height=2, sw_last_width, sw_last_height;
static int sw_present_width=3, sw_present_height=2, sw_present_active, sw_heap_valid;
static size_t sw_last_pitch;
static unsigned sw_present_pitch=10, fmt=RETRO_PIXEL_FORMAT_RGB565;
static uint16_t heap[8], loan[10];
static void *tex_buffer=heap, *sw_present_target;
static bool offer;
static struct retro_framebuffer offered;
static unsigned callbacks, probes;
static const void *last_data;
static size_t last_pitch;
static unsigned last_width, last_height;
static bool environ_cb(unsigned cmd, void *data) {
    assert(cmd==RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER);
    ++probes;
    if (!offer) return false;
    *(struct retro_framebuffer *)data=offered;
    return true;
}
static void video_cb(const void *data,unsigned width,unsigned height,size_t pitch) {
    ++callbacks;
    last_data=data; last_width=width; last_height=height; last_pitch=pitch;
}
"""

SCENARIOS = r"""
int main(void) {
    /* First skipped frame must not expose uninitialized memory. */
    retro_run_video();
    assert(callbacks==0 && probes==0);
    /* Direct output retains the exact pointer and padded pitch. */
    sw_present_active=1; sw_present_target=loan;
    retro_run_video();
    assert(callbacks==1 && last_data==loan && last_pitch==10);
    assert(last_width==3 && last_height==2);
    /* Transient loss followed by skipped frame duplicates prior image. */
    sw_present_active=0; sw_present_target=NULL;
    retro_run_video();
    assert(callbacks==2 && last_data==NULL && last_pitch==10 && probes==0);
    /* Geometry change during a skip cannot duplicate the old size. */
    scr_width=4;
    retro_run_video();
    assert(callbacks==2);
    /* A completed heap frame restores output after the resize. */
    sw_present_active=1; sw_heap_valid=1;
    retro_run_video();
    assert(callbacks==3 && last_data==heap && last_width==4 && last_pitch==8);
    /* With no duplication support, validate padded copy and guard pixels. */
    scr_width=3; libretro_can_dupe=false; offer=true;
    offered=(struct retro_framebuffer){loan,3,2,10,RETRO_PIXEL_FORMAT_RGB565,
                                        RETRO_MEMORY_ACCESS_WRITE};
    assert(ambient_valid_sw_frame(&offered));
    for(unsigned i=0;i<8;++i) heap[i]=(uint16_t)(i+10);
    memset(loan,0x55,sizeof loan);
    retro_run_video();
    assert(callbacks==4 && probes==1 && last_data==loan && last_pitch==10);
    assert(!memcmp(loan,heap,6) && !memcmp(loan+5,heap+3,6));
    assert(loan[3]==0x5555 && loan[4]==0x5555 &&
           loan[8]==0x5555 && loan[9]==0x5555);
    /* A malformed loan must not be used, even if the frontend says yes. */
    offered.pitch=5;
    assert(!ambient_valid_sw_frame(&offered));
    retro_run_video();
    assert(callbacks==5 && probes==2 && last_data==heap && last_pitch==6);
    offered.pitch=10; offered.access_flags=0;
    assert(!ambient_valid_sw_frame(&offered));
    offered.access_flags=RETRO_MEMORY_ACCESS_WRITE; offered.width=4;
    assert(!ambient_valid_sw_frame(&offered));
    offered.width=3; offered.data=(uint8_t*)loan+1;
    assert(!ambient_valid_sw_frame(&offered));
    /* Completed heap remains valid for a skip without frontend duplication. */
    sw_present_active=0;
    retro_run_video();
    assert(callbacks==6 && last_data==heap && probes==2);
    /* Never present an invalidated heap (shutdown/direct-frame transition). */
    sw_heap_valid=0;
    retro_run_video();
    assert(callbacks==6);
}
"""


class CoreFrameTransitionEvidence(unittest.TestCase):
    def test_vitaquake2_present_and_fallback(self):
        patches = VITAQUAKE2_FRAME_PATCHES["libretro/libretro.c"]
        validate = next(new for old, new in patches
                        if old.startswith("static void sw_acquire_framebuffer(void)"))
        validate = validate.split("static void sw_acquire_framebuffer(void)")[0]
        present = next(new for old, new in patches
                       if old.startswith("static void retro_run_video(void)"))
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "transition.c"
            path.write_text(PREAMBLE + validate + present + SCENARIOS)
            binary = path.with_suffix("")
            subprocess.run([cc, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
