/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Production woven-surface qualification. Entries require independent
 * TFF/BFF pixel-reference evidence and a matching firmware/codec identity.
 * An empty table is intentional until actual device evidence exists.
 */
#ifndef AMBIENT_MC_WOVEN_CONTRACT_H
#define AMBIENT_MC_WOVEN_CONTRACT_H
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <string.h>
struct ambient_woven_device {
    const char *fingerprint, *decoder, *codec;
    unsigned width,height;
    unsigned output_height; // full woven output geometry, 0 means input height
    unsigned field_output_pts; // 0: frame-only, 1: first field PTS, 2: second, 3: independent half-height surfaces
};
static const struct ambient_woven_device ambient_woven_devices[]={
    // No production hardware has passed the exact-field acceptance matrix.
    {NULL,NULL,NULL,0,0,0,0}
};
static inline const struct ambient_woven_device *ambient_woven_lookup(const char *fingerprint,const char *decoder,
    const char *codec,unsigned width,unsigned height)
{
    if(!fingerprint || !*fingerprint || !decoder || !*decoder || !codec || !*codec)return NULL;
    for(const struct ambient_woven_device *p=ambient_woven_devices;p->fingerprint;p++)
        if(p->decoder && p->codec && !strcmp(p->fingerprint,fingerprint) && !strcmp(p->decoder,decoder) &&
            !strcmp(p->codec,codec) && p->width==width && p->height==height && p->field_output_pts<=3)return p;
    return NULL;
}
static inline bool ambient_woven_match(const char *fingerprint,const char *decoder,
    const char *codec,unsigned width,unsigned height)
{
    return ambient_woven_lookup(fingerprint,decoder,codec,width,height)!=NULL;
}
static inline bool ambient_woven_firmware(const char *fingerprint)
{
    if(!fingerprint || !*fingerprint)return false;
    for(const struct ambient_woven_device *p=ambient_woven_devices;p->fingerprint;p++)
        if(!strcmp(p->fingerprint,fingerprint))return true;
    return false;
}
#ifdef __ANDROID__
#include <sys/system_properties.h>
#include <dlfcn.h>
static inline void ambient_woven_read_property(void *cookie,const char *name,
    const char *value,uint32_t serial)
{
    (void)name;(void)serial;
    char *out=cookie;
    size_t n=strlen(value);
    if(n && n<256)memcpy(out,value,n+1);
}
static inline bool ambient_woven_fingerprint(char out[256])
{
    out[0]=0;
    const prop_info *p=__system_property_find("ro.build.fingerprint");
    // Ordinary MPV is built for API 23; avoid linking a newer NDK symbol.
    typedef void (*read_fn)(const prop_info *,
        void (*)(void *,const char *,const char *,uint32_t),void *);
    read_fn read=(read_fn)dlsym(RTLD_DEFAULT,"__system_property_read_callback");
    if(!p || !read)return false;
    read(p,ambient_woven_read_property,out);
    return out[0]!=0;
}
#else
static inline bool ambient_woven_fingerprint(char out[256]){out[0]=0;return false;}
#endif

