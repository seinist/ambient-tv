#!/usr/bin/env python3
"""Exercise the exact Android geometry helper introduced by the MPV patch."""
import pathlib
import subprocess
import tempfile
import unittest

PATCH = pathlib.Path(__file__).resolve().parents[2] / "native/ambientmpv/patches/mpv-android-surface-resize.patch"

STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdio.h>
typedef struct {int w,h,format,calls;bool fail;} ANativeWindow;
struct vo_android_state { ANativeWindow *native_window; bool geometry_valid; int geometry_w,geometry_h,geometry_format; };
struct vo {struct vo_android_state *android;};
static int ANativeWindow_getWidth(ANativeWindow *w){return w->w;}
static int ANativeWindow_getHeight(ANativeWindow *w){return w->h;}
static int ANativeWindow_getFormat(ANativeWindow *w){return w->format;}
static int ANativeWindow_setBuffersGeometry(ANativeWindow *w,int width,int height,int format){
    w->calls++;
    if(w->fail)return -1;
    w->w=width;w->h=height;w->format=format;return 0;
}
'''
MAIN = r'''
int main(void){
    unsigned skipped=0,attempted=0;
    for(unsigned mask=0;mask<64;mask++)for(unsigned n=0;n<100;n++){
        ANativeWindow window={.w=1920,.h=1080,.format=1};
        struct vo_android_state ctx={.native_window=&window};
        struct vo vo={&ctx};
        // First request always reaches Android, even if dimensions match.
        vo_android_update_geometry(&vo,1920,1080);
        assert(window.calls==1&&ctx.geometry_valid);
        int w=mask&1?1280:1920,h=mask&2?720:1080;
        if(mask&4)window.w=800;
        if(mask&8)window.h=600;
        if(mask&16)window.format=2;
        window.fail=!!(mask&32);
        bool same=mask%32==0;
        vo_android_update_geometry(&vo,w,h);
        assert(window.calls==(same?1:2));
        if(same)skipped++;else attempted++;
        assert(ctx.geometry_valid==(same||!window.fail));
        window.fail=false;
        int before=window.calls;
        vo_android_update_geometry(&vo,w,h);
        assert(window.calls==before+(!same&&!!(mask&32)));
        assert(ctx.geometry_valid&&window.w==w&&window.h==h);
        before=window.calls;
        vo_android_update_geometry(&vo,w,h);
        assert(window.calls==before);
        // A newly initialized window generation cannot inherit a cache hit.
        struct vo_android_state newctx={.native_window=&window};
        vo.android=&newctx;
        vo_android_update_geometry(&vo,w,h);
        assert(window.calls==before+1&&newctx.geometry_valid);
        newctx.native_window=NULL;
        vo_android_update_geometry(&vo,w,h);
        assert(window.calls==before+1);
    }
    printf("6400 geometry transitions passed (%u unchanged, %u changed)\n",skipped,attempted);
    return 0;
}
'''


class MpvAndroidGeometryTest(unittest.TestCase):
    def test_exact_helper(self):
        patch = PATCH.read_text()
        lines = patch.splitlines()
        start = lines.index("+void vo_android_update_geometry(struct vo *vo, int w, int h)")
        end = lines.index("+}", start)
        helper = "\n".join(line[1:] for line in lines[start:end + 1])
        self.assertEqual(patch.count("+    vo_android_update_geometry(ctx->vo, w, h);"), 2)
        self.assertIn("+    return ra_vk_ctx_resize(ctx, w, h);", patch)
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory)
            (path / "test.c").write_text(STUB + helper + MAIN)
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined", "-fno-sanitize-recover=all", str(path / "test.c"), "-o", str(path / "test")], check=True)
            subprocess.run([str(path / "test")], check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
