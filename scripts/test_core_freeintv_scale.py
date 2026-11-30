"""Verify the exact FreeIntv dual-screen scale kernel and its workspace guards."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES
from core_vulkan_frame_contract import (FREEINTV_CLEAR_OLD, FREEINTV_PRESENT_OLD,
                                       prepare_vulkan_frame_contract)

HARNESS = r"""
static uint32_t seed=0x9e3779b9u;
static uint32_t rnd(void) { seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed; }
static void check(unsigned w,unsigned h,unsigned offset,unsigned pitch) {
    unsigned n=pitch*(2*h+2)+8;
    unsigned *src=malloc(w*h*sizeof(*src)), *a=malloc(n*sizeof(*a)), *b=malloc(n*sizeof(*b));
    assert(src&&a&&b);
    for(unsigned i=0;i<w*h;++i)src[i]=rnd();
    for(unsigned i=0;i<n;++i)a[i]=b[i]=rnd();
    for(unsigned y=0;y<2*h;++y)for(unsigned x=0;x<2*w;++x)a[pitch+y*pitch+offset+x]=src[(y/2)*w+x/2];
    ambient_freeintv_scale2x(src,b+pitch+offset,w,h,pitch);
    assert(!memcmp(a,b,n*sizeof(*a)));free(src);free(a);free(b);
}
int main(void) {
    for(unsigned w=1;w<70;++w)for(unsigned h=1;h<20;++h)for(unsigned off=0;off<4;++off)check(w,h,off,2*w+off+3);
    for(unsigned i=0;i<32;++i){check(352,224,0,1074);check(352,224,370,1074);}
    puts("5308 complete workspace comparisons");
}
"""


class FreeIntvScaleTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/libretro.c" and "ambient_freeintv_scale2x" in new]
        self.assertEqual(len(patches), 2)
        helper = patches[0][1].split("// Render display with game screen",1)[0]
        self.assertIn("game_x_offset <= WORKSPACE_WIDTH - GAME_SCREEN_WIDTH", patches[1][1])
        self.assertIn("GAME_SCREEN_HEIGHT <= WORKSPACE_HEIGHT", patches[1][1])
        source = ("#include <assert.h>\n#include <stdint.h>\n#include <stdio.h>\n"
                  "#include <stdlib.h>\n#include <string.h>\n" + helper + HARNESS)
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "scale.c"
            path.write_text(source)
            exe = path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)


    def test_scale_and_frame_contract_compose_for_all_public_profiles(self):
        patches = [(old, new) for path, old, new in PATCHES["freeintv"]
                   if path == "src/libretro.c" and "ambient_freeintv_scale2x" in new]
        self.assertEqual(len(patches), 2)
        header, game_screen = [old for old, _ in patches]
        # The scale anchor is the real function header and its original loop
        # contributes two of the compositor's 19 indexed workspace accesses.
        fixture = (header + "\r\n{\r\n    unsigned int* multi_buffer;\r\n" +
                   FREEINTV_CLEAR_OLD + game_screen +
                   "    multi_buffer[y * WORKSPACE_WIDTH + x] = 0;\r\n" * 17 +
                   "if (y >= WORKSPACE_HEIGHT) continue;\r\n"
                   "                for (x = h->x\r\n}\r\n" + FREEINTV_PRESENT_OLD)
        for profile in ("baseline", "optimized", "optimized-a57"):
            with self.subTest(profile=profile), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                path = root / "src/libretro.c"
                path.parent.mkdir()
                source = fixture
                if profile != "baseline":
                    for old, new in patches:
                        self.assertEqual(source.count(old), 1)
                        source = source.replace(old, new)
                    # A missing optimized call is not a valid baseline fallback.
                    invalid = source.replace("GAME_WIDTH, GAME_HEIGHT, WORKSPACE_WIDTH);",
                                             "GAME_WIDTH, GAME_HEIGHT, 1);")
                    self.assertNotEqual(invalid, source)
                    path.write_bytes(invalid.encode())
                    with self.assertRaisesRegex(ValueError, "scaled target stride"):
                        prepare_vulkan_frame_contract(root, "freeintv")
                    self.assertEqual(path.read_bytes().decode(), invalid)
                path.write_bytes(source.encode())
                prepare_vulkan_frame_contract(root, "freeintv")
                actual = path.read_bytes().decode()
                self.assertIn("render_multi_screen(unsigned int *multi_buffer, size_t stride)", actual)
                self.assertNotIn("multi_buffer[y * WORKSPACE_WIDTH", actual)
                self.assertIn("multi_buffer[(size_t)y * stride + workspace_x]", actual)
                if profile == "baseline":
                    self.assertNotIn("ambient_freeintv_scale2x", actual)
                else:
                    self.assertIn("unsigned int width, unsigned int height, size_t pitch)", actual)
                    self.assertIn("GAME_WIDTH, GAME_HEIGHT, stride);", actual)
                    self.assertNotIn("GAME_WIDTH, GAME_HEIGHT, WORKSPACE_WIDTH);", actual)


if __name__ == "__main__":
    unittest.main()
