"""Caprice32: register-resident span renderers equal the upstream global-pointer loops bit for bit."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PRELUDE = r"""
#include <assert.h>
#include <stdint.h>
#include <string.h>
static struct { uint32_t *scr_pos; unsigned int scr_bps; } CPC;
static struct { unsigned int palette[34]; } GateArray;
static uint8_t RendBuff[800], Widths[64];
static uint8_t *RendWid, *RendOut;
static uint32_t seed = 0xC0FFEE11u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

HARNESS = r"""
typedef void (*render_fn)(void);
static uint32_t screenA[200000], screenB[200000];
static void run(render_fn fn, uint32_t *screen, int start, int spans, uint8_t **out, uint8_t **wid, uint32_t **pos) {
  RendOut = RendBuff; RendWid = Widths; CPC.scr_pos = screen + start;
  for (int i = 0; i < spans; ++i) fn();
  *out = RendOut; *wid = RendWid; *pos = CPC.scr_pos;
}
int main(void) {
  render_fn olds[4] = { old_render16bpp, old_render16bpp_doubleY, old_render32bpp, old_render32bpp_doubleY };
  render_fn news[4] = { new_render16bpp, new_render16bpp_doubleY, new_render32bpp, new_render32bpp_doubleY };
  for (int round = 0; round < 4000; ++round) {
    for (int i = 0; i < 34; ++i) GateArray.palette[i] = rnd();
    for (int i = 0; i < 800; ++i) RendBuff[i] = rnd() % 34;
    for (int i = 0; i < 64; ++i) Widths[i] = rnd() % 13;
    CPC.scr_bps = 384 + rnd() % 400;
    int variant = round % 4, spans = 1 + rnd() % 60, start = rnd() % 1000;
    for (int i = 0; i < 200000; ++i) screenA[i] = screenB[i] = rnd();
    uint8_t *oa, *wa, *ob, *wb; uint32_t *pa, *pb;
    run(olds[variant], screenA, start, spans, &oa, &wa, &pa);
    run(news[variant], screenB, start, spans, &ob, &wb, &pb);
    assert(oa == ob && wa == wb && pa - screenA == pb - screenB);
    assert(memcmp(screenA, screenB, sizeof screenA) == 0);
  }
  return 0;
}
"""


class Cap32RenderTest(unittest.TestCase):
    def test_exact_span_renderers(self):
        compiler = shutil.which("clang") or shutil.which("gcc")
        if compiler is None:
            self.skipTest("No C compiler")
        ((path, old, new),) = PATCHES["cap32"]
        # The upstream file uses CRLF line endings; the compiled fixture is LF.
        old, new = old.replace("\r\n", "\n"), new.replace("\r\n", "\n")
        self.assertEqual(path, "cap32/crtc.c")
        rename = lambda block, prefix: block.replace("void render", f"void {prefix}render")
        source = PRELUDE + rename(old, "old_") + rename(new, "new_") + HARNESS
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "render.c"
            binary = Path(directory) / "render"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=gnu11", "-Wno-deprecated-register", *flags, str(src), "-o",
                                    str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
