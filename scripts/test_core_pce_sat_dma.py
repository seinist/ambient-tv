"""Check both exact SAT DMA implementations over the entire 16-bit address space."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (PCE_SAT_DMA_OLD, PCE_SAT_DMA_NEW,
                                  SGX_SAT_DMA_OLD, SGX_SAT_DMA_NEW)

PREAMBLE = "#include <stdint.h>\n#include <string.h>\n#include <assert.h>\n#include <stdio.h>\n#include <chrono>\n#include <algorithm>\n#define INLINE inline\n#define VRAM_Size 0x8000\nstruct vdc_t {uint16_t SATB; uint16_t SAT[256]; uint16_t VRAM[65536]; uint32_t rebuilds, undefined;};\nstatic vdc_t *active;\n#define VDC_UNDEFINED(msg) do { (void)(msg); ++active->undefined; } while(0)\nstatic void RebuildSATCache(vdc_t *vdc){++vdc->rebuilds;}\n"
HARNESS = "static vdc_t a,b;\nstatic uint32_t seed=0x9e3779b9u;\nstatic uint32_t rnd(){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}\ntypedef void (*Dma)(vdc_t*);\nstatic void compare(Dma original,Dma optimized,bool sgx){\n   for(unsigned start=0;start<65536;++start){\n      a.SATB=b.SATB=start;\n      memset(a.SAT,0xa5,sizeof a.SAT);memset(b.SAT,0x5a,sizeof b.SAT);\n      a.rebuilds=b.rebuilds=a.undefined=b.undefined=0;\n      active=&a; original(&a); active=&b; optimized(&b);\n      assert(a.rebuilds==1 && b.rebuilds==1);\n      assert(a.undefined==b.undefined && a.undefined==(sgx && start>VRAM_Size-256));\n      assert(!memcmp(a.SAT,b.SAT,sizeof a.SAT));\n      for(unsigned j=0;j<256;++j)assert(b.SAT[j]==b.VRAM[(start+j)&65535u]);\n   }\n}\nint main(){\n   for(unsigned i=0;i<65536;++i)a.VRAM[i]=b.VRAM[i]=(uint16_t)rnd();\n   compare(PceOriginal,PceOptimized,false);compare(SgxOriginal,SgxOptimized,true);\n   assert(!memcmp(a.VRAM,b.VRAM,sizeof a.VRAM));\n   puts(\"131072 complete DMA transfers, 33554432 word comparisons\");\n}\n"


class PceSatDmaTest(unittest.TestCase):
    def test_exact_dma_transfers(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        source = PREAMBLE
        for code, name in ((PCE_SAT_DMA_OLD, "PceOriginal"),
                           (PCE_SAT_DMA_NEW, "PceOptimized"),
                           (SGX_SAT_DMA_OLD, "SgxOriginal"),
                           (SGX_SAT_DMA_NEW, "SgxOptimized")):
            source += code.replace("DoSATDMA", name, 1)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "sat_dma.cpp"
            exe = path.with_suffix("")
            path.write_text(source + HARNESS)
            subprocess.run([compiler, "-std=c++11", "-O2",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
