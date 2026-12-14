"""RACE priority/row clipping regression using the pinned full sprite sorter."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

FIXTURE = r"""void sortSprites(unsigned int bw)
{
    unsigned int spriteCode;
    unsigned char x, y, prevx=0, prevy=0;
    unsigned int i, j;
    unsigned short tile;
    MYSPRITEREF *spr;

    /* initialize the number of sprites in each structure */
    memset(mySprPri40.count, 0, 152);
    memset(mySprPri80.count, 0, 152);
    memset(mySprPriC0.count, 0, 152);

    for (i=0;i<64;i++)
    {
        spriteCode = *((unsigned short *)(sprite_table+4*i));

        prevx = (spriteCode & 0x0400 ? prevx : 0) + *(sprite_table+4*i+2);
        x = prevx + *scrollSpriteX;

        prevy = (spriteCode & 0x0200 ? prevy : 0) + *(sprite_table+4*i+3);
        y = prevy + *scrollSpriteY;

        if ((x>167 && x<249) || (y>151 && y<249) || (spriteCode<=0xff) || ((spriteCode & 0x1800)==0))
            continue;

		mySprites[i].x = x;
		mySprites[i].pal = bw ? ((spriteCode>>11)&0x04) : ((sprite_palette_numbers[i]&0xf)<<2);
		mySprites[i].flip = spriteCode>>8;
		tile = (spriteCode & 0x01ff)<<3;

        for (j = 0; j < 8; ++j,++y)
        {
        	if (y>151)
        		continue;
            switch (spriteCode & 0x1800)
            {
                case 0x1800:
                spr = &mySprPriC0.refs[y][mySprPriC0.count[y]++];
                break;
                case 0x1000:
                spr = &mySprPri80.refs[y][mySprPri80.count[y]++];
                break;
                case 0x0800:
                spr = &mySprPri40.refs[y][mySprPri40.count[y]++];
                break;
                default: continue;
            }
            spr->id = i;
            spr->tile = tile + (spriteCode&0x4000 ? 7-j : j);
        }
    }
}"""
PREAMBLE = r"""#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <assert.h>

typedef struct { unsigned char flip, x, pal; } MYSPRITE;
typedef struct { unsigned short tile; unsigned char id; } MYSPRITEREF;
typedef struct { unsigned char count[152]; MYSPRITEREF refs[152][64]; } MYSPRITEDEF;
typedef struct { MYSPRITEDEF pri40, pri80, priC0; MYSPRITE sprites[64]; } State;
static State *state;
#define mySprPri40 (state->pri40)
#define mySprPri80 (state->pri80)
#define mySprPriC0 (state->priC0)
#define mySprites (state->sprites)
static unsigned short sprite_words[128];
static unsigned char *sprite_table = (unsigned char *)sprite_words;
static unsigned char sx, sy, palette[64];
static unsigned char *scrollSpriteX = &sx, *scrollSpriteY = &sy, *sprite_palette_numbers = palette;
"""
HARNESS = r"""
static unsigned seed=0x5d1a947bu;
static unsigned rnd(void) { seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed; }
static State a,b;

static void compare(unsigned bw)
{
    memset(&a,0x5a,sizeof a); memset(&b,0x5a,sizeof b);
    state=&a; old_sort(bw);
    state=&b; new_sort(bw);
    assert(memcmp(&a,&b,sizeof a)==0);
}
int main(void)
{
    unsigned cases=0;
    for(unsigned y=0;y<256;y++)
        for(unsigned x=0;x<256;x++)
            for(unsigned pri=1;pri<=3;pri++)
                for(unsigned flip=0;flip<2;flip++) {
                    memset(sprite_words,0,sizeof sprite_words);
                    sx=sy=0;
                    sprite_words[0]=(unsigned short)(0x100 | (pri<<11) | (flip<<14) | ((x+y)&0xff));
                    sprite_table[2]=(unsigned char)x; sprite_table[3]=(unsigned char)y;
                    palette[0]=(unsigned char)rnd();
                    compare((x^y)&1); ++cases;
                }
    for(unsigned n=0;n<20000;n++) {
        sx=(unsigned char)rnd();sy=(unsigned char)rnd();
        for(unsigned i=0;i<128;i++)sprite_words[i]=(unsigned short)rnd();
        for(unsigned i=0;i<64;i++)palette[i]=(unsigned char)rnd();
        compare(n&1);++cases;
    }
    /* Every sprite in a single priority list on the same scanline. */
    for(unsigned pri=1;pri<=3;pri++) for(unsigned y=0;y<256;y++) {
        sx=sy=0;
        for(unsigned i=0;i<64;i++) {
            sprite_words[2*i]=(unsigned short)(0x100|(pri<<11)|(i&0xff));
            sprite_table[4*i+2]=0;sprite_table[4*i+3]=(unsigned char)y;
        }
        compare(y&1);++cases;
    }
    printf("%u complete sprite sorting comparisons passed\n",cases);
}
"""

class RaceSpriteSortTest(unittest.TestCase):
    def test_exact_sort(self):
        old, new = next((old, new) for path, old, new in PATCHES["race"]
                        if path == "graphics.c" and "Priority is constant for this sprite" in new)
        self.assertEqual(FIXTURE.count(old), 1)
        source = PREAMBLE + FIXTURE.replace("void sortSprites(", "void old_sort(")
        source += FIXTURE.replace(old, new).replace("void sortSprites(", "void new_sort(")
        source += HARNESS
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "sort.c"
            path.write_text(source)
            binary = path.with_suffix("")
            # The pinned palette ternary mixes signed and unsigned operands.
            # AArch64 GCC 13/14 with UBSan reports a false -Wstringop-overflow for
            # count[line]: rows are clipped to [-7,151], so line is always < 152;
            # the exhaustive comparison below exercises every row and wrap.
            subprocess.run([cc, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-Wno-sign-compare", "-Wno-stringop-overflow", "-fsanitize=undefined",
                            "-fno-sanitize-recover=all", str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=120)

if __name__ == "__main__":
    unittest.main()
