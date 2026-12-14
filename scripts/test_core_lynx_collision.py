"""Check exact Lynx sprite dispatch, collision state, RAM aliasing and cycle counts."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import LYNX_COLLISION_OLD, LYNX_COLLISION_NEW, patched_sources

PREAMBLE = "#include <stdint.h>\n#include <assert.h>\n#include <stdio.h>\n#include <string.h>\n#include <chrono>\ntypedef uint32_t uint32;\ntypedef uint16_t uint16;\ntypedef uint8_t uint8;\n#define INLINE inline\n#define SPR_RDWR_CYC 3\n#define RAM_PEEK(m) (mRamPointer[(uint16)(m)])\n#define RAM_POKE(m1,m2) {mRamPointer[(uint16)(m1)]=(m2);}\nstatic uint32 cycles_used;\nenum {sprite_background_shadow=0,sprite_background_noncollide,sprite_boundary_shadow,\n      sprite_boundary,sprite_normal,sprite_noncollide,sprite_xor_shadow,sprite_shadow};\nstruct CSusie {\n    uint8 *mRamPointer;\n    uint32 mLineBaseAddress,mLineCollisionAddress;\n    int mSPRCTL0_Type,mSPRCOLL_Collide,mSPRSYS_NoCollide,mSPRCOLL_Number,mCollision;\n    void WritePixel(uint32,uint32);\n    uint32 ReadPixel(uint32);\n    void WriteCollision(uint32,uint32);\n    uint32 ReadCollision(uint32);\n    void ProcessPixel(uint32,uint32);\n    void OriginalPixel(uint32,uint32);\n};\n"
# Exact unchanged RAM helpers from the pinned upstream translation unit.
METHODS = "INLINE void CSusie::WritePixel(uint32 hoff,uint32 pixel)\n{\n        const uint16 scr_addr=mLineBaseAddress+(hoff/2);\n\n        uint8 dest=RAM_PEEK(scr_addr);\n        if(!(hoff&0x01))\n        {\n                // Upper nibble screen write\n                dest&=0x0f;\n                dest|=pixel<<4;\n        }\n        else\n        {\n                // Lower nibble screen write\n                dest&=0xf0;\n                dest|=pixel;\n        }\n        RAM_POKE(scr_addr,dest);\n\n        // Increment cycle count for the read/modify/write\n        cycles_used+=2*SPR_RDWR_CYC;\n}\n\nINLINE uint32 CSusie::ReadPixel(uint32 hoff)\n{\n        const uint16 scr_addr=mLineBaseAddress+(hoff/2);\n\n        uint32 data=RAM_PEEK(scr_addr);\n        if(!(hoff&0x01))\n        {\n                // Upper nibble read\n                data>>=4;\n        }\n        else\n        {\n                // Lower nibble read\n                data&=0x0f;\n        }\n\n        // Increment cycle count for the read/modify/write\n        cycles_used+=SPR_RDWR_CYC;\n\n        return data;\n}\n\nINLINE void CSusie::WriteCollision(uint32 hoff,uint32 pixel)\n{\n        const uint16 col_addr=mLineCollisionAddress+(hoff/2);\n\n        uint8 dest=RAM_PEEK(col_addr);\n        if(!(hoff&0x01))\n        {\n                // Upper nibble screen write\n                dest&=0x0f;\n                dest|=pixel<<4;\n        }\n        else\n        {\n                // Lower nibble screen write\n                dest&=0xf0;\n                dest|=pixel;\n        }\n        RAM_POKE(col_addr,dest);\n\n        // Increment cycle count for the read/modify/write\n        cycles_used+=2*SPR_RDWR_CYC;\n}\n\nINLINE uint32 CSusie::ReadCollision(uint32 hoff)\n{\n        const uint16 col_addr=mLineCollisionAddress+(hoff/2);\n\n        uint32 data=RAM_PEEK(col_addr);\n        if(!(hoff&0x01))\n        {\n                // Upper nibble read\n                data>>=4;\n        }\n        else\n        {\n                // Lower nibble read\n                data&=0x0f;\n        }\n\n        // Increment cycle count for the read/modify/write\n        cycles_used+=SPR_RDWR_CYC;\n\n        return data;\n}\n\n\n"
HARNESS = "static uint8 a[65536],b[65536];\nstatic uint32 seed=0x9e3779b9u;\nstatic uint32 rnd(){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}\nint main(){\n    for(auto &x:a)x=rnd();memcpy(b,a,sizeof a);\n    unsigned count=0;\n    for(int type=-1;type<=8;++type)\n      for(unsigned value=0;value<272;++value)\n        for(int flags=0;flags<4;++flags)\n          for(unsigned parity=0;parity<2;++parity)\n            for(int alias=0;alias<2;++alias)\n              for(int i=0;i<32;++i){\n                const uint32 pixel=value<256?value:((rnd()&0xffffff00u)|0x100u|(value&15));\n                uint32 base=rnd(),col=alias?base:rnd();\n                uint32 hoff=(rnd()&~1u)|parity;\n                uint16 addr=(uint16)(base+hoff/2),caddr=(uint16)(col+hoff/2);\n                a[addr]=b[addr]=rnd();a[caddr]=b[caddr]=rnd();\n                const int number=(int)(rnd()&255)-32;\n                const int maximum=(int)(rnd()&31)-8;\n                CSusie old={a,base,col,type,flags&1,flags&2,number,maximum};\n                CSusie opt={b,base,col,type,flags&1,flags&2,number,maximum};\n                uint32 start=rnd();cycles_used=start;old.OriginalPixel(hoff,pixel);\n                uint32 end=cycles_used;cycles_used=start;opt.ProcessPixel(hoff,pixel);\n                assert(old.mCollision==opt.mCollision && end==cycles_used);\n                assert(a[addr]==b[addr]&&a[caddr]==b[caddr]);++count;\n              }\n    assert(!memcmp(a,b,sizeof a));\n    printf(\"%u sprite dispatch cases with RAM alias and cycle comparison\\n\",count);\n    return 0;\n}\n"


class LynxCollisionTest(unittest.TestCase):
    def test_exact_sprite_dispatch(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        source = (PREAMBLE + METHODS +
                  LYNX_COLLISION_OLD.replace("CSusie::ProcessPixel", "CSusie::OriginalPixel", 1) +
                  LYNX_COLLISION_NEW + HARNESS)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "collision.cpp"
            exe = path.with_suffix("")
            path.write_text(source)
            subprocess.run([compiler, "-std=c++11", "-O2",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)

    def test_source_evidence(self):
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            for profile in ("optimized", "optimized-a57"):
                self.assertIn("mednafen/lynx/susie.cpp", patched_sources("mednafen_lynx", abi, profile))
            self.assertNotIn("mednafen/lynx/susie.cpp", patched_sources("mednafen_lynx", abi, "baseline"))


if __name__ == "__main__":
    unittest.main()
