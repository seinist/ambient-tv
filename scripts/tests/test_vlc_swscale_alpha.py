"""Compile the actual VLC alpha hotpath patch against its pinned reference block."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
PATCH = ROOT / "native/vlc-aar/patches/0990-swscale-alpha-row-hotpaths.patch"
# Exact upstream c84ef1ed, modules/video_chroma/swscale.c, lines 608-635.
ORIGINAL = r'''static void ExtractA( picture_t *p_dst, const picture_t *restrict p_src,
                      unsigned offset )
{
    plane_t *d = &p_dst->p[0];
    const plane_t *s = &p_src->p[0];

    for( unsigned y = 0; y < p_dst->format.i_height; y++ )
        for( unsigned x = 0; x < p_dst->format.i_width; x++ )
            d->p_pixels[y*d->i_pitch+x] = s->p_pixels[y*s->i_pitch+4*x+offset];
}

static void InjectA( picture_t *p_dst, const picture_t *restrict p_src,
                     unsigned offset )
{
    plane_t *d = &p_dst->p[0];
    const plane_t *s = &p_src->p[0];

    for( unsigned y = 0; y < p_src->format.i_height; y++ )
        for( unsigned x = 0; x < p_src->format.i_width; x++ )
            d->p_pixels[y*d->i_pitch+4*x+offset] = s->p_pixels[y*s->i_pitch+x];
}

static void FillA( plane_t *d, unsigned i_offset )
{
    for( int y = 0; y < d->i_visible_lines; y++ )
        for( int x = 0; x < d->i_visible_pitch; x += d->i_pixel_pitch )
            d->p_pixels[y*d->i_pitch+x+i_offset] = 0xff;
}
'''

DRIVER = r'''#include <assert.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef struct {
    uint8_t *p_pixels;
    int i_pitch, i_visible_lines, i_visible_pitch, i_pixel_pitch;
} plane_t;
typedef struct {
    plane_t p[4];
    struct { unsigned i_width, i_height; } format;
} picture_t;

#define ExtractA ReferenceExtractA
#define InjectA ReferenceInjectA
#define FillA ReferenceFillA
#include "reference.inc"
#undef ExtractA
#undef InjectA
#undef FillA
#include "candidate.inc"

static uint32_t state = 132597;
static uint32_t next(void) {
    state ^= state << 13;
    state ^= state >> 17;
    state ^= state << 5;
    return state;
}
static picture_t picture(uint8_t *p, unsigned w, unsigned h, int pitch, int pixelpitch) {
    picture_t v = {0};
    v.p[0] = (plane_t){p, pitch, (int)h, (int)w * pixelpitch, pixelpitch};
    v.format.i_width = w;
    v.format.i_height = h;
    return v;
}
int main(void) {
    enum { CAP = 65536 };
    uint8_t *a = malloc(CAP), *b = malloc(CAP), *c = malloc(CAP);
    assert(a && b && c);
    for (unsigned j = 0; j < CAP; j++) a[j] = (uint8_t)next();
    for (unsigned i = 0; i < 10000; i++) {
        unsigned w = next() % 128, h = next() % 46, offset = i % 4;
        int sp = 4 * w + 1 + next() % 31, dp = w + 1 + next() % 23;
        memset(b, 0x71, CAP); memset(c, 0x71, CAP);
        picture_t src = picture(a + i % 13, w, h, sp, 4);
        picture_t dst = picture(b + i % 7, w, h, dp, 1);
        picture_t alt = picture(c + i % 7, w, h, dp, 1);
        ReferenceExtractA(&dst, &src, offset); ExtractA(&alt, &src, offset);
        assert(!memcmp(b, c, CAP));
        memset(b, 0x29, CAP); memset(c, 0x29, CAP);
        src = picture(a + i % 13, w, h, dp, 1);
        dst = picture(b + i % 7, w, h, sp, 4);
        alt = picture(c + i % 7, w, h, sp, 4);
        ReferenceInjectA(&dst, &src, offset); InjectA(&alt, &src, offset);
        assert(!memcmp(b, c, CAP));
        for (int p = 1; p <= 4; p++) {
            memset(b, 0x21, CAP); memset(c, 0x21, CAP);
            dst = picture(b + i % 7, w, h, sp, p);
            alt = picture(c + i % 7, w, h, sp, p);
            unsigned off = offset % (unsigned)p;
            ReferenceFillA(&dst.p[0], off); FillA(&alt.p[0], off);
            assert(!memcmp(b, c, CAP));
        }
    }
    free(a); free(b); free(c);
    return 0;
}
'''


class VlcSwscaleAlphaTest(unittest.TestCase):
    def test_patch_and_exact_pixels(self):
        compilers = [c for c in ("clang", "gcc") if shutil.which(c)]
        self.assertTrue(compilers, "C compiler required")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / "modules/video_chroma/swscale.c"
            path.parent.mkdir(parents=True)
            source = "\n" * 607 + ORIGINAL + "\nstatic void CopyPad( picture_t *p_dst, const picture_t *p_src )\n"
            path.write_text(source)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            subprocess.run(["git", "apply", "--check", str(PATCH)], cwd=root, check=True)
            subprocess.run(["git", "apply", str(PATCH)], cwd=root, check=True)
            patched = path.read_text().split("static void ExtractA(", 1)[1]
            candidate = "static void ExtractA(" + patched.split("static void CopyPad(", 1)[0].rstrip() + "\n"
            (root / "reference.inc").write_text(ORIGINAL)
            (root / "candidate.inc").write_text(candidate)
            (root / "driver.c").write_text(DRIVER)
            subprocess.run(["git", "apply", "--reverse", str(PATCH)], cwd=root, check=True)
            self.assertEqual(path.read_text(), source)
            for compiler in compilers:
                with self.subTest(compiler=compiler):
                    subprocess.run([compiler, "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror",
                                    "-fsanitize=undefined", "-fno-sanitize-recover=all",
                                    "driver.c", "-o", "test-alpha"], cwd=root, check=True)
                    subprocess.run([str(root / "test-alpha")], cwd=root, check=True)


if __name__ == "__main__":
    unittest.main()
