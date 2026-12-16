import subprocess
import tempfile
import unittest
from pathlib import Path

from check_shared_native_exports import LIBRETRO, require_exports


class SharedNativeExportsTest(unittest.TestCase):
    def library(self, root, exports):
        source = root / "probe.c"
        binary = root / "probe.so"
        source.write_text("\n".join(
            f'__attribute__((visibility("default"))) void {name}(void) {{}}'
            for name in sorted(exports)
        ) + '\n__attribute__((visibility("hidden"))) void hidden_symbol(void) {}\n')
        subprocess.run(["cc", "-shared", "-fPIC", "-fvisibility=hidden", str(source), "-o", str(binary)], check=True)
        return binary.read_bytes()

    def test_requires_defined_visible_symbols(self):
        with tempfile.TemporaryDirectory() as temp:
            data = self.library(Path(temp), LIBRETRO)
            require_exports(data, LIBRETRO, "libretrodroid")
            with self.assertRaisesRegex(ValueError, "missing exports"):
                require_exports(data, {"hidden_symbol"}, "libretrodroid")

    def test_missing_registration_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            data = self.library(Path(temp), set())
            with self.assertRaisesRegex(ValueError, "ambientBindSharedShader"):
                require_exports(data, LIBRETRO, "libretrodroid")


if __name__ == "__main__":
    unittest.main()
