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
#include <string.h>
typedef struct {int w,h,format,calls;bool fail;} ANativeWindow;
struct vo_android_state { ANativeWindow *native_window; bool geometry_valid; int geometry_w,geometry_h,geometry_format; };
struct vo {struct vo_android_state *android; int dwidth,dheight;};
struct ra_ctx_fns {const char *name;};
struct ra_ctx {struct vo *vo; const struct ra_ctx_fns *fns;};
static bool resize_ok;
static int actual_w,actual_h,resize_calls;
static bool ra_vk_ctx_resize(struct ra_ctx *ctx,int w,int h){
    (void)w;(void)h;resize_calls++;
    ctx->vo->dwidth=actual_w;ctx->vo->dheight=actual_h;
    return resize_ok;
}
#define MP_VERBOSE(ctx,...) ((void)(ctx))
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
        struct vo vo={.android=&ctx};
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
    for(unsigned mask=0;mask<64;mask++)for(unsigned n=0;n<100;n++){
        struct vo vo={.dwidth=mask&1?1920:0,.dheight=mask&2?1080:0};
        struct ra_ctx_fns fns={.name=mask&4?"androidvk":"other"};
        struct ra_ctx ctx={.vo=&vo,.fns=&fns};
        int old_w=vo.dwidth,old_h=vo.dheight;
        resize_ok=!!(mask&8);actual_w=resize_ok?1280:0;actual_h=resize_ok?720:0;
        resize_calls=0;
        assert(recover(&ctx,1280,720)&&resize_calls==1);
        assert(vo.dwidth==(resize_ok?1280:old_w>0&&old_h>0?old_w:1280));
        assert(vo.dheight==(resize_ok?720:old_w>0&&old_h>0?old_h:720));
        int w=mask&16?0:2560,h=mask&32?0:1440;
        bool accepted=ra_ctx_accept_android_vk_extent(&ctx,w,h);
        assert(accepted==(!!(mask&4)&&w>0&&h>0));
        if(accepted){
            assert(vo.dwidth==w&&vo.dheight==h);
            assert(!ra_ctx_accept_android_vk_extent(&ctx,w,h));
        }
        assert(resize_calls==1); // No swapchain resize on acquired frame.
    }
    puts("6400 swapchain recovery cases passed");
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
        start = lines.index("+static inline bool ra_ctx_accept_android_vk_extent(struct ra_ctx *ctx, int w, int h)")
        end = lines.index("+}", start)
        helper += "\n" + "\n".join(line[1:] for line in lines[start:end + 1])
        start = lines.index("+    int old_w = ctx->vo->dwidth, old_h = ctx->vo->dheight;")
        end = lines.index("     return true;", start)
        helper += "\nstatic bool recover(struct ra_ctx *ctx,int w,int h){\n" + "\n".join(line[1:] for line in lines[start:end + 1]) + "\n}\n"
        self.assertIn("+        resize_internal(vo, false);", patch)
        self.assertIn("+    if (update_swapchain && vo->dwidth && vo->dheight) {", patch)
        self.assertEqual(patch.count("+    if (ra_ctx_accept_android_vk_extent("), 2)
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory)
            (path / "test.c").write_text(STUB + helper + MAIN)
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined", "-fno-sanitize-recover=all", str(path / "test.c"), "-o", str(path / "test")], check=True)
            subprocess.run([str(path / "test")], check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
