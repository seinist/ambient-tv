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
};
static const struct ambient_woven_device ambient_woven_devices[]={
    // No production hardware has passed the exact-field acceptance matrix.
    {NULL,NULL,NULL,0,0}
};
static inline bool ambient_woven_match(const char *fingerprint,const char *decoder,
    const char *codec,unsigned width,unsigned height)
{
    if(!fingerprint || !*fingerprint || !decoder || !*decoder || !codec || !*codec)return false;
    for(const struct ambient_woven_device *p=ambient_woven_devices;p->fingerprint;p++)
        if(p->decoder && p->codec && !strcmp(p->fingerprint,fingerprint) && !strcmp(p->decoder,decoder) &&
            !strcmp(p->codec,codec) && p->width==width && p->height==height)return true;
    return false;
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

/* A complete frame-coded MPEG-2 picture, with exactly one picture coding
 * extension and at least one slice. Single fields, repeat and progressive
 * pictures deliberately leave this narrow initial contract. */
static inline bool ambient_woven_mpeg2_picture(const uint8_t *data,size_t size,bool *top_first)
{
    unsigned pictures=0,coding=0,slices=0;
    bool parity=false;
    if(!data || !top_first || size<9 || size>64u*1024u*1024u)return false;
    for(size_t i=0;i+3<size;i++){
        if(data[i] || data[i+1] || data[i+2]!=1)continue;
        unsigned code=data[i+3];
        if(code==0){if(++pictures!=1)return false;}
        else if(code==0xb5){
            if(i+4>=size)return false;
            const uint8_t *ext=data+i+4;
            if((ext[0]>>4)==1 && (size-i<6 || (ext[1]&8) || (ext[1]&6)!=2))return false;
            if((ext[0]>>4)==8){
                if(pictures!=1 || slices || ++coding!=1 || size-i<9 ||
                    (ext[2]&3)!=3 || (ext[3]&3) || (ext[4]&0x80))
                    return false;
                parity=(ext[3]&0x80)!=0;
            }
        }else if(code>=1 && code<=0xaf){
            if(pictures!=1 || coding!=1)return false;
            slices++;
        }
        i+=3;
    }
    if(pictures!=1 || coding!=1 || !slices)return false;
    *top_first=parity;return true;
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
struct ambient_woven_picture {int64_t pts;bool used,top_first;};
struct ambient_woven_queue {struct ambient_woven_picture pending[AMBIENT_WOVEN_QUEUE];};
static inline bool ambient_woven_queue_put(struct ambient_woven_queue *q,int64_t pts,bool top)
{
    if(pts<0)return false;
    unsigned slot=AMBIENT_WOVEN_QUEUE;
    for(unsigned i=0;i<AMBIENT_WOVEN_QUEUE;i++){
        if(q->pending[i].used && q->pending[i].pts==pts)return false;
        if(!q->pending[i].used && slot==AMBIENT_WOVEN_QUEUE)slot=i;
    }
    if(slot==AMBIENT_WOVEN_QUEUE)return false;
    q->pending[slot]=(struct ambient_woven_picture){pts,true,top};return true;
}
static inline bool ambient_woven_queue_take(struct ambient_woven_queue *q,int64_t pts,bool *top)
{
    for(unsigned i=0;i<AMBIENT_WOVEN_QUEUE;i++)if(q->pending[i].used && q->pending[i].pts==pts){
        *top=q->pending[i].top_first;q->pending[i].used=false;return true;
    }
    return false;
}
#endif
