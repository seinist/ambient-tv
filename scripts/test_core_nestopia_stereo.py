"""Nestopia mono-to-stereo regression, using the actual production helper."""
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES


def helper():
    new = next(new for path, old, new in PATCHES["nestopia"] if old == "#include <stdint.h>")
    return new.split("\n", 1)[1]


MODEL = r"""
#define AMBIENT_NESTOPIA_NEON 1
struct int16x8_t { int16_t v[8]; };
struct int16x8x2_t { int16x8_t val[2]; };
static int16x8_t vld1q_s16(const int16_t *p) { int16x8_t a; for(unsigned i=0;i<8;i++) a.v[i]=p[i]; return a; }
static void vst2q_s16(int16_t *p,int16x8x2_t a) { for(unsigned i=0;i<8;i++) {p[2*i]=a.val[0].v[i];p[2*i+1]=a.val[1].v[i];} }
"""
SCENARIOS = r"""
#include <assert.h>
#include <stdio.h>
#include <string.h>
int main() {
  unsigned cases=0;uint32_t seed=1;
  int16_t a[976],b[1952],expected[1952];
  for(unsigned n=0;n<=960;n++) for(unsigned off=0;off<8;off++) {
    for(unsigned i=0;i<976;i++) {seed=seed*1664525u+1013904223u;a[i]=(int16_t)(seed>>16);}
    for(unsigned i=0;i<1952;i++) b[i]=expected[i]=(int16_t)0x55aa;
    for(unsigned i=0;i<n;i++)expected[off+2*i]=expected[off+2*i+1]=a[off+i];
    ambient_nestopia_stereo(a+off,b+off,n);
    assert(!memcmp(b,expected,sizeof b));cases++;
  }
  printf("%u audio buffer comparisons passed\n",cases);
}
"""


class NestopiaStereoTest(unittest.TestCase):
    def test_differential(self):
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        native=platform.machine().lower() in {"aarch64","arm64"}
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"nestopia.cpp"
            for vector in (False,True):
                body=helper()
                if not vector or not native:
                    body=body.replace("#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)","#if 0")
                path.write_text("#include <stdint.h>\n"+(MODEL if vector and not native else "")+body+SCENARIOS)
                binary=path.with_suffix("")
                subprocess.run([cxx,"-std=c++98","-O2","-fsanitize=undefined","-fno-sanitize-recover=all",str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True)

    def test_arm_codegen(self):
        clang=shutil.which("clang++")
        if not clang:
            self.skipTest("clang++ unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"nestopia.cpp"
            path.write_text("#include <stdint.h>\n"+helper()+r"""
extern "C" void stereo(const int16_t *a,int16_t *b,unsigned n){ambient_nestopia_stereo(a,b,n);}
""")
            for target,flags,expected in (("aarch64-none-elf",[],"st2"),("armv7a-none-eabi",["-mfpu=neon"],"vst2.16")):
                asm=path.with_suffix(".s")
                subprocess.run([clang,"--target="+target,*flags,"-ffreestanding","-std=c++98","-O2","-S",str(path),"-o",str(asm)],check=True)
                self.assertIn(expected,asm.read_text())


if __name__ == "__main__":
    unittest.main()
