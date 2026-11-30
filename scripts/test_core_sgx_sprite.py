"""Run the exact SuperGrafx non-collision sprite dispatch, including clipped spans."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (SGX_SPRITE_HEADER_OLD, SGX_SPRITE_HEADER_NEW,
                                  SGX_SPRITE_LOOP_OLD, SGX_SPRITE_LOOP_NEW)
from test_core_pce_sprite import MODEL as PCE_MODEL

MODEL = PCE_MODEL.replace("AMBIENT_PCE_NEON", "AMBIENT_SGX_NEON")
WRAPPER = "#define SPRF_HFLIP 0x00800\nstruct Vdc { uint8 spr_tile_cache[1][1][16]; };\nstruct Sprite { unsigned no,sub_y,flags; };\nstatic void NAME(uint16 *line, int32 screen_pos, int32 end, Vdc *vdc, bool forward, uint32 prio_or)\n{\n   Sprite SpriteList[1]={{0,0,forward?SPRF_HFLIP:0u}};\n   for(int i=0;i<1;++i) {\n      int32 pos=screen_pos;\n      if(pos>end) continue;\n      uint16 *dest_pix=line+pos;\n      if(false) {}\nBLOCK\n   }\n}\n"
HARNESS = "static uint32 seed=0x9e3779b9u;\nstatic uint32 rnd(){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}\nstatic void compare(int pos,int end,Vdc *vdc,bool forward,uint32 prio){\n   uint16 a[128],b[128];\n   for(unsigned i=0;i<128;++i)a[i]=b[i]=(uint16)rnd();\n   Original(a+32,pos,end,vdc,forward,prio);\n   Optimized(b+32,pos,end,vdc,forward,prio);\n   assert(!memcmp(a,b,sizeof a));\n}\nint main(){\n   Vdc vdc={};\n   for(int end=-2;end<=520;++end)\n      for(int pos=-32;pos<=540;++pos)\n         assert(ambient_sgx_visible_sprite(pos,end)==(pos>=0 && pos+16<=end));\n   const int positions[]={-32,-16,-1,0,1,16,17,31,32,33,47,48,49,63,64,65};\n   for(unsigned mask=0;mask<65536;++mask){\n      for(unsigned j=0;j<16;++j)vdc.spr_tile_cache[0][0][j]=(mask&(1u<<j))?1+rnd()%15:0;\n      for(unsigned flip=0;flip<2;++flip)\n         for(unsigned priority=0;priority<2;++priority){\n            uint32 prio=0x100u|((rnd()&15)<<4)|(priority?0x8000:0);\n            compare(positions[mask&15],64,&vdc,flip,prio);\n            compare(mask&31,64,&vdc,flip,prio);\n         }\n   }\n   puts(\"524288 sprite comparisons plus 299679 range checks\");\n}\n"


class SuperGrafxSpriteTest(unittest.TestCase):
    def test_exact_sprite_dispatch(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        helper = SGX_SPRITE_HEADER_NEW[len(SGX_SPRITE_HEADER_OLD):].lstrip("\n")
        split = WRAPPER.index("static void NAME")
        prefix, wrapper = WRAPPER[:split], WRAPPER[split:]
        source = (MODEL + helper + prefix +
                  wrapper.replace("NAME", "Original").replace("BLOCK", SGX_SPRITE_LOOP_OLD) +
                  wrapper.replace("NAME", "Optimized").replace("BLOCK", SGX_SPRITE_LOOP_NEW) +
                  HARNESS)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "sprite.cpp"
            exe = path.with_suffix("")
            path.write_text(source)
            required = ["-DAMBIENT_TEST_REQUIRE_NATIVE_NEON=1"] if os.environ.get(
                "AMBIENT_REQUIRE_NATIVE_NEON") == "1" else []
            subprocess.run([compiler, "-std=c++11", "-O2", *required,
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
