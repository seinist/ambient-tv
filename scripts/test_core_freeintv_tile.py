"""Check both exact FreeIntv background tile paths, including guard/collision lanes."""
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
    unsigned int a[768], b[768], c[768], d[768];
    for(unsigned int trial=0;trial<94464;++trial){
        const unsigned int bits=(rnd()&~255u)|(trial&255u),fg=rnd(),bg=rnd(),flag=(trial&1)?256u:rnd();
        const unsigned int offset=trial/256;
        for(unsigned int i=0;i<768;++i){a[i]=b[i]=rnd();c[i]=d[i]=rnd();}
        original_fg(a+offset,c+offset,bits,fg,bg,flag);
        optimized_fg(b+offset,d+offset,bits,fg,bg,flag);
        assert(!memcmp(a,b,sizeof a));assert(!memcmp(c,d,sizeof c));
        for(unsigned int i=0;i<768;++i){a[i]=b[i]=rnd();c[i]=d[i]=rnd();}
        original_cs(a+offset,c+offset,bits,fg,bg,flag);
        optimized_cs(b+offset,d+offset,bits,fg,bg,flag);
        assert(!memcmp(a,b,sizeof a));assert(!memcmp(c,d,sizeof c));
    }
    puts("188928 tile rows, 290193408 complete buffer word comparisons");
}
"""


class FreeIntvTileTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/stic.c" and "ambient_stic_tile" in new]
        self.assertEqual(len(patches),3)
        helper = patches[0][1].split("void drawBackgroundFGBG",1)[0]
        source = "#include <assert.h>\n#include <stdio.h>\n#include <string.h>\n" + helper
        for suffix,(old,new) in zip(("fg","cs"),patches[1:]):
            for prefix,body in (("original",old),("optimized",new)):
                source += ("\nstatic void "+prefix+"_"+suffix+"(unsigned int *scanBuffer, unsigned int *collBuffer,"
                           "unsigned int gdata,unsigned int fgcolor,unsigned int bgcolor,unsigned int cbit){\n"
                           "int x=0;\n"+("int i;\n" if prefix=="original" else "")+body+
                           "\nassert(x==16);\n}\n")
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/"tile.c"
            path.write_text(source+HARNESS)
            exe=path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)


if __name__ == "__main__":
    unittest.main()
