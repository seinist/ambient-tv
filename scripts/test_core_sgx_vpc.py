"""Differential and source-anchor coverage for SuperGrafx VPC priority spans."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (SGX_VPC_OLD, SGX_VPC_NEW, SGX_VPC_INNER_OLD,
                                  SGX_VPC_INNER_NEW, SGX_VDC_OLD, SGX_OLD,
                                  SGX_SPRITE_HEADER_OLD, SGX_SPRITE_LOOP_OLD, SGX_SAT_DMA_OLD,
                                  prepare_hotpaths, patched_sources)

PREAMBLE = "#include <stdint.h>\n#include <assert.h>\n#include <string.h>\n#include <stdio.h>\n#include <chrono>\n#include <algorithm>\ntypedef uint32_t uint32;\ntypedef uint16_t uint16;\ntypedef uint8_t uint8;\n#define ALPHA_MASK 0x2000\nstatic struct { uint8 priority[2]; uint16 winwidths[2]; } vpc;\nstatic struct { uint8 CR; uint32 color_table_cache[512]; } vce;\nstatic uint16 systemColorMap16[2][512];\nstatic const int prio_select[4] = {1, 1, 0, 0};\nstatic const int prio_shift[4] = {4, 0, 4, 0};\n"
HARNESS = "static uint32 seed=0x9e3779b9u;\nstatic uint32 rnd(){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}\nstatic uint16 a[1026], b[1026], left[1024], right[1024];\nstatic void test(unsigned count, unsigned w0, unsigned w1, unsigned p0, unsigned p1) {\n   vpc.winwidths[0]=w0; vpc.winwidths[1]=w1;\n   vpc.priority[0]=p0; vpc.priority[1]=p1;\n   vce.CR=rnd()&255; vce.color_table_cache[0]=rnd();\n   memset(a,0xa5,sizeof a); memset(b,0xa5,sizeof b);\n   OriginalMixVPC(count,left,right,a+1); MixVPC(count,left,right,b+1);\n   assert(!memcmp(a,b,sizeof a));\n}\nint main(){\n   for(auto &map:systemColorMap16)for(auto &p:map)p=rnd();\n   for(auto &p:left)p=rnd();for(auto &p:right)p=rnd();\n   for(unsigned p0=0;p0<256;++p0)for(unsigned p1=0;p1<256;++p1){\n      test(512,64,64,p0,p1);\n      test(512,128,384,p0,p1);\n      test(512,384,128,p0,p1);\n   }\n   const unsigned edges[]={0,1,63,64,65,66,79,80,319,320,321,575,576,577,1023,65535};\n   for(unsigned count=0;count<=1024;count+=7)\n      for(auto w0:edges)for(auto w1:edges)test(count,w0,w1,rnd(),rnd());\n   for(unsigned i=0;i<10000;++i){\n      for(auto &p:left)p=rnd();for(auto &p:right)p=rnd();\n      test(rnd()%1025,rnd()&65535,rnd()&65535,rnd(),rnd());\n   }\n   puts(\"244240 differential scanlines passed\");\n}\n"


class SuperGrafxVpcTest(unittest.TestCase):
    def test_exact_scanlines(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        original = SGX_VPC_OLD.replace("static void MixVPC(", "static void OriginalMixVPC(", 1)
        original = original.replace('"vpc_mix_inner.inc"', '"original.inc"')
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "original.inc").write_text(SGX_VPC_INNER_OLD)
            (root / "vpc_mix_inner.inc").write_text(SGX_VPC_INNER_NEW)
            path = root / "vpc.cpp"
            exe = path.with_suffix("")
            path.write_text(PREAMBLE + original + SGX_VPC_NEW + HARNESS)
            subprocess.run([compiler, "-std=c++11", "-O2",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)

    def test_source_evidence_and_inner_drift(self):
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            for profile in ("optimized", "optimized-a57"):
                self.assertIn("mednafen/pce_fast/vpc_mix_inner.inc",
                              patched_sources("mednafen_supergrafx", abi, profile))
            self.assertNotIn("mednafen/pce_fast/vpc_mix_inner.inc",
                             patched_sources("mednafen_supergrafx", abi, "baseline"))
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            entry = root / "libretro.cpp"
            entry.write_text(SGX_OLD)
            vdc = root / "mednafen/pce_fast/vdc.cpp"
            vdc.parent.mkdir(parents=True)
            vdc.write_text(SGX_VDC_OLD + SGX_VPC_OLD + SGX_SPRITE_HEADER_OLD + SGX_SPRITE_LOOP_OLD + SGX_SAT_DMA_OLD)
            inner = vdc.with_name("vpc_mix_inner.inc")
            inner.write_text(SGX_VPC_INNER_OLD + "/* drift */")
            snapshot = {p: p.read_bytes() for p in (entry, vdc, inner)}
            with self.assertRaises(ValueError):
                prepare_hotpaths(root, "mednafen_supergrafx")
            self.assertEqual(snapshot, {p: p.read_bytes() for p in snapshot})


if __name__ == "__main__":
    unittest.main()
