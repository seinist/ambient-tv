"""Run PokeMini's production screen-shake helper against a pixel reference."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES


class PokeMiniShiftTest(unittest.TestCase):
    def test_signed_shifts_and_all_supported_scales(self):
        old, replacement = next((p[1], p[2]) for p in PATCHES["pokemini"]
                                if p[1].startswith("// Set specified area of array to zero"))
        helper = replacement.split("\n///////////////////////////////////////////////////////////", 1)[0]
        self.assertIn("ambient_pm_shift_pixels(video_buffer, (size_t)video_width * video_height, offset)", replacement)
        self.assertNotIn("ReverseArray", replacement)
        cc = shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        harness = r"""
#include <stdint.h>
#include <stddef.h>
#include <string.h>
""" + helper + r"""
#include <assert.h>
#include <stdlib.h>
static void verify(uint16_t *data, uint16_t *ref, size_t n, int64_t d) {
    data[0]=0xbeef; data[n+1]=0xcafe;
    for(size_t i=0;i<n;i++) data[i+1]=ref[i]=(uint16_t)(i*127+1);
    ambient_pm_shift_pixels(data+1,n,d);
    for(size_t i=0;i<n;i++) {
        int64_t src=(int64_t)i-d;
        assert(data[i+1]==(src>=0&&src<(int64_t)n?ref[src]:0));
    }
    assert(data[0]==0xbeef&&data[n+1]==0xcafe);
}
int main(void) {
    for(size_t n=0;n<=128;n++)
        for(int64_t d=-(int64_t)n-3;d<=(int64_t)n+3;d++) {
            uint16_t data[130], ref[128];
            verify(data,ref,n,d);
        }
    for(size_t scale=1;scale<=7;scale++) {
        size_t width=96*scale,n=width*64*scale;
        uint16_t *p=malloc((n+2)*sizeof(*p)),*ref=malloc(n*sizeof(*ref));
        assert(p&&ref);
        for(int row=-8;row<=8;row++)
            verify(p,ref,n,(int64_t)row*width*scale);
        free(p);free(ref);
    }
    uint16_t p[4]={1,2,3,4};
    ambient_pm_shift_pixels(p,4,INT64_MIN);
    assert(!p[0]&&!p[1]&&!p[2]&&!p[3]);
    p[1]=7;
    ambient_pm_shift_pixels(p,4,INT64_MAX);
    assert(!p[1]);
    ambient_pm_shift_pixels(NULL,10,1);
    return 0;
}
"""
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "shift.c"
            path.write_text(harness)
            binary = path.with_suffix("")
            subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined",str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)


if __name__ == "__main__":
    unittest.main()
