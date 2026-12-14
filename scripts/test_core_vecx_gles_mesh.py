"""Vectrex GLES mesh generation, exact isolated vertices and chain bounds."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

HEADER = r"""#include <assert.h>
#include <stdint.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <limits.h>
typedef struct {long x0,y0,x1,y1; unsigned char color;} vector_t;
enum {VECTREX_COLORS=128, ALG_MAX_X=33000, ALG_MAX_Y=41000};
typedef struct {uint32_t pos; union {uint32_t rest; struct {uint16_t offsets; int8_t colour; uint8_t packedTexCoords;};};} GLVERTEX;
static const float dotScale=1.0f;
"""
CASES = r"""static uint32_t rng=42;
static uint32_t next(void){rng=rng*1664525u+1013904223u;return rng;}
static GLVERTEX original_vertex(long x,long y,float dx,float dy,unsigned color,unsigned tc){
   GLVERTEX v;
   v.pos=(uint32_t)x | ((uint32_t)y<<16);
   v.rest=((int8_t)(dx*64.0f+0.5f)&255) | (((int8_t)(dy*64.0f+0.5f)&255)<<8) | (color<<16) | (tc<<24);
   return v;
}
static void ref_quad(GLVERTEX *out,GLVERTEX a,GLVERTEX b,GLVERTEX c,GLVERTEX d){
   out[0]=a;out[1]=b;out[2]=c;out[3]=b;out[4]=c;out[5]=d;
}
static void original_line(const vector_t *v,GLVERTEX *out){
   float dx=v->x1-v->x0,dy=v->y1-v->y0,length=sqrt(dx*dx+dy*dy);
   dx/=length;dy/=length;
   unsigned color=v->color;
   GLVERTEX a=original_vertex(v->x0,v->y0,-dy,dx,color,0x10),b=original_vertex(v->x0,v->y0,dy,-dx,color,0x12);
   GLVERTEX c=original_vertex(v->x1,v->y1,-dy,dx,color,0x10),d=original_vertex(v->x1,v->y1,dy,-dx,color,0x12);
   ref_quad(out,original_vertex(v->x0,v->y0,-dy-dx,dx-dy,color,0x20),original_vertex(v->x0,v->y0,dy-dx,-dx-dy,color,0x22),a,b);
   ref_quad(out+6,a,b,c,d);
   ref_quad(out+12,c,d,original_vertex(v->x1,v->y1,-dy+dx,dx+dy,color,0x00),original_vertex(v->x1,v->y1,dy+dx,-dx+dy,color,0x02));
}
static void validate_vertices(const GLVERTEX *out,size_t n){
   assert(n%6==0);
   for(size_t i=0;i<n;++i){
      assert((out[i].pos&65535u)<ALG_MAX_X && (out[i].pos>>16)<ALG_MAX_Y);
      assert(out[i].colour>0);
      assert(abs((int)(int8_t)(out[i].rest&255))<=92);
      assert(abs((int)(int8_t)((out[i].rest>>8)&255))<=92);
   }
   for(size_t i=0;i<n;i+=6){assert(!memcmp(out+i+1,out+i+3,sizeof(*out)));assert(!memcmp(out+i+2,out+i+4,sizeof(*out)));}
}
static size_t checked(vector_t *list,long count,GLVERTEX *out,size_t capacity){
   vector_t before[32];assert(count>=0&&count<=32);memcpy(before,list,(size_t)count*sizeof(*list));
   memset(out,0xa5,(capacity+1)*sizeof(*out));
   size_t n=ambient_vecx_build_vertices(list,count,out,capacity);
   assert(n<=capacity && !memcmp(before,list,(size_t)count*sizeof(*list)));
   for(size_t i=n;i<=capacity;i++)assert(out[i].pos==0xa5a5a5a5&&out[i].rest==0xa5a5a5a5);
   validate_vertices(out,n);return n;
}
int main(void){
   GLVERTEX out[577],ref[18];size_t comparisons=0,vertices=0,rounding=0,joins=0;
   vector_t a={10,10,20,10,1},b={20,10,20,20,2},c={20,10,30,10,3};
   vector_t list[32]={a,b};
   assert(checked(list,2,out,36)==24);
   /* Both sides of the right angle use the exact same join position and offsets. */
   assert(out[10].pos==out[12].pos && out[10].offsets==out[12].offsets);
   assert(out[11].pos==out[13].pos && out[11].offsets==out[13].offsets);
   assert((int8_t)(out[10].rest&255)==-63 && (int8_t)((out[10].rest>>8)&255)==64);
   list[1]=c;assert(checked(list,2,out,36)==24);
   list[1]=(vector_t){20,10,10,10,2};assert(checked(list,2,out,36)==36);
   list[1]=(vector_t){20,10,30,10,0};list[2]=(vector_t){30,10,40,10,3};assert(checked(list,3,out,54)==36);
   list[1]=(vector_t){20,10,20,10,4};list[2]=c;assert(checked(list,3,out,54)==36);
   list[0].color=0;assert(checked(list,3,out,54)==24);
   list[0]=a;list[1]=(vector_t){LONG_MIN,LONG_MAX,1,1,3};assert(checked(list,3,out,54)==36);
   assert(checked(list,3,out,17)==0);assert(checked(list,3,out,18)==18);
   assert(ambient_vecx_build_vertices(NULL,1,out,36)==0);assert(ambient_vecx_build_vertices(list,-1,out,36)==0);
   for(unsigned i=0;i<100000;i++){
      vector_t v={(long)(next()%ALG_MAX_X),(long)(next()%ALG_MAX_Y),(long)(next()%ALG_MAX_X),(long)(next()%ALG_MAX_Y),(unsigned char)(1+next()%127)};
      if(v.x0==v.x1&&v.y0==v.y1)continue;
      assert(checked(&v,1,out,18)==18);original_line(&v,ref);
      for(unsigned j=0;j<18;j++){
         assert(out[j].pos==ref[j].pos && (out[j].rest&0xffff0000u)==(ref[j].rest&0xffff0000u));
#ifdef __FAST_MATH__
         assert(abs((int)(int8_t)(out[j].rest&255)-(int)(int8_t)(ref[j].rest&255))<=1);
         assert(abs((int)(int8_t)((out[j].rest>>8)&255)-(int)(int8_t)((ref[j].rest>>8)&255))<=1);
         rounding += out[j].rest != ref[j].rest;
#else
         assert(out[j].rest==ref[j].rest);
#endif
         ++comparisons;
      }
   }
   for(unsigned i=0;i<100000;i++){
      long ax=(long)(next()%1001)-500,ay=(long)(next()%1001)-500;
      long bx=(long)(next()%1001)-500,by=(long)(next()%1001)-500;
      if((!ax&&!ay)||(!bx&&!by))continue;
      double al=hypot((double)ax,(double)ay),bl=hypot((double)bx,(double)by);
      double dx=ax/al,dy=ay/al,nx=bx/bl,ny=by/bl;
      double dot=dx*nx+dy*ny;
      /* Exclude branch boundaries where float rounding can change the decision. */
      if(fabs(dot)<1e-5 || fabs(dot-0.99)<1e-5)continue;
      list[0]=(vector_t){16000-ax,20000-ay,16000,20000,11};
      list[1]=(vector_t){16000,20000,16000+bx,20000+by,22};
      size_t n=checked(list,2,out,36);
      if(dot<0){assert(n==36);continue;}
      assert(n==24);
      double fx=(dx+nx)*(dot>0.99?0.5:1/(1+dot));
      double fy=(dy+ny)*(dot>0.99?0.5:1/(1+dot));
      assert(out[10].pos==(16000u|(20000u<<16)) && out[11].pos==out[10].pos);
      assert(out[10].pos==out[12].pos && out[10].offsets==out[12].offsets);
      assert(out[11].pos==out[13].pos && out[11].offsets==out[13].offsets);
      assert(out[10].colour==11&&out[11].colour==11&&out[12].colour==22&&out[13].colour==22);
      assert(abs((int)(int8_t)(out[10].rest&255)-(int)(-fy*64+0.5))<=1);
      assert(abs((int)(int8_t)((out[10].rest>>8)&255)-(int)(fx*64+0.5))<=1);
      assert(abs((int)(int8_t)(out[11].rest&255)-(int)(fy*64+0.5))<=1);
      assert(abs((int)(int8_t)((out[11].rest>>8)&255)-(int)(-fx*64+0.5))<=1);
      ++joins;
   }
   for(unsigned round=0;round<10000;round++){
      long x=16500,y=20500;
      for(unsigned i=0;i<32;i++){
         long nx=x+(long)(next()%1001)-500,ny=y+(long)(next()%1001)-500;
         if((next()&7)==0){nx=x;ny=y;}
         list[i]=(vector_t){x,y,nx,ny,(unsigned char)(next()%130)};
         if((next()&31)==0)list[i].x0=LONG_MIN;
         x=nx;y=ny;
      }
      vertices+=checked(list,32,out,576);
      vertices+=checked(list,32,out,next()%577);
   }
   printf("%zu standalone vertices; %zu randomized chain vertices validated; %zu fast-math rounding differences; %zu analytic joins checked\n",comparisons,vertices,rounding,joins);return 0;
}
"""


class VecxGlesMeshTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        path, old, kernel = next(p for p in PATCHES["vecx"]
                                 if p[1].startswith("static inline uint32_t make_all("))
        self.assertTrue(remaining_compatibility_patch("vecx", path, old))
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "mesh.c"
            path.write_text(HEADER + kernel + "\n" + CASES)
            for flag in ("-fno-fast-math", "-ffast-math"):
                binary = path.with_suffix("")
                subprocess.run([compiler, "-std=gnu99", "-O2", flag, "-Wall", "-Wextra", "-Werror",
                                "-fsanitize=address,undefined,float-cast-overflow", "-fno-sanitize-recover=all",
                                "-no-pie", str(path), "-lm", "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=120)


if __name__ == "__main__":
    unittest.main()
