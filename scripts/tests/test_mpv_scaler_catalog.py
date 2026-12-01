"""Check the exact generated MPV scaler mapping, without requiring an NDK."""
import pathlib
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from prepare_mpv_scaler_catalog import OLD, NEW, MARKER, prepare

# Minimal C model of pinned map_scaler's filter lookup and common overrides.
# The branch under test is the actual stager output, not a second implementation.
STUB = r'''
#include <assert.h>
#include <math.h>
#include <stdbool.h>
#include <stddef.h>
#include <string.h>
struct filter {int id;};
static const struct filter jinc={1}, other={2};
struct pl_filter_config {const char *name,*description;const struct filter *kernel,*window;float radius,blur,antiring,clamp;bool polar;};
static const struct pl_filter_config pl_filter_ewa_lanczos={"ewa_lanczos","Jinc",&jinc,&jinc,3.2383154841662362f,1,0,0,true};
static const struct pl_filter_config pl_filter_bilinear={"bilinear","Bilinear",&other,0,1,1,0,0,false};
static const struct pl_filter_config known={"known","Known",&other,0,2,1,0,0,false};
static const struct pl_filter_config future={"ewa_lanczossoft","Future",&jinc,&jinc,3.2383154841662362f,1.0164667662867047f,.1f,0,true};
struct pl_filter_preset {const char *name;const struct pl_filter_config *filter;};
struct pl_filter_function_preset {const struct filter *function;};
struct scaler_params {struct pl_filter_config config;};
static bool future_available;
static const struct pl_filter_preset *pl_find_filter_preset(const char *n){
    static const struct pl_filter_preset base={"ewa_lanczos",&pl_filter_ewa_lanczos},k={"known",&known},f={"ewa_lanczossoft",&future};
    return !strcmp(n,base.name)?&base:!strcmp(n,k.name)?&k:future_available&&!strcmp(n,f.name)?&f:NULL;
}
static const struct pl_filter_function_preset *pl_find_filter_function_preset(const char *n){
    static const struct pl_filter_function_preset p={&other};return !strcmp(n,"raw")?&p:NULL;
}
static const struct pl_filter_config *map(struct scaler_params *par,const char *kernel_name,float blur,float ar,float clamp){
    const struct pl_filter_preset *preset;
    const struct pl_filter_function_preset *fpreset;
'''
SUFFIX = r'''
        par->config=(struct pl_filter_config){.kernel=fpreset->function};
    } else return &pl_filter_bilinear;
    par->config.clamp=clamp;
    if(ar>0)par->config.antiring=ar;
    if(blur>0)par->config.blur=blur;
    return &par->config;
}
int main(void){
    struct scaler_params owners[3]={0};
    for(int u=0;u<3;u++)for(int b=0;b<2;b++)for(int a=0;a<2;a++){
        float blur=b?1.25f:0,ar=a?.6f:0;
        const struct pl_filter_config *s=map(&owners[u],"ewa_lanczossoft",blur,ar,.25f);
        assert(s==&owners[u].config&&!strcmp(s->name,"ewa_lanczossoft"));
        assert(s->polar&&s->kernel==&jinc&&s->window==&jinc&&s->radius==pl_filter_ewa_lanczos.radius);
        assert(s->blur==(b?blur:1.0164667662867047f)&&s->antiring==ar&&s->clamp==.25f);
        s=map(&owners[u],"ewa_lanczos",blur,ar,0);assert(!strcmp(s->name,"ewa_lanczos")&&s->blur==(b?blur:1.f));
        s=map(&owners[u],"known",0,0,0);assert(!strcmp(s->name,"known")&&!s->polar);
        s=map(&owners[u],"raw",0,0,0);assert(s->kernel==&other&&!s->polar);
        assert(map(&owners[u],"unknown",0,0,0)==&pl_filter_bilinear);
    }
    future_available=true;
    const struct pl_filter_config *s=map(&owners[0],"ewa_lanczossoft",0,0,0);
    assert(!strcmp(s->description,"Future")&&s->antiring==.1f);
    assert(pl_filter_ewa_lanczos.blur==1.f&&pl_filter_ewa_lanczos.antiring==0.f);
    return 0;
}
'''


class MpvScalerCatalogTest(unittest.TestCase):
    def test_exact_mapping_and_idempotence(self):
        with tempfile.TemporaryDirectory() as td:
            source = pathlib.Path(td)
            path = source / 'video/out/vo_gpu_next.c'
            path.parent.mkdir(parents=True)
            original = STUB + OLD + SUFFIX
            path.write_text(original)
            prepare(source)
            staged = path.read_text()
            self.assertEqual(staged, original.replace(OLD, NEW))
            before = path.stat().st_mtime_ns
            prepare(source)
            self.assertEqual(path.stat().st_mtime_ns, before)
            self.assertEqual(path.read_text(), staged)
            binary = source / 'test'
            subprocess.run(['cc', '-std=c11', '-O2', '-Wall', '-Wextra', '-Werror',
                            '-fsanitize=undefined', '-x', 'c', str(path), '-o', str(binary)], check=True)
            subprocess.run([str(binary)], check=True)

    def test_rejects_drift(self):
        with tempfile.TemporaryDirectory() as td:
            source = pathlib.Path(td)
            path = source / 'video/out/vo_gpu_next.c'
            path.parent.mkdir(parents=True)
            for broken in ('', OLD + OLD, MARKER, NEW + NEW, NEW + OLD,
                           NEW.replace('1.0164667662867047', '1.0')):
                with self.subTest(broken=broken):
                    path.write_text(broken)
                    with self.assertRaises(ValueError):
                        prepare(source)
                    self.assertEqual(path.read_text(), broken)


if __name__ == '__main__':
    unittest.main()