enum ambient_woven_kind { AMBIENT_WOVEN_MPEG2, AMBIENT_WOVEN_AVC, AMBIENT_WOVEN_HEVC };
struct ambient_woven_field {
    enum ambient_woven_kind codec;
    bool field,top,reference,idr,reset,config;
    unsigned frame_num,pps,timing;
    int64_t poc,pts;
};
/* A single coded picture or field, one picture coding extension and slices. */
static inline bool ambient_woven_mpeg2_info(const uint8_t *data,size_t size,struct ambient_woven_field *info)
{
    unsigned pictures=0,coding=0,slices=0,structure=0,frame_num=0;
    bool parity=false,config=false;
    if(!data || !info || size<9 || size>64u*1024u*1024u)return false;
    for(size_t i=0;i+3<size;i++){
        if(data[i] || data[i+1] || data[i+2]!=1)continue;
        unsigned code=data[i+3];
        if(code==0){
            if(++pictures!=1 || size-i<6)return false;
            frame_num=((unsigned)data[i+4]<<2)|(data[i+5]>>6);
        }else if(code==0xb3){if(pictures)return false;config=true;}
        else if(code==0xb5){
            if(i+4>=size)return false;
            const uint8_t *ext=data+i+4;
            if((ext[0]>>4)==1 && (size-i<6 || (ext[1]&8) || (ext[1]&6)!=2))return false;
            if((ext[0]>>4)==8){
                if(pictures!=1 || slices || ++coding!=1 || size-i<9 ||
                    !(ext[2]&3) || (ext[3]&3) || (ext[4]&0x80))
                    return false;
                structure=ext[2]&3;
                if(structure!=3 && (ext[3]&0x80))return false;
                parity=structure==3?(ext[3]&0x80)!=0:structure==1;
            }
        }else if(code>=1 && code<=0xaf){
            if(pictures!=1 || coding!=1)return false;
            slices++;
        }
        i+=3;
    }
    if(pictures!=1 || coding!=1 || !slices)return false;
    *info=(struct ambient_woven_field){.codec=AMBIENT_WOVEN_MPEG2,.field=structure!=3,
        .top=parity,.frame_num=frame_num,.config=config};
    return true;
}
static inline bool ambient_woven_mpeg2_picture(const uint8_t *data,size_t size,bool *top_first)
{
    struct ambient_woven_field info={0};
    if(!top_first || !ambient_woven_mpeg2_info(data,size,&info) || info.field)return false;
    *top_first=info.top;return true;
}
/* Post-BSF Annex B: exactly one first slice and one or more continuations.
 * The CBS validator must additionally verify the identity of every slice.
 * Reject extension layers and trailing parameter/timing NALs here. */
#define AMBIENT_WOVEN_PARSER_FLAG 0x100000
static inline bool ambient_woven_annexb_picture(const uint8_t *data,size_t size,bool hevc)
{
    if(!data || size<5 || size>64u*1024u*1024u)return false;
    size_t i=0;
    while(i<size && !data[i])i++;
    if(i<2 || i>=size || data[i]!=1)return false;
    unsigned pictures=0,slices=0;
    while(i<size){
        size_t start=i+1,end=start;
        while(end+2<size && (data[end] || data[end+1] || data[end+2]!=1))end++;
        bool next=end+2<size;
        if(!next)end=size;
        while(end>start && !data[end-1])end--;
        if(end-start<(hevc?3u:2u) || (data[start]&0x80))return false;
        unsigned type=hevc?(data[start]>>1)&63:data[start]&31;
        if(hevc && ((data[start]&1)||(data[start+1]&0xf8)||!(data[start+1]&7)))return false;
        if(hevc?type<=31:(type==1||type==5)){
            bool first=(data[start+(hevc?2:1)]&0x80)!=0;
            if(first){if(++pictures!=1)return false;}
            else if(pictures!=1)return false;
            if(++slices>4096)return false;
            if(hevc && !(type<=9 || (type>=16 && type<=21)))return false;
        }else if(hevc?(type<32||type>39||type==36||type==37):
                       !(type==6||type==7||type==8||type==9||type==12)){
            return false;
        }else if(pictures && (hevc?type!=38:type!=12)){
            return false;
        }
        if(!next)break;
        i=end;
        // The end may have been trimmed across the next start-code zeros.
        while(i<size && !data[i])i++;
        if(i>=size || data[i]!=1)return false;
    }
    return pictures==1;
}
#define AMBIENT_WOVEN_QUEUE 64
struct ambient_woven_picture {int64_t pts,other_pts;bool used,top_first;unsigned phase;int64_t pair_pts;};
struct ambient_woven_queue {struct ambient_woven_picture pending[AMBIENT_WOVEN_QUEUE];};
static inline bool ambient_woven_queue_put_pair(struct ambient_woven_queue *q,int64_t pts,int64_t other,bool top)
{
    if(!q || pts<0 || (other>=0 && other==pts))return false;
    unsigned slot=AMBIENT_WOVEN_QUEUE;
    for(unsigned i=0;i<AMBIENT_WOVEN_QUEUE;i++){
        if(q->pending[i].used &&
            (q->pending[i].pts==pts || q->pending[i].other_pts==pts ||
             (other>=0 && (q->pending[i].pts==other || q->pending[i].other_pts==other))))return false;
        if(!q->pending[i].used && slot==AMBIENT_WOVEN_QUEUE)slot=i;
    }
    if(slot==AMBIENT_WOVEN_QUEUE)return false;
    q->pending[slot]=(struct ambient_woven_picture){.pts=pts,.other_pts=other,.used=true,.top_first=top};return true;
}
static inline bool ambient_woven_queue_put(struct ambient_woven_queue *q,int64_t pts,bool top)
{
    return ambient_woven_queue_put_pair(q,pts,-1,top);
}
static inline bool ambient_woven_queue_field(struct ambient_woven_queue *q,int64_t pts,int64_t pair,bool top,unsigned phase)
{
    if(!ambient_woven_queue_put(q,pts,top))return false;
    for(unsigned i=0;i<AMBIENT_WOVEN_QUEUE;i++)if(q->pending[i].used && q->pending[i].pts==pts){
        q->pending[i].phase=phase;q->pending[i].pair_pts=pair;return true;
    }
    return false;
}
struct ambient_woven_pair {bool pending;struct ambient_woven_field first;};
/* Narrow woven-output contract: adjacent coded fields must be complementary
 * and in display order. A device must prove which of the two PTS values it
 * emits for the full frame. Independent field surfaces are not mislabeled.
 * Return 0 for stored first field, 1 for queued full frame, -1 for fallback. */
