"""Differential checks for FreeIntv ColorSquares solid spans and collisions."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES


HARNESS = r"""static unsigned int seed=0x9e3779b9u;
static unsigned int rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
int main(void){
    unsigned int a[770],b[770],c[770],d[770],colors[16];
    for(int i=0;i<16;++i)colors[i]=rnd();
    for(int x=0;x<=368;++x)
        for(int p=0;p<16;++p)
            for(int q=0;q<16;++q)
                for(int flags=0;flags<4;++flags){
                    for(int i=0;i<770;++i){a[i]=b[i]=rnd();c[i]=d[i]=rnd();}
                    oldsquare(a+1,c+1,colors[p],colors[q],(flags&1)*256,(flags>>1)*256,x);
                    newsquare(b+1,d+1,colors[p],colors[q],(flags&1)*256,(flags>>1)*256,x);
                    assert(!memcmp(a,b,sizeof a));assert(!memcmp(c,d,sizeof c));
                }
    puts("377856 square tiles: full scan/collision and guard buffers match");
}
"""


class FreeIntvSquaresTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/stic.c" and "ambient_stic_fill_pair" in new]
        self.assertEqual(len(patches),2)
        helper = patches[0][1].split("void drawBackgroundColorStack",1)[0]
        source = "#include <assert.h>\n#include <stdio.h>\n#include <string.h>\n" + helper
        for name,body in zip(("oldsquare","newsquare"),patches[1]):
            source += ("\nstatic void "+name+"(unsigned int *scanBuffer,unsigned int *collBuffer,"
                       "unsigned int color1,unsigned int color2,int cbit1,int cbit2,int x){\nint start=x;\n"+
                       ("int i;\n" if name=="oldsquare" else "")+body+"\nassert(x==start+16);\n}\n")
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/"squares.c"
            path.write_text(source+HARNESS)
            exe=path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)


if __name__ == "__main__":
    unittest.main()
