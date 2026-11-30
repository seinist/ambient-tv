"""Beetle PSX scanout word wrapping, upscaled crop and NEON 15-bit output."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch
from core_hotpath_patches import patched_sources

HEADER = r"""#include <stdint.h>
#include <stddef.h>
#if defined(__SSE2__)
#include <emmintrin.h>
#elif defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#define GPU_HAVE_NEON 1
#endif
/* Use libc's fortified declarations in hosted tests; freestanding codegen
 * has no target sysroot and needs the compiler builtin instead. */
#if __STDC_HOSTED__
#include <string.h>
#else
#define memcpy __builtin_memcpy
#endif
#define INLINE inline
"""
CASES = r"""#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
static uint32_t state=42;
static uint32_t rng(void){return state=state*1664525u+1013904223u;}
int main(void){
 size_t checks15=0,checks24=0;
 uint16_t all[65536];uint32_t out[4098];
 for(unsigned i=0;i<65536;i++)all[i]=(uint16_t)i;
 for(unsigned base=0;base<65536;base+=4096){ambient_scanout15(out,all,4096,base,65536);for(unsigned i=0;i<4096;i++){unsigned p=base+i;assert(out[i]==((p&31)*0x80000u+((p>>5)&31)*0x800u+((p>>10)&31)*8));checks15++;}}
 for(unsigned s=0;s<=3;s++){
  const unsigned words=1024u<<s,mask=words*2-1;
  uint16_t *src=malloc(words*sizeof(*src));assert(src);
  for(unsigned i=0;i<words;i++)src[i]=(uint16_t)(rng()>>16);
  const unsigned sizes[]={0,1,7,8,9,15,16,17,255,320,640,1024,2049,4096};
  for(unsigned off=0;off<words;off++)for(unsigned k=0;k<sizeof sizes/sizeof *sizes;k++){
    const unsigned n=sizes[k];out[0]=out[n+1]=0x12345678;ambient_scanout15(out+1,src,n,off,words);
    for(unsigned i=0;i<n;i++){unsigned p=src[(off+i)%words];assert(out[i+1]==((p&31)*0x80000u+((p>>5)&31)*0x800u+((p>>10)&31)*8));checks15++;}
    assert(out[0]==0x12345678&&out[n+1]==0x12345678);
  }
  for(unsigned fb=0;fb<=mask;fb++){
    unsigned w=fb/2,next=(w+(1u<<s))%words;
    uint8_t bytes[]={src[w]&255,src[w]>>8,src[next]&255,src[next]>>8};
    unsigned off=(fb>>s)&1;uint32_t expected=(uint32_t)bytes[off]|((uint32_t)bytes[off+1]<<8)|((uint32_t)bytes[off+2]<<16);
    assert((ambient_scanout24_pixel(src,fb,mask,s)&0xffffff)==expected);checks24++;
  }
  free(src);
 }
 printf("%zu scanout15, %zu scanout24 comparisons passed\n",checks15,checks24);return 0;
}
"""

def helpers():
    patch = next(p[2] for p in PATCHES["mednafen_psx_hw"] if p[1].startswith("static INLINE void ReorderRGB_Var("))
    h24 = patch.split("#if defined(GPU_HAVE_NEON) && defined(AMBIENT_BEETLE_SCANOUT15)",1)[0]
    h15 = patch.split("/* Native and upscaled VRAM rows",1)[1].split("#endif\n\nstatic INLINE void ReorderRGB_Var(",1)[0]
    return "/* Native and upscaled VRAM rows" + h15, h24

ROW_HEADER = r"""#include <stdbool.h>
#include <string.h>
#define RED_SHIFT 16
#define GREEN_SHIFT 8
#define BLUE_SHIFT 0
#define MAKECOLOR(r,g,b,a) ((uint32_t)(r)<<16 | (uint32_t)(g)<<8 | (uint32_t)(b))
#define MAX(a,b) ((a)>(b)?(a):(b))
#define MIN(a,b) ((a)<(b)?(a):(b))
typedef struct {int32_t x0,w;} MDFN_Surface;
"""
ROW_CASES = r"""#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
static uint32_t state=42;
static uint32_t rng(void){return state=state*1664525u+1013904223u;}
int main(void){
 size_t checks=0;
 const int widths[]={0,1,3,7,8,9,15,16,17,63,255,320,640};
 const unsigned origins[]={0,1,2,3,1023,1024,2035,2036,2037,2045,2046,2047};
 for(unsigned s=0;s<=3;s++){
  const unsigned up=1u<<s,words=1024u*up,mask=words*2-1;
  uint16_t *src=malloc(words*sizeof(*src));assert(src);
  for(unsigned i=0;i<words;i++)src[i]=(uint16_t)(rng()>>16);
  for(unsigned fmt=0;fmt<2;fmt++)for(unsigned oi=0;oi<sizeof origins/sizeof *origins;oi++)
  for(int x0=-3;x0<=20;x0++)for(unsigned wi=0;wi<sizeof widths/sizeof *widths;wi++)
  for(unsigned skip_margin=0;skip_margin<2;skip_margin++){
    const int start=3*up,end=83*up,dmw=90*up,w=widths[wi];
    const unsigned origin=origins[oi]*up;
    MDFN_Surface surface={x0,w};
    uint32_t out[642];for(unsigned j=0;j<642;j++)out[j]=0x12345678;
    ScanoutRow(&surface,out+1,fmt!=0,src,start,end,dmw,(int32_t)origin,s,up,skip_margin!=0);
    for(int j=0;j<w;j++){
      const int x=x0+j;uint32_t expected=0x12345678;
      if(x>=start&&x<end){
        const unsigned skip=(unsigned)(x-start);
        if(fmt){
          const unsigned cursor=(origin+3u*(skip/up)*up)&mask;
          const unsigned word=cursor/2,next=(word+up)%words;
          const uint8_t bytes[]={src[word]&255,src[word]>>8,src[next]&255,src[next]>>8};
          const unsigned off=(cursor/up)&1;
          expected=((uint32_t)bytes[off]<<16)|((uint32_t)bytes[off+1]<<8)|bytes[off+2];
        }else{
          unsigned p=src[((origin/2)+skip)%words];
          expected=((p&31)<<19)|((p&0x3e0)<<6)|((p&0x7c00)>>7);
        }
      }else if(!skip_margin&&x>=0&&x<dmw)expected=0;
      assert(out[j+1]==expected);checks++;
    }
    assert(out[0]==0x12345678);for(int j=w+1;j<642;j++)assert(out[j]==0x12345678);
  }
  free(src);
 }
 printf("%zu clipped scanout pixels passed\n",checks);return 0;
}
"""

class BeetlePsxScanoutTest(unittest.TestCase):
    def test_scanout_integration(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        patches = PATCHES["mednafen_psx_hw"]
        reorder = next(p[2] for p in patches if p[1].startswith("static INLINE void ReorderRGB_Var("))
        row = next(p[2] for p in patches if p[1].startswith("static INLINE void ScanoutRow("))
        for flags in ([], ["-U__SSE2__", "-U__ARM_NEON", "-U__ARM_NEON__"]):
            with self.subTest(flags=flags), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "row.c"
                path.write_text(HEADER + ROW_HEADER + reorder + row + ROW_CASES)
                binary = path.with_suffix("")
                subprocess.run([compiler,*flags,"-DAMBIENT_BEETLE_SCANOUT15=1","-std=c99","-O2",
                                "-Wall","-Wextra","-Werror","-Wno-unused-parameter",
                                "-fsanitize=address,undefined","-fno-sanitize-recover=all","-no-pie",
                                str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True,timeout=120)


    def test_native(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "scan.c"
            path.write_text(HEADER + "".join(helpers()) + CASES)
            binary = path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all","-no-pie",
                            str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True,timeout=120)

    def test_codegen(self):
        compiler = shutil.which("clang")
        if not compiler:
            self.skipTest("Clang unavailable")
        for flags, patterns in [
            (["--target=aarch64-none-elf"],("st4",)),
            (["--target=armv7a-none-eabi","-mfpu=neon", "-mfloat-abi=softfp"],("vst4.8",))]:
            with self.subTest(target=flags[0]), tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "scan.c"
                path.write_text(HEADER + helpers()[0] + "\nvoid run(uint32_t*d,const uint16_t*s,unsigned n,unsigned w,unsigned r){ambient_scanout15(d,s,n,w,r);}\n")
                asm = path.with_suffix(".s")
                subprocess.run([compiler,*flags,"-ffreestanding","-O3","-S",str(path),"-o",str(asm)],check=True)
                for pattern in patterns:
                    self.assertIn(pattern,asm.read_text())

    def test_profiles(self):
        compatible = [p for p in PATCHES["mednafen_psx_hw"] if remaining_compatibility_patch("mednafen_psx_hw",p[0],p[1])]
        self.assertEqual(len(compatible),2)
        for profile in ("baseline","optimized","optimized-a57"):
            self.assertIn("mednafen/psx/gpu.c",patched_sources("mednafen_psx_hw","arm64-v8a",profile))

if __name__ == "__main__":
    unittest.main()
