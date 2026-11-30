"""Vectrex signed projection, bounded options and Bresenham differential."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

HARNESS = r"""#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <limits.h>
#define INLINE inline
#include "helper.c"
static int actual[4096][2];
static unsigned count;
static void draw_point(int x, int y, uint16_t col) {
   assert(col == 123 && count < 4096);
   actual[count][0] = x; actual[count++][1] = y;
}
#include "line.c"
/* Translate to a positive quadrant, then use the pinned unsigned routine. */
static unsigned reference(int x0, int y0, int x1, int y1)
{
   unsigned a = x0+2048, b = y0+2048, c = x1+2048, d = y1+2048, n = 0;
   int dx = abs((int)c-(int)a), sx = a<c ? 1 : -1;
   int dy = abs((int)d-(int)b), sy = b<d ? 1 : -1;
   int err = (dx>dy ? dx : -dy) / 2, e2;
   for (;;) {
      assert(n < count && actual[n][0] == (int)a-2048 && actual[n][1] == (int)b-2048); ++n;
      if (a==c && b==d) break;
      e2=err;
      if(e2>-dx){err-=dy;a+=sx;}
      if(e2<dy){err+=dx;b+=sy;}
   }
   return n;
}
static uint32_t rng=123;
static uint32_t next(void){rng=rng*1664525u+1013904223u;return rng;}
int main(void)
{
   size_t projections=0, lines=0, points=0, rounding=0;
   const char *bad[]={NULL,"","NaN","nan","Inf","-inf","1e0","1e300","1.0x","--1","-",".","1.0.0"," 1","1 ","9999999999999999999999999999","0.1","2"};
   for(size_t i=0;i<sizeof(bad)/sizeof(*bad);i++) assert(ambient_vecx_transform(bad[i],1)==1);
   assert(ambient_vecx_transform("NaN",0)==0 && ambient_vecx_transform("-0.1",0)==0);
   const char *shifts[]={"-0.035","-0.03","-0.005","0","0.005","0.03","0.1"};
   const int limits[]={33000,41000};
   for(int m=1;m<=4;m++) {
      char option[2]={(char)('0'+m),0}; int w,h;unsigned char point;
      ambient_vecx_geometry(option,2164800,&w,&h,&point);
      assert(w==330*m&&h==410*m&&point==(m==1?1:m==4?3:2));
      ambient_vecx_geometry(option,135300,&w,&h,&point);
      assert(w==330&&h==410&&point==1);
      for(int axis=0;axis<2;axis++)for(int s=845;s<=1010;s+=5) {
         char opt[16];snprintf(opt,sizeof(opt),"%d.%03d",s/1000,s%1000);
         float scale=ambient_vecx_transform(opt,1);assert(scale==(float)strtod(opt,NULL));
         for(size_t j=0;j<sizeof(shifts)/sizeof(*shifts);j++) {
            float shift=ambient_vecx_transform(shifts[j],0);assert(shift==(float)strtod(shifts[j],NULL));
            shift=0.5*(1-scale)+shift/2.;
            int limit=limits[axis],extent=(axis?410:330)*m;
            for(int x=0;x<limit;x+=17) {int out=INT_MIN;
               assert(ambient_vecx_project(x,limit,scale,shift,extent,&out));
               int expected=(int)(((float)x/(float)limit*scale+shift)*(float)extent);
#ifdef __FAST_MATH__
               assert(abs(out-expected)<=1); rounding += out != expected;
#else
               assert(out==expected);
#endif
               ++projections;
            }
            int out=123;assert(!ambient_vecx_project(LONG_MIN,limit,scale,shift,extent,&out)&&out==123);
            assert(!ambient_vecx_project(LONG_MAX,limit,scale,shift,extent,&out)&&out==123);
            assert(!ambient_vecx_project(limit,limit,scale,shift,extent,&out));
         }
      }
   }
   const char *bad_geometry[]={NULL,"","0","5","22","4x","-1","99999999999999999999"};
   for(size_t i=0;i<sizeof(bad_geometry)/sizeof(*bad_geometry);i++){int w,h;unsigned char p;ambient_vecx_geometry(bad_geometry[i],2164800,&w,&h,&p);assert(w==330&&h==410&&p==1);}
   for(unsigned i=0;i<20000;i++) {
      int x0=(int)(next()%1800)-100,y0=(int)(next()%1800)-100,x1=(int)(next()%1800)-100,y1=(int)(next()%1800)-100;
      count=0;draw_line(x0,y0,x1,y1,123);assert(reference(x0,y0,x1,y1)==count);++lines;points+=count;
   }
   printf("%zu projections, %zu lines, %zu line points passed; %zu fast-math rounding differences\n",projections,lines,points,rounding);return 0;
}
"""


class VecxProjectionTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        changes = PATCHES["vecx"]
        transform = next(p for p in changes if p[1].startswith("static float get_float_variable("))
        line = next(p for p in changes if p[1].startswith("static INLINE void draw_line("))
        for path, old, _ in (transform, line):
            self.assertTrue(remaining_compatibility_patch("vecx", path, old))
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            (path / "helper.c").write_text(transform[2].split("static float get_float_variable(", 1)[0].rstrip() + "\n")
            (path / "line.c").write_text(line[2] + "\n")
            (path / "test.c").write_text(HARNESS)
            for flag in ("-fno-fast-math", "-ffast-math"):
                binary = path / "test"
                subprocess.run([compiler, "-std=c99", "-O2", flag, "-Wall", "-Wextra", "-Werror",
                                "-fsanitize=address,undefined,float-cast-overflow", "-fno-sanitize-recover=all",
                                "-no-pie", str(path / "test.c"), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=120)


if __name__ == "__main__":
    unittest.main()
