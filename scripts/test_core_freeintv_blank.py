"""Check the exact FreeIntv disabled-display branch, including scan padding."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES

HARNESS = r"""
static unsigned int seed=0x9e3779b9u;
static unsigned int rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
int main(void){
    static unsigned int a[352*224+2], b[352*224+2], c[768+2], d[768+2];
    unsigned int memory[45], colors[16];
    for(unsigned int trial=0;trial<1024;++trial){
        for(unsigned int i=0;i<16;++i)colors[i]=rnd()&0xffffffu;
        memory[0x2c]=(rnd()&~15u)|(trial&15u);
        for(unsigned int i=0;i<sizeof a/sizeof *a;++i)a[i]=b[i]=rnd();
        for(unsigned int i=0;i<sizeof c/sizeof *c;++i)c[i]=d[i]=rnd();
        original(0,a+1,c+1,memory,colors);
        optimized(0,b+1,d+1,memory,colors);
        assert(!memcmp(a,b,sizeof a));assert(!memcmp(c,d,sizeof c));
    }
    puts("1024 blank frames, 81530880 frame/scan/guard comparisons");
}
"""


class FreeIntvBlankTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/stic.c" and "Preserve the visible parts of scanBuffer" in new]
        self.assertEqual(len(patches),1)
        old,new = patches[0]
        source = "#include <assert.h>\n#include <stdio.h>\n#include <string.h>\n"
        for name,body in (("original",old),("optimized",new)):
            source += ("\nstatic void "+name+"(int enabled,unsigned int *frame,unsigned int *scanBuffer,"
                       "const unsigned int *Memory,const unsigned int *colors){\nint row,i;\n"+
                       ("int offset=0;\n" if name=="original" else "")+body+"    }\n}\n")
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/"blank.c"
            path.write_text(source+HARNESS)
            exe=path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)


if __name__ == "__main__":
    unittest.main()
