"""Check Handy Mikey's exact renderer against bounds-corrected scalar scanout."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PREAMBLE = "#include <stdint.h>\n#include <assert.h>\n#include <stdio.h>\n#include <string.h>\n#include <stddef.h>\ntypedef uint32_t ULONG;\ntypedef uint16_t UWORD;\ntypedef uint8_t UBYTE;\n#define SCREEN_WIDTH 160\n#define DMA_RDWR_CYC 4\n#define TRUE 1\n#define FALSE 0\nstatic bool gSkipFrame,gSystemIRQ;\nenum {MIKIE_NO_ROTATE, MIKIE_ROTATE_L, MIKIE_ROTATE_B, MIKIE_ROTATE_R};\nenum {MIKIE_PIXEL_FORMAT_8BPP, MIKIE_PIXEL_FORMAT_16BPP_BGR555, MIKIE_PIXEL_FORMAT_16BPP_555, MIKIE_PIXEL_FORMAT_16BPP_565, MIKIE_PIXEL_FORMAT_24BPP, MIKIE_PIXEL_FORMAT_32BPP};\nstruct CMikie {\n    UBYTE *mpDisplayBits,*mpDisplayCurrent,*mpRamPointer;\n    ULONG mDisplayAddress,mTimerStatusFlags,mTimerInterruptMask,mIODAT_REST_SIGNAL;\n    ULONG mDISPCTL_DMAEnable,mDISPCTL_Flip,mTIM_2_BKUP,mLynxLine,mLynxLineDMACounter,mLynxAddr;\n    ULONG mDisplayRotate,mDisplayFormat,mDisplayPitch;\n    struct {ULONG Index;} mPalette[16];\n    ULONG mColourMap[4096];\n    ULONG DisplayRenderLine();\n    ULONG ReferenceLine();\n};\n"
HARNESS = "static UBYTE ram[65536];\nalignas(4) static UBYTE a[200*704], b[200*704];\nstatic ULONG rng=0x9e3779b9u;\nstatic ULONG rnd(){rng^=rng<<13;rng^=rng>>17;rng^=rng<<5;return rng;}\nint main(){\n    for(auto &x:ram)x=rnd();\n    unsigned count=0;\n    const ULONG starts[]={0,1,77,79,80,0xffaf,0xffb0,0xfffe,0xffff,0x10000,0xffffffff,0xffff0040};\n    for(unsigned rot=0;rot<=4;++rot)for(unsigned fmt=0;fmt<=6;++fmt)\n      for(unsigned flip=0;flip<2;++flip)for(auto start:starts)for(unsigned flags=0;flags<32;++flags){\n        CMikie old={};\n        old.mpRamPointer=ram;\n        old.mpDisplayBits=flags&1?a:nullptr;\n        old.mpDisplayCurrent=flags&2?a+176*704/2:nullptr;\n        old.mDISPCTL_DMAEnable=flags&4;\n        old.mTimerInterruptMask=(flags&8)?1:0;\n        old.mDisplayRotate=rot;old.mDisplayFormat=fmt;old.mDISPCTL_Flip=flip;\n        old.mDisplayPitch=704;\n        // Center the column in a tall buffer so both rotated directions have guards.\n        if(old.mpDisplayCurrent)old.mpDisplayCurrent=a+((rot==3)?180:10)*704+352;\n        if(old.mpDisplayCurrent && rot==2)old.mpDisplayCurrent=a+100*704+680;\n        old.mLynxAddr=start;old.mDisplayAddress=start;\n        old.mLynxLine=(flags&16)?99:100;old.mTIM_2_BKUP=102;\n        old.mLynxLineDMACounter=2;old.mTimerStatusFlags=rnd();\n        for(auto &p:old.mPalette)p.Index=rnd();\n        for(auto &v:old.mColourMap)v=rnd();\n        CMikie opt=old;\n        if(old.mpDisplayBits)opt.mpDisplayBits=b;\n        if(old.mpDisplayCurrent)opt.mpDisplayCurrent=b+(old.mpDisplayCurrent-a);\n        memset(a,0xa5,sizeof a);memset(b,0xa5,sizeof b);\n        gSkipFrame=(flags&16)&&((flags&8)!=0);gSystemIRQ=false;\n        const ULONG cycles=old.ReferenceLine();const bool irq=gSystemIRQ;\n        gSystemIRQ=false;assert(opt.DisplayRenderLine()==cycles);assert(gSystemIRQ==irq);\n        assert(!memcmp(a,b,sizeof a));\n        assert(old.mLynxAddr==opt.mLynxAddr && old.mLynxLine==opt.mLynxLine);\n        assert(old.mLynxLineDMACounter==opt.mLynxLineDMACounter && old.mTimerStatusFlags==opt.mTimerStatusFlags);\n        assert(old.mIODAT_REST_SIGNAL==opt.mIODAT_REST_SIGNAL);\n        if(old.mpDisplayCurrent)assert(old.mpDisplayCurrent-a==opt.mpDisplayCurrent-b);\n        else assert(!opt.mpDisplayCurrent);\n        ++count;\n      }\n    printf(\"%u Mikey line/rotation/timing comparisons passed\\n\",count);\n}\n"


class HandyMikieTest(unittest.TestCase):
    def test_exact_display_line(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        old, new = next((old, new) for path, old, new in PATCHES["handy"]
                        if path == "lynx/mikie.cpp")
        # Independent reference: retain the original renderer and correct
        # only the out-of-bounds RAM and palette reads, not the per-line LUT.
        reference = old.replace("DisplayRenderLine", "ReferenceLine", 1)
        reference = reference.replace("mpRamPointer[mLynxAddr]", "mpRamPointer[(UWORD)mLynxAddr]")
        reference = re.sub(r"mColourMap\[mPalette\[(source(?:&0x0f|>>4))\]\.Index\]",
                           r"mColourMap[mPalette[\1].Index & 0xfffu]", reference)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "mikie.cpp"
            exe = path.with_suffix("")
            path.write_text(PREAMBLE + reference + new + HARNESS)
            subprocess.run([compiler, "-std=c++11", "-O2",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
