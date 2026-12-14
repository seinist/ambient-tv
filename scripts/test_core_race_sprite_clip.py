"""Exhaustively test the actual double-sided RACE sprite clipping branch."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""#include <assert.h>
#include <stdint.h>
#include <string.h>
#include <stdio.h>
typedef struct { unsigned char flip, x, pal; } MYSPRITE;
static void clipped(unsigned short *draw, const unsigned short *pal, unsigned pattern, int cx, int x0, int x1, int flip_value)
{
    MYSPRITE sprite = {(unsigned char)(flip_value ? 0x80 : 0), 0, 0};
    MYSPRITE *spr = &sprite;
    if (x0 >= x1 || cx+8 <= x0 || cx >= x1) {
        return;
    }
"""
HARNESS = r"""}
static void compare(unsigned pattern, int cx, int x0, int x1, int flip)
{
    unsigned short a[24], b[24], pal[4] = {0xaaaa, 0x1234, 0xbeef, 0xeeee};
    for (int i=0; i<24; ++i) a[i]=b[i]=(unsigned short)(0x5100+i);
    for (int p=x0; p<x1; ++p)
    {
        const int offset=p-cx;
        if (offset >= 0 && offset < 8)
        {
            const unsigned index=(pattern >> (flip ? 2*offset : 14-2*offset)) & 3;
            if (index) a[p+8]=pal[index];
        }
    }
    clipped(b+8,pal,pattern,cx,x0,x1,flip);
    assert(!memcmp(a,b,sizeof a));
}
int main(void)
{
    unsigned long long cases=0;
    for (unsigned pattern=0; pattern<65536; ++pattern)
        for (int flip=0; flip<2; ++flip)
            for (int first=1; first<=7; ++first)
                for (int width=0; width<=8; ++width)
                {
                    compare(pattern,-first,0,width,flip);
                    compare(pattern,4-first,4,4+width,flip);
                    cases+=2;
                }
    printf("%llu partial sprite comparisons passed\n", cases);
}
"""

class RaceSpriteClipTest(unittest.TestCase):
    def test_exact_double_sided_clip(self):
        path, old, new = next((path, old, new) for path, old, new in PATCHES["race"]
                              if old.startswith("        if (cx<x0)\n"))
        self.assertTrue(remaining_compatibility_patch("race", path, old))
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "clip.c"
            path.write_text(PREAMBLE + new + HARNESS)
            binary = path.with_suffix("")
            subprocess.run([cc, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=90)

if __name__ == "__main__":
    unittest.main()
