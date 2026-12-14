"""Gambatte fast LCD response: actual original and patched loops."""
import os
import platform
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

PREAMBLE = r"""#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <assert.h>
#include <stdio.h>
#if defined(VIDEO_RGB565) || defined(VIDEO_ABGR1555)
namespace gambatte { typedef uint16_t video_pixel_t; }
#else
namespace gambatte { typedef uint32_t video_pixel_t; }
#endif
#define LCD_RESPONSE_TIME_FAKE 0.5f
static size_t VIDEO_WIDTH, VIDEO_HEIGHT, VIDEO_PITCH;
static gambatte::video_pixel_t *video_buf;
static float *video_buf_acc_r, *video_buf_acc_g, *video_buf_acc_b;
"""
MODEL = r"""#define __ARM_NEON 1
struct uint32x4_t { uint32_t v[4]; };
struct int32x4_t { int32_t v[4]; };
struct float32x4_t { float v[4]; };
struct uint16x4_t { uint16_t v[4]; };
static inline uint32x4_t vdupq_n_u32(uint32_t x){return {{x,x,x,x}};}
static inline int32x4_t vdupq_n_s32(int32_t x){return {{x,x,x,x}};}
static inline float32x4_t vdupq_n_f32(float x){return {{x,x,x,x}};}
static inline uint32x4_t vshlq_u32(uint32x4_t a,int32x4_t s){for(int i=0;i<4;i++)a.v[i]=s.v[i]<0?a.v[i]>>-s.v[i]:a.v[i]<<s.v[i];return a;}
static inline uint32x4_t vshlq_n_u32(uint32x4_t a,int s){for(int i=0;i<4;i++)a.v[i]<<=s;return a;}
static inline uint32x4_t vandq_u32(uint32x4_t a,uint32x4_t b){for(int i=0;i<4;i++)a.v[i]&=b.v[i];return a;}
static inline uint32x4_t vorrq_u32(uint32x4_t a,uint32x4_t b){for(int i=0;i<4;i++)a.v[i]|=b.v[i];return a;}
static inline float32x4_t vcvtq_f32_u32(uint32x4_t a){float32x4_t r;for(int i=0;i<4;i++)r.v[i]=float(a.v[i]);return r;}
static inline uint32x4_t vcvtq_u32_f32(float32x4_t a){uint32x4_t r;for(int i=0;i<4;i++)r.v[i]=uint32_t(a.v[i]);return r;}
static inline float32x4_t vmulq_n_f32(float32x4_t a,float n){for(int i=0;i<4;i++)a.v[i]*=n;return a;}
static inline float32x4_t vaddq_f32(float32x4_t a,float32x4_t b){for(int i=0;i<4;i++)a.v[i]+=b.v[i];return a;}
static inline float32x4_t vld1q_f32(const float *p){float32x4_t a;memcpy(a.v,p,sizeof a.v);return a;}
static inline void vst1q_f32(float *p,float32x4_t a){memcpy(p,a.v,sizeof a.v);}
static inline uint16x4_t vld1_u16(const uint16_t *p){uint16x4_t a;memcpy(a.v,p,sizeof a.v);return a;}
static inline uint32x4_t vmovl_u16(uint16x4_t a){uint32x4_t r;for(int i=0;i<4;i++)r.v[i]=a.v[i];return r;}
static inline uint16x4_t vmovn_u32(uint32x4_t a){uint16x4_t r;for(int i=0;i<4;i++)r.v[i]=uint16_t(a.v[i]);return r;}
static inline void vst1_u16(uint16_t *p,uint16x4_t a){memcpy(p,a.v,sizeof a.v);}
static inline uint32x4_t vld1q_u32(const uint32_t *p){uint32x4_t a;memcpy(a.v,p,sizeof a.v);return a;}
static inline void vst1q_u32(uint32_t *p,uint32x4_t a){memcpy(p,a.v,sizeof a.v);}
"""
HARNESS = r"""static uint32_t seed=0x789ad52u;
static uint32_t rnd(){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
struct State { gambatte::video_pixel_t pixels[1024]; float r[1024],g[1024],b[1024]; };
static void run(State& state, void (*fn)(),size_t offset){
   video_buf=state.pixels+offset;video_buf_acc_r=state.r+offset;
   video_buf_acc_g=state.g+offset;video_buf_acc_b=state.b+offset;fn();
}
static bool same(float a,float b){
   // ARMv7 NEON may flush subnormals to zero; they are far below a visible LSB.
   return a==b || (a>=0.0f&&b>=0.0f&&a<1.1754943508222875e-38f&&b<1.1754943508222875e-38f);
}
#include <vector>
struct FullState {
   std::vector<gambatte::video_pixel_t> pixels;
   std::vector<float> r,g,b;
   explicit FullState(size_t n):pixels(n),r(n),g(n),b(n){}
   void run(void (*fn)()) {
      video_buf=pixels.data();video_buf_acc_r=r.data();
      video_buf_acc_g=g.data();video_buf_acc_b=b.data();fn();
   }
};
static void full_frames(){
   for(size_t machines=1;machines<=2;machines++){
      VIDEO_WIDTH=160*machines;VIDEO_HEIGHT=144;VIDEO_PITCH=256*machines;
      size_t n=VIDEO_PITCH*VIDEO_HEIGHT;
      FullState a(n),b(n);
      for(size_t i=0;i<n;i++){
         a.pixels[i]=static_cast<gambatte::video_pixel_t>(rnd());
         a.r[i]=a.g[i]=a.b[i]=float(rnd()%8192)*31.0f/8192.0f;
      }b=a;
      for(unsigned frame=0;frame<192;frame++){
         for(size_t y=0;y<VIDEO_HEIGHT;y++)for(size_t x=0;x<VIDEO_WIDTH;x++){
            size_t i=y*VIDEO_PITCH+x;
            a.pixels[i]=b.pixels[i]=frame<32?static_cast<gambatte::video_pixel_t>(rnd()):0;
         }
         a.run(old_ghost);b.run(new_ghost);
         assert(a.pixels==b.pixels);
         for(size_t i=0;i<n;i++)
            assert(same(a.r[i],b.r[i])&&same(a.g[i],b.g[i])&&same(a.b[i],b.b[i]));
      }
   }
   puts("384 full-resolution frame comparisons passed");
}
int main(){
   full_frames();
   unsigned cases=0;uint64_t pixels=0;
   for(size_t width=0;width<=160;width++)for(size_t pad=0;pad<=3;pad++){
      State a={},b={};VIDEO_WIDTH=width;VIDEO_HEIGHT=3;VIDEO_PITCH=width+pad;
      size_t offset=(width+pad)%4+1;
      for(size_t i=0;i<1024;i++){
         a.pixels[i]=static_cast<gambatte::video_pixel_t>(rnd());
         a.r[i]=float(rnd()%8192)*31.0f/8192.0f;
         a.g[i]=float(rnd()%8192)*31.0f/8192.0f;
         a.b[i]=float(rnd()%8192)*31.0f/8192.0f;
      }b=a;
      for(unsigned frame=0;frame<192;frame++){
         for(size_t y=0;y<VIDEO_HEIGHT;y++)for(size_t x=0;x<width;x++){
            size_t i=offset+y*VIDEO_PITCH+x;
            a.pixels[i]=b.pixels[i]=frame<32?static_cast<gambatte::video_pixel_t>(rnd()):0;
         }
         run(a,old_ghost,offset);run(b,new_ghost,offset);
         assert(memcmp(a.pixels,b.pixels,sizeof a.pixels)==0);
         for(size_t i=0;i<1024;i++){
            assert(same(a.r[i],b.r[i])&&same(a.g[i],b.g[i])&&same(a.b[i],b.b[i]));
         }
         ++cases;pixels+=width*VIDEO_HEIGHT;
      }
   }
   printf("%u frame comparisons, %llu visible pixels\n",cases,(unsigned long long)pixels);
}
"""

