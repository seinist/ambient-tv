"""Exercise the actual PCSX RGB565 generic vector loop and libretro bulk/tail adapter."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch
from core_hotpath_patches import patched_sources

HEADERS = r"""
#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
"""
REFERENCES = r"""
static uint16_t ref555(const uint8_t *s){unsigned p=s[0]|((unsigned)s[1]<<8);return (uint16_t)(((p&31)<<11)|(((p>>5)&31)<<6)|((p>>10)&31));}
static uint16_t ref888(const uint8_t *s){return (uint16_t)(((unsigned)(s[0]>>3)<<11)|((unsigned)(s[1]>>2)<<5)|(s[2]>>3));}
"""
STUBS = r"""
static unsigned bulk_calls;
static void bgr555_to_rgb565(void *dst,const void *src,int n){assert(n>=16&&!(n%16)&&!(((uintptr_t)dst|(uintptr_t)src)&1));bulk_calls++;for(int i=0;i<n;i++){uint16_t c=ref555((const uint8_t*)src+i*2);memcpy((uint8_t*)dst+i*2,&c,2);}}
static void bgr888_to_rgb565(void *dst,const void *src,int n){assert(n>=16&&!(n%16)&&!((uintptr_t)dst&3));bulk_calls++;for(int i=0;i<n;i++){uint16_t c=ref888((const uint8_t*)src+i*3);memcpy((uint8_t*)dst+i*2,&c,2);}}
"""
ADAPTER_CASES = r"""
static uint32_t seed=123;
static uint32_t rng(void){return seed=1664525u*seed+1013904223u;}
int main(void){
 size_t checks=0;
 for(int fmt=0;fmt<2;fmt++)for(int n=0;n<=640;n++)for(int off=0;off<8;off++)for(int align=0;align<8;align++){
   size_t bpp=fmt?3:2,src_bytes=(size_t)n*bpp;
   uint8_t *s=malloc(src_bytes+off+1),*d=malloc((size_t)n*2+align+8);assert(s&&d);
   for(size_t j=0;j<src_bytes;j++)s[off+j]=(uint8_t)(rng()>>24);
   memset(d,0x55,(size_t)n*2+align+8);
   if(fmt)ambient_bgr888_rgb565(d+align,s+off,n);else ambient_bgr555_rgb565(d+align,s+off,n);
   for(int j=0;j<n;j++){uint16_t actual;memcpy(&actual,d+align+j*2,2);assert(actual==(fmt?ref888(s+off+j*bpp):ref555(s+off+j*bpp)));checks++;}
   for(int j=0;j<align;j++)assert(d[j]==0x55);
   for(int j=0;j<8;j++)assert(d[align+n*2+j]==0x55);
   free(s);free(d);
 }
 ambient_bgr555_rgb565(NULL,NULL,-1);ambient_bgr888_rgb565(NULL,NULL,0);assert(bulk_calls>0);
 printf("%zu RGB565 pixel checks, %u bulk dispatches passed\n",checks,bulk_calls);return 0;
}
"""
VECTOR_CASES = r"""
static uint32_t seed=123;
static uint32_t rng(void){return seed=1664525u*seed+1013904223u;}
int main(void){
 size_t checks=0;
 for(int n=0;n<=640;n++)for(int src_off=0;src_off<8;src_off++)for(int dst_off=0;dst_off<8;dst_off++){
   uint16_t *s=malloc((n+src_off+1)*sizeof(*s)),*d=malloc((n+dst_off+8)*sizeof(*d));assert(s&&d);
   for(int j=0;j<n;j++)s[src_off+j]=(uint16_t)(rng()>>16);
   memset(d,0x55,(n+dst_off+8)*sizeof(*d));
   bgr555_to_rgb565(d+dst_off,s+src_off,n);
   for(int j=0;j<n;j++){unsigned p=s[src_off+j];assert(d[dst_off+j]==(((p&31)<<11)|(((p>>5)&31)<<6)|((p>>10)&31)));checks++;}
   for(int j=0;j<dst_off;j++)assert(d[j]==0x5555);
   for(int j=0;j<8;j++)assert(d[dst_off+n+j]==0x5555);
   free(s);free(d);
 }
 printf("%zu actual vector/scalar RGB565 checks passed\n",checks);return 0;
}
"""
class PcsxRgb565Test(unittest.TestCase):
    def run_c(self, source):
        cc = shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "rgb565.c"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([cc,"-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            "-no-pie",str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True,timeout=60)

    def test_adapter(self):
        old,new = next((p[1],p[2]) for p in PATCHES["pcsx_rearmed"]
                       if p[1].startswith("static const struct cspace_func_type {"))
        helper = new.split("static const struct cspace_func_type {",1)[0]
        self.assertIn("{ ambient_bgr555_rgb565,",new)
        self.assertIn("{ ambient_bgr888_rgb565,",new)
        self.assertTrue(remaining_compatibility_patch("pcsx_rearmed","frontend/libretro.c",old))
        self.run_c(HEADERS + REFERENCES + STUBS + helper + ADAPTER_CASES)

    def test_native_vector(self):
        old,new = next((p[1],p[2]) for p in PATCHES["pcsx_rearmed"]
                       if p[1].startswith("#if defined(__ARM_NEON) || defined(__ARM_NEON__)"))
        self.assertTrue(remaining_compatibility_patch("pcsx_rearmed","frontend/cspace.c",old))
        self.run_c(HEADERS + new + "\n" + VECTOR_CASES)

    def test_default_evidence(self):
        self.assertTrue({"frontend/cspace.c","frontend/libretro.c"}.issubset(
            patched_sources("pcsx_rearmed","arm64-v8a","baseline")))

if __name__ == "__main__":
    unittest.main()
