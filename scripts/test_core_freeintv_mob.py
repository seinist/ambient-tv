"""Differential checks for the exact FreeIntv MOB rasterization kernels."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES


HARNESS = r"""static unsigned int seed = 0x918279abu;
static unsigned int rnd(void){seed ^= seed << 13;seed ^= seed >> 17;seed ^= seed << 5;return seed;}
int main(void){
    unsigned int a[770],b[770],c[770],d[770];
    for (unsigned int bits=0;bits<256;++bits)
        for (int wide=0;wide<2;++wide)
            for (int flags=0;flags<8;++flags)
                for (int pos=1;pos<=167;++pos){
                    const int delay=16+2*(rnd()&7u), rx=flags<<8;
                    const int color=(int)(rnd()&0xffffffu), bit=1<<(rnd()&7u);
                    const int bits2=rnd()&255u, priority=(flags>>2)&1;
                    for (int i=0;i<770;++i){a[i]=b[i]=rnd();c[i]=d[i]=rnd();}
                    original(a+1,c+1,bits,bits2,color,bit,wide,rx,priority,delay,pos);
                    optimized(b+1,d+1,bits,bits2,color,bit,wide,rx,priority,delay,pos);
                    assert(!memcmp(a,b,sizeof a));assert(!memcmp(c,d,sizeof c));
                }
    puts("684032 sprite pairs: complete scan/collision and guard buffers match");
}
"""


class FreeIntvMobTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/stic.c" and "ambient_stic_mob_row" in new]
        self.assertEqual(len(patches),2)
        helper = patches[0][1].split("void drawSprites",1)[0]
        source = "#include <assert.h>\n#include <stdio.h>\n#include <string.h>\n" + helper
        for name,body in zip(("original","optimized"),patches[1]):
            source += ("\nstatic void "+name+"(unsigned int *scanBuffer,unsigned int *collBuffer,"
                       "int gdata,int gdata2,int fgcolor,int cbit,int sizeX,int Rx,int priority,"
                       "int delayH,int posX){\nint x=delayH-16+posX*2;\n"+
                       ("int j,k;\n" if name=="original" else "")+body+"\n}\n")
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/"mob.c"
            path.write_text(source+HARNESS)
            exe=path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)


if __name__ == "__main__":
    unittest.main()
