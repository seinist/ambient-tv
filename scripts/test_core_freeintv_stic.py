"""Differential test for the pinned FreeIntv STIC collision loops."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES

HARNESS = r"""
static uint32_t seed=0x9e3779b9u;
static uint32_t rnd(void) { seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed; }
int main(void) {
    unsigned int expected[10], before[10];
    for (unsigned trial=0;trial<65536;++trial) {
        for (unsigned i=0;i<768;++i) {
            unsigned v=rnd();
            collBuffer[i]=(trial&1)? (v&1023u):((v&7)? (v&768u):(v&1023u));
        }
        if (trial<1024) {
            memset(collBuffer,0,sizeof collBuffer);
            collBuffer[2]=collBuffer[334]=trial;
            collBuffer[386]=collBuffer[718]=trial^1023u;
            collBuffer[0]=collBuffer[1]=collBuffer[336]=collBuffer[383]=~0u;
            collBuffer[384]=collBuffer[385]=collBuffer[720]=collBuffer[767]=~0u;
        }
        for(unsigned j=0;j<10;++j) before[j]=Memory[0x17+j]=rnd();
        original();
        memcpy(expected,Memory+0x17,sizeof expected);
        memcpy(Memory+0x17,before,sizeof before);
        optimized();
        assert(!memcmp(expected,Memory+0x17,sizeof expected));
    }
    puts("65536 dual-row trials; 655360 register/guard comparisons");
}
"""


class FreeIntvSticTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/stic.c" and "ambient_stic_collisions" in new]
        self.assertEqual(len(patches), 2)
        helper = patches[0][1].split("void STICDrawFrame",1)[0]
        old, new = patches[1]
        source = ("#include <assert.h>\n#include <stdint.h>\n#include <stdio.h>\n"
                  "#include <string.h>\n"
                  "static unsigned int collBuffer[768], Memory[65536];\n" +
                  helper + "\nstatic void original(void) { int i;\n" + old +
                  "\n}\nstatic void optimized(void) {\n" + new + "\n}\n" + HARNESS)
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "stic.c"
            path.write_text(source)
            exe = path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)


if __name__ == "__main__":
    unittest.main()
