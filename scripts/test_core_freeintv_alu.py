"""Differential checks for FreeIntv CP1610 integer ALU and flags."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

HARNESS = r"""static uint32_t seed=0x9e3779b9u;
static uint32_t rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
static void check(int a,int b){
    Flag_Sign=1;Flag_Zero=0;
    int r=oldAdd(a,b),o=Flag_Overflow,c=Flag_Carry,s=Flag_Sign,z=Flag_Zero;
    assert(AddSetSZOC(a,b)==r&&Flag_Overflow==o&&Flag_Carry==c&&Flag_Sign==s&&Flag_Zero==z);
    Flag_Sign=1;Flag_Zero=0;
    r=oldSub(a,b);o=Flag_Overflow;c=Flag_Carry;
    assert(SubSetOC(a,b)==r&&Flag_Overflow==o&&Flag_Carry==c&&Flag_Sign==1&&Flag_Zero==0);
}
int main(void){
    static const int edge[]={0,1,2,127,128,255,256,32766,32767,32768,32769,65534,65535,65536,65537,-1,-32768,-65536};
    for(int a=0;a<65536;a++){
        for(unsigned j=0;j<sizeof edge/sizeof *edge;j++){check(a,edge[j]);check(edge[j],a);}
        check(a,(int)(rnd()&65535));
    }
    for(int i=0;i<1000000;i++)check((int)(rnd()&0xffffff)-0x800000,(int)(rnd()&0xffffff)-0x800000);
    /* For out-of-range signed operands, check the explicitly defined modulo arithmetic independently. */
    static const int ext[]={INT_MIN,INT_MIN+1,INT_MAX-1,INT_MAX,-1,0,1,65535};
    for(unsigned i=0;i<sizeof ext/sizeof *ext;i++)for(unsigned j=0;j<sizeof ext/sizeof *ext;j++){
        uint32_t a=(uint32_t)ext[i],b=(uint32_t)ext[j],sum=a+b,sub=a+(b^65535u)+1u;
        assert(AddSetSZOC(ext[i],ext[j])==(int)(sum&65535u));
        assert(Flag_Carry==(int)((sum>>16)&1u)&&Flag_Sign==(int)((sum>>15)&1u)&&Flag_Zero==((sum&65535u)==0));
        assert(Flag_Overflow==(((a&32768u)==(b&32768u))&&((a&32768u)!=(sum&32768u))));
        assert(SubSetOC(ext[i],ext[j])==(int)(sub&65535u));
        assert(Flag_Carry==(int)((sub>>16)&1u)&&Flag_Overflow==(((a&32768u)!=(b&32768u))&&((a&32768u)!=(sub&32768u))));
    }
    puts("2424832+1000000 differential pairs; 64 extreme pairs passed");
}
"""

class FreeIntvAluTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/cp1610.c" and old.startswith("int AddSetSZOC(")]
        self.assertEqual(len(patches),1)
        old,new = patches[0]
        self.assertTrue(remaining_compatibility_patch("freeintv","src/cp1610.c",old))
        source = ("#include <assert.h>\n#include <stdint.h>\n#include <stdio.h>\n#include <limits.h>\n"
                  "int Flag_Overflow,Flag_Carry,Flag_Sign,Flag_Zero;\n" +
                  old.replace("int AddSetSZOC(", "int oldAdd(",1).replace("int SubSetOC(", "int oldSub(",1) +
                  "\n" + new + "\n" + HARNESS)
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)/"alu.c"
            path.write_text(source)
            exe = path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)

if __name__ == "__main__":
    unittest.main()
