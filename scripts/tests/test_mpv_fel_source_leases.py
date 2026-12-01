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


class FelSourceLeaseTest(unittest.TestCase):
    def test_schedule(self):
        source = SOURCE.read_text()
        # Compile exact ownership/scheduler code; eligibility and color compatibility
        # are intentionally mocked, not tested by this ownership fixture.
        a = source[source.index("#define SVP_FEL_PHASES"):source.index("static inline bool svp_fel_eligible(")]
        b = source[source.index("struct svp_fel_schedule {"):source.index("/* Never interpolate across")]
        c = source[source.index("static inline bool svp_fel_push("):source.rindex("#endif")]
        code = STUB + a + b + "\nstatic bool svp_fel_eligible(const struct mp_image *a){return a!=NULL;}\nstatic bool svp_fel_compatible(const struct mp_image *a,const struct mp_image *b){return a&&b;}\n" + c + MAIN
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(code)
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined", str(p / "test.c"), "-lm", "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
