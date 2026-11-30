"""Check narrow and empty RACE windows in every core profile."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES, remaining_compatibility_patch
from core_hotpath_patches import patched_sources

HARNESS = r"""
#include <assert.h>
#include <stdio.h>
#include <string.h>
int main(void) {
    unsigned long long cases = 0;
    for(unsigned pattern=0;pattern<65536;pattern++)
        for(unsigned first=0;first<8;first++)
            for(unsigned visible=0;visible<=8-first;visible++)
                for(int flip=0;flip<2;flip++) {
                    uint16_t a[12], b[12], pal[4]={0x7777,0xeeee,0x1234,0xabcd};
                    for(int i=0;i<12;i++) a[i]=b[i]=(uint16_t)(0x5555+i);
                    for(unsigned p=first;p<first+visible;p++) {
                        unsigned q=flip?7-p:p;
                        unsigned c=(pattern >> (14-2*q))&3;
                        if(c) a[2+p-first]=pal[c];
                    }
                    ambient_race_clip_span(b+2,pal,pattern,first,visible,flip);
                    assert(!memcmp(a,b,sizeof a)); cases++;
                }
    printf("%llu partial tile comparisons\n", cases);
    for(int x=0;x<256;x++) for(int w=0;w<256;w++) {
        int x0=x,x1=x+w;
        clamp_window(&x0,&x1);
        assert(x0>=0&&x0<=x1&&x1<=160);
        for(int p=0;p<160;p++) assert((p>=x0&&p<x1)==(p>=x&&p<x+w));
    }
    puts("65536 window geometries passed");
}
"""

# Pinned upstream drawScrollPlane, exercised with the actual compatibility and
# optimized patch pairs. A per-pixel tilemap oracle is independent of the loops.
SCROLL_SOURCE = r"""void drawScrollPlane(unsigned short* draw,
					 unsigned short* tile_table,int scrpal,
					 unsigned char dx,unsigned char dy,
					 int x0,int x1,unsigned int bw)
{
	unsigned short*tiles;
	unsigned short*pal;
	unsigned int pattern;
	unsigned int j,count,pix,idy,tile;
	int i,x2;

	dx+=x0;
	tiles = tile_table+((dy>>3)<<5)+(dx>>3);

	count = 8-(dx&0x7);
	dx &= 0xf8;
	dy &= 0x7;
	idy = 7-dy;

	i = x0;

    if (count<8)
    {
		tile = *(tiles++);
		pattern = patterns[(((tile&0x1ff))<<3) + (tile&0x4000 ? idy:dy)];
		if (pattern)
		{
			pal = &myPalettes[scrpal + (bw ? (tile&0x2000 ? 4 : 0) : ((tile>>7)&0x3c))];
			if (tile&0x8000)
			{
                pattern>>=((8-count)<<1);
                for (j=i;pattern;++j)
                {
                    pix = pattern & 0x3;
                    if (pix)
                        draw[j] = pal[pix];
                    pattern>>=2;
                }
			}
			else
			{
                pattern &= (0xffff>>((8-count)<<1));
                for (j=i+count-1;pattern;--j)
                {
                    pix = pattern & 0x3;
                    if (pix)
                        draw[j] = pal[pix];
                    pattern>>=2;
                }
			}
		}
        i+=count;
		dx+=8;
		if (dx==0)
			tiles-=32;
    }

    x2 = i+((x1-i)&0xf8);

	for (;i<x2;i+=8)
	{
		tile = *(tiles++);
		pattern = patterns[(((tile&0x1ff))<<3) + (tile&0x4000 ? idy:dy)];
		if (pattern)
		{
			pal = &myPalettes[scrpal + (bw ? (tile&0x2000 ? 4 : 0) : ((tile>>7)&0x3c))];
			/* Plot a full 8-pixel tile row by expanding each byte of the
			 * pattern through the mypatterns LUT (byte -> 4 pixel indices)
			 * and writing the 8 pixels straight out, skipping transparent
			 * (index 0) pixels. This avoids the data-dependent shift loop and
			 * is bit-identical to it (verified for all pattern values). */
			{
				unsigned short* gb = &draw[i];
				const unsigned char* p2;
				unsigned char lo = pattern & 0xff;
				unsigned char hi = (pattern >> 8) & 0xff;
				if (tile&0x8000)
				{
					/* horizontal flip: reverse pixel order */
					p2 = &mypatterns[lo<<2];
					if (p2[3]) gb[0] = pal[p2[3]];
					if (p2[2]) gb[1] = pal[p2[2]];
					if (p2[1]) gb[2] = pal[p2[1]];
					if (p2[0]) gb[3] = pal[p2[0]];
					p2 = &mypatterns[hi<<2];
					if (p2[3]) gb[4] = pal[p2[3]];
					if (p2[2]) gb[5] = pal[p2[2]];
					if (p2[1]) gb[6] = pal[p2[1]];
					if (p2[0]) gb[7] = pal[p2[0]];
				}
				else
				{
					p2 = &mypatterns[hi<<2];
					if (p2[0]) gb[0] = pal[p2[0]];
					if (p2[1]) gb[1] = pal[p2[1]];
					if (p2[2]) gb[2] = pal[p2[2]];
					if (p2[3]) gb[3] = pal[p2[3]];
					p2 = &mypatterns[lo<<2];
					if (p2[0]) gb[4] = pal[p2[0]];
					if (p2[1]) gb[5] = pal[p2[1]];
					if (p2[2]) gb[6] = pal[p2[2]];
					if (p2[3]) gb[7] = pal[p2[3]];
				}
			}
		}
		dx+=8;
		if (dx==0)
			tiles-=32;
	}

	if (x2!=x1)
	{
        count = x1-x2;
		tile = *(tiles++);
		pattern = patterns[(((tile&0x1ff))<<3) + (tile&0x4000 ? idy:dy)];
		if (pattern)
		{
			pal = &myPalettes[scrpal + (bw ? (tile&0x2000 ? 4 : 0) : ((tile>>7)&0x3c))];
			if (tile&0x8000)
			{
                pattern &= (0xffff>>((8-count)<<1));
                for (j=i;pattern;++j)
                {
                    pix = pattern & 0x3;
                    if (pix)
                        draw[j] = pal[pix];
                    pattern>>=2;
                }
			}
			else
			{
			    pattern>>=((8-count)<<1);
                for (j=i+count-1;pattern;--j)
                {
                    pix = pattern & 0x3;
                    if (pix)
                        draw[j] = pal[pix];
                    pattern>>=2;
                }
			}
		}
	}
}
"""
SCROLL_PREAMBLE = r"""#include <stdint.h>
#include <assert.h>
#include <stdio.h>
#include <string.h>
static unsigned short patterns[4096], myPalettes[192];
static unsigned char mypatterns[1024];
"""
SCROLL_HARNESS = r"""
static unsigned seed = 0x7d31aee1u;
static unsigned rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
static unsigned short map[1024];

