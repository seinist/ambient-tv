"""Differential test for the exact SuperGrafx VDC source replacement."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import SGX_VDC_OLD, SGX_VDC_NEW, patched_sources

HEADERS = r"""
#include <stdint.h>
#include <string.h>
#include <assert.h>
#include <stdio.h>
typedef uint8_t uint8;
typedef uint16_t uint16;
typedef uint32_t uint32;
typedef uint64_t uint64;
#define INLINE inline
#define VRAM_Size 32768
struct vdc_t {
   uint16 VRAM[VRAM_Size];
   uint64 bg_tile_cache[VRAM_Size / 2];
   uint8 spr_tile_cache[1024][16][16];
   uint8 spr_tile_clean[1024];
};
"""
HARNESS = r"""
static uint32 seed=0x9e3779b9u;
static uint32 random_word() {
   seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed;
}
static vdc_t a,b;
int main() {
   // All byte values, every plane, plus randomized packed tiles.
   for (unsigned p=0;p<4;++p)
      for (unsigned i=0;i<256;++i) {
         uint32 planes[4]={0,0,0,0}; planes[p]=i;
         uint64 expected=0;
         for (unsigned x=0;x<8;++x)
            expected |= (uint64)(((i >> x)&1u)<<p) << (x*8);
         assert(ambient_sgx_pack8(planes[0],planes[1],planes[2],planes[3])==expected);
      }
   for (unsigned i=0;i<1000000;++i) {
      uint16 address=random_word() % VRAM_Size;
      unsigned base=(address>>4)*16+(address&7);
      a.VRAM[base]=b.VRAM[base]=random_word();
      a.VRAM[base+8]=b.VRAM[base+8]=random_word();
      OriginalTile(&a,address); FixTileCache(&b,address);
      unsigned offset=(address>>4)*8+(address&7);
      assert(a.bg_tile_cache[offset]==b.bg_tile_cache[offset]);
   }
   assert(!memcmp(a.bg_tile_cache,b.bg_tile_cache,sizeof a.bg_tile_cache));
   for (unsigned i=0;i<8192;++i) {
      uint16 tile=random_word()%512;
      uint32 mode=random_word()%8;
      for (unsigned word=0;word<64;++word)
         a.VRAM[tile*64+word]=b.VRAM[tile*64+word]=random_word();
      a.spr_tile_clean[tile]=b.spr_tile_clean[tile]=0;
      OriginalSprite(&a,tile,mode); CheckFixSpriteTileCache(&b,tile,mode);
      assert(a.spr_tile_clean[tile]==b.spr_tile_clean[tile]);
      assert(!memcmp(a.spr_tile_cache[tile],b.spr_tile_cache[tile],sizeof a.spr_tile_cache[tile]));
      // A repeated clean lookup must leave the previous cached row intact.
      a.VRAM[tile*64]^=0xffff; b.VRAM[tile*64]^=0xffff;
      OriginalSprite(&a,tile,mode); CheckFixSpriteTileCache(&b,tile,mode);
      assert(!memcmp(a.spr_tile_cache[tile],b.spr_tile_cache[tile],sizeof a.spr_tile_cache[tile]));
   }
   // Out-of-VRAM tile numbers still mark the cache clean without decoding.
   for (unsigned tile=512;tile<1024;++tile) {
      OriginalSprite(&a,tile,5); CheckFixSpriteTileCache(&b,tile,5);
   }
   assert(!memcmp(a.spr_tile_clean,b.spr_tile_clean,sizeof a.spr_tile_clean));
   assert(!memcmp(a.spr_tile_cache,b.spr_tile_cache,sizeof a.spr_tile_cache));
   puts("1024 single-plane values, 1000000 background rows, 8192 sprite tiles plus cached/invalid lookups");
}
"""


class SuperGrafxVdcTest(unittest.TestCase):
    def test_exact_vdc_cache(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        original = SGX_VDC_OLD.replace("FixTileCache(", "OriginalTile(", 1).replace(
            "CheckFixSpriteTileCache(", "OriginalSprite(", 1)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "vdc.cpp"
            exe = path.with_suffix("")
            path.write_text(HEADERS + original + SGX_VDC_NEW + HARNESS)
            for flags in ([], ["-DMSB_FIRST=1"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c++11", "-O2",
                                    "-fsanitize=undefined", "-fno-sanitize-recover=all",
                                    *flags, str(path), "-o", str(exe)], check=True)
                    subprocess.run([str(exe)], check=True, timeout=90)

    def test_source_evidence(self):
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            for profile in ("optimized", "optimized-a57"):
                self.assertIn("mednafen/pce_fast/vdc.cpp",
                              patched_sources("mednafen_supergrafx", abi, profile))
            self.assertNotIn("mednafen/pce_fast/vdc.cpp",
                             patched_sources("mednafen_supergrafx", abi, "baseline"))


if __name__ == "__main__":
    unittest.main()
