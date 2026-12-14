"""Check the exact FreeIntv PSG/Intellivoice cold initialization routines."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES, remaining_compatibility_patch


PREAMBLE = r"""#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#define AUDIO_FREQUENCY 44100
static int PSGBufferSize,PSGBufferPos,Ticks,StepE,OutA,OutB,OutC,OutN,OutE,CountA,CountB,CountC,CountN,CountE;
static int16_t PSGBuffer[7467];
static unsigned reg_reads;
static void readRegisters(void){++reg_reads;}
static int ivoiceBufferSize;
static int16_t ivoiceBuffer[AUDIO_FREQUENCY / 60 * 2];
static const unsigned char mask[1]={0};
typedef struct {
    const unsigned char *rom[16];
    int rate,wind,wind_sum,pal_mode,cur_len,sc_head,sc_tail,halted,lrq,page,silent;
    struct {int rng,rpt;} filt;
    double time_scale;
    int16_t *cur_buf;
    unsigned int scratch[4096],window[16];
} ivoice_t;
static ivoice_t intellivoice;
"""

HARNESS = r"""int main(void){
    for(int trial=0;trial<1024;++trial){
        PSGBufferSize=PSGBufferPos=Ticks=StepE=OutA=OutB=OutC=OutN=OutE=CountA=CountB=CountC=CountN=CountE=123;
        memset(PSGBuffer,0xcd,sizeof PSGBuffer);
        memset(ivoiceBuffer,0xab,sizeof ivoiceBuffer);
        memset(&intellivoice,0xff,sizeof intellivoice);
        PSGInit();assert(ivoice_init(0,1.0)==0);
        assert(PSGBufferSize==7467&&!PSGBufferPos&&!Ticks&&!StepE);
        assert(!OutA&&!OutB&&!OutC&&OutN==0x10004&&!OutE);
        assert(!CountA&&!CountB&&!CountC&&!CountN&&!CountE);
        for(int i=0;i<7467;++i)assert(!PSGBuffer[i]);
        assert(ivoiceBufferSize==1470&&intellivoice.cur_buf==ivoiceBuffer&&!intellivoice.cur_len);
        assert(intellivoice.rate==44100&&intellivoice.rom[1]==mask&&intellivoice.filt.rng==1&&intellivoice.filt.rpt==-1);
        assert(intellivoice.halted==1&&intellivoice.lrq==0x8000&&intellivoice.page==0x8000&&intellivoice.silent==1);
        assert(!intellivoice.sc_head&&!intellivoice.sc_tail&&!intellivoice.wind_sum&&!intellivoice.pal_mode&&intellivoice.time_scale==1.0);
        for(int i=0;i<1470;++i)assert(!ivoiceBuffer[i]);
        for(int i=0;i<4096;++i)assert(!intellivoice.scratch[i]);
        for(int i=0;i<16;++i)assert(!intellivoice.window[i]);
    }
    assert(reg_reads==1024);
    puts("1024 full PSG/Intellivoice reset cycles passed");
}
"""


class FreeIntvAudioResetTest(unittest.TestCase):
    def test_native(self):
        patches = [(path,old,new) for path,old,new in PATCHES["freeintv"]
                   if old.startswith(("void PSGInit()", "int ivoice_init\r\n"))]
        self.assertEqual(len(patches),2)
        for path,old,new in patches:
            self.assertTrue(remaining_compatibility_patch("freeintv",path,old))
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/"audio_reset.c"
            path.write_text(PREAMBLE + "\n".join(new for _,_,new in patches) + "\n" + HARNESS)
            exe=path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)


if __name__ == "__main__":
    unittest.main()