static void reference(unsigned short *dst, int pal, unsigned dx, unsigned dy, int x0, int x1, unsigned bw)
{
    for (int x = x0; x < x1; ++x) {
        unsigned sx = (dx + x) & 255, sy = dy & 255;
        unsigned tile = map[(sy >> 3) * 32 + (sx >> 3)];
        unsigned row = tile & 0x4000 ? 7 - (sy & 7) : sy & 7;
        unsigned pattern = patterns[(tile & 511) * 8 + row];
        unsigned shift = tile & 0x8000 ? (sx & 7) * 2 : (7 - (sx & 7)) * 2;
        unsigned pixel = (pattern >> shift) & 3;
        unsigned bank = bw ? (tile & 0x2000 ? 4 : 0) : (tile >> 7) & 0x3c;
        if (pixel)
            dst[x] = myPalettes[pal + bank + pixel];
    }
}
static void compare(int pal, unsigned dx, unsigned dy, int x0, int x1, unsigned bw)
{
    unsigned short a[176], b[176], c[176];
    for (int i = 0; i < 176; ++i) a[i] = b[i] = c[i] = (unsigned short)rnd();
    reference(a+8,pal,dx,dy,x0,x1,bw);
    default_scroll(b+8,map,pal,dx,dy,x0,x1,bw);
    optimized_scroll(c+8,map,pal,dx,dy,x0,x1,bw);
    assert(memcmp(a,b,sizeof a) == 0);
    assert(memcmp(a,c,sizeof a) == 0);
}
int main(void)
{
    for (unsigned i = 0; i < 256; ++i)
        for (unsigned p = 0; p < 4; ++p)
            mypatterns[i*4+p] = (i >> (6-2*p)) & 3;
    for (int i = 0; i < 192; ++i) myPalettes[i] = (unsigned short)rnd();
    for (int i = 0; i < 4096; ++i) patterns[i] = i%7 ? (unsigned short)rnd() : 0;
    for (int i = 0; i < 1024; ++i) map[i] = (unsigned short)rnd();
    unsigned cases = 0;
    for (unsigned dx = 0; dx < 256; ++dx)
        for (int x0 = 0; x0 <= 160; ++x0)
            for (int width = 0; width <= 9 && x0+width <= 160; ++width) {
                unsigned dy = rnd() & 255, bw = rnd() & 1;
                compare(bw ? 64 : 128,dx,dy,x0,x0+width,bw); ++cases;
            }
    for (unsigned i = 0; i < 20000; ++i) {
        int x0 = rnd()%161, x1 = x0 + rnd()%(161-x0);
        unsigned dx = rnd()&255, dy = rnd()&255, bw = rnd()&1;
        compare(i&1 ? 64 : 128,dx,dy,x0,x1,bw); ++cases;
    }
    printf("%u complete scrollplane comparisons per profile\n",cases);
}
"""


class RaceClipTest(unittest.TestCase):
    def test_exact_clip(self):
        patches = [(old, new) for path, old, new in PATCHES["race"]
                   if remaining_compatibility_patch("race", path, old)]
        self.assertEqual(len(patches), 5)
        for profile in ("default", "optimized", "optimized-a57"):
            self.assertIn("graphics.c", patched_sources("race", "arm64-v8a", profile))
        anchor, replacement = patches[1]
        self.assertTrue(replacement.endswith(anchor))
        helper = replacement[:-len(anchor)]
        clamp = patches[4][1]
        source = "#include <stdint.h>\n#define NGPC_SIZEX 160\n" + helper
        source += "static void clamp_window(int *a,int *b) {int x0=*a,x1=*b;\n" + clamp + "\n*a=x0;*b=x1;}\n"
        source += HARNESS
        self.assertIn("i += visible;", patches[3][1])
        self.assertIn("if (i == x1)\n            return;", patches[3][1])
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "clip.c"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True,timeout=90)


    def test_complete_scrollplane(self):
        import platform
        from test_core_race_plot import MODEL, helper as neon_helper

        patch_list = [(old, new) for path, old, new in PATCHES["race"]
                      if path == "graphics.c"]
        anchor, replacement = next((old, new) for old, new in patch_list
                                   if old.startswith("void drawScrollPlane("))
        clip_helper = replacement[:-len(anchor)]
        native = platform.machine().lower() in {"aarch64", "arm64"}
        simd = "#define AMBIENT_RACE_NEON 1\n" + ("#include <arm_neon.h>\n" if native else MODEL)
        source = SCROLL_PREAMBLE + simd + neon_helper() + "\n" + clip_helper
        for profile in ("default", "optimized"):
            body = SCROLL_SOURCE
            applied = 0
            for old, new in patch_list:
                if old == anchor or old not in body:
                    continue
                if profile == "default" and not remaining_compatibility_patch("race", "graphics.c", old):
                    continue
                self.assertEqual(body.count(old), 1)
                body = body.replace(old, new)
                applied += 1
            self.assertEqual(applied, 2 if profile == "default" else 3)
            source += body.replace("void drawScrollPlane(", "void " + profile + "_scroll(")
        source += SCROLL_HARNESS
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "scroll.c"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([cc,"-std=c99","-O2","-fsanitize=undefined",
                            "-fno-sanitize-recover=all",str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True,timeout=90)

if __name__ == "__main__":
    unittest.main()
