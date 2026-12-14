"""Gambatte accurate LCD response: guard FMA rounding boundaries and preserve the history ring."""
import os
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES
from test_core_gambatte_ghost import PREAMBLE, MODEL

ACCURATE_MODEL = r"""struct uint32x2_t { uint32_t v[2]; };
static inline float32x4_t vsubq_f32(float32x4_t a,float32x4_t b){for(int i=0;i<4;i++)a.v[i]-=b.v[i];return a;}
static inline uint32x4_t vcleq_f32(float32x4_t a,float32x4_t b){uint32x4_t r;for(int i=0;i<4;i++)r.v[i]=a.v[i]<=b.v[i]?UINT32_MAX:0;return r;}
static inline uint32x4_t vcgeq_f32(float32x4_t a,float32x4_t b){return vcleq_f32(b,a);}
static inline uint32x2_t vget_low_u32(uint32x4_t a){return {{a.v[0],a.v[1]}};}
static inline uint32x2_t vget_high_u32(uint32x4_t a){return {{a.v[2],a.v[3]}};}
static inline uint32x2_t vorr_u32(uint32x2_t a,uint32x2_t b){return {{a.v[0]|b.v[0],a.v[1]|b.v[1]}};}
static inline uint32_t vget_lane_u32(uint32x2_t a,int i){return a.v[i];}
"""
HARNESS = r"""#include <cmath>
#include <vector>
static uint32_t seed=0x5ca7a31du;
static uint32_t rnd(){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
static float response[4]={0.333f,std::pow(0.333f,2.0f),std::pow(0.333f,3.0f),std::pow(0.333f,4.0f)};
static unsigned reference(unsigned a,unsigned b,unsigned c,unsigned d,unsigned e,bool fused){
   float x=float(a);unsigned p[4]={b,c,d,e};
   for(int i=0;i<4;i++){
      float diff=float(p[i])-x;
      if(fused)x=std::fma(diff,response[i],x);
      else{float product=diff*response[i];x+=product;}
   }
   return unsigned(x+0.5f)&31;
}
static void exhaustive(){
   unsigned guarded=0,different=0;
   for(unsigned a=0;a<32;a++)for(unsigned b=0;b<32;b++)for(unsigned c=0;c<32;c++)
      for(unsigned d=0;d<32;d++)for(unsigned e=0;e<32;e+=4){
         uint32_t es[4]={e,e+1,e+2,e+3}, result[4], mask[4];
         uint32x4_t ambiguous=vdupq_n_u32(0);
         uint32x4_t out=ambient_gambatte_accurate_channel<0>(vdupq_n_u32(a),vdupq_n_u32(b),
              vdupq_n_u32(c),vdupq_n_u32(d),vld1q_u32(es),response,ambiguous);
         vst1q_u32(result,out);vst1q_u32(mask,ambiguous);
         for(unsigned i=0;i<4;i++){
            unsigned separate=reference(a,b,c,d,e+i,false), fused=reference(a,b,c,d,e+i,true);
            if(separate!=fused)++different;
            if(mask[i])++guarded;
            else assert(result[i]==separate&&result[i]==fused);
         }
      }
   printf("33554432 channel histories, %u guarded, %u contraction disagreements\n",guarded,different);
}
static gambatte::video_pixel_t pixel_reference(gambatte::video_pixel_t a,gambatte::video_pixel_t b,
      gambatte::video_pixel_t c,gambatte::video_pixel_t d,gambatte::video_pixel_t e){
#if defined(VIDEO_RGB565)
   const unsigned shifts[3]={11,6,0};
#elif defined(VIDEO_ABGR1555)
   const unsigned shifts[3]={0,5,10};
#else
   const unsigned shifts[3]={16,8,0};
#endif
   unsigned out=0;
   for(unsigned shift:shifts)out|=reference((a>>shift)&31,(b>>shift)&31,(c>>shift)&31,
      (d>>shift)&31,(e>>shift)&31,false)<<shift;
   return static_cast<gambatte::video_pixel_t>(out);
}
static void scalar_pixel(gambatte::video_pixel_t *curr,const gambatte::video_pixel_t *p1,
      const gambatte::video_pixel_t *p2,const gambatte::video_pixel_t *p3,gambatte::video_pixel_t *p4){
   const auto old=*curr;*curr=pixel_reference(old,*p1,*p2,*p3,*p4);*p4=old;
}
static void run_frame(gambatte::video_pixel_t *curr,gambatte::video_pixel_t *ring[4],unsigned &oldest,
                      size_t width,size_t height,size_t pitch,bool vector){
   auto p4=ring[oldest],p3=ring[(oldest+1)&3],p2=ring[(oldest+2)&3],p1=ring[(oldest+3)&3];
   for(size_t y=0;y<height;y++){
      for(size_t x=0;x<width;x++){
         if(vector&&width-x>=4&&ambient_gambatte_accurate4(curr+x,p1+x,p2+x,p3+x,p4+x,response)){
            x+=3;continue;
         }
         scalar_pixel(curr+x,p1+x,p2+x,p3+x,p4+x);
      }
      curr+=pitch;p1+=pitch;p2+=pitch;p3+=pitch;p4+=pitch;
   }
   oldest=(oldest+3)&3;
}
static void frame_case(size_t width,size_t height,size_t pitch,size_t offset,unsigned frames){
   const size_t n=pitch*height+8;
   std::vector<gambatte::video_pixel_t> a(n),b(n),ar[4],br[4];
   for(size_t i=0;i<n;i++)a[i]=static_cast<gambatte::video_pixel_t>(rnd());
   b=a;
   gambatte::video_pixel_t *ap[4],*bp[4];
   for(unsigned j=0;j<4;j++){
      ar[j].resize(n);for(size_t i=0;i<n;i++)ar[j][i]=static_cast<gambatte::video_pixel_t>(rnd());
      br[j]=ar[j];ap[j]=ar[j].data()+offset;bp[j]=br[j].data()+offset;
   }
   unsigned ao=0,bo=0;
   for(unsigned f=0;f<frames;f++){
      for(size_t y=0;y<height;y++)for(size_t x=0;x<width;x++){
         size_t i=offset+y*pitch+x;a[i]=b[i]=static_cast<gambatte::video_pixel_t>(rnd());
      }
      run_frame(a.data()+offset,ap,ao,width,height,pitch,false);
      run_frame(b.data()+offset,bp,bo,width,height,pitch,true);
      assert(a==b&&ao==bo);
      for(unsigned j=0;j<4;j++)assert(ar[j]==br[j]);
   }
}
int main(){
#if defined(VIDEO_RGB565)
   exhaustive();
#endif
   for(size_t w=0;w<=160;w++)for(size_t pad=0;pad<4;pad++)frame_case(w,3,w+pad,1+(w+pad)%4,16);
   frame_case(160,144,256,1,64);frame_case(320,144,512,2,64);
   puts("10432 complete frame/ring comparisons passed");
}
"""

