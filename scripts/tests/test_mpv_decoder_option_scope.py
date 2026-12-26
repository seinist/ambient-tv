"""Exercise the actual staged MPV AVOption loop with a small portable C harness."""
import ast
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]


class DecoderOptionScopeTest(unittest.TestCase):
    def test_only_unsupported_mediacodec_private_options_are_skipped(self):
        tree = ast.parse((ROOT / "scripts/prepare_svp_mpv_mediacodec.py").read_text())
        changes = [node for node in ast.walk(tree) if isinstance(node, ast.Call)
                   and isinstance(node.func, ast.Name) and node.func.id == "insert"
                   and len(node.args) == 4 and isinstance(node.args[1], ast.Constant)
                   and node.args[1].value == "    mp_set_avopts(vd->log, avctx, lavc_param->avopts);"]
        self.assertEqual(len(changes), 1)
        code = ast.literal_eval(changes[0].args[2]).split("#if HAVE_VULKAN", 1)[0]
        source = r'''
#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#include <string.h>
#define AV_OPT_SEARCH_CHILDREN 1
struct codec { const char *name; };
struct params { char **avopts; };
struct filter { void *log; };
static const char *seen[32];
static int count;
static void *av_opt_find(void *ctx, const char *key, void *u, int f, int flags) {
    (void)ctx; (void)u; (void)f; (void)flags;
    return !strcmp(key, "source_trc") ? (void*)key : NULL;
}
static void mp_set_avopts(void *log, void *ctx, char **kv) {
    (void)log; (void)ctx;
    assert(kv[0] && kv[1] && !kv[2]);
    seen[count++] = kv[0];
}
static void run(const char *name, char **options) {
    struct codec c = {name}, *lavc_codec = &c;
    struct params p = {options}, *lavc_param = &p;
    struct filter v = {0}, *vd = &v;
    void *avctx = NULL;
    count = 0;
''' + code + r'''
}
int main(void) {
    char *options[] = {"hw_min_height","720","h264_sw_max_height","1080",
        "dolbyvision","2","source_primaries","9","source_trc","16",
        "source_colorspace","9","flags2","+export_mvs","custom_typo","1",
        "ambient_raw_dovi","1",NULL};
    run("mpeg2video", options);
    assert(count == 4);
    assert(!strcmp(seen[0], "source_trc"));
    assert(!strcmp(seen[1], "flags2"));
    assert(!strcmp(seen[2], "custom_typo"));
    assert(!strcmp(seen[3], "ambient_raw_dovi"));
    run("hevc_mediacodec", options);
    assert(count == 9);
    run("h264", NULL);
    assert(count == 0);
    return 0;
}
'''
        with tempfile.TemporaryDirectory() as work:
            path = pathlib.Path(work)
            (path / "test.c").write_text(source)
            subprocess.run(["cc", "-std=c99", "-Wall", "-Wextra", "-Werror",
                            str(path / "test.c"), "-o", str(path / "test")], check=True)
            subprocess.run([str(path / "test")], check=True)


if __name__ == "__main__":
    unittest.main()
