#!/usr/bin/env python3
"""Exercise actual FEL source ownership with modeled pinned MPV/libplacebo calls."""
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <setjmp.h>
#include <string.h>
typedef int pl_gpu;
typedef struct texture {unsigned key;} *pl_tex;
struct vo {int unused;};
struct dovi {bool nlq_active;};
struct pl_icc_profile {int unused;};
struct pl_frame {
    int num_planes;
    struct pl_frame *enhancement_layer;
    struct {int sys; struct dovi *dovi;} repr;
    struct pl_icc_profile profile;
    void *icc,*lut;unsigned num_overlays;
};
struct pl_source_frame {void *frame_data;double pts;};
struct pl_color_map_params {const int *tone_mapping_function,*gamut_mapping;};
struct pl_render_params {struct pl_color_map_params *color_map_params;void *peak_detect_params,*dither_params,*frame_mixer;};
static const struct pl_color_map_params pl_color_map_default_params={0};
static const struct pl_render_params pl_render_fast_params={0};
static const int pl_tone_map_clip,pl_gamut_map_clip;
#define PL_COLOR_SYSTEM_DOLBYVISION 1
#define PL_RENDER_ERR_SAMPLING 1
#define PL_RENDER_ERR_FBO 2
struct frame_priv {struct vo *vo;void *hwdec,*el_hwdec;pl_tex el_tex[4],*svp_fel_el_uploads;struct pl_frame el_frame;};
struct mp_image {int w,h;double pts;struct frame_priv *priv;};
struct quality {bool terminal_uncertain,device_lost;};
struct svp_fel_vo_cache {int reconstruct;pl_tex sources[4],uploads[4],el_uploads[4];uint64_t ids[4];struct quality quality;};
struct priv {pl_gpu gpu;};
static unsigned created,destroyed,refs,allocs,maps,unmaps,renders,changes;
static unsigned bl_planes,el_planes,format,fail;
static bool hw_bl,hw_el;
static jmp_buf quarantine;
static void svp_fel_vo_quarantine(void){longjmp(quarantine,1);}
static void pl_tex_destroy(pl_gpu gpu,pl_tex *tex){assert(gpu==1);if(*tex){free(*tex);*tex=NULL;destroyed++;}}
static void upload(pl_tex *tex,unsigned key){if(*tex&&(*tex)->key!=key)pl_tex_destroy(1,tex);if(!*tex){*tex=malloc(sizeof(**tex));assert(*tex);(*tex)->key=key;created++;}}
static bool svp_fel_eligible(struct mp_image *source){return source&&fail!=1;}
static void svp_placebo_quality_source_changed(pl_gpu gpu,struct quality *q,pl_tex tex){(void)q;(void)tex;assert(gpu==1);changes++;}
static bool svp_fel_target(pl_gpu gpu,struct quality *q,pl_tex *tex,int w,int h){assert(gpu==1&&w==640&&h==480&&!q->device_lost);if(fail==2)return false;upload(tex,1000);return true;}
static struct mp_image *mp_image_new_ref(struct mp_image *source){if(fail==3)return NULL;struct mp_image *r=malloc(sizeof(*r));assert(r);*r=*source;r->priv=NULL;refs++;return r;}
static void mp_image_unrefp(struct mp_image **p){assert(*p&&refs);if((*p)->priv){assert(allocs);free((*p)->priv);allocs--;}free(*p);*p=NULL;refs--;}
static void *checked_alloc(struct mp_image *owner,size_t n){assert(owner&&refs);if(fail==4)return NULL;void *p=calloc(1,n);assert(p);allocs++;return p;}
#define ta_znew(owner,type) ((type *)checked_alloc(owner,sizeof(type)))
static bool map_frame(pl_gpu gpu,pl_tex *tex,const struct pl_source_frame *src,struct pl_frame *frame){
    assert(gpu==1);maps++;struct mp_image *mpi=src->frame_data;struct frame_priv *fp=mpi->priv;
    assert(fp&&fp->svp_fel_el_uploads&&fp->vo);frame->num_planes=bl_planes;fp->el_frame.num_planes=el_planes;
    fp->hwdec=hw_bl?fp:NULL;fp->el_hwdec=hw_el?fp:NULL;
    for(unsigned i=0;!hw_bl&&i<bl_planes;i++)upload(&tex[i],format*8+i);
    for(unsigned i=0;!hw_el&&i<el_planes;i++)upload(&fp->svp_fel_el_uploads[i],format*8+i+4);
    if(fail==5){mp_image_unrefp(&mpi);return false;}
    static struct dovi d={.nlq_active=true};frame->repr.sys=PL_COLOR_SYSTEM_DOLBYVISION;frame->repr.dovi=&d;
    if(fail!=6)frame->enhancement_layer=&fp->el_frame;
    return true;
}
static void unmap_frame(pl_gpu gpu,struct pl_frame *frame,const struct pl_source_frame *src){assert(gpu==1&&frame);unmaps++;struct mp_image *mpi=src->frame_data;for(unsigned i=0;i<4;i++)assert(!mpi->priv->el_tex[i]);mp_image_unrefp(&mpi);}
static struct pl_frame svp_fel_rgb(pl_tex tex){assert(tex);return (struct pl_frame){0};}
static void pl_renderer_reset_errors(int r,void *unused){assert(r==1&&!unused);}
static bool pl_render_image(int r,const struct pl_frame *image,const struct pl_frame *target,const struct pl_render_params *params){assert(r==1&&image->enhancement_layer&&target&&params->color_map_params->tone_mapping_function==&pl_tone_map_clip&&params->color_map_params->gamut_mapping==&pl_gamut_map_clip);renders++;return fail!=7;}
struct mock_errors {unsigned errors;};
static struct mock_errors pl_renderer_get_errors(int r){assert(r==1);return (struct mock_errors){.errors=fail==8?PL_RENDER_ERR_SAMPLING:fail==9?PL_RENDER_ERR_FBO:0};}
'''
MAIN = r'''
static void check(const struct svp_fel_vo_cache *s,unsigned bl,unsigned el){
    assert(!refs&&!allocs);
    for(unsigned i=0;i<4;i++){assert(!!s->uploads[i]==(i<bl));assert(!!s->el_uploads[i]==(i<el));}
}
int main(void){
    struct priv p={.gpu=1};struct vo vo={0};struct mp_image source={.w=640,.h=480};
    struct svp_fel_vo_cache s={.reconstruct=1};uint64_t id=1;unsigned cases=0;
    for(unsigned mode=0;mode<4;mode++)for(unsigned bl=1;bl<=4;bl++)for(unsigned el=1;el<=4;el++)for(unsigned fmt=1;fmt<=3;fmt++){
        hw_bl=mode&1;hw_el=mode&2;bl_planes=bl;el_planes=el;format=fmt;
        assert(svp_fel_vo_source(&p,&vo,&s,&source,id++,0));check(&s,hw_bl?0:bl,hw_el?0:el);
        unsigned before=created,old_maps=maps;
        for(unsigned n=0;n<16;n++){assert(svp_fel_vo_source(&p,&vo,&s,&source,id++,0));check(&s,hw_bl?0:bl,hw_el?0:el);}
        assert(created==before&&maps==old_maps+16);
        assert(svp_fel_vo_source(&p,&vo,&s,&source,id-1,0));assert(maps==old_maps+16);cases++;
    }
    hw_bl=hw_el=false;bl_planes=el_planes=3;format=4;
    for(unsigned f=1;f<=9;f++){
        fail=0;assert(svp_fel_vo_source(&p,&vo,&s,&source,id++,0));check(&s,3,3);
        fail=f;unsigned prev_maps=maps;
        assert(!svp_fel_vo_source(&p,&vo,&s,&source,id++,0));assert(!s.ids[0]);
        check(&s,f<=4?3:0,f<=4?3:0);
        assert(maps==prev_maps+(f>=5));
        fail=0;assert(svp_fel_vo_source(&p,&vo,&s,&source,id++,0));check(&s,3,3);
    }
    unsigned prev_maps=maps,prev_changes=changes;
    s.quality.device_lost=true;assert(!svp_fel_vo_source(&p,&vo,&s,&source,id-1,0));assert(!svp_fel_vo_source(&p,&vo,&s,&source,id,0));assert(maps==prev_maps&&changes==prev_changes);
    s.quality.device_lost=false;s.quality.terminal_uncertain=true;
    if(!setjmp(quarantine)){svp_fel_vo_source(&p,&vo,&s,&source,id,0);assert(0);}
    assert(maps==prev_maps&&changes==prev_changes);
    svp_fel_vo_trim_uploads(1,&s,0,0);pl_tex_destroy(1,&s.sources[0]);check(&s,0,0);
    assert(created==destroyed&&maps==unmaps+1);
    printf("%u format/plane/hardware transitions, %u maps, %u allocations/releases, 9 injected failures\n",cases,maps,created);
    return 0;
}
'''


def function(src, name):
    i = src.index(name)
    return src[i:src.index('\n}', i)+2]


class FelUploadCacheTest(unittest.TestCase):
    def test_source_cache(self):
        src = (ROOT / 'native/ambientsvp/adapters/svp_mpv_fel_vo.h').read_text()
        code = '\n'.join((function(src, 'static inline void svp_fel_vo_trim_uploads('), function(src, 'static inline bool svp_fel_vo_source(')))
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / 'test.c').write_text(STUB+code+MAIN)
            subprocess.run(['cc','-std=c11','-O2','-Wall','-Wextra','-Werror','-fsanitize=undefined','-fno-sanitize-recover=all',str(p/'test.c'),'-o',str(p/'test')],check=True)
            subprocess.run([str(p/'test')],check=True,timeout=10)


if __name__ == '__main__':
    unittest.main()
