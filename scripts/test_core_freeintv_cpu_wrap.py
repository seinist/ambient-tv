"""Verify the exact patched FreeIntv CP1610 address wrapping with a stub bus."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""#include <assert.h>
#include <stdint.h>
#include <stdio.h>
unsigned int R[8];
const int PC=7,SP=6;
int Flag_DoubleByteData,Flag_InteruptEnable,Flag_Carry,Flag_Overflow,Flag_Sign,Flag_Zero,InstructionRegister,SR1;
int Interuptable[1024];
int (*OpCodes[1024])(int);
static unsigned int ram[65536], reads[4], writes, write_addr, write_val, nreads;
static int readMem(int adr){assert(nreads<4);reads[nreads++]=(unsigned)adr&65535u;return (int)ram[(unsigned)adr&65535u];}
static void writeMem(int adr,int val){++writes;write_addr=(unsigned)adr&65535u;write_val=(unsigned)val&65535u;}
"""
HARNESS = r"""static int handler(int v){assert(v==0x34);assert(R[PC]==0);return 6;}
static uint32_t seed=0x9e3779b9u;
static uint32_t rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
int main(void){
    for(unsigned i=0;i<65536;i++)ram[i]=rnd()&65535;
    for(unsigned a=0;a<65536;a++){
        R[PC]=a;nreads=0;assert(readOperand()==(int)ram[a]);assert(R[PC]==((a+1)&65535u)&&nreads==1&&reads[0]==a);
        R[PC]=a;nreads=0;assert(readOperandIndirect()==(int)ram[ram[a]]);assert(R[PC]==((a+1)&65535u)&&nreads==2&&reads[0]==a&&reads[1]==ram[a]);
        for(int reg=0;reg<8;reg++)for(int dbl=0;dbl<2;dbl++){
            R[reg]=a;nreads=0;Flag_DoubleByteData=dbl;
            unsigned addr=reg==6?(a-1)&65535u:a;unsigned inc=reg==4||reg==5||reg==7;
            unsigned val=ram[addr];if(dbl)val=(val&255)|((inc?ram[(addr+1)&65535u]&255:val&255)<<8);
            assert(readIndirect(reg)==(int)val&&R[reg]==((addr+inc*(1+dbl))&65535u));
            assert(nreads==1+inc*dbl&&reads[0]==addr);if(inc&&dbl)assert(reads[1]==((addr+1)&65535u));
        }
    }
    const unsigned edge[]={0,1,2,0x7fff,0x8000,0xfffd,0xfffe,0xffff};
    for(unsigned p=0;p<8;p++)for(unsigned o=0;o<8;o++)for(unsigned v=0;v<64;v++)for(unsigned f=0;f<16;f++)for(unsigned ext=0;ext<16;ext++){
        unsigned pc=edge[p],offset=edge[o];R[PC]=pc;ram[pc]=offset;nreads=0;
        Flag_Carry=f&1;Flag_Overflow=(f>>1)&1;Flag_Sign=(f>>2)&1;Flag_Zero=(f>>3)&1;InstructionRegister=ext;
        const int conditions[]={1,Flag_Carry,Flag_Overflow,!Flag_Sign,Flag_Zero,Flag_Sign!=Flag_Overflow,Flag_Zero||Flag_Sign!=Flag_Overflow,Flag_Sign!=Flag_Carry};
        int taken=(v&16)?((v&15)==ext):(conditions[v&7]^((v>>3)&1));
        unsigned expected=(pc+1+(taken?((v&32)?0u-offset-1:offset):0))&65535u;
        assert(Branch(v)==(taken?9:7)&&R[PC]==expected&&nreads==1&&reads[0]==pc);
    }
    OpCodes[0x34]=handler;Interuptable[0x34]=1;ram[65535]=0x34;
    for(int irq=0;irq<2;irq++)for(int dbl=0;dbl<2;dbl++){
        R[PC]=65535;R[SP]=65535;Flag_InteruptEnable=irq;Flag_DoubleByteData=dbl;SR1=1;nreads=writes=0;
        assert(CP1610Tick(0)==(irq?18:6));assert(!Flag_DoubleByteData&&R[PC]==(irq?0x1004u:0));
        assert(writes==(unsigned)irq&&nreads==1);if(irq)assert(write_addr==65535&&write_val==0&&R[SP]==0&&SR1==0);
    }
    R[PC]=0;assert(HLT(0)==0&&R[PC]==65535);
    OpCodes[0]=HLT;Interuptable[0]=0;ram[65535]=0;R[PC]=65535;nreads=0;Flag_InteruptEnable=0;assert(CP1610Tick(0)==0&&R[PC]==65535);
    puts("1179648 operand/stack checks; 1048576 branch checks; tick/interrupt/HLT passed");
}
"""

class FreeIntvCpuWrapTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/cp1610.c" and old.startswith(("int readIndirect(", "int CP1610Tick(", "int Branch("))]
        self.assertEqual(len(patches),3)
        for old,_ in patches:
            self.assertTrue(remaining_compatibility_patch("freeintv","src/cp1610.c",old))
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/"wrap.c"
            path.write_text(PREAMBLE + "\n".join(new for _,new in patches) + "\n" + HARNESS)
            exe=path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-Wno-unused-parameter","-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)

if __name__ == "__main__":
    unittest.main()