static inline int ambient_woven_pair_submit(struct ambient_woven_pair *p,
    struct ambient_woven_queue *q,const struct ambient_woven_field *f,unsigned mode)
{
    if(!p || !q || !f || f->pts<0)return -1;
    if(!f->field){
        if(p->pending || mode==3)return -1;
        return ambient_woven_queue_put(q,f->pts,f->top)?1:-1;
    }
    if(mode<1 || mode>3 || f->reset)return -1;
    for(unsigned i=0;i<AMBIENT_WOVEN_QUEUE;i++)if(q->pending[i].used &&
        (q->pending[i].pts==f->pts || q->pending[i].other_pts==f->pts))return -1;
    if(!p->pending){
        if(f->codec==AMBIENT_WOVEN_HEVC && f->timing!=(f->top?11u:12u))return -1;
        if(mode==3 && !ambient_woven_queue_field(q,f->pts,f->pts,f->top,1))return -1;
        p->first=*f;p->pending=true;return 0;
    }
    const struct ambient_woven_field *a=&p->first;
    if(a->codec!=f->codec || a->top==f->top || a->pts>=f->pts || f->config ||
        a->pps!=f->pps || f->idr ||
        (f->codec!=AMBIENT_WOVEN_HEVC && a->frame_num!=f->frame_num) ||
        (f->codec==AMBIENT_WOVEN_AVC && a->reference!=f->reference) ||
        (f->codec!=AMBIENT_WOVEN_MPEG2 && (a->poc==INT64_MAX || f->poc!=a->poc+1)) ||
        (f->codec==AMBIENT_WOVEN_HEVC && f->timing!=(f->top?9u:10u)))return -1;
    int64_t pts=mode==1?a->pts:f->pts,other=mode==1?f->pts:a->pts;
    if(mode==3 ? !ambient_woven_queue_field(q,f->pts,a->pts,a->top,2) :
        !ambient_woven_queue_put_pair(q,pts,other,a->top))return -1;
    p->pending=false;return 1;
}
static inline bool ambient_woven_queue_take_info(struct ambient_woven_queue *q,int64_t pts,struct ambient_woven_picture *out)
{
    for(unsigned i=0;i<AMBIENT_WOVEN_QUEUE;i++)if(q->pending[i].used && q->pending[i].pts==pts){
        *out=q->pending[i];q->pending[i]=(struct ambient_woven_picture){0};return true;
    }
    return false;
}
static inline bool ambient_woven_queue_take(struct ambient_woven_queue *q,int64_t pts,bool *top)
{
    struct ambient_woven_picture info;
    if(!ambient_woven_queue_take_info(q,pts,&info))return false;
    *top=info.top_first;return true;
}
#endif
