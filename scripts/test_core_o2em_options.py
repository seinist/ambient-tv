"""Validate pinned O2EM percent parsing before fixed-point conversion."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch


class O2emOptionsTest(unittest.TestCase):
    def test_percent_options(self):
        patches = [p for p in PATCHES["o2em"]
                   if p[1].startswith(("static void check_variables(bool startup)",
                                       "      audio_volume = atoi(var.value);",
                                       "      low_pass_range = (strtol(var.value,"))]
        self.assertEqual(len(patches), 3)
        self.assertTrue(all(remaining_compatibility_patch("o2em", p[0], p[1])
                            for p in patches))
        helper = patches[0][2].split("\nstatic void check_variables", 1)[0]
        self.assertIn("ambient_o2em_percent(var.value, 100)", patches[1][2])
        self.assertIn("ambient_o2em_percent(var.value, 60) * 0x10000", patches[2][2])
        cc = shutil.which("cc")
        if not cc:
            self.skipTest("C compiler unavailable")
        source = r"""
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <assert.h>
""" + helper + r"""
int main(void) {
    char b[80];
    for (int x=-100000; x<=100000; ++x) {
        snprintf(b,sizeof b,"%d",x);
        int32_t expected=x<0?0:x>100?100:x;
        int32_t v=ambient_o2em_percent(b,60);
        assert(v==expected);
        assert((v*65536)/100>=0);
    }
    const char *invalid[]={NULL,""," ","+","--1","1.0","1garbage",
                           "20%","1 2","nan","0x40"};
    for (size_t i=0;i<sizeof invalid/sizeof invalid[0];++i) {
        assert(ambient_o2em_percent(invalid[i],60)==60);
        assert(ambient_o2em_percent(invalid[i],100)==100);
    }
    assert(ambient_o2em_percent("99999999999999999999999999999999999",60)==100);
    assert(ambient_o2em_percent("-99999999999999999999999999999999999",60)==0);
    return 0;
}
"""
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "percent.c"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined",str(path),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)

if __name__ == "__main__":
    unittest.main()
