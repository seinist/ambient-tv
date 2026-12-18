"""MAME 2003-Plus: tiled XY-swap conversion and pass-through row copies equal upstream frame_convert."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

START = "static INLINE void pix_convert_pass8888"
END = "extern bool retro_audio_buff_underrun;"

PRELUDE = r"""
#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#define INLINE inline
typedef uint32_t rgb_t;
struct rectangle { int min_x, max_x, min_y, max_y; };
struct mame_bitmap { int rowpixels; void *base; };
struct mame_display { struct rectangle game_visible_area; struct mame_bitmap *game_bitmap; };
enum { VCT_PASS8888, VCT_PASS1555, VCT_PASSPAL, VCT_PALTO565 };
static unsigned video_conversion_type;
static bool video_flip_x, video_flip_y, video_swap_xy;
static const rgb_t *video_palette;
static uint16_t *video_buffer;
static uint32_t seed = 0x2468ace1u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

HARNESS = r"""
int main(void) {
  static rgb_t palette[65536];
  for (int i = 0; i < 65536; i++) palette[i] = rnd();
  video_palette = palette;
  for (int round = 0; round < 3000; round++) {
    const int width = 1 + rnd() % 300, height = 1 + rnd() % 90, pitch = width + rnd() % 7;
    uint32_t *bitmap = malloc((size_t)pitch * height * 4);
    for (int i = 0; i < pitch * height; i++) bitmap[i] = rnd();
    struct mame_bitmap bm = { pitch, bitmap };
    struct mame_display display;
    display.game_bitmap = &bm;
    display.game_visible_area.min_x = rnd() % width;
    display.game_visible_area.max_x = display.game_visible_area.min_x + rnd() % (width - display.game_visible_area.min_x);
    display.game_visible_area.min_y = rnd() % height;
    display.game_visible_area.max_y = display.game_visible_area.min_y + rnd() % (height - display.game_visible_area.min_y);
    if (rnd() % 16 == 0) display.game_visible_area.max_x = display.game_visible_area.min_x - 1;
    video_conversion_type = rnd() % 4;
    video_flip_x = rnd() & 1; video_flip_y = rnd() & 1; video_swap_xy = rnd() & 1;
    const size_t bytes = (size_t)pitch * height * 4 + 16;
    uint16_t *a = malloc(bytes), *b = malloc(bytes);
    for (size_t i = 0; i < bytes / 2; i++) a[i] = (uint16_t)rnd();
    memcpy(b, a, bytes);
    video_buffer = a; frame_convert_old(&display);
    video_buffer = b; frame_convert_new(&display);
    assert(memcmp(a, b, bytes) == 0);
    free(a); free(b); free(bitmap);
  }
  return 0;
}
"""


def convert(source):
    return source[source.index(START):source.index(END)]


class Mame2003PlusConvertTest(unittest.TestCase):
    def test_exact_frame_conversion(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        patches = PATCHES["mame2003_plus"]
        self.assertEqual({path for path, _, _ in patches}, {"src/mame2003/video.c"})
        # Reconstruct the touched region before and after the patch from the replacements.
        _, swap_old, swap_new = patches[1]
        _, pass_old, pass_new = patches[2]
        body_old = SKELETON.replace("@@SWAP@@", swap_old).replace("@@PASS@@", pass_old)
        body_new = SKELETON.replace("@@SWAP@@", swap_new).replace("@@PASS@@", pass_new)
        source = PRELUDE
        for name, body in (("old", body_old), ("new", body_new)):
            source += ("#define frame_convert frame_convert_" + name + "\n"
                       + body.replace("static INLINE void pix_convert_",
                                      "static INLINE void " + name + "_pix_convert_")
                             .replace("CONVERT(pix_convert_", "CONVERT(" + name + "_pix_convert_")
                       + "#undef frame_convert\n#undef CONVERT_NOSWAP\n#undef CONVERT_SWAP\n"
                         "#undef CONVERT_CHOOSE\n#undef CONVERT\n")
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "convert.c"
            binary = Path(directory) / "convert"
            path.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu99", *flags, "-fno-strict-aliasing",
                                    "-Wno-unused-variable", str(path), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


# The upstream frame_convert region (pinned commit) with the two patched spans as placeholders.
SKELETON = None


def _load_skeleton():
    here = Path(__file__).resolve().parent / "fixtures" / "mame2003_plus_frame_convert.c"
    return here.read_text(encoding="utf-8")


SKELETON = _load_skeleton()


if __name__ == "__main__":
    unittest.main()
