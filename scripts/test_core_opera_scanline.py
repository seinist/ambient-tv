"""Exercise production 3DO scanline replacements; cross-compile real NEON if clang is available."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES


def source():
    patches = [p for p in PATCHES["opera"] if p[0] == "libopera/opera_vdlp.c"]
    code = "#include <stdint.h>\n" + patches[0][2].replace("#include <string.h>\n", "")
    for _, old, new in patches[1:]:
        fmt = old.split("fixed_clut_to_")[1].split("(")[0]
        typ = "uint32_t" if fmt == "XRGB8888" else "uint16_t"
        expr = {"0RGB1555": "p & 0x7fff", "RGB565": "((p & 0x7fe0) << 1) | (p & 31)",
                "XRGB8888": "((p & 0x7c00u) << 9) | ((p & 0x3e0u) << 6) | ((p & 31u) << 3)"}[fmt]
        code += f"static {typ} fixed_clut_to_{fmt}(uint16_t p) {{return {expr};}}\n"
        for name, body in (("reference", old), ("optimized", new)):
            code += f"void {name}_{fmt}(uint32_t *src, {typ} *dst, int width) {{int x;\n{body}\n}}\n"
    return code


class OperaScanlineTest(unittest.TestCase):
    def test_scalar_tail_and_guards(self):
        cc = shutil.which("cc")
        self.assertIsNotNone(cc)
        code = source() + r"""
#include <assert.h>
#include <string.h>
int main(void) {
    uint32_t src[1025];
    uint16_t a[1027], b[1027];
    uint32_t c[1027], d[1027];
    for (unsigned base=0; base<65536; base+=1024) {
        for (unsigned i=0;i<1025;i++) src[i]=0xdead0000u | ((base+i)&65535u);
        for (int w=0;w<=1025;w++) {
            memset(a,0x55,sizeof a); memset(b,0x55,sizeof b);
            reference_0RGB1555(src,a+1,w); optimized_0RGB1555(src,b+1,w);
            assert(!memcmp(a,b,sizeof a));
            reference_RGB565(src,a+1,w); optimized_RGB565(src,b+1,w);
            assert(!memcmp(a,b,sizeof a));
            memset(c,0x55,sizeof c); memset(d,0x55,sizeof d);
            reference_XRGB8888(src,c+1,w); optimized_XRGB8888(src,d+1,w);
            assert(!memcmp(c,d,sizeof c));
        }
    }
}
"""
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "scan.c"
            path.write_text(code)
            subprocess.run([cc, "-O2", "-fno-strict-aliasing", "-fsanitize=undefined",
                            "-fno-sanitize-recover=all", str(path), "-o", str(path.with_suffix(""))], check=True)
            subprocess.run([str(path.with_suffix(""))], check=True)

    def test_aarch64_neon_compiles(self):
        clang = shutil.which("clang")
        if not clang:
            self.skipTest("clang not installed")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "scan.c"
            path.write_text(source())
            assembly = path.with_suffix(".s")
            subprocess.run([clang, "--target=aarch64-none-elf", "-ffreestanding", "-O2",
                            "-fno-strict-aliasing", "-S", str(path), "-o", str(assembly)], check=True)
            self.assertIn("ld2", assembly.read_text())
