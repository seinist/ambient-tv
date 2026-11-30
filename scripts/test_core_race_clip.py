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


if __name__ == "__main__":
    unittest.main()
