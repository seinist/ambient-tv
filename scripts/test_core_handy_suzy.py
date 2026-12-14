"""Verify the Handy RAM bus wrap and exact optimized Suzy sprite dispatch."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES, remaining_compatibility_patch, prepare_remaining
from core_hotpath_patches import patched_sources, replace_once
from core_build_policy import COMPATIBILITY_HOTPATH_CORES

PREAMBLE = "#include <stdint.h>\n#include <assert.h>\n#include <stdio.h>\n#include <string.h>\n#include <chrono>\n#include <initializer_list>\ntypedef uint32_t ULONG;\ntypedef uint16_t UWORD;\ntypedef uint8_t UBYTE;\n#define SPR_RDWR_CYC 3\nstatic ULONG cycles_used;\nenum {sprite_background_shadow=0,sprite_background_noncollide,sprite_boundary_shadow,\n      sprite_boundary,sprite_normal,sprite_noncollide,sprite_xor_shadow,sprite_shadow};\nstruct CSusie {\n    UBYTE *mRamPointer;\n    ULONG mLineBaseAddress,mLineCollisionAddress;\n    int mSPRCTL0_Type,mSPRCOLL_Collide,mSPRSYS_NoCollide,mSPRCOLL_Number,mCollision;\n    void WritePixel(ULONG,ULONG);\n    ULONG ReadPixel(ULONG);\n    void WriteCollision(ULONG,ULONG);\n    ULONG ReadCollision(ULONG);\n    void ProcessPixel(ULONG,ULONG);\n    void OriginalPixel(ULONG,ULONG);\n    void CheckBus();\n};\n"
METHODS = "inline void CSusie::WritePixel(ULONG hoff,ULONG pixel)\n{\n   ULONG scr_addr=mLineBaseAddress+(hoff/2);\n\n   UBYTE dest=RAM_PEEK(scr_addr);\n   if(!(hoff&0x01)) {\n      // Upper nibble screen write\n      dest&=0x0f;\n      dest|=pixel<<4;\n   } else {\n      // Lower nibble screen write\n      dest&=0xf0;\n      dest|=pixel;\n   }\n   RAM_POKE(scr_addr,dest);\n\n   // Increment cycle count for the read/modify/write\n   cycles_used+=2*SPR_RDWR_CYC;\n}\n\ninline ULONG CSusie::ReadPixel(ULONG hoff)\n{\n   ULONG scr_addr=mLineBaseAddress+(hoff/2);\n\n   ULONG data=RAM_PEEK(scr_addr);\n   if(!(hoff&0x01)) {\n      // Upper nibble read\n      data>>=4;\n   } else {\n      // Lower nibble read\n      data&=0x0f;\n   }\n\n   // Increment cycle count for the read/modify/write\n   cycles_used+=SPR_RDWR_CYC;\n\n   return data;\n}\n\ninline void CSusie::WriteCollision(ULONG hoff,ULONG pixel)\n{\n   ULONG col_addr=mLineCollisionAddress+(hoff/2);\n\n   UBYTE dest=RAM_PEEK(col_addr);\n   if(!(hoff&0x01)) {\n      // Upper nibble screen write\n      dest&=0x0f;\n      dest|=pixel<<4;\n   } else {\n      // Lower nibble screen write\n      dest&=0xf0;\n      dest|=pixel;\n   }\n   RAM_POKE(col_addr,dest);\n\n   // Increment cycle count for the read/modify/write\n   cycles_used+=2*SPR_RDWR_CYC;\n}\n\ninline ULONG CSusie::ReadCollision(ULONG hoff)\n{\n   ULONG col_addr=mLineCollisionAddress+(hoff/2);\n\n   ULONG data=RAM_PEEK(col_addr);\n   if(!(hoff&0x01)) {\n      // Upper nibble read\n      data>>=4;\n   } else {\n      // Lower nibble read\n      data&=0x0f;\n   }\n\n   // Increment cycle count for the read/modify/write\n   cycles_used+=SPR_RDWR_CYC;\n\n   return data;\n}\n\n\n"
BUS = "void CSusie::CheckBus(){\n    for(ULONG high: {0u,0x10000u,0xffff0000u})\n      for(ULONG low=0;low<65536;++low){\n        ULONG addr=high|low, next=addr;\n        assert(RAM_PEEK(next++)==mRamPointer[low]);assert(next==addr+1u);\n        next=addr;\n        assert(RAM_PEEKW(next++)==(ULONG(mRamPointer[low])|(ULONG(mRamPointer[(low+1)&65535u])<<8)));\n        assert(next==addr+1u);\n        next=addr;UBYTE expected=(UBYTE)(low^high^0xa5);\n        RAM_POKE(next++,expected);assert(next==addr+1u);assert(mRamPointer[low]==expected);\n      }\n    puts(\"196608 wrapped bus address cases passed\");\n}\n"
HARNESS = "static UBYTE a[65536],b[65536];\nstatic ULONG seed=0x9e3779b9u;\nstatic ULONG rnd(){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}\nint main(){\n    for(auto &x:a)x=rnd();\n    CSusie bus={};bus.mRamPointer=a;bus.CheckBus();\n    memcpy(b,a,sizeof a);\n    unsigned count=0;\n    for(int type=-1;type<=8;++type)\n      for(unsigned value=0;value<272;++value)\n        for(int flags=0;flags<4;++flags)\n          for(unsigned parity=0;parity<2;++parity)\n            for(int alias=0;alias<2;++alias)\n              for(int i=0;i<32;++i){\n                const ULONG pixel=value<256?value:((rnd()&0xffffff00u)|0x100u|(value&15));\n                ULONG base=rnd(),col=alias?base:rnd();\n                ULONG hoff=(rnd()&~1u)|parity;\n                UWORD addr=(UWORD)(base+hoff/2),caddr=(UWORD)(col+hoff/2);\n                a[addr]=b[addr]=rnd();a[caddr]=b[caddr]=rnd();\n                const int number=(int)(rnd()&255)-32;\n                const int maximum=(int)(rnd()&31)-8;\n                CSusie old={a,base,col,type,flags&1,flags&2,number,maximum};\n                CSusie opt={b,base,col,type,flags&1,flags&2,number,maximum};\n                ULONG start=rnd();cycles_used=start;old.OriginalPixel(hoff,pixel);\n                ULONG end=cycles_used;cycles_used=start;opt.ProcessPixel(hoff,pixel);\n                assert(old.mCollision==opt.mCollision && end==cycles_used);\n                assert(a[addr]==b[addr]&&a[caddr]==b[caddr]);++count;\n              }\n    assert(!memcmp(a,b,sizeof a));\n    printf(\"%u sprite dispatch cases with RAM alias and cycle comparison\\n\",count);\n    return 0;\n}\n"


class HandySuzyTest(unittest.TestCase):
    def test_exact_sprite_dispatch(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        patches = [(old, new) for path, old, new in PATCHES["handy"] if path == "lynx/susie.cpp"]
        (macro_old, macro_new), (old, new) = patches
        source = (PREAMBLE + macro_new + METHODS +
                  old.replace("CSusie::ProcessPixel", "CSusie::OriginalPixel", 1) +
                  new + BUS + HARNESS)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "handy.cpp"
            exe = path.with_suffix("")
            path.write_text(source)
            subprocess.run([compiler, "-std=c++11", "-O2",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)

    def test_default_safety_patches(self):
        self.assertIn("handy", COMPATIBILITY_HOTPATH_CORES)
        patches = [(path, old, new) for path, old, new in PATCHES["handy"]
                   if remaining_compatibility_patch("handy", path, old)]
        self.assertEqual({path for path, _, _ in patches}, {"lynx/susie.cpp", "lynx/mikie.cpp", "lynx/ram.cpp",
                                                             "lynx/cart.cpp", "lynx/system.cpp", "libretro/libretro.cpp"})
        self.assertEqual(len(patches), 12)
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            originals = {}
            expected = {}
            for relative, old, new in patches:
                originals[relative] = originals.get(relative, "") + old
                expected[relative] = expected.get(relative, "") + new
            for relative, source in originals.items():
                target = root / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(source)
            prepare_remaining(root, "handy", replace_once, compatibility_only=True)
            for relative, source in expected.items():
                self.assertEqual((root / relative).read_text(), source)
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            for profile in ("baseline", "optimized", "optimized-a57"):
                self.assertTrue({"lynx/susie.cpp", "lynx/mikie.cpp", "lynx/ram.cpp", "lynx/cart.cpp", "lynx/system.cpp",
                                 "libretro/libretro.cpp"} <=
                                patched_sources("handy", abi, profile))


if __name__ == "__main__":
    unittest.main()
