"""Pin-checked O2EM ROM geometry and ABGR1555 phosphor history regression."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES


class O2emMediaTest(unittest.TestCase):
    def test_rom_geometry_and_ghost_history(self):
        guard = next(p[2] for p in PATCHES["o2em"] if p[1].startswith("   /* Get ROM CRC */"))
        guard = guard.split("   /* Get ROM CRC */", 1)[0]
        ghost = next(p[2] for p in PATCHES["o2em"] if p[1].startswith("#define BLEND_FRAMES_GHOST("))
        cc = shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        source = r"""
#include <stdint.h>
#include <stdbool.h>
#include <stddef.h>
#include <assert.h>
#include <stdarg.h>
#define RETRO_LOG_ERROR 3
static void log_cb(int level, const char *fmt, ...) {(void)level;(void)fmt;}
static uint8_t rom_table[8][4096];
static bool valid(const uint8_t *data, size_t size) {
""" + guard + r"""
    return true;
}
#define EMUWIDTH 3
#define EMUHEIGHT 2
#define TEX_WIDTH 5
static uint16_t mbmp[TEX_WIDTH*EMUHEIGHT], mbmp_prev[TEX_WIDTH*EMUHEIGHT];
""" + ghost + r"""
static void blend(void) { BLEND_FRAMES_GHOST(95); }
int main(void) {
    uint8_t rom=1;
    for (size_t n=0;n<=1024*1024;n+=1024) {
        bool expected = (n==2048 || n==3072 || n==4096 || n==6144 ||
           n==8192 || n==9216 || n==10240 || n==12288 || n==14336 ||
           n==15360 || n==16384 || n==18432 || n==21504 || n==24576 ||
           n==32768 || n==65536 || n==131072 || n==262144 || n==524288 || n==1048576);
        assert(valid(&rom,n)==expected);
    }
    assert(!valid(NULL,2048)); assert(!valid(&rom,SIZE_MAX));
    for (int i=0;i<TEX_WIDTH*EMUHEIGHT;i++) {
        mbmp[i]=0; mbmp_prev[i]=0x7fff;
    }
    mbmp[3]=mbmp[4]=mbmp[8]=mbmp[9]=0x1234;
    blend();
    // 31*95/128 = 23 on every independent five-bit channel.
    for (int y=0;y<EMUHEIGHT;y++) for (int x=0;x<EMUWIDTH;x++) {
        int i=y*TEX_WIDTH+x;
        assert(mbmp[i]==(23|(23<<5)|(23<<10)));
        assert(mbmp_prev[i]==mbmp[i]);
    }
    for (int y=0;y<EMUHEIGHT;y++) for (int x=EMUWIDTH;x<TEX_WIDTH;x++) {
        assert(mbmp[y*TEX_WIDTH+x]==0x1234);
        assert(mbmp_prev[y*TEX_WIDTH+x]==0x7fff);
    }
    blend();
    // Bright current frame never dims below itself.
    assert(mbmp[0]==(23|(23<<5)|(23<<10)));
    return 0;
}
"""
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "media.c"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([cc, "-std=c99", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
