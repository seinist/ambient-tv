"""Regression for the native warning classifier backing packed LOG_MESSAGE events."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientmpv/ambientmpv.c"


class MpvAhbRejectionTest(unittest.TestCase):
    def test_exact_native_failure_classification(self):
        source = SOURCE.read_text()
        start = source.index("static int hard_ahb_import_rejection(")
        end = source.index("\n}", start) + 2
        code = "#include <assert.h>\n#include <string.h>\n" + source[start:end] + r'''
int main(void) {
    assert(hard_ahb_import_rejection(
        "Ambient AHB import rejected: gpu submit (sw=? 1280x720 planes=1)"));
    assert(hard_ahb_import_rejection(
        "vp9_mediacodec: Ambient AHB import rejected: no free job slot (sw=? planes=0)"));
    assert(hard_ahb_import_rejection(
        "Ambient AHB import rejected: aimage acquire (no matching timestamp) (sw=nv12)"));
    assert(hard_ahb_import_rejection(
        "Ambient AHB import rejected: vulkan frame pool init (sw=nv12)"));
    assert(!hard_ahb_import_rejection(
        "Ambient AHB import rejected: chroma siting for raw planes (sw=nv12)"));
    assert(!hard_ahb_import_rejection(
        "Ambient AHB import rejected: image view (sw=nv12)"));
    assert(!hard_ahb_import_rejection(
        "Ambient AHB import rejected: gpu submit extra (sw=nv12)"));
    assert(!hard_ahb_import_rejection("gpu submit failed"));
    assert(!hard_ahb_import_rejection("Ambient AHB import rejected: gpu submit"));
    assert(!hard_ahb_import_rejection(NULL));
    return 0;
}
'''
        with tempfile.TemporaryDirectory() as tmp:
            src = pathlib.Path(tmp) / "test.c"
            exe = pathlib.Path(tmp) / "test"
            src.write_text(code)
            subprocess.run(
                ["cc", "-std=c11", "-Wall", "-Wextra", "-Werror",
                 "-fsanitize=undefined", str(src), "-o", str(exe)], check=True
            )
            subprocess.run([str(exe)], check=True)


if __name__ == "__main__":
    unittest.main()