class GambatteAccurateTest(unittest.TestCase):
    def test_exact_accurate_ghost(self):
        anchor = "static void blend_frames_lcd_ghost(void)\n"
        helper = next(new[:-len(old)] for path, old, new in PATCHES["gambatte"] if old == anchor)
        native = platform.machine().lower() in {"aarch64", "arm64"}
        if os.environ.get("AMBIENT_REQUIRE_NATIVE_NEON") == "1":
            self.assertTrue(native, "native ARM64 required")
        source = PREAMBLE.split("#define LCD_RESPONSE_TIME_FAKE", 1)[0]
        source += "#include <arm_neon.h>\n" if native else MODEL + ACCURATE_MODEL
        source += helper + HARNESS
        cc = shutil.which("c++")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "accurate.cpp"
            path.write_text(source)
            binary = path.with_suffix("")
            for fmt in ("VIDEO_RGB565", "VIDEO_ABGR1555", "RGB32"):
                subprocess.run([cc, "-std=c++11", "-O3", "-Wall", "-Wextra", "-Werror",
                                "-Wno-unused-function", "-fsanitize=undefined",
                                "-fno-sanitize-recover=all", "-ffp-contract=off", "-D" + fmt,
                                str(path), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=180)

if __name__ == "__main__":
    unittest.main()
