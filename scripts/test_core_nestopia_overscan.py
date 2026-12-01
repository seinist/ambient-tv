"""Nestopia overscan options must never create an out-of-range crop."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

HARNESS = r"""
int main() {
    unsigned cases=0;
    for(unsigned limit : {16u,24u})
        for(int previous=0;previous<=(int)limit;++previous) {
            for(unsigned n=0;n<10000;++n) {
                std::string s=std::to_string(n);
                assert(ambient_nestopia_overscan(s.c_str(),limit,previous)==
                       (n<=limit?(int)n:previous));
                ++cases;
            }
            for(const char *s : {(const char*)nullptr,"","-1","+1"," 1","1 ","1x",
                    "9999999999999999999999999","\xff","0x10","1.0"}) {
                assert(ambient_nestopia_overscan(s,limit,previous)==previous);
                ++cases;
            }
            assert(ambient_nestopia_overscan("00001",limit,previous)==1);
            ++cases;
        }
    printf("%u assertions passed\n",cases);
}
"""


class NestopiaOverscanTest(unittest.TestCase):
    def test_native(self):
        patches = [(path, old, new) for path, old, new in PATCHES["nestopia"]
                   if "ambient_nestopia_overscan" in new]
        self.assertEqual(len(patches), 5)
        for path, old, new in patches:
            self.assertTrue(remaining_compatibility_patch("nestopia", path, old))
        _, old, new = patches[0]
        self.assertTrue(new.endswith(old))
        helper = new[:-len(old)]
        cxx = shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "overscan.cpp"
            path.write_text("#include <cassert>\n#include <cstdio>\n#include <string>\n"
                            + helper + HARNESS)
            binary = path.with_suffix("")
            subprocess.run([cxx, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
