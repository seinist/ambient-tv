"""Check all WonderSwan foreground window endpoints and guard pixels."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import WSWAN_WINDOW_OLD, WSWAN_WINDOW_NEW

PREAMBLE = "#include <stdint.h>\n#include <stdbool.h>\n#include <string.h>\n#include <stdio.h>\n#include <assert.h>\ntypedef uint32_t uint32;\ntypedef uint8_t uint8;\n"
WRAPPER = "static void NAME(bool *output,uint8 windowtype,uint8 wsLine,\n                 uint8 FGx0,uint8 FGx1,uint8 FGy0,uint8 FGy1)\n{\n    bool in_window[256+8*2];\n    uint32 j=0;\nBLOCK\n    memcpy(output,in_window,sizeof in_window);\n}\n"
HARNESS = "static void compare(uint8 left,uint8 right,uint8 line,uint8 top,uint8 bottom){\n    bool a[274],b[274];\n    for(unsigned mode=0;mode<=0x30;mode+=0x10){\n        memset(a,1,sizeof a);memset(b,1,sizeof b);\n        OldFG(a+1,mode,line,left,right,top,bottom);NewFG(b+1,mode,line,left,right,top,bottom);\n        assert(!memcmp(a,b,sizeof a));assert(a[0]&&a[273]);\n    }\n\n}\nint main(void){\n    for(unsigned left=0;left<256;++left)for(unsigned right=0;right<256;++right){\n        compare(left,right,50,50,50);\n        compare(left,right,49,50,100);\n        compare(left,right,101,50,100);\n        compare(left,right,50,100,0);\n    }\n    for(unsigned top=0;top<256;++top)for(unsigned bottom=0;bottom<256;++bottom){\n        compare(0,255,top,top,bottom);\n        compare(223,223,bottom,top,bottom);\n    }\n    puts(\"1572864 full window comparisons including guard cells\");\n    return 0;\n}\n"


class WonderSwanWindowTest(unittest.TestCase):
    def test_exact_foreground_window(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        source = (PREAMBLE +
                  WRAPPER.replace("NAME", "OldFG").replace("BLOCK", WSWAN_WINDOW_OLD) +
                  WRAPPER.replace("NAME", "NewFG").replace("BLOCK", WSWAN_WINDOW_NEW) +
                  HARNESS)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "window.c"
            exe = path.with_suffix("")
            path.write_text(source)
            subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
