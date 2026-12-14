"""Compile the pinned libplacebo FBO functions before/after the actual stager.

PINNED and the pl_find_fmt body in STUB are excerpts from libplacebo
commit e2972fdd09adacd383656738d7d280f0cd84a761, LGPL-2.1-or-later.
The GPU, allocation and device-format inputs are host fixtures, not a driver.
"""
import pathlib
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from prepare_mpv_placebo_fbo import transform, prepare, REPLACEMENTS, LEGACY_REPLACEMENTS

STUB = r'''
#define _POSIX_C_SOURCE 200809L
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <time.h>
#define PL_ARRAY_SIZE(x) ((int)(sizeof(x)/sizeof((x)[0])))
#define PL_DEF(x,y) ((x)?(x):(y))
#define PL_TRACE(...) ((void)0)
#define PL_WARN(...) ((void)0)
#define pl_assert assert
#define pl_grow(...) ((void)0)
#define CAPACITY 64
#define PL_ARRAY_APPEND(rr,p,x) do { (void)(rr);assert((p).num<CAPACITY);(p).elem[(p).num++]=(x); }while(0)
enum pl_fmt_type {PL_FMT_FLOAT=1,PL_FMT_UNORM,PL_FMT_SNORM};
enum pl_fmt_caps {PL_FMT_CAP_LINEAR=1,PL_FMT_CAP_SAMPLEABLE=2,PL_FMT_CAP_RENDERABLE=4,PL_FMT_CAP_BLITTABLE=8,PL_FMT_CAP_STORABLE=16};
enum pl_render_error {PL_RENDER_ERR_FBO=1,PL_RENDER_ERR_OTHER=2};
typedef struct format {enum pl_fmt_type type;int num_components;enum pl_fmt_caps caps;bool opaque;int texel_size,component_depth[4],host_bits[4];} *pl_fmt;
struct gpu {int num_formats;pl_fmt formats[256];};typedef struct gpu *pl_gpu;
struct pl_tex_params {int w,h;pl_fmt format;bool sampleable,renderable,blit_src,storable;int debug_tag;};
struct texture {struct pl_tex_params params;};typedef struct texture *pl_tex;typedef int pl_debug_tag;
struct pool {int num;pl_tex elem[CAPACITY];};
struct pl_renderer_t {pl_gpu gpu;enum pl_render_error errors;pl_fmt ambient_fbofmt[2][5];struct pool fbos[3];};typedef struct pl_renderer_t *pl_renderer;
struct pl_render_params {bool disable_fbos,force_low_bit_depth_fbos;};
struct pass_state {const struct pl_render_params *params;pl_renderer rr;pl_fmt fbofmt[5];bool *fbos_used;int ambient_fbo_first_unused;struct {int stage;} info;void *tmp;};
static unsigned query_calls, recreate_calls, fail_next;
static bool pl_fmt_is_ordered(pl_fmt fmt){(void)fmt;return true;}
static __attribute__((noinline)) pl_fmt pl_find_fmt(pl_gpu gpu, enum pl_fmt_type type, int num_components,
                    int min_depth, int host_bits, enum pl_fmt_caps caps)
{
    query_calls++;
    for (int n = 0; n < gpu->num_formats; n++) {
        pl_fmt fmt = gpu->formats[n];
        if (fmt->type != type || fmt->num_components != num_components)
            continue;
        if ((fmt->caps & caps) != caps)
            continue;

        // When specifying some particular host representation, ensure the
        // format is non-opaque, ordered and unpadded
        if (host_bits && fmt->opaque)
            continue;
        if (host_bits && fmt->texel_size * 8 != host_bits * num_components)
            continue;
        if (host_bits && !pl_fmt_is_ordered(fmt))
            continue;

        for (int i = 0; i < fmt->num_components; i++) {
            if (fmt->component_depth[i] < min_depth)
                goto next_fmt;
            if (host_bits && fmt->host_bits[i] != host_bits)
                goto next_fmt;
        }

        return fmt;

next_fmt: ; // equivalent to `continue`
    }

    // ran out of formats
    PL_TRACE(gpu, "No matching format found");
    return NULL;
}
static __attribute__((noinline)) bool pl_tex_recreate(pl_gpu gpu, pl_tex *t,const struct pl_tex_params *params){
    (void)gpu;recreate_calls++;
    if(fail_next){fail_next=0;return false;}
    if(!*t){*t=calloc(1,sizeof(**t));assert(*t);}
    (*t)->params=*params;return true;
}
'''
PINNED = r'''
struct pl_renderer_t {
    enum pl_render_error errors;
};
struct pass_state {
    bool *fbos_used;
};
static void find_fbo_format(struct pass_state *pass)
{
    const struct pl_render_params *params = pass->params;
    pl_renderer rr = pass->rr;
    if (params->disable_fbos || (rr->errors & PL_RENDER_ERR_FBO) || pass->fbofmt[4])
        return;

    struct {
        enum pl_fmt_type type;
        int depth;
        enum pl_fmt_caps caps;
    } configs[] = {
        // Prefer floating point formats first
        {PL_FMT_FLOAT, 16, PL_FMT_CAP_LINEAR},
        {PL_FMT_FLOAT, 16, PL_FMT_CAP_SAMPLEABLE},

        // Otherwise, fall back to unorm/snorm, preferring linearly sampleable
        {PL_FMT_UNORM, 16, PL_FMT_CAP_LINEAR},
        {PL_FMT_SNORM, 16, PL_FMT_CAP_LINEAR},
        {PL_FMT_UNORM, 16, PL_FMT_CAP_SAMPLEABLE},
        {PL_FMT_SNORM, 16, PL_FMT_CAP_SAMPLEABLE},

        // As a final fallback, allow 8-bit FBO formats (for UNORM only)
        {PL_FMT_UNORM, 8, PL_FMT_CAP_LINEAR},
        {PL_FMT_UNORM, 8, PL_FMT_CAP_SAMPLEABLE},
    };

    pl_fmt fmt = NULL;
    for (int i = 0; i < PL_ARRAY_SIZE(configs); i++) {
        if (params->force_low_bit_depth_fbos && configs[i].depth > 8)
            continue;

        fmt = pl_find_fmt(rr->gpu, configs[i].type, 4, configs[i].depth, 0,
                          PL_FMT_CAP_RENDERABLE | configs[i].caps);
        if (!fmt)
            continue;

        pass->fbofmt[4] = fmt;

        // Probe the right variant for each number of channels, falling
        // back to the next biggest format
        for (int c = 3; c >= 1; c--) {
            pass->fbofmt[c] = pl_find_fmt(rr->gpu, configs[i].type, c,
                                        configs[i].depth, 0, fmt->caps);
            pass->fbofmt[c] = PL_DEF(pass->fbofmt[c], pass->fbofmt[c+1]);
        }
        return;
    }

    PL_WARN(rr, "Found no renderable FBO format! Most features disabled");
    rr->errors |= PL_RENDER_ERR_FBO;
}

static pl_tex get_fbo(struct pass_state *pass, int w, int h, pl_fmt fmt,
                      int comps, pl_debug_tag debug_tag)
{
    pl_renderer rr = pass->rr;
    const int n = pass->info.stage;
    comps = PL_DEF(comps, 4);
    fmt = PL_DEF(fmt, pass->fbofmt[comps]);
    if (!fmt)
        return NULL;

    pl_assert(w && h);
    struct pl_tex_params params = {
        .w          = w,
        .h          = h,
        .format     = fmt,
        .sampleable = true,
        .renderable = true,
        .blit_src   = fmt->caps & PL_FMT_CAP_BLITTABLE,
        .storable   = fmt->caps & PL_FMT_CAP_STORABLE,
        .debug_tag  = debug_tag,
    };

    int best_idx = -1;
    int best_diff = 0;

    // Find the best-fitting texture out of rr->fbos
    for (int i = 0; i < rr->fbos[n].num; i++) {
        if (pass->fbos_used[i])
            continue;

        // Orthogonal distance, with penalty for format mismatches
        int diff = abs(rr->fbos[n].elem[i]->params.w - w) +
                   abs(rr->fbos[n].elem[i]->params.h - h) +
                   ((rr->fbos[n].elem[i]->params.format != fmt) ? 1000 : 0);

        if (best_idx < 0 || diff < best_diff) {
            best_idx = i;
            best_diff = diff;
        }
    }

    // No texture found at all, add a new one
    if (best_idx < 0) {
        best_idx = rr->fbos[n].num;
        PL_ARRAY_APPEND(rr, rr->fbos[n], NULL);
        pl_grow(pass->tmp, &pass->fbos_used, rr->fbos[n].num * sizeof(bool));
        pass->fbos_used[best_idx] = false;
    }

    if (!pl_tex_recreate(rr->gpu, &rr->fbos[n].elem[best_idx], &params))
        return NULL;

    pass->fbos_used[best_idx] = true;
    return rr->fbos[n].elem[best_idx];
}
static void begin(struct pass_state *pass, size_t size) {
    memset(pass->fbos_used, 0, size);
}
'''
CASES = r'''
static uint32_t rng=0x9e3779b9u;
static unsigned rand_n(unsigned n){rng^=rng<<13;rng^=rng>>17;rng^=rng<<5;return rng%n;}
static struct format formats[128];
static struct gpu gpu;
static void build_gpu(unsigned mask){
    gpu.num_formats=0;
    for(unsigned i=0;i<128;i++){
        struct format *f=&formats[i];
        *f=(struct format){.type=1+i%3,.num_components=1+i/3%4,
            .caps=PL_FMT_CAP_SAMPLEABLE | ((i/12%2)?PL_FMT_CAP_LINEAR:0) | ((i/24%2)?PL_FMT_CAP_RENDERABLE:0) | ((i/48%2)?PL_FMT_CAP_STORABLE:0),
            .component_depth={i<64?8:16,i<64?8:16,i<64?8:16,i<64?8:16}};
        if(mask&(1u<<(i%12)))gpu.formats[gpu.num_formats++]=f;
    }
}
static void clear(struct pl_renderer_t *rr){for(int s=0;s<3;s++)for(int i=0;i<rr->fbos[s].num;i++)free(rr->fbos[s].elem[i]);}
static void check_formats(void){
    unsigned cases=0;
    for(unsigned mask=0;mask<4096;mask+=3){
        build_gpu(mask);struct pl_renderer_t a={.gpu=&gpu},b={.gpu=&gpu};
        bool used[CAPACITY]={0};struct pl_render_params opts={0};
        for(unsigned n=0;n<16;n++){
            opts.force_low_bit_depth_fbos=(n&1)!=0;opts.disable_fbos=(n&4)!=0;
            // Error reset and pre-populated inter-pass table must keep priority.
            if(n&2)a.errors=b.errors=0;
            struct pass_state p={.rr=&a,.params=&opts,.fbos_used=used},q={.rr=&b,.params=&opts,.fbos_used=used};
            if(n&8)p.fbofmt[4]=q.fbofmt[4]=&formats[127];
            old_find_fbo_format(&p);new_find_fbo_format(&q);
            assert(!memcmp(p.fbofmt,q.fbofmt,sizeof(p.fbofmt))&&a.errors==b.errors);cases++;
        }
    }
    printf("%u format/cache/error cases\n",cases);
}
static int selected(struct pl_renderer_t *rr,int stage,pl_tex t){if(!t)return -1;for(int i=0;i<rr->fbos[stage].num;i++)if(rr->fbos[stage].elem[i]==t)return i;abort();}
static void check_pool(void){
    unsigned cases=0;
    for(unsigned run=0;run<10000;run++){
        struct pl_renderer_t a={.gpu=&gpu},b={.gpu=&gpu};bool ua[CAPACITY]={0},ub[CAPACITY]={0};
        struct pl_render_params opts={0};struct pass_state p={.rr=&a,.params=&opts,.fbos_used=ua},q={.rr=&b,.params=&opts,.fbos_used=ub};
        for(int s=0;s<3;s++){
            int n=rand_n(32);a.fbos[s].num=b.fbos[s].num=n;
            for(int i=0;i<n;i++){
                a.fbos[s].elem[i]=calloc(1,sizeof(struct texture));b.fbos[s].elem[i]=calloc(1,sizeof(struct texture));
                assert(a.fbos[s].elem[i]&&b.fbos[s].elem[i]);
                a.fbos[s].elem[i]->params=(struct pl_tex_params){.w=1+rand_n(5)*320,.h=1+rand_n(5)*180,.format=&formats[rand_n(4)]};
                *b.fbos[s].elem[i]=*a.fbos[s].elem[i];
            }
        }
        for(int frame=0;frame<4;frame++){
            int stage=rand_n(3);p.info.stage=q.info.stage=stage;
            old_begin(&p,sizeof(ua));new_begin(&q,sizeof(ub));
            for(unsigned k=0;k<32;k++){
                int w=1+rand_n(5)*320,h=1+rand_n(5)*180;pl_fmt f=&formats[rand_n(4)];
                bool fail=(rand_n(20)==0 && a.fbos[stage].num>0); // fail only on an existing slot
                if(fail){bool available=false;for(int i=0;i<a.fbos[stage].num;i++)if(!ua[i])available=true;fail=available;}
                if(k>=CAPACITY || a.fbos[stage].num==CAPACITY){bool available=false;for(int i=0;i<a.fbos[stage].num;i++)if(!ua[i])available=true;if(!available)break;}
                fail_next=fail;pl_tex t=old_get_fbo(&p,w,h,f,4,0);
                fail_next=fail;pl_tex u=new_get_fbo(&q,w,h,f,4,0);
                assert(selected(&a,stage,t)==selected(&b,stage,u));
                assert(!memcmp(ua,ub,sizeof(ua))&&a.fbos[stage].num==b.fbos[stage].num);
                int first=0;while(first<b.fbos[stage].num&&ub[first])first++;
                assert(q.ambient_fbo_first_unused==first);
                if(t)assert(u&&t->params.w==u->params.w&&t->params.h==u->params.h&&t->params.format==u->params.format);
                cases++;
            }
        }
        clear(&a);clear(&b);
    }
    printf("%u pool selection/resize/reset/allocation-failure cases\n",cases);
}
static void check_edges(void){
    build_gpu(4095);
    struct pl_renderer_t a={.gpu=&gpu},b={.gpu=&gpu};
    struct pl_render_params opts={0};bool ua[CAPACITY]={0},ub[CAPACITY]={0};
    struct pass_state p={.rr=&a,.params=&opts,.fbos_used=ua},q={.rr=&b,.params=&opts,.fbos_used=ub};
    assert(!old_get_fbo(&p,640,360,NULL,0,0)&&!new_get_fbo(&q,640,360,NULL,0,0));
    old_find_fbo_format(&p);new_find_fbo_format(&q);
    unsigned queries=query_calls;
    memset(q.fbofmt,0,sizeof(q.fbofmt));new_find_fbo_format(&q);
    assert(query_calls==queries&&q.fbofmt[4]==p.fbofmt[4]);
    opts.force_low_bit_depth_fbos=true;
    memset(p.fbofmt,0,sizeof(p.fbofmt));memset(q.fbofmt,0,sizeof(q.fbofmt));
    old_find_fbo_format(&p);new_find_fbo_format(&q);
    assert(!memcmp(p.fbofmt,q.fbofmt,sizeof(p.fbofmt)));
    queries=query_calls;memset(q.fbofmt,0,sizeof(q.fbofmt));new_find_fbo_format(&q);assert(query_calls==queries);
    opts.disable_fbos=true;memset(q.fbofmt,0,sizeof(q.fbofmt));new_find_fbo_format(&q);assert(!q.fbofmt[4]&&query_calls==queries);
    opts.disable_fbos=false;b.errors=PL_RENDER_ERR_FBO;new_find_fbo_format(&q);assert(!q.fbofmt[4]);
    b.errors=0;new_find_fbo_format(&q);assert(q.fbofmt[4]==p.fbofmt[4]&&query_calls==queries);
    for(int i=1;i<=4;i++){
        pl_tex t=old_get_fbo(&p,640,360,NULL,i,0),u=new_get_fbo(&q,640,360,NULL,i,0);
        assert(t&&u&&t->params.format==u->params.format&&selected(&a,0,t)==selected(&b,0,u));
    }
    fail_next=1;assert(!old_get_fbo(&p,640,360,NULL,0,0));
    fail_next=1;assert(!new_get_fbo(&q,640,360,NULL,0,0));
    assert(a.fbos[0].num==5&&b.fbos[0].num==5&&q.ambient_fbo_first_unused==4&&!ub[4]);
    // The pinned implementation dereferences the empty entry on retry.
    // The optimized pool must remain bounded and recover without changing
    // the selection of valid textures.
    fail_next=1;assert(!new_get_fbo(&q,640,360,NULL,0,0));
    assert(b.fbos[0].num==5&&q.ambient_fbo_first_unused==4&&!ub[4]);
    assert(new_get_fbo(&q,640,360,NULL,0,0)==b.fbos[0].elem[4]);
    assert(b.fbos[0].num==5&&q.ambient_fbo_first_unused==5&&ub[4]);
    new_begin(&q,sizeof(ub));
    free(b.fbos[0].elem[0]);b.fbos[0].elem[0]=NULL;
    assert(new_get_fbo(&q,640,360,NULL,0,0)==b.fbos[0].elem[3]);
    assert(q.ambient_fbo_first_unused==0);
    for(int i=0;i<4;i++)assert(new_get_fbo(&q,640,360,NULL,0,0));
    assert(b.fbos[0].num==5&&q.ambient_fbo_first_unused==5&&ub[0]);
    clear(&a);clear(&b);
    puts("format owner/cache and failed append edges passed");
}
int main(void){check_formats();check_pool();check_edges();return 0;}
'''


