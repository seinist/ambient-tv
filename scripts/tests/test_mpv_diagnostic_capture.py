#!/usr/bin/env python3
"""Host test of the MPV shim's diagnostic log queue (no libmpv, no JNI)."""
import pathlib
import shutil
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientmpv/ambientmpv.c"
BEGIN = "/* --- Diagnostic log capture (begin)"
END = "/* --- Diagnostic log capture (end)"

HARNESS = r'''
#include <assert.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <string.h>
%s
static char out[AMBIENT_MPV_CAPTURE_LINES][AMBIENT_MPV_CAPTURE_CHARS];
int main(void) {
    unsigned long dropped = 9;
    (void) ambient_mpv_verbose;
    ambient_mpv_capture(20, "vo", "off\n");
    assert(ambient_mpv_capture_take(out, &dropped) == 0 && dropped == 0);
    atomic_store(&ambient_mpv_capture_enabled, 1);
    ambient_mpv_capture(20, "vo/gpu", "failed\n");
    ambient_mpv_capture(30, "ao", "caf\xc3\xa9");
    ambient_mpv_capture(50, "vd", "v");
    assert(ambient_mpv_capture_take(out, &dropped) == 3 && dropped == 0);
    assert(strcmp(out[0], "E|vo/gpu: failed") == 0);
    assert(strcmp(out[1], "W|ao: caf??") == 0);
    assert(strcmp(out[2], "I|vd: v") == 0);
    for (int i = 0; i < AMBIENT_MPV_CAPTURE_LINES + 5; ++i) {
        char text[16]; snprintf(text, sizeof(text), "%%d", i);
        ambient_mpv_capture(40, "x", text);
    }
    assert(ambient_mpv_capture_take(out, &dropped) == AMBIENT_MPV_CAPTURE_LINES && dropped == 5);
    assert(strcmp(out[0], "I|x: 5") == 0);
    char longer[2000]; memset(longer, 'a', sizeof(longer) - 1); longer[sizeof(longer) - 1] = 0;
    ambient_mpv_capture(40, "x", longer);
    assert(ambient_mpv_capture_take(out, &dropped) == 1 && strlen(out[0]) == AMBIENT_MPV_CAPTURE_CHARS - 1);
    puts("ok");
    return 0;
}
'''


class MpvDiagnosticCaptureTest(unittest.TestCase):
    def test_queue_is_off_by_default_bounded_and_ascii(self):
        compiler = shutil.which("cc") or shutil.which("gcc") or shutil.which("clang")
        if not compiler:
            self.skipTest("no C compiler")
        text = SOURCE.read_text()
        start, end = text.index(BEGIN), text.index(END)
        with tempfile.TemporaryDirectory() as tmp:
            c = pathlib.Path(tmp, "capture.c")
            c.write_text(HARNESS % text[start:end])
            binary = pathlib.Path(tmp, "capture")
            subprocess.run([compiler, "-std=c11", "-Wall", "-Werror", "-pthread", str(c), "-o", str(binary)], check=True)
            result = subprocess.run([str(binary)], capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout.strip(), "ok")


if __name__ == "__main__":
    unittest.main()
