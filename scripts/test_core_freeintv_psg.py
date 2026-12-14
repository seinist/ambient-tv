"""Verify the exact FreeIntv PSG tick and mixer table against upstream."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES


PREAMBLE = r"""#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
unsigned int Memory[65536];
int Volume[16] = { 0, 92, 128, 192, 256, 384, 512, 768, 1024, 1536, 2048, 3072, 4096, 6144, 8192, 10922 };
int Envelope_Shift[4] = {8, 2, 1, 0};
#define VolA    (Memory[0x01FB] & 0x0F)
#define VolB    (Memory[0x01FC] & 0x0F)
#define VolC    (Memory[0x01FD] & 0x0F)
#define EnvA    ((Memory[0x01FB] >> 4) & 0x03)
#define EnvB    ((Memory[0x01FC] >> 4) & 0x03)
#define EnvC    ((Memory[0x01FD] >> 4) & 0x03)
#define ToneA   ((Memory[0x01F8] & 0x01) != 0)
#define ToneB   ((Memory[0x01F8] & 0x02) != 0)
#define ToneC   ((Memory[0x01F8] & 0x04) != 0)
#define NoiseA  ((Memory[0x01F8] & 0x08) != 0)
#define NoiseB  ((Memory[0x01F8] & 0x10) != 0)
#define NoiseC  ((Memory[0x01F8] & 0x20) != 0)
int Ticks,CountA,CountB,CountC,CountN,CountE,OutA,OutB,OutC,OutN,OutE,ChA,ChB,ChC,NoiseP,EnvP,StepE,EnvContinue,EnvAttack,EnvAlternate,EnvHold,PSGBufferPos;
int16_t PSGBuffer[7467];
"""

HARNESS = r"""static unsigned int seed=0x9e3779b9u;
static unsigned int rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
#define STATE(X) X(Ticks) X(CountA) X(CountB) X(CountC) X(CountN) X(CountE) X(OutA) X(OutB) X(OutC) X(OutN) X(OutE) X(ChA) X(ChB) X(ChC) X(NoiseP) X(EnvP) X(StepE) X(EnvContinue) X(EnvAttack) X(EnvAlternate) X(EnvHold) X(PSGBufferPos)
#define DECL(n) int n;
struct state { STATE(DECL) int16_t samples[7467]; };
#undef DECL
static void save(struct state *s){
#define SAVE(n) s->n=n;
    STATE(SAVE)
#undef SAVE
    memcpy(s->samples,PSGBuffer,sizeof PSGBuffer);
}
static void load(const struct state *s){
#define LOAD(n) n=s->n;
    STATE(LOAD)
#undef LOAD
    memcpy(PSGBuffer,s->samples,sizeof PSGBuffer);
}
static void compare(const struct state *s){
#define CHECK(n) assert(s->n==n);
    STATE(CHECK)
#undef CHECK
    assert(!memcmp(s->samples,PSGBuffer,sizeof PSGBuffer));
}
int main(void){
    for(int reg=0;reg<64;++reg)for(int e=0;e<16;++e){
        int env=(reg>>4)&3;
        assert(ambient_psg_amplitude[reg][e]==((Volume[reg&15]*(env==0))|Volume[e>>Envelope_Shift[env]]));
    }
    struct state orig,opt;
    for(int trial=0;trial<1024;++trial){
        Ticks=rnd()&3;CountA=rnd()%32;CountB=rnd()%32;CountC=rnd()%32;CountN=rnd()%32;CountE=rnd()%32;
        OutA=rnd()&1;OutB=rnd()&1;OutC=rnd()&1;OutN=rnd()&0x1ffff;OutE=rnd()&15;
        ChA=1+rnd()%4096;ChB=1+rnd()%4096;ChC=1+rnd()%4096;NoiseP=2+2*(rnd()%32);EnvP=2+2*(rnd()%64);
        StepE=(int)(rnd()%3)-1;EnvContinue=trial&1;EnvAttack=(trial>>1)&1;EnvAlternate=(trial>>2)&1;EnvHold=(trial>>3)&1;
        PSGBufferPos=trial&1?7466:rnd()%7467;
        for(int i=0;i<7467;++i)PSGBuffer[i]=(int16_t)rnd();
        save(&orig);save(&opt);
        for(int call=0;call<128;++call){
            Memory[0x1f8]=rnd()&63;Memory[0x1fb]=rnd()&63;Memory[0x1fc]=rnd()&63;Memory[0x1fd]=rnd()&63;
            const int ticks=call==127?40000:(call%7==0?108:rnd()%32);
            load(&orig);original(ticks);save(&orig);
            load(&opt);optimized(ticks);compare(&orig);save(&opt);
        }
    }
    puts("1024 amplitude entries; 131072 full PSG state/ring-buffer comparisons passed");
}
"""


class FreeIntvPsgTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/psg.c" and "ambient_psg_amplitude" in new]
        self.assertEqual(len(patches),2)
        old_header, new_header = patches[0]
        self.assertTrue(new_header.startswith(old_header))
        table = new_header[len(old_header):]
        old, new = patches[1]
        source = (PREAMBLE + old.replace("void PSGTick", "void original", 1) + "\n" +
                  table + "\n" + new.replace("void PSGTick", "void optimized", 1) + "\n" + HARNESS)
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/"psg.c"
            path.write_text(source)
            exe=path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)


if __name__ == "__main__":
    unittest.main()