def functions(source, prefix):
    return source[source.index('static void find_fbo_format'):].replace(
        'find_fbo_format(', prefix + '_find_fbo_format(').replace(
        'get_fbo(', prefix + '_get_fbo(').replace('void begin(', 'void ' + prefix + '_begin(')


class MpvPlaceboFboTest(unittest.TestCase):
    def test_native_selection_and_cache(self):
        candidate = transform(PINNED)
        with tempfile.TemporaryDirectory() as td:
            path = pathlib.Path(td) / 'test.c'
            path.write_text(STUB + functions(PINNED, 'old') + functions(candidate, 'new') + CASES)
            binary = path.with_suffix('')
            subprocess.run(['cc', '-std=c11', '-O2', '-Wall', '-Wextra', '-Werror',
                            '-fsanitize=undefined', '-fno-sanitize-recover=all',
                            str(path), '-o', str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=15)

    def test_staging_is_idempotent_and_rejects_drift(self):
        with tempfile.TemporaryDirectory() as td:
            source = pathlib.Path(td)
            path = source / 'src/renderer.c'
            path.parent.mkdir()
            path.write_text(PINNED)
            prepare(source)
            self.assertEqual(path.read_text(), transform(PINNED))
            before = path.stat().st_mtime_ns
            prepare(source)
            self.assertEqual(path.stat().st_mtime_ns, before)
            legacy = PINNED
            for old, new in LEGACY_REPLACEMENTS:
                legacy = legacy.replace(old, new)
            path.write_text(legacy)
            prepare(source)
            self.assertEqual(path.read_text(), transform(PINNED))
            for old, new in REPLACEMENTS:
                for broken in (PINNED.replace(old, ''), PINNED + old,
                               transform(PINNED).replace(new, old)):
                    path.write_text(broken)
                    with self.assertRaises(ValueError):
                        prepare(source)
                    self.assertEqual(path.read_text(), broken)


if __name__ == '__main__':
    unittest.main()
