"""Verify WonderSwan host palette coherence across RAM writes and format changes."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (WSWAN_RESOLVED_HEAD_NEW,
                                  WSWAN_RESOLVED_WRITE_OLD, WSWAN_RESOLVED_WRITE_NEW,
                                  WSWAN_RESOLVED_FORMAT_OLD, WSWAN_RESOLVED_FORMAT_NEW,
                                  WSWAN_RESOLVED_RESET_OLD, WSWAN_RESOLVED_RESET_NEW,
                                  WSWAN_RESOLVED_SCAN_OLD, WSWAN_RESOLVED_SCAN_NEW)

PREAMBLE = "#include <stdint.h>\n#include <stdbool.h>\n#include <string.h>\n#include <stdio.h>\n#include <assert.h>\n#include <time.h>\ntypedef uint32_t uint32;\ntypedef uint16_t uint16;\ntypedef uint8_t uint8;\nstatic uint8 wsRAM[65536];\nstatic uint32 wsCols[16][16];\n#define MAKECOLOR_15(r,g,b,a) (((r>>3)<<10)|((g>>3)<<5)|(b>>3))\n#define MAKECOLOR_15_1(r,g,b,a) (((b>>3)<<10)|((g>>3)<<5)|(r>>3))\n#define MAKECOLOR_16(r,g,b,a) (((r>>3)<<11)|((g>>2)<<5)|(b>>3))\n#define MAKECOLOR_24(r,g,b,a) ((r<<16)|(g<<8)|b)\nstatic void WSwan_SetMonoPalette(int depth,uint32 start,uint32 end){(void)depth;(void)start;(void)end;}\nstatic uint32 old_wsCols[16][16],old_ColorMap[4096];\n"
FORMAT_WRAPPER = "void NAME(int depth, uint32 mono_start, uint32 mono_end)\n{\n   unsigned r, g, b;\n   for(r = 0; r < 16; r++)\n      for(g = 0; g < 16; g++)\n         for(b = 0; b < 16; b++)\n         {\n            uint32 neo_r, neo_g, neo_b;\n\n            neo_r = r * 17;\n            neo_g = g * 17;\n            neo_b = b * 17;\n\n            switch(depth)\n            {\n               case 15: ColorMap[(r << 8) | (g << 4) | (b << 0)] = MAKECOLOR_15(neo_r, neo_g, neo_b, 0); break;\n#if defined(ABGR1555)\n               case 16: ColorMap[(r << 8) | (g << 4) | (b << 0)] = MAKECOLOR_15_1(neo_r, neo_g, neo_b, 0); break;\n#else\n               case 16: ColorMap[(r << 8) | (g << 4) | (b << 0)] = MAKECOLOR_16(neo_r, neo_g, neo_b, 0); break;\n#endif\n               case 24: ColorMap[(r << 8) | (g << 4) | (b << 0)] = MAKECOLOR_24(neo_r, neo_g, neo_b, 0); break;\n            }\n         }\n\nBLOCK}\n"
RESET_WRAPPER = "static void NAME(void){\n    unsigned u0,u1;\nBLOCK}\n"
SCAN_WRAPPER = "static __attribute__((noinline)) void NAME(uint16 *target,int depth,const uint8 *b_bg,const uint8 *b_bg_pal){\n    unsigned l;\nBLOCK}\n"
HARNESS = "static uint32 seed=0x9e3779b9u;\nstatic uint32 rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}\nstatic uint8 pixels[256],palettes[256];\nstatic union {uint32 align; uint16 u16[456]; uint32 u32[228];} a,b;\nstatic void compare(int depth){\n    for(unsigned x=0;x<256;x++){pixels[x]=(uint8)rnd();palettes[x]=rnd()&15;}\n    memset(&a,0xa5,sizeof a);memset(&b,0xa5,sizeof b);\n    OldScan(a.u16+2,depth,pixels,palettes);NewScan(b.u16+2,depth,pixels,palettes);\n    assert(!memcmp(&a,&b,sizeof a));\n    assert(!memcmp(wsCols,old_wsCols,sizeof wsCols));\n    assert(!memcmp(ColorMap,old_ColorMap,sizeof ColorMap));\n    for(unsigned i=0;i<16;i++)for(unsigned j=0;j<16;j++)assert(ambient_ws_colors[i][j]==old_ColorMap[old_wsCols[i][j]]);\n}\nint main(void){\n    const int depths[]={15,16,24,17};\n    unsigned count=0;\n    for(unsigned d=0;d<4;d++){\n        NewFormat(depths[d],0,0);OldFormat(depths[d],0,0);NewReset();OldReset();compare(depths[d]);++count;\n        /* Every 12-bit color is written through both RAM byte lanes. */\n        for(unsigned color=0;color<4096;color++){\n            unsigned index=color&255,addr=0xfe00+index*2;\n            wsRAM[addr]=color&255;WSwan_GfxWSCPaletteRAMWrite(addr,wsRAM[addr]);OldWrite(addr,wsRAM[addr]);\n            compare(depths[d]);++count;\n            wsRAM[addr+1]=(color>>8)|0xf0;WSwan_GfxWSCPaletteRAMWrite(addr+1,wsRAM[addr+1]);OldWrite(addr+1,wsRAM[addr+1]);\n            assert(wsCols[index>>4][index&15]==color);\n            compare(depths[d]);++count;\n        }\n        /* MemoryStateAction reconstructs colors from all palette RAM bytes. */\n        for(unsigned i=0xfe00;i<=0xffff;i++)wsRAM[i]=rnd();\n        for(unsigned i=0xfe00;i<=0xffff;i++){WSwan_GfxWSCPaletteRAMWrite(i,wsRAM[i]);OldWrite(i,wsRAM[i]);}\n        compare(depths[d]);++count;\n        NewFormat(depths[(d+1)&3],0,0);OldFormat(depths[(d+1)&3],0,0);compare(depths[(d+1)&3]);++count;\n        NewReset();OldReset();compare(depths[d]);++count;\n    }\n    printf(\"%u scanlines and %u resolved palette checks\\n\",count,count*256);\n    return 0;\n}\n"


class WonderSwanPaletteTest(unittest.TestCase):
    def test_exact_resolved_palette(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        old_write = (WSWAN_RESOLVED_WRITE_OLD.replace("WSwan_GfxWSCPaletteRAMWrite", "OldWrite")
                     .replace("wsCols", "old_wsCols").replace("   ws_offset=", "   (void)data;\n   ws_offset="))
        old_format = (FORMAT_WRAPPER.replace("NAME", "OldFormat").replace("BLOCK", WSWAN_RESOLVED_FORMAT_OLD)
                      .replace("ColorMap", "old_ColorMap"))
        old_reset = (RESET_WRAPPER.replace("NAME", "OldReset").replace("BLOCK", WSWAN_RESOLVED_RESET_OLD)
                     .replace("wsCols", "old_wsCols"))
        old_scan = (SCAN_WRAPPER.replace("NAME", "OldScan").replace("BLOCK", WSWAN_RESOLVED_SCAN_OLD)
                    .replace("wsCols", "old_wsCols").replace("ColorMap", "old_ColorMap"))
        source = (PREAMBLE + WSWAN_RESOLVED_HEAD_NEW + WSWAN_RESOLVED_WRITE_NEW +
                  old_write + old_format + old_reset +
                  FORMAT_WRAPPER.replace("NAME", "NewFormat").replace("BLOCK", WSWAN_RESOLVED_FORMAT_NEW) +
                  RESET_WRAPPER.replace("NAME", "NewReset").replace("BLOCK", WSWAN_RESOLVED_RESET_NEW) +
                  old_scan +
                  SCAN_WRAPPER.replace("NAME", "NewScan").replace("BLOCK", WSWAN_RESOLVED_SCAN_NEW) +
                  HARNESS)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "palette.c"
            exe = path.with_suffix("")
            path.write_text(source)
            for flags in ([], ["-DABGR1555"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                                    "-fsanitize=undefined", "-fno-sanitize-recover=all",
                                    *flags, str(path), "-o", str(exe)], check=True)
                    subprocess.run([str(exe)], check=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
