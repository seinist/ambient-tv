"""Nestopia crosshair geometry and all-profile safety regression."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES, prepare_remaining, remaining_compatibility_patch
from core_hotpath_patches import replace_once
from core_build_policy import COMPATIBILITY_HOTPATH_CORES

PREAMBLE = r"""
#include <stdint.h>
#include <stddef.h>
#include <limits.h>
#include <cassert>
#include <vector>
namespace Api { struct Video { struct Output { enum { WIDTH=256, HEIGHT=240, NTSC_WIDTH=602 }; }; }; }
#define CROSSHAIR_SIZE 3
#define MAX(a,b) ((a)>(b)?(a):(b))
#define MIN(a,b) ((a)<(b)?(a):(b))
static int video_width;
static uint32_t *video_buffer;
"""
HARNESS = r"""
int main() {
    const uint32_t guard=0x5a5a5a5a;
    const int widths[]={256,602};
    for(int width:widths) {
        video_width=width;
        std::vector<uint32_t> frame(width*240,guard);
        video_buffer=frame.data();
        for(int y=0;y<240;y++)for(int x=0;x<256;x++) {
            draw_crosshair(x,y);
            int px=width==602?(int)(x*2.36):x;
            for(int dy=-4;dy<=4;dy++)for(int dx=-4;dx<=4;dx++) {
                int xx=px+dx,yy=y+dy;
                if(xx<0||xx>=width||yy<0||yy>=240)continue;
                bool hit=(dy==0&&dx>=-3&&dx<=3)||(dx==0&&dy>=-3&&dy<=3);
                uint32_t expected=hit?((dx+dy)%2==0?UINT32_MAX:0):guard;
                assert(frame[yy*width+xx]==expected);
                if(hit)frame[yy*width+xx]=guard;
            }
            // In particular, a clipped right-edge arm cannot wrap to the
            // next row. ASan guards the last row's allocation boundary.
            if(px>=width-3&&y<239)assert(frame[(y+1)*width]==guard);
        }
        for(uint32_t value:frame)assert(value==guard);
        const int invalid[]={INT_MIN,-1,256,602,INT_MAX};
        for(int x:invalid)draw_crosshair(x,120);
        const int invalid_y[]={INT_MIN,-1,240,INT_MAX};
        for(int y:invalid_y)draw_crosshair(128,y);
        video_width=0;draw_crosshair(10,10);
        video_width=width;video_buffer=nullptr;draw_crosshair(10,10);
        for(uint32_t value:frame)assert(value==guard);
    }
}
"""


class NestopiaCrosshairTest(unittest.TestCase):
    @staticmethod
    def patch():
        return next((old,new) for path,old,new in PATCHES["nestopia"]
                    if path=="libretro/libretro.cpp" and old.startswith("void draw_crosshair("))

    def test_native(self):
        _,new=self.patch()
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"crosshair.cpp"
            path.write_text(PREAMBLE+new+HARNESS)
            binary=path.with_suffix("")
            subprocess.run([cxx,"-std=c++11","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)

    def test_default_profile_patch(self):
        self.assertIn("nestopia",COMPATIBILITY_HOTPATH_CORES)
        files={}
        for relative,old,new in PATCHES["nestopia"]:
            if remaining_compatibility_patch("nestopia",relative,old):
                files.setdefault(relative,[]).append((old,new))
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            for relative,selected in files.items():
                source=root/relative
                source.parent.mkdir(parents=True,exist_ok=True)
                source.write_text("\n/* fixture */\n".join(old for old,_ in selected))
            prepare_remaining(root,"nestopia",replace_once,compatibility_only=True)
            for relative,selected in files.items():
                self.assertEqual((root/relative).read_text(),
                                 "\n/* fixture */\n".join(new for _,new in selected))


if __name__=="__main__":
    unittest.main()
