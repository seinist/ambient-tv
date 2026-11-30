"""Flycast palette hash cache: exact byte changes and reset/output semantics."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

HEADER = r"""#include <cstdint>
#include <cstring>
using u32=uint32_t;
#ifdef AMBIENT_TEST_XXHASH
#include <xxhash.h>
#else
// CI need not have the upstream library installed. The stub hashes every
// byte and preserves the same deterministic input/length/seed contract.
static u32 XXH32(const void* ptr, size_t size, u32 seed){
 const auto* p=static_cast<const unsigned char*>(ptr);
 u32 h=seed^2166136261u;
 for(size_t i=0;i<size;i++)h=(h^p[i])*16777619u;
 return h;
}
#endif
"""
CASES = r"""#include <cassert>
#include <cstdio>
#include <chrono>
#include <algorithm>
static u32 state=123;
static u32 rng(){state=state*1664525u+1013904223u;return state;}
static void baseline(const u32* palette,u32* h16,u32* h256){
 for(unsigned i=0;i<64;i++)h16[i]=XXH32(palette+i*16,64,7);
 for(unsigned i=0;i<4;i++)h256[i]=XXH32(palette+i*256,1024,7);
}
static size_t test(){
 AmbientPaletteHashCache cache;
 u32 palette[1024]={},a[64],b[4],c[64],d[4];size_t checks=0;
 for(unsigned n=0;n<20000;n++){
  unsigned mode=n%8;
  if(mode==1)palette[rng()%1024]=rng();
  else if(mode==2)for(unsigned i=0;i<16;i++)palette[(n*16+i)%1024]=rng();
  else if(mode==3)for(unsigned i=0;i<256;i++)palette[(n%4)*256+i]=rng();
  else if(mode==4)for(auto& x:palette)x=rng();
  else if(mode==5)std::memset(palette,0,sizeof(palette));
  else if(mode==6)palette[(n*3)%1024]^=0x80000000u;
  std::memset(c,0xa5,sizeof(c));std::memset(d,0x5a,sizeof(d));
  baseline(palette,a,b);cache.update(palette,c,d);
  for(unsigned i=0;i<64;i++){assert(a[i]==c[i]);checks++;}
  for(unsigned i=0;i<4;i++){assert(b[i]==d[i]);checks++;}
 }
 return checks;
}
static volatile u32 sink;
template<bool Cached> static double bench(unsigned changes){
 AmbientPaletteHashCache cache;u32 palette[1024]={},h16[64],h256[4];state=123;
 auto start=std::chrono::steady_clock::now();
 for(unsigned n=0;n<30000;n++){
  for(unsigned i=0;i<changes;i++)palette[(n+i)%1024]=rng();
  if constexpr(Cached)cache.update(palette,h16,h256);else baseline(palette,h16,h256);
  sink=h16[n%64]+h256[n%4];
 }
 return std::chrono::duration<double>(std::chrono::steady_clock::now()-start).count();
}
int main(int argc,char**){if(argc==1){printf("%zu checks passed\n",test());return 0;}for(unsigned changes:{0u,1u,16u,256u,1024u}){double a[5],b[5];for(unsigned i=0;i<5;i++){a[i]=bench<false>(changes);b[i]=bench<true>(changes);}std::sort(a,a+5);std::sort(b,b+5);printf("%u: %.3fx (%.3f vs %.3f ms)\n",changes,a[2]/b[2],a[2]*1000,b[2]*1000);}}
"""

def kernel():
    entry = next(new for _, old, new in PATCHES["flycast"]
                 if old == "void palette_update()\n{")
    return entry.split("void palette_update()\n{", 1)[0]


class FlycastPaletteHashTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("c++")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "hash.cpp"
            path.write_text(HEADER + kernel() + CASES)
            binary = path.with_suffix("")
            subprocess.run([compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                            "-no-pie", str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=120)


if __name__ == "__main__":
    unittest.main()
