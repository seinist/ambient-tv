"""Differential validation of the exact pinned WonderSwan tile-cache patch."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (WSWAN_TCACHE_TABLE_OLD, WSWAN_TCACHE_TABLE_NEW,
                                  WSWAN_TCACHE_OLD, WSWAN_TCACHE_NEW, patched_sources)

PREAMBLE = "#include <stdint.h>\n#include <stdbool.h>\n#include <string.h>\n#include <stdio.h>\n#include <assert.h>\n#include <time.h>\n#define INLINE inline\n#define NO_INLINE __attribute__((noinline))\ntypedef uint8_t uint8;\ntypedef uint32_t uint32;\ntypedef uint64_t uint64;\nstatic uint8 wsRAM[65536];\n"
GLOBALS = "uint8 wsTCache[512*64],wsTCache2[512*64],wsTCacheFlipped[512*64],wsTCacheFlipped2[512*64];\nuint8 wsTCacheUpdate[512],wsTCacheUpdate2[512],wsTileRow[8];\nint wsVMode;\n"
# Exact unchanged public invalidation and mode functions from the same pin.
UNCHANGED = "void WSWan_TCacheInvalidByAddr(uint32 ws_offset)\n{\n   if(wsVMode  && (ws_offset>=0x4000)&&(ws_offset<0x8000))\n   {\n      wsTCacheUpdate[(ws_offset-0x4000)>>5]=false; /*invalidate tile*/\n      return;\n   }\n   else if((ws_offset>=0x2000)&&(ws_offset<0x4000))\n   {\n      wsTCacheUpdate[(ws_offset-0x2000)>>4]=false; /*invalidate tile*/\n      return;\n   }\n\n   if(wsVMode  && (ws_offset>=0x8000)&&(ws_offset<0xc000))\n   {\n      wsTCacheUpdate2[(ws_offset-0x8000)>>5]=false; /*invalidate tile*/\n      return;\n   }\n   else if((ws_offset>=0x4000)&&(ws_offset<0x6000))\n   {\n      wsTCacheUpdate2[(ws_offset-0x4000)>>4]=false; /*invalidate tile*/\n      return;\n   }\n}\n\nvoid wsSetVideo(int number,bool force)\n{\n   if((number!=wsVMode)||(force))\n   { \n      wsVMode=number;\n      memset(wsTCacheUpdate,0,512);\n      memset(wsTCacheUpdate2,0,512);\n   }\n}\n\n"
HARNESS = "static uint32 rng=0x9e3779b9u;\nstatic uint32 rnd(void){rng^=rng<<13;rng^=rng>>17;rng^=rng<<5;return rng;}\nstatic void check(unsigned number,unsigned line,int flipv,int fliph,int bank){\n    old_wsGetTile(number,line,flipv,fliph,bank);wsGetTile(number,line,flipv,fliph,bank);\n    assert(!memcmp(old_wsTileRow,wsTileRow,8));\n    assert(!memcmp(old_wsTCacheUpdate,wsTCacheUpdate,512));\n    assert(!memcmp(old_wsTCacheUpdate2,wsTCacheUpdate2,512));\n}\nstatic void compare_cache(void){\n    assert(!memcmp(old_wsTCache,wsTCache,sizeof wsTCache));\n    assert(!memcmp(old_wsTCache2,wsTCache2,sizeof wsTCache2));\n    assert(!memcmp(old_wsTCacheFlipped,wsTCacheFlipped,sizeof wsTCacheFlipped));\n    assert(!memcmp(old_wsTCacheFlipped2,wsTCacheFlipped2,sizeof wsTCacheFlipped2));\n}\nint main(void){\n    wsMakeTiles();old_wsMakeTiles();\n    for(unsigned a=0;a<256;a++)for(unsigned b=0;b<256;b++){\n       uint64 row=ambient_ws_plane[a]|(ambient_ws_plane[b]<<1);uint8 n[8],f[8];\n       ambient_ws_store_row(n,f,row);assert(!memcmp(n,tiles[a][b][0],8));assert(!memcmp(f,tiles[a][b][1],8));\n    }\n    for(unsigned i=0;i<65536;i++)wsRAM[i]=rnd();\n    for(int mode=0;mode<8;mode++){\n       old_wsVMode=wsVMode=mode;\n       memset(wsTCacheUpdate,0,512);memset(old_wsTCacheUpdate,0,512);\n       memset(wsTCacheUpdate2,0,512);memset(old_wsTCacheUpdate2,0,512);\n       for(int bank=0;bank<2;bank++)for(unsigned tile=0;tile<512;tile++)\n         for(unsigned line=0;line<8;line++)for(int flipv=0;flipv<2;flipv++)for(int fliph=0;fliph<2;fliph++)check(tile,line,flipv,fliph,bank);\n       compare_cache();\n       for(unsigned k=0;k<2000;k++){\n          unsigned tile=rnd()&511, bank=rnd()&1;\n          bool second=bank&&(mode&7);\n          unsigned addr=(mode==6||mode==7)?(second?0x8000:0x4000)+(tile<<5):(second?0x4000:0x2000)+(tile<<4);\n          wsRAM[addr+(rnd()&((mode==6||mode==7)?31:15))]^=0xff;\n          (second?wsTCacheUpdate2:wsTCacheUpdate)[tile]=0;\n          (second?old_wsTCacheUpdate2:old_wsTCacheUpdate)[tile]=0;\n          check(tile,rnd()&7,rnd()&1,rnd()&1,bank);\n       }\n       compare_cache();\n    }\n    /* Exercise the original public invalidation/mode functions, including\n     * writes at both ends of all VRAM banks and repeated mode changes. */\n    const int modes[]={0,6,7,0,7,6,6};\n    for(unsigned m=0;m<sizeof(modes)/sizeof(modes[0]);++m){\n       int mode=modes[m];\n       wsSetVideo(mode,m==6);old_wsSetVideo(mode,m==6);\n       assert(!memcmp(old_wsTCacheUpdate,wsTCacheUpdate,512));\n       assert(!memcmp(old_wsTCacheUpdate2,wsTCacheUpdate2,512));\n       for(int bank=0;bank<2;bank++)for(unsigned tile=0;tile<512;tile++)check(tile,0,0,0,bank);\n       for(unsigned addr=0;addr<65536;addr++){\n          wsRAM[addr]^=(uint8)(addr+1);\n          WSWan_TCacheInvalidByAddr(addr);old_WSWan_TCacheInvalidByAddr(addr);\n          unsigned tile=0;int bank=0;bool visible=false;\n          if(mode==0 && addr>=0x2000 && addr<0x4000){tile=(addr-0x2000)>>4;visible=true;}\n          if(mode!=0 && addr>=0x4000 && addr<0xc000){bank=addr>=0x8000;tile=(addr-(bank?0x8000:0x4000))>>5;visible=true;}\n          if(visible){\n             assert(!(bank?wsTCacheUpdate2:wsTCacheUpdate)[tile]);\n             check(tile,rnd()&7,rnd()&1,rnd()&1,bank);\n          }\n       }\n       compare_cache();\n    }\n    puts(\"65536 plane pairs, 278144 tile rows, 458752 VRAM writes and cache comparisons\");\n    return 0;\n}\n"


class WonderSwanTileTest(unittest.TestCase):
    def test_exact_tile_cache(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        names = ("wsTCache", "wsTCache2", "wsTCacheFlipped", "wsTCacheFlipped2",
                 "wsTCacheUpdate", "wsTCacheUpdate2", "wsTileRow", "wsVMode",
                 "wsMakeTiles", "wsGetTile", "wsSetVideo", "WSWan_TCacheInvalidByAddr")
        original = re.sub(r"\b(" + "|".join(names) + r")\b", r"old_\1",
                          GLOBALS + WSWAN_TCACHE_TABLE_OLD + UNCHANGED + WSWAN_TCACHE_OLD)
        optimized = GLOBALS + WSWAN_TCACHE_TABLE_NEW + UNCHANGED + WSWAN_TCACHE_NEW
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "tcache.c"
            exe = path.with_suffix("")
            path.write_text(PREAMBLE + original + optimized + HARNESS)
            for flags in ([], ["-DTCACHE_OFF=1"], ["-U__BYTE_ORDER__"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                                    "-fsanitize=undefined", "-fno-sanitize-recover=all",
                                    *flags, str(path), "-o", str(exe)], check=True)
                    subprocess.run([str(exe)], check=True, timeout=90)

    def test_source_evidence(self):
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            for profile in ("optimized", "optimized-a57"):
                self.assertIn("mednafen/wswan/tcache.c",
                              patched_sources("mednafen_wswan", abi, profile))
            self.assertNotIn("mednafen/wswan/tcache.c",
                             patched_sources("mednafen_wswan", abi, "baseline"))


if __name__ == "__main__":
    unittest.main()
