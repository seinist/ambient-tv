"""Exercise the actual bounded vitaQuake II resolution parser on the native host."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_vulkan_frame_contract import VITAQUAKE2_FRAME_PATCHES

HARNESS = r'''#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <limits.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
struct retro_core_option_value { const char *value; };
struct retro_core_option_v2_definition {
    const char *key;
    struct retro_core_option_value values[32];
};
static struct retro_core_option_v2_definition option_defs_us[] = {
    {"other", {{"123x456"}, {NULL}}},
    {"vitaquakeii_resolution", {{"320x240"}, {"400x240"}, {"480x272"}, {"512x384"},
      {"640x368"}, {"640x480"}, {"720x408"}, {"800x600"}, {"960x544"}, {"1024x768"},
      {"1280x720"}, {"1280x800"}, {"1280x1024"}, {"1360x768"}, {"1366x768"},
      {"1440x900"}, {"1600x900"}, {"1680x1050"}, {"1920x1080"}, {"1920x1200"},
      {"2560x1080"}, {"2560x1440"}, {"2560x1600"}, {"3440x1440"}, {"3840x2160"},
      {"5120x2880"}, {"7680x4320"}, {"15360x8640"}, {NULL}}},
    {NULL, {{NULL}}}
};
#include "helper.inc"
int main(void) {
    unsigned checks = 0;
    struct retro_core_option_v2_definition *def = &option_defs_us[1];
    for (unsigned i = 0; i < 28; ++i) {
        int w = -1, h = -1, ew = 0, eh = 0;
        assert(sscanf(def->values[i].value, "%dx%d", &ew, &eh) == 2);
        assert(ambient_vitaquake2_resolution(def->values[i].value, &w, &h));
        assert(w == ew && h == eh);
        ++checks;
    }
    const char *bad[] = {NULL,"", "0x0", "320x0", "0x240", "-320x240", "+320x240", "320x-240",
        "320", "x240", "320x", "320xx240", "320x240x1", "320x240 ", " 320x240", "0320x240",
        "0x140x240", "2147483648x240", "99999999999999999999999x240", "320x99999999999999999999",
        "16385x1", "1x16385", "123x456", "320X240", "320x240\n", "320x24.0", "1x1"};
    for (unsigned i = 0; i < sizeof(bad)/sizeof(bad[0]); ++i) {
        int w = 960, h = 544;
        assert(!ambient_vitaquake2_resolution(bad[i], &w, &h));
        assert(w == 960 && h == 544);
        ++checks;
    }
    /* Simulate drifted/malformed option entries as well as a completely full table. */
    for (unsigned i = 0; i < sizeof(bad)/sizeof(bad[0]); ++i) {
        if (!bad[i] || !strcmp(bad[i], "123x456") || !strcmp(bad[i], "1x1") || !strcmp(bad[i], "0320x240")) continue;
        def->values[28].value = bad[i];
        int w = 960, h = 544;
        assert(!ambient_vitaquake2_resolution(bad[i], &w, &h));
        assert(w == 960 && h == 544);
        ++checks;
    }
    def->values[28].value = "16384x16384";
    def->values[29].value = "2x2";
    def->values[30].value = "3x3";
    def->values[31].value = "4x4";
    int w = 960, h = 544;
    assert(!ambient_vitaquake2_resolution("not-found", &w, &h));
    assert(w == 960 && h == 544);
    assert(ambient_vitaquake2_resolution("4x4", &w, &h));
    assert(w == 4 && h == 4);
    assert(!ambient_vitaquake2_resolution("320x240", NULL, &h));
    assert(!ambient_vitaquake2_resolution("320x240", &w, NULL));
    checks += 4;
    /* Exhaust all mutations of one byte of a known option, including NUL. */
    for (unsigned pos = 0; pos < 7; ++pos) {
        for (unsigned byte = 0; byte < 256; ++byte) {
            char value[] = "320x240";
            value[pos] = (char)byte;
            bool expected = false;
            for (unsigned i = 0; i < 32; ++i)
                if (!strcmp(value, def->values[i].value)) expected = true;
            w = 960; h = 544;
            assert(ambient_vitaquake2_resolution(value, &w, &h) == expected);
            if (!expected) assert(w == 960 && h == 544);
            ++checks;
        }
    }
    printf("PASS %u resolution cases\n", checks);
    return 0;
}
'''


class Vitaquake2ResolutionTest(unittest.TestCase):
    def test_native(self):
        old, new = next((old, new) for old, new in VITAQUAKE2_FRAME_PATCHES["libretro/libretro.c"]
                        if old == "bool initial_resolution_set = false;\n")
        self.assertTrue(new.endswith("\n" + old))
        helper = new[:-len("\n" + old)]
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            (path / "helper.inc").write_text(helper)
            (path / "test.c").write_text(HARNESS)
            binary = path / "test"
            subprocess.run([compiler, "-std=c99", "-O1", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                            "-no-pie", str(path / "test.c"), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=90)


if __name__ == "__main__":
    unittest.main()
