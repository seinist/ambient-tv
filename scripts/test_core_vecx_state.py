"""Vectrex state layout, ILP32 legacy recovery and vector-list bounds.

CPU/PSG are stubs; both long widths are modeled in the local host harness.
"""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

STATE_HARNESS = r"""#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifdef MODEL32
typedef int32_t state_long;
#else
typedef int64_t state_long;
#endif
typedef struct {
    uint8_t reg[16], rlatch;
    uint16_t tperiod[3], tcounter[3];
    uint8_t amplitude[3], nperiod;
    uint16_t ncounter;
    uint32_t nshift;
    uint16_t eperiod, ecounter;
    uint8_t eseg, estep, evol, tdisable[3], ndisable[3], emode[3], sign[3];
} psg_t;
static psg_t psg;
static unsigned char cpu[40], vecx_ram[1024], alg_vector_color;
static int e6809_statesz(void){return sizeof(cpu);}
static void e6809_serialize(char *p){memcpy(p,cpu,sizeof(cpu));}
static void e6809_deserialize(char *p){memcpy(cpu,p,sizeof(cpu));}
static void vecx_psg_state_save(psg_t *p){*p=psg;}
static void vecx_psg_state_load(psg_t *p){psg=*p;}
#define VECTOR_CNT 4
static int vectors_set[VECTOR_CNT*2], *vectors_draw, *vectors_erse;
static state_long vector_hash[7], vector_draw_cnt, vector_erse_cnt;
static unsigned via_ora, via_orb, via_ddra, via_ddrb, via_t1on, via_t1int, via_t1c, via_t1ll, via_t1lh, via_t1pb7, via_t2on, via_t2int, via_t2c, via_t2ll, via_sr, via_srb, via_src, via_srclk, via_acr, via_pcr, via_ifr, via_ier, via_ca2, via_cb2h, via_cb2s, alg_rsh, alg_xsh, alg_ysh, alg_zsh, alg_jch0, alg_jch1, alg_jch2, alg_jch3, alg_jsh, alg_compare, alg_vectoring;
static state_long alg_curr_x, alg_curr_y, alg_vector_x0, alg_vector_y0, alg_vector_x1, alg_vector_y1, alg_vector_dx, alg_vector_dy;
static unsigned *int_fields[] = {&via_ora, &via_orb, &via_ddra, &via_ddrb, &via_t1on, &via_t1int, &via_t1c, &via_t1ll, &via_t1lh, &via_t1pb7, &via_t2on, &via_t2int, &via_t2c, &via_t2ll, &via_t2ll, &via_sr, &via_srb, &via_src, &via_srclk, &via_acr, &via_pcr, &via_ifr, &via_ier, &via_ca2, &via_cb2h, &via_cb2s, &alg_rsh, &alg_rsh, &alg_xsh, &alg_ysh, &alg_zsh, &alg_jch0, &alg_jch1, &alg_jch2, &alg_jch3, &alg_jsh, &alg_compare, &alg_vectoring};
static state_long *long_fields[] = {&alg_curr_x, &alg_curr_y, &alg_vector_x0, &alg_vector_y0, &alg_vector_x1, &alg_vector_y1, &alg_vector_dx, &alg_vector_dy};
#define long state_long
#include "state.c"
#undef long
static uint32_t rng=37;
static unsigned next(void){rng=rng*1664525u+1013904223u;return rng;}
static void random_bytes(void *ptr,size_t n){unsigned char *p=ptr;for(size_t i=0;i<n;++i)p[i]=(unsigned char)(next()>>24);}
static void baseline(unsigned char *dst)
{
   memcpy(dst,cpu,40);dst+=40;
   for(unsigned i=0;i<16;++i){*dst++=psg.reg[i];*dst++=i==15?psg.rlatch:psg.reg[i+1];}
#define PUT(field,n) do {memcpy(dst,&(field),n);dst+=(n);} while(0)
   for(unsigned i=0;i<3;i++){
      PUT(psg.tperiod[i],2);PUT(psg.tcounter[i],2);PUT(psg.amplitude[i],1);PUT(psg.tdisable[i],1);
      PUT(psg.ndisable[i],1);PUT(psg.emode[i],1);PUT(psg.sign[i],1);
   }
   PUT(psg.nperiod,1);PUT(psg.ncounter,2);PUT(psg.nshift,1);PUT(psg.eperiod,2);PUT(psg.ecounter,2);
   PUT(psg.eseg,1);PUT(psg.estep,1);PUT(psg.evol,1);
   PUT(vecx_ram,1024);
   for(unsigned i=0;i<38;i++)PUT(*int_fields[i],4);
   for(unsigned i=0;i<8;i++)PUT(*long_fields[i],sizeof(state_long));
   PUT(vector_draw_cnt,sizeof(state_long));PUT(vector_erse_cnt,sizeof(state_long));PUT(alg_vector_color,1);
#undef PUT
}
static void clear_state(void){
   memset(cpu,0,sizeof(cpu));memset(&psg,0,sizeof(psg));memset(vecx_ram,0,sizeof(vecx_ram));
   for(unsigned i=0;i<38;i++)*int_fields[i]=0;
   for(unsigned i=0;i<8;i++)*long_fields[i]=0;
   vector_draw_cnt=vector_erse_cnt=-1;vectors_draw=vectors_set+VECTOR_CNT;vectors_erse=vectors_set;
   memset(vector_hash,0x55,sizeof(vector_hash));alg_vector_color=0;
}
static void verify_reset(void){assert(!vector_draw_cnt&&!vector_erse_cnt&&vectors_draw==vectors_set&&vectors_erse==vectors_set+VECTOR_CNT);for(unsigned i=0;i<7;i++)assert(vector_hash[i]==0);}
int main(void)
{
   int n=vecx_statesz();assert(n==40+70+1025+38*4+10*(int)sizeof(state_long));
   unsigned char *encoded=malloc(n),*expected=malloc(n),*reencoded=malloc(n);assert(encoded&&expected&&reencoded);
   unsigned count=0;
   for(unsigned round=0;round<1024;round++){
      random_bytes(cpu,sizeof(cpu));random_bytes(&psg,sizeof(psg));random_bytes(vecx_ram,sizeof(vecx_ram));
      for(unsigned i=0;i<38;i++)*int_fields[i]=next();
      for(unsigned i=0;i<8;i++)random_bytes(long_fields[i],sizeof(state_long));
      random_bytes(&vector_draw_cnt,sizeof(state_long));random_bytes(&vector_erse_cnt,sizeof(state_long));alg_vector_color=next()>>24;
      baseline(expected);memset(encoded,0xa5,n);assert(vecx_serialize((char*)encoded,n));assert(!memcmp(encoded,expected,n));count+=n;
      assert(!vecx_serialize(NULL,n));assert(!vecx_serialize((char*)encoded,n-1));assert(!memcmp(encoded,expected,n));
      clear_state();assert(!vecx_deserialize(NULL,n));assert(!vecx_deserialize((char*)encoded,n-1));assert(vector_draw_cnt==-1);
      assert(vecx_deserialize((char*)encoded,n));verify_reset();assert(vecx_serialize((char*)reencoded,n));
      const size_t prefix=n-2*sizeof(state_long)-1;
      assert(!memcmp(reencoded,expected,prefix));assert(reencoded[n-1]==expected[n-1]);count+=prefix+1;
#ifdef MODEL32
      unsigned char *legacy=malloc(n-8);assert(legacy);memcpy(legacy,encoded,n-8);clear_state();
      assert(vecx_deserialize((char*)legacy,n-8));verify_reset();assert(!alg_vectoring&&!alg_vector_color);
      assert(vecx_serialize((char*)reencoded,n));
      /* Legacy recovery discards alg_vectoring, which is the final unsigned field. */
      size_t field=40+70+1024+37*4;assert(!memcmp(reencoded,expected,field));assert(!memcmp(reencoded+field+4,expected+field+4,prefix-field-4));count+=prefix-4;
      free(legacy);
#endif
   }
   printf("%zu-bit long model: %u byte comparisons passed\n",8*sizeof(state_long),count);
   free(encoded);free(expected);free(reencoded);return 0;
}
"""
LINES_HARNESS = r"""#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#define einline inline
#define VECTOR_CNT 4
#define VECTOR_HASH 65521
#define VECTREX_COLORS 128
static struct vector {long x0,y0,x1,y1;unsigned char color;} *vectors_draw,*vectors_erse;
static long vector_hash[VECTOR_HASH],vector_draw_cnt,vector_erse_cnt;
#include "addline.c"
int main(void){
   vectors_draw=calloc(VECTOR_CNT,sizeof(*vectors_draw));vectors_erse=calloc(VECTOR_CNT,sizeof(*vectors_erse));
   assert(vectors_draw&&vectors_erse);
   for(int round=0;round<1024;++round){
      vector_draw_cnt=vector_erse_cnt=0;memset(vector_hash,0,sizeof(vector_hash));
      for(int i=0;i<VECTOR_CNT;++i)alg_addline(i,0,i+1,0,1);
      assert(vector_draw_cnt==VECTOR_CNT);
      for(int i=0;i<VECTOR_CNT;++i){alg_addline(i,0,i+1,0,2);assert(vectors_draw[i].color==2);}
      for(int i=10;i<110;++i){alg_addline(i,0,i+1,0,3);assert(vector_draw_cnt==VECTOR_CNT);}
      for(int i=0;i<VECTOR_CNT;++i){assert(vectors_draw[i].x0==i&&vectors_draw[i].x1==i+1&&vectors_draw[i].color==2);}
   }
   free(vectors_draw);free(vectors_erse);puts("1024 full-vector lists / 102400 rejected insertions passed");return 0;
}
"""


class VecxStateTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        changes = PATCHES["vecx"]
        state = next(p for p in changes if p[1].startswith("int vecx_statesz(void)"))
        lines = next(p for p in changes if p[1].startswith("static einline void alg_addline("))
        for path, old, _ in (state, lines):
            self.assertTrue(remaining_compatibility_patch("vecx", path, old))
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            (path / "state.c").write_text(state[2] + "\n")
            (path / "test.c").write_text(STATE_HARNESS)
            (path / "addline.c").write_text(lines[2] + "\n")
            (path / "lines_test.c").write_text(LINES_HARNESS)
            for name, flag in (("test.c", "-DMODEL32"), ("test.c", "-DMODEL64"),
                               ("lines_test.c", "-DMODEL64")):
                binary = path / "test"
                subprocess.run([compiler, "-std=c99", "-O2", flag, "-Wall", "-Wextra", "-Werror",
                                "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                                "-no-pie", str(path / name), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=120)


if __name__ == "__main__":
    unittest.main()
