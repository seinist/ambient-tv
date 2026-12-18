"""Differential checks for Genesis Plus GX's packed Mode 4/5 pattern cache."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES


def helper(core="genesis_plus_gx"):
    replacement = next(new for path, old, new in PATCHES[core]
                       if path == "core/vdp_render.c" and old == "void update_bg_pattern_cache_m4(int index)")
    return replacement.replace("\r\n", "\n").split("\nvoid update_bg_pattern_cache_m4", 1)[0]


PREAMBLE = "#include <stdint.h>\n#include <string.h>\ntypedef uint8_t uint8;\ntypedef uint32_t uint32;\n"
SCENARIOS = r"""
#include <assert.h>
#include <stdio.h>
static void ref(uint8 *dst, uint32 bp,unsigned y,unsigned bank,unsigned order) {
 for (unsigned x=0;x<8;x++) {
   uint8 c=bp&15;
   dst[(y<<3)|(x^order)]=c;
   dst[bank| (y<<3)|(x^order^7)]=c;
   dst[2*bank|((y^7)<<3)|(x^order)]=c;
   dst[3*bank|((y^7)<<3)|(x^order^7)]=c;
   bp>>=4;
 }
}
static uint32 seed=1;
static uint32 rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
#define N (3*128+64+16)
int main(void){
 uint8 a[N],b[N];unsigned cases=0;
 for(unsigned mode=0;mode<3;mode++)for(unsigned y=0;y<8;y++)for(unsigned off=0;off<8;off++)for(unsigned i=0;i<4096;i++){
   unsigned order=mode==0?0:mode==1?3:7;
   unsigned bank=mode==0?64:128;
   uint32 bp=rnd(); if(i<256)bp=0x01010101u*i;
   memset(a,0x55,sizeof a);memcpy(b,a,sizeof a);
   ref(a+off,bp,y,bank,order);ambient_genesis_pattern_row(b+off,bp,y,bank,order);
   assert(!memcmp(a,b,sizeof a));cases++;
 }
 printf("%u pattern row comparisons passed\n",cases);
}
"""


class GenesisPatternTest(unittest.TestCase):
    def test_native(self):
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "pattern.c"
            path.write_text(PREAMBLE + helper() + SCENARIOS)
            binary = path.with_suffix("")
            for flags in ([], ["-DAMBIENT_GENESIS_PATTERN_SCALAR"]):
                subprocess.run([cc, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined",
                                "-fno-sanitize-recover=all", *flags, str(path), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=30)

    def test_cache_update_and_dirty_flags(self):
        # Genesis Plus GX Wide reuses the recipe; its Mode 5 cache tests MSB_FIRST instead.
        for core in ("genesis_plus_gx", "genesis_plus_gx_wide"):
            with self.subTest(core=core):
                self.check_cache_update_and_dirty_flags(core)

    def check_cache_update_and_dirty_flags(self, core):
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        pairs = [(old.replace("\r\n", "\n"), new.replace("\r\n", "\n"))
                 for path, old, new in PATCHES[core] if path == "core/vdp_render.c"]
        self.assertEqual(len(pairs), 6)
        source = PREAMBLE + helper(core) + r"""
