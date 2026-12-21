"""Exercise the actual startup safety replacements without game assets."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from core_vulkan_frame_contract import VITAQUAKE2_FRAME_PATCHES


def replacement(path, marker):
    return next(new for old, new in VITAQUAKE2_FRAME_PATCHES[path] if marker in old)


class VitaQuake2ContentTest(unittest.TestCase):
    def test_long_autoexec_and_empty_search(self):
        autoexec = replacement("qcommon/files.c", "char name [MAX_QPATH]")
        find = replacement("libretro/libretro.c", "COM_FilePath (path, findbase)")
        source = r'''
#include <assert.h>
#include <stdio.h>
#include <string.h>
#define MAX_OSPATH 4096
#define BASEDIRNAME "baseq2"
static char findbase[4096], findpattern[4096], expected[4096];
static char basedir[4096];
static struct { char *string; } cv = { basedir }, *fs_basedir = &cv;
static char *Cvar_VariableString(const char *name) { (void)name; return ""; }
static size_t strlcpy(char *d, const char *s, size_t n) {
    size_t len = strlen(s); if (n) { size_t m = len < n-1 ? len : n-1; memcpy(d,s,m);d[m]=0; } return len;
}
static char *search(char *path) {
    char *p;
''' + find + r'''
    return findbase;
}
static int checks;
static void autoexec(void) {
    char *dir;
''' + autoexec + r'''
    assert(strcmp(name, expected) == 0);
    ++checks;
}
int main(void) {
    memset(basedir, 'a', 180); basedir[0] = '/'; basedir[180] = 0;
    snprintf(expected, sizeof(expected), "%s", basedir);
    strcat(expected, "/baseq2/autoexec.cfg");
    autoexec(); assert(checks == 1);
    assert(search(expected) && strcmp(findpattern,"autoexec.cfg") == 0);
    assert(!search("") && !search(NULL));
    assert(search("*.pak") && strcmp(findbase,".") == 0 && strcmp(findpattern,"*.pak") == 0);
    assert(search("/file") && strcmp(findbase,"/") == 0 && strcmp(findpattern,"file") == 0);
    memset(basedir, 'a', sizeof(basedir)-1); basedir[sizeof(basedir)-1] = 0;
    autoexec(); assert(checks == 1);
    return 0;
}
'''
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "test.c"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run(["cc", "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-D_FORTIFY_SOURCE=2", "-fsanitize=undefined", str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=30)
