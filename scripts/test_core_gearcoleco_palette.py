"""Execute the Gearcoleco palette kernels and exact scalar remainder."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

HARNESS = r"""
static uint32_t seed = 0x4ab1c293u;
static uint32_t rnd() { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
typedef void (*convert_t)(const u16*, u16*, const u16*, int);
typedef int (*prefix_t)(const u16*, u16*, const u16*, int);
static void compare(convert_t convert, prefix_t prefix, int count, int width, int alignment)
{
    u16 src[1032], pal[64], dst[1032], expected[1032];
    for (int i = 0; i < count; ++i) pal[i] = (u16)rnd();
    for (int i = 0; i < 1032; ++i) {
        src[i] = (u16)(rnd() % count);
        dst[i] = expected[i] = (u16)rnd();
    }
    for (int i = 0; i < width; ++i)
        expected[alignment+i] = pal[src[alignment+i]];
    convert(src+alignment, dst+alignment, pal, width);
    assert(memcmp(dst, expected, sizeof(dst)) == 0);
    int processed = prefix(src+alignment, dst+alignment, pal, width);
#if defined(__aarch64__) && (defined(__ARM_NEON) || defined(__ARM_NEON__))
    assert(processed == width / 16 * 16);
#elif defined(__ARM_NEON) || defined(__ARM_NEON__)
    assert(processed == (count == 16 ? width / 8 * 8 : 0));
#else
    assert(processed == 0);
#endif
}
int main()
{
    for (int n = 0; n <= 1024; ++n)
        for (int a = 0; a < 4; ++a) {
            compare(tms, ambient_tms_palette16, 16, n, a);
            compare(f18a, ambient_f18a_palette16, 64, n, a);
        }
    puts("8200 palette conversions passed");
}
"""

class GearcolecoPaletteTest(unittest.TestCase):
    def test_native(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        source = "#include <stdint.h>\n#include <assert.h>\n#include <string.h>\n#include <stdio.h>\ntypedef uint16_t u16;\n"
        source += "#if defined(AMBIENT_REQUIRE_NATIVE_NEON) && !defined(__ARM_NEON) && !defined(__ARM_NEON__)\n#error NEON required\n#endif\n"
        for path, name in (("src/TMS9918A.cpp", "tms"), ("src/F18A.cpp", "f18a")):
            pairs = [(old, new) for file, old, new in PATCHES["gearcoleco"] if file == path]
            self.assertEqual(len(pairs), 2)
            old, new = pairs[0]
            self.assertTrue(new.startswith(old))
            source += new[len(old):]
            block = pairs[1][1].split("    // The usual no-overscan path", 1)[1]
            block = block[block.index("        int i = "):block.index("        return;")]
            source += "static void " + name + "(const u16* srcFrameBuffer, u16* dst, const u16* pal, int size) {\n" + block + "}\n"
        source += HARNESS
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "palette.cpp"
            exe = path.with_suffix("")
            path.write_text(source)
            require = ["-DAMBIENT_REQUIRE_NATIVE_NEON=1"] if os.environ.get("AMBIENT_REQUIRE_NATIVE_NEON") == "1" else []
            subprocess.run([compiler, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            *require, str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)

if __name__ == "__main__":
    unittest.main()