typedef uint16_t uint16;
static uint32 vram_words[0x10000/4], bp_lut[65536];
#define vram ((uint8*)vram_words)
static uint16 bg_name_list[2048];
static uint8 bg_name_dirty[2048], bg_pattern_cache[0x80000];
"""
        for mode, decl, loop in ((4, pairs[2], pairs[3]), (5, pairs[4], pairs[5])):
            for version, label in ((0, "reference"), (1, "candidate")):
                source += f"\nstatic void {label}{mode}(int index)\n{{\n{decl[version]}\n"
                source += r"""
  for(i = 0; i < index; i++) {
    name = bg_name_list[i];
    dst = &bg_pattern_cache[name << 6];
    for(y = 0; y < 8; y++) {
      if(bg_name_dirty[name] & (1 << y)) {
"""
                if mode == 4:
                    source += r"""
        bp01 = *(uint16 *)&vram[(name << 5) | (y << 2) | (0)];
        bp23 = *(uint16 *)&vram[(name << 5) | (y << 2) | (2)];
        bp = (bp_lut[bp01] >> 2) | (bp_lut[bp23]);
"""
                else:
                    source += "        bp = *(uint32 *)&vram[(name << 5) | (y << 2)];\n"
                source += loop[version] + "\n      }\n    }\n    bg_name_dirty[name] = 0;\n  }\n}\n"
        source += r"""
#include <assert.h>
#include <stdio.h>
static uint8 expected[sizeof(bg_pattern_cache)], dirty[sizeof(bg_name_dirty)];
static uint32 seed=1;
static uint32 rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
int main(void){
  for(unsigned i=0;i<sizeof(vram_words)/sizeof(vram_words[0]);i++)vram_words[i]=rnd();
  for(unsigned i=0;i<65536;i++)bp_lut[i]=rnd();
  unsigned cases=0;
  for(unsigned mode=4;mode<=5;mode++)for(unsigned mask=0;mask<256;mask++){
    const unsigned last=mode==4?511:2047;
    bg_name_list[0]=0;bg_name_list[1]=1;bg_name_list[2]=last-1;bg_name_list[3]=last;
    bg_name_list[4]=0; /* duplicate is already clean */
    memset(bg_name_dirty,0,sizeof(bg_name_dirty));
    for(unsigned i=0;i<4;i++)bg_name_dirty[bg_name_list[i]]=(uint8)(mask^(i*85));
    bg_name_dirty[16]=0xa5; /* unlisted dirty tile must survive */
    memcpy(dirty,bg_name_dirty,sizeof(dirty));
    memset(bg_pattern_cache,0xa5,sizeof(bg_pattern_cache));
    if(mode==4)reference4(5);else reference5(5);
    memcpy(expected,bg_pattern_cache,sizeof(expected));
    for(unsigned i=0;i<4;i++)assert(bg_name_dirty[bg_name_list[i]]==0);
    assert(bg_name_dirty[16]==0xa5);
    memset(bg_pattern_cache,0xa5,sizeof(bg_pattern_cache));
    memcpy(bg_name_dirty,dirty,sizeof(dirty));
    if(mode==4)candidate4(5);else candidate5(5);
    assert(!memcmp(expected,bg_pattern_cache,sizeof(expected)));
    for(unsigned i=0;i<4;i++)dirty[bg_name_list[i]]=0;
    assert(!memcmp(dirty,bg_name_dirty,sizeof(dirty)));cases++;
  }
  printf("%u complete cache updates passed\n",cases);
}
"""
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "cache.c"
            path.write_text(source)
            binary = path.with_suffix("")
            for flags in ([], ["-DLSB_FIRST"], ["-DLSB_FIRST", "-DAMBIENT_GENESIS_PATTERN_SCALAR"]):
                subprocess.run([cc, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror", "-fno-strict-aliasing",
                                "-fsanitize=undefined", "-fno-sanitize-recover=all", *flags,
                                str(path), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=30)

    def test_arm_codegen(self):
        clang = shutil.which("clang")
        if not clang:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "pattern.c"
            path.write_text(PREAMBLE.replace("#include <string.h>", "#define memcpy __builtin_memcpy") + helper() + r"""
void mode4(uint8 *dst,uint32 bp,unsigned y) {ambient_genesis_pattern_row(dst,bp,y,0x8000,0);}
void mode5(uint8 *dst,uint32 bp,unsigned y) {ambient_genesis_pattern_row(dst,bp,y,0x20000,3);}
""")
            for target in ("aarch64-none-elf", "armv7a-none-eabi"):
                asm = path.with_suffix(".s")
                subprocess.run([clang, "--target=" + target, "-ffreestanding", "-std=c99", "-O2", "-S",
                                str(path), "-o", str(asm)], check=True)
                self.assertIn("rev", asm.read_text())


if __name__ == "__main__":
    unittest.main()
