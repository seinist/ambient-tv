#!/usr/bin/env python3
"""Exercise production FEL scheduler ownership with mock MPV/FFmpeg allocation failures."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_mpv_fel_pair.h"

STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdatomic.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
static int remaining=-1, live_buffers, live_images, image_refs, allocations;
static void *alloc(size_t n,size_t size) {
    if(remaining==0)return NULL;
    if(remaining>0)remaining--;
    allocations++;
    return calloc(n,size);
}
#define calloc alloc
#define AV_BUFFER_FLAG_READONLY 1
typedef struct backing {unsigned refs; uint8_t *data; size_t size; void (*destroy)(void *,uint8_t *); void *opaque;} backing;
typedef struct AVBufferRef {backing *b; uint8_t *data; size_t size;} AVBufferRef;
static AVBufferRef *av_buffer_create(uint8_t *data,size_t size,void (*destroy)(void *,uint8_t *),void *opaque,int flags) {
    assert(flags==AV_BUFFER_FLAG_READONLY);
    backing *b=alloc(1,sizeof(*b)); if(!b)return NULL;
    AVBufferRef *r=alloc(1,sizeof(*r));if(!r){free(b);return NULL;}
    *b=(backing){1,data,size,destroy,opaque};*r=(AVBufferRef){b,data,size};live_buffers++;return r;
}
static AVBufferRef *av_buffer_ref(AVBufferRef *src) {
    AVBufferRef *r=alloc(1,sizeof(*r));if(!r)return NULL;
    *r=*src;r->b->refs++;return r;
}
static void av_buffer_unref(AVBufferRef **p) {
    if(!p||!*p)return;
    backing *b=(*p)->b;free(*p);*p=NULL;
    if(!--b->refs){b->destroy(b->opaque,b->data);free(b);live_buffers--;}
}
struct mp_image { double pts,pkt_duration,nominal_fps; AVBufferRef *ambient_svp_pair; };
static struct mp_image *image_new(double pts) {
    struct mp_image *r=alloc(1,sizeof(*r));if(r){r->pts=pts;live_images++;}return r;
}
static struct mp_image *mp_image_new_ref(struct mp_image *src) {
    assert(!src->ambient_svp_pair);struct mp_image *r=image_new(src->pts);if(r)image_refs++;return r;
}
static void mp_image_unrefp(struct mp_image **p) {
    if(!p||!*p)return;
    av_buffer_unref(&(*p)->ambient_svp_pair);free(*p);*p=NULL;live_images--;
}
typedef struct { bool extended; int marker; } AmbientSvpQuality;
static bool ambient_svp_quality_extended(const AmbientSvpQuality *q){return q->extended;}
'''

MAIN = r'''
static void check_batch(struct svp_fel_schedule *s,unsigned expected,bool extended) {
    assert(s->count==expected);
    const struct svp_fel_pair *first=svp_fel_get(s->outputs[0]);
    const struct svp_fel_sources *sources=svp_fel_sources_get(first);
    backing *shared=s->outputs[0]->ambient_svp_pair->b;
    assert(sources && sources->quality.marker==99 && sources->quality.extended==extended);
    assert(shared->size==sizeof(struct svp_fel_batch)+expected*sizeof(struct svp_fel_pair));
    assert((const void *)sources==(const void *)shared->data);
    for(unsigned i=0;i<expected;i++) {
        const struct svp_fel_pair *p=svp_fel_get(s->outputs[i]);
        assert(p==first+i && svp_fel_sources_get(p)==sources);
        assert(s->outputs[i]->ambient_svp_pair->b==shared);
        assert(fabs(p->phase-(double)i/expected)<1e-6);
        assert(fabs(s->outputs[i]->pts-(sources->source[0]->pts+i/192.0))<1e-8);
        assert(s->outputs[i]->pkt_duration==1.0/192 && s->outputs[i]->nominal_fps==192);
    }
    assert(shared->refs==expected);
}
static void normal(bool extended) {
    struct svp_fel_schedule s={0};AmbientSvpQuality q={extended,99};
    assert(svp_fel_push(&s,image_new(0),24,192,&q));
    struct mp_image *b=image_new(1.0/24);
    image_refs=0;
    assert(svp_fel_push(&s,b,24,192,&q));
    if(extended)assert(svp_fel_push(&s,image_new(2.0/24),24,192,&q));
    check_batch(&s,8,extended);assert(image_refs==10 && live_buffers==1);
    struct mp_image *first=svp_fel_take(&s);
    struct mp_image *saved=svp_fel_take(&s),*o;
    mp_image_unrefp(&first);
    while((o=svp_fel_take(&s)))mp_image_unrefp(&o);
    if(extended){
        image_refs=0;
        assert(svp_fel_push(&s,image_new(3.0/24),24,192,&q));
        check_batch(&s,8,true);assert(image_refs==12);
        const struct svp_fel_sources *src=svp_fel_sources_get(svp_fel_get(s.outputs[0]));
        assert(src->source[2]&&src->source[3]);
    }
    svp_fel_reset(&s);
    const struct svp_fel_sources *src=svp_fel_sources_get(svp_fel_get(saved));
    assert(src&&src->source[0]->pts==0&&src->source[1]->pts==1.0/24);
    mp_image_unrefp(&saved);assert(!live_images&&!live_buffers);
}
static void failures(bool extended){
    unsigned failed=0,succeeded=0;
    for(int n=0;n<100;n++){
        struct svp_fel_schedule s={0};AmbientSvpQuality q={extended,99};
        assert(svp_fel_push(&s,image_new(0),24,192,&q));
        if(extended){
            assert(svp_fel_push(&s,image_new(1.0/24),24,192,&q));
            assert(svp_fel_push(&s,image_new(2.0/24),24,192,&q));
            struct mp_image *o;while((o=svp_fel_take(&s)))mp_image_unrefp(&o);
        }
        struct mp_image *img=image_new((extended?3.0:1.0)/24);
        unsigned before=s.count;uint64_t tick=s.tick;
        int images=live_images,buffers=live_buffers;
        struct mp_image *prev=s.previous,*older=s.older,*lookahead=s.lookahead;
        remaining=n;bool ok=svp_fel_push(&s,img,24,192,&q);remaining=-1;
        if(!ok){
            failed++;assert(s.count==before&&s.tick==tick&&s.previous==prev&&s.older==older&&s.lookahead==lookahead);
            assert(live_images==images&&live_buffers==buffers);
            for(unsigned i=0;i<SVP_FEL_PHASES;i++)assert(!s.outputs[i]);
            assert(svp_fel_push(&s,img,24,192,&q));
        }else succeeded++;
        check_batch(&s,8,extended);svp_fel_reset(&s);assert(!live_images&&!live_buffers);
    }
    assert(failed==(extended?22u:20u)&&succeeded==100-failed);
}
static void single_phase(void){
    struct svp_fel_schedule s={0};AmbientSvpQuality q={false,99};
    assert(svp_fel_push(&s,image_new(0),24,25,&q));
    assert(svp_fel_push(&s,image_new(1.0/24),24,25,&q));
    struct mp_image *o;while((o=svp_fel_take(&s)))mp_image_unrefp(&o);
    image_refs=0;
    assert(svp_fel_push(&s,image_new(2.0/24),24,25,&q));
    assert(s.count==1&&image_refs==3);
    const struct svp_fel_pair *p=svp_fel_get(s.outputs[0]);
    backing *shared=s.outputs[0]->ambient_svp_pair->b;
    assert(shared->refs==1 && shared->size==sizeof(struct svp_fel_batch)+sizeof(*p));
    assert((const void *)svp_fel_sources_get(p)==(const void *)shared->data&&live_buffers==1);
    svp_fel_reset(&s);assert(!live_images&&!live_buffers);
}
static void release_orders(void){
    for(unsigned count=2;count<=8;count++)for(unsigned round=0;round<1000;round++){
        struct svp_fel_schedule s={0};AmbientSvpQuality q={false,99};
        assert(svp_fel_push(&s,image_new(0),24,24.0*count,&q));
        struct mp_image *next=image_new(1.0/24);
        allocations=0;
        assert(svp_fel_push(&s,next,24,24.0*count,&q));
        assert(s.count==count && (unsigned)allocations==2*count+4 && live_buffers==1);
        struct mp_image *outputs[SVP_FEL_PHASES];
        for(unsigned i=0;i<count;i++)outputs[i]=svp_fel_take(&s);
        unsigned last=round%count;
        const struct svp_fel_pair *pair=svp_fel_get(outputs[last]);
        AVBufferRef *copy=av_buffer_ref(outputs[last]->ambient_svp_pair);
        assert(copy&&copy->data==(uint8_t *)pair);
        svp_fel_reset(&s);
        for(unsigned i=1;i<=count;i++)mp_image_unrefp(&outputs[(last+i)%count]);
        assert(live_images==2&&live_buffers==1&&copy->b->refs==1);
        const struct svp_fel_pair *p=(const struct svp_fel_pair *)copy->data;
        assert(fabs(p->phase-(double)last/count)<1e-6);
        assert(p->sources->source[0]->pts==0&&p->sources->source[1]->pts==1.0/24);
        av_buffer_unref(&copy);assert(!live_images&&!live_buffers);
    }
}
int main(void){normal(false);normal(true);failures(false);failures(true);single_phase();release_orders();puts("FEL batch: 7000 release orders, 200 allocation schedules, exact phase references passed");return 0;}
'''


ELIGIBILITY_STUB = r'''
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdatomic.h>
#include <stdio.h>
#include <math.h>
#include <assert.h>
#define PL_API_VER 367
#define PL_HAVE_DOVI 1
#define PL_HAVE_VULKAN 1
#define PL_COLOR_SYSTEM_DOLBYVISION 3
#define MP_IMGFIELD_INTERLACED 1
#define MP_NOPTS_VALUE (-1e20)
#define IMGFMT_VULKAN 8
struct dovi {bool nlq_active;};
struct mp_image {struct mp_image *enhancement_layer;void *dovi,*ambient_svp_pair,*film_grain,*icc_profile;struct {bool no_dovi,no_enhancement_layer;struct {int sys,levels;struct dovi *dovi;}repr;struct {int primaries,transfer;}color;int rotate;bool vflip;struct {int x0,y0,x1,y1;}crop;}params;int fields,w,h,imgfmt;double pts;bool ambient_mc_fel,ambient_mc_el;};
'''

ELIGIBILITY_MAIN = r'''
static inline bool svp_fel_compatible(const struct mp_image *a,const struct mp_image *b)
{
    if(!svp_fel_eligible(a)||!svp_fel_eligible(b))return false;
    const struct mp_image *ae=a->enhancement_layer,*be=b->enhancement_layer;
    return a->w==b->w&&a->h==b->h&&a->imgfmt==b->imgfmt&&
        a->params.repr.sys==b->params.repr.sys&&a->params.repr.levels==b->params.repr.levels&&
        a->params.color.primaries==b->params.color.primaries&&a->params.color.transfer==b->params.color.transfer&&
        ae->w==be->w&&ae->h==be->h&&ae->imgfmt==be->imgfmt&&
        ae->params.repr.sys==be->params.repr.sys&&ae->params.repr.levels==be->params.repr.levels&&
        ae->params.color.primaries==be->params.color.primaries&&ae->params.color.transfer==be->params.color.transfer;
}
#define NOINLINE __attribute__((noinline))
static atomic_uint_fast64_t ids1=1,ids2=1;
NOINLINE bool oldcheck(const struct mp_image *a,const struct mp_image *b){if(!svp_fel_eligible(b))return false;if(!atomic_fetch_add_explicit(&ids1,1,memory_order_relaxed))return false;return svp_fel_compatible(a,b);}
NOINLINE bool newcheck(const struct mp_image *a,const struct mp_image *b){if(!svp_fel_eligible(b))return false;if(!atomic_fetch_add_explicit(&ids2,1,memory_order_relaxed))return false;return svp_fel_compatible_admitted(a,b);}
static struct dovi d={true},bad={false};
static void init(struct mp_image *a,struct mp_image *el,bool hw){*el=(struct mp_image){.w=960,.h=540,.pts=.125,.imgfmt=hw?8:9,.ambient_mc_el=hw,.params={.repr={.sys=1,.levels=2},.color={3,4}}};*a=(struct mp_image){.enhancement_layer=el,.dovi=&d,.w=1920,.h=1080,.pts=.125,.imgfmt=hw?8:9,.ambient_mc_fel=hw,.params={.repr={.sys=3,.levels=1,.dovi=&d},.color={3,4}}};}
static void mutate(struct mp_image *a,struct mp_image *e,unsigned m){switch(m){case 0:break;case 1:a->enhancement_layer=NULL;break;case 2:a->dovi=NULL;break;case 3:a->ambient_svp_pair=a;break;case 4:a->film_grain=a;break;case 5:a->icc_profile=a;break;case 6:a->params.no_dovi=true;break;case 7:a->params.no_enhancement_layer=true;break;case 8:a->params.repr.sys=1;break;case 9:a->params.repr.dovi=NULL;break;case 10:a->params.repr.dovi=&bad;break;case 11:a->params.rotate=90;break;case 12:a->params.vflip=true;break;case 13:a->fields=1;break;case 14:a->pts=NAN;break;case 15:a->pts=MP_NOPTS_VALUE;break;case 16:a->w=31;break;case 17:a->h=31;break;case 18:a->w=1921;break;case 19:a->w=3840;break;case 20:a->params.crop.x0=1;break;case 21:a->params.crop.y0=1;break;case 22:a->params.crop.x1=1900;break;case 23:a->params.crop.y1=1000;break;case 24:a->ambient_mc_el=true;break;case 25:a->ambient_mc_fel=!a->ambient_mc_fel;break;case 26:e->ambient_mc_el=!e->ambient_mc_el;break;case 27:e->ambient_mc_fel=true;break;case 28:a->imgfmt=10;break;case 29:e->imgfmt=10;break;case 30:e->dovi=&d;break;case 31:e->pts+=.0001;break;case 32:e->w=0;break;case 33:e->h=0;break;case 34:e->enhancement_layer=a;break;case 35:e->ambient_svp_pair=a;break;case 36:e->film_grain=a;break;case 37:e->fields=1;break;case 38:e->pts=INFINITY;break;case 39:e->pts=MP_NOPTS_VALUE;break;case 40:e->w=959;break;case 41:e->h=539;break;case 42:a->params.repr.levels=2;break;case 43:a->params.color.primaries=2;break;case 44:a->params.color.transfer=2;break;case 45:e->params.repr.sys=2;break;case 46:e->params.repr.levels=3;break;case 47:e->params.color.primaries=4;break;case 48:e->params.color.transfer=5;break;case 49:e->w=a->w;e->h=a->h;break;case 50:a->pts=e->pts=.5;break;case 51:a->params.crop.x1=a->w;a->params.crop.y1=a->h;break;case 52:e->pts+=.0000001;break;default:abort();}}
int main(void){unsigned count=0;for(int ah=0;ah<2;ah++)for(int bh=0;bh<2;bh++)for(unsigned i=0;i<53;i++)for(unsigned j=0;j<53;j++){struct mp_image a,ae,b,be;init(&a,&ae,ah);init(&b,&be,bh);mutate(&a,&ae,i);mutate(&b,&be,j);assert(oldcheck(&a,&b)==newcheck(&a,&b));count++;}printf("%u exact parity cases\n",count);return 0;}
'''


class FelSourceLeaseTest(unittest.TestCase):
    def test_schedule(self):
        source = SOURCE.read_text()
        # Compile exact ownership/scheduler code; eligibility and color compatibility
        # are intentionally mocked, not tested by this ownership fixture.
        a = source[source.index("#define SVP_FEL_PHASES"):source.index("static inline bool svp_fel_eligible(")]
        b = source[source.index("struct svp_fel_schedule {"):source.index("/* Never interpolate across")]
        c = source[source.index("static inline bool svp_fel_push("):source.rindex("#endif")]
        code = STUB + a + b + "\nstatic bool svp_fel_eligible(const struct mp_image *a){return a!=NULL;}\nstatic bool svp_fel_compatible_admitted(const struct mp_image *a,const struct mp_image *b){return a&&b;}\n" + c + MAIN
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(code)
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined", str(p / "test.c"), "-lm", "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=10)

    def test_eligibility(self):
        source = SOURCE.read_text()
        eligible = source[source.index("static inline bool svp_fel_eligible("):source.index("struct svp_fel_schedule {")]
        compatible = source[source.index("static inline bool svp_fel_compatible_admitted("):source.index("static inline bool svp_fel_push(")]
        code = ELIGIBILITY_STUB + eligible + compatible + ELIGIBILITY_MAIN
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(code)
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined", "-fno-sanitize-recover=all", str(p / "test.c"), "-lm", "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