class GambatteGhostTest(unittest.TestCase):
    def test_exact_fast_ghost(self):
        old, new = next((old, new) for path, old, new in PATCHES["gambatte"]
                        if "ambient_gambatte_ghost4" in new)
        anchor = "static void blend_frames_lcd_ghost_fast(void)"
        self.assertTrue(old.startswith(anchor))
        self.assertEqual(new.count(anchor), 1)
        helper, body = new.split(anchor, 1)
        native = platform.machine().lower() in {"aarch64", "arm64"}
        if os.environ.get("AMBIENT_REQUIRE_NATIVE_NEON") == "1":
            self.assertTrue(native, "native ARM64 required")
        source = PREAMBLE + ("#include <arm_neon.h>\n" if native else MODEL)
        source += helper + old.replace("blend_frames_lcd_ghost_fast", "old_ghost")
        source += (anchor + body).replace("blend_frames_lcd_ghost_fast", "new_ghost")
        source += HARNESS
        cc = shutil.which("c++")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "ghost.cpp"
            path.write_text(source)
            binary = path.with_suffix("")
            for fmt in ("VIDEO_RGB565", "VIDEO_ABGR1555", "RGB32"):
                subprocess.run([cc, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                                "-Wno-unused-function", "-fsanitize=undefined",
                                "-fno-sanitize-recover=all", "-D" + fmt,
                                str(path), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=120)

if __name__ == "__main__":
    unittest.main()
