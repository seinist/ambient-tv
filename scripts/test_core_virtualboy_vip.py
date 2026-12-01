"""Virtual Boy VIP exact brightness and mode-specific LUT regression."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (VB_BRIGHT_OLD, VB_BRIGHT_NEW, VB_LUT_OLD,
                                  VB_LUT_NEW, VB_SELECT_NEW, VB_CALL_NEW, VB_PRESCALE_NEW, patched_sources)

PREAMBLE = r"""
#include <stdint.h>
#include <stdbool.h>
#include <string.h>
#include <math.h>
#include <assert.h>
#include <stdio.h>
typedef int32_t int32;
typedef uint32_t uint32;
typedef uint8_t uint8;
static uint32 VBPrescale,VBSBS_Separation,HLILUT[256];
static bool VidSettingsDirty;
static uint8_t BRTA,BRTB,BRTC,REST,Repeat;
static int32 BrightnessCache[4];
static uint32 BrightCLUT[2][4],ColorLUT[2][256],AnaSlowColorLUT[256][256];
static double ColorLUTNoGC[2][256][3];
static uint32 VB3DMode,VB3DReverse,Anaglyph_Colors[2],Default_Color;
enum {VB3DMODE_ANAGLYPH,VB3DMODE_CSCOPE,VB3DMODE_SIDEBYSIDE,VB3DMODE_VLI,VB3DMODE_HLI};
#define MAKECOLOR(r,g,b,a) (((uint32)(r)<<16)|((uint32)(g)<<8)|(uint32)(b))
"""
HARNESS = r"""
static uint32 rng=1;
static uint32 random_word(void) {rng=rng*1664525u+1013904223u;return rng;}
static void check(unsigned a,unsigned b,unsigned c,unsigned rest,unsigned repeat) {
   int32 expected[4];uint32 clut[2][4];
   BRTA=a;BRTB=b;BRTC=c;REST=rest;Repeat=repeat;
   OriginalBrightness();memcpy(expected,BrightnessCache,sizeof expected);memcpy(clut,BrightCLUT,sizeof clut);
   RecalcBrightnessCache();
   assert(!memcmp(expected,BrightnessCache,sizeof expected));
   assert(!memcmp(clut,BrightCLUT,sizeof clut));
}
static uint32 expected_color[2][256],expected_slow[256][256];
static void lut_check(unsigned mode,unsigned non_rgb,unsigned reverse,unsigned l,unsigned r) {
   VB3DMode=mode;VB3DReverse=reverse;Anaglyph_Colors[0]=l;Anaglyph_Colors[1]=r;Default_Color=0x638eef;
   bool expected=mode!=VB3DMODE_CSCOPE && mode!=VB3DMODE_SIDEBYSIDE &&
      mode!=VB3DMODE_VLI && mode!=VB3DMODE_HLI &&
      (non_rgb||((l&255)&&(r&255))||((l&65280)&&(r&65280))||((l&16711680)&&(r&16711680)));
   assert(expected==ambient_vb_needs_slow_lut(non_rgb));
   OriginalLUT();memcpy(expected_color,ColorLUT,sizeof expected_color);memcpy(expected_slow,AnaSlowColorLUT,sizeof expected_slow);
   memset(AnaSlowColorLUT,0xa5,sizeof AnaSlowColorLUT);
   MakeColorLUT(expected);
   assert(!memcmp(expected_color,ColorLUT,sizeof expected_color));
   if(expected)assert(!memcmp(expected_slow,AnaSlowColorLUT,sizeof expected_slow));
   else for(unsigned i=0;i<256;++i)for(unsigned j=0;j<256;++j)assert(AnaSlowColorLUT[i][j]==0xa5a5a5a5);
}
static void prescale_check(void) {
   for(unsigned mode=0;mode<6;++mode)
      for(unsigned scale=0;scale<64;++scale) {
         memset(HLILUT,0xa5,sizeof HLILUT);
         VidSettingsDirty=false;
         VIP_Set3DMode(mode,true,scale,8);
         assert(VidSettingsDirty && VB3DMode==mode && VB3DReverse==1 &&
                VBPrescale==scale && VBSBS_Separation==8);
         for(unsigned p=0;p<256;++p) {
            uint32 expected=0xa5a5a5a5;
            if(mode==VB3DMODE_HLI && scale<=4) {
               expected=0;
               for(unsigned i=0;i<4;++i)
                  for(unsigned r=0;r<scale;++r)
                     expected|=(uint32)((p>>(i*2))&3) << (2*(i*scale+r));
            }
            assert(HLILUT[p]==expected);
         }
      }
   VIP_Set3DMode(VB3DMODE_HLI,false,UINT32_MAX,0);
   assert(VBPrescale==UINT32_MAX);
}
int main(void) {
   prescale_check();
   for(unsigned e=0;e<2;++e)for(unsigned i=0;i<256;++i)ColorLUT[e][i]=random_word();
   for(unsigned a=0;a<16;++a)for(unsigned b=0;b<16;++b)
      for(unsigned c=0;c<16;++c)for(unsigned rest=0;rest<16;++rest)
         for(unsigned rep=0;rep<16;++rep)check(a,b,c,rest,rep);
   for(unsigned i=0;i<1000000;++i) {
      uint32 x=random_word();unsigned a=x&255,b=(x>>8)&255,c=(x>>16)&255,rest=x>>24;
      check(a,b,c,rest,random_word()>>24);
   }
   for(unsigned mode=0;mode<6;++mode)for(unsigned rgb=0;rgb<2;++rgb)
      for(unsigned reverse=0;reverse<2;++reverse) {
         lut_check(mode,rgb,reverse,0xff0000,0x00ffff);
         lut_check(mode,rgb,reverse,0x112233,0x445566);
      }
   puts("2048576 brightness cases; 48 mode/format/reversal LUT cases");return 0;
}
"""

class VirtualBoyVipTest(unittest.TestCase):
    def test_exact_brightness_and_lazy_combined_lut(self):
        compiler=shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        original=VB_BRIGHT_OLD.replace("RecalcBrightnessCache","OriginalBrightness",1)
        lut=VB_LUT_OLD.replace("MakeColorLUT","OriginalLUT",1)
        with tempfile.TemporaryDirectory() as tmp:
            src=Path(tmp)/"vip.c";exe=Path(tmp)/"vip"
            src.write_text(PREAMBLE+original+"\n"+VB_BRIGHT_NEW+"\n"+lut+"\n"+VB_LUT_NEW+"\n"+VB_PRESCALE_NEW+"\n"+HARNESS)
            subprocess.run([compiler,"-std=c99","-O2",str(src),"-lm","-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True)

    def test_mode_dispatch_and_link_evidence(self):
        self.assertIn("ambient_vb_needs_slow_lut(non_rgb_output)",VB_SELECT_NEW)
        self.assertIn("MakeColorLUT(ambient_vb_needs_slow_lut(non_rgb))",VB_CALL_NEW)
        self.assertIn("mednafen/vb/vip.c",patched_sources("mednafen_vb","arm64-v8a","optimized"))
        self.assertNotIn("mednafen/vb/vip.c",patched_sources("mednafen_vb","arm64-v8a","baseline"))

if __name__=="__main__":
    unittest.main()
