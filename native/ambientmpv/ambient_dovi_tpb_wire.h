/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Private bounded transport appended to frame-owned AVDOVIMetadata.
 * No pointer or platform-sized fields. Shared only by the pinned MPV stack.
 */
#ifndef AMBIENT_DOVI_TPB_WIRE_H
#define AMBIENT_DOVI_TPB_WIRE_H
#include "ambient_dovi_tpb_reference.h"
#include <stdlib.h>
#define AMBIENT_TPB_WIRE_AXIS 8
#define AMBIENT_TPB_WIRE_COUNT 512
static const uint8_t ambient_tpb_wire_magic[16]={
    0x41,0x6d,0x62,0x54,0x50,0x42,0x2d,0x31,0xb7,0x93,0x7f,0x2c,0x6a,0xe1,0x09,0x55
};
struct ambient_tpb_wire_channel {
    uint32_t knots[3],degree[3],count;
    float coef[AMBIENT_TPB_WIRE_COUNT];
};
struct ambient_tpb_wire {
    uint8_t magic[16];
    uint32_t version;
    float low[3],high[3];
    struct ambient_tpb_wire_channel channel[3];
};
static inline bool ambient_tpb_wire_valid(const struct ambient_tpb_wire *w)
{
    if(!w || memcmp(w->magic,ambient_tpb_wire_magic,16) || w->version!=1)return false;
    for(unsigned c=0;c<3;c++){
        if(!(w->low[c]>=0 && w->low[c]<=w->high[c] && w->high[c]<=1))return false;
        const struct ambient_tpb_wire_channel *ch=&w->channel[c];
        unsigned count=1;
        for(unsigned a=0;a<3;a++){
            if(ch->knots[a]<2 || ch->knots[a]>AMBIENT_TPB_WIRE_AXIS ||
                ch->degree[a]<1 || ch->degree[a]>3 ||
                ch->knots[a]+ch->degree[a]-1>AMBIENT_TPB_WIRE_AXIS)return false;
            count*=ch->knots[a]+ch->degree[a]-1;
        }
        if(ch->count!=count || count>AMBIENT_TPB_WIRE_COUNT)return false;
        for(unsigned i=0;i<count;i++)if(!isfinite(ch->coef[i]))return false;
    }
    return true;
}
static inline uint32_t ambient_tpb_crc32(const uint8_t *p,size_t n)
{
    uint32_t crc=UINT32_MAX;
    for(size_t i=0;i<n;i++){
        crc^=(uint32_t)p[i]<<24;
        for(unsigned j=0;j<8;j++)crc=(crc<<1)^((crc>>31)?UINT32_C(0x04c11db7):0);
    }
    return crc;
}
/* Experimental extension of the published common RPU header (6+11 bits)
 * with Table 8 payload, zero alignment, CRC and RBSP terminator. Require
 * the paired Type-2 format and partition dimensions; never scan for a
 * plausible payload. Real Type-3 samples are required to qualify the
 * assumed common-envelope layout. Only one binary16 partition, no L0
 * override or residual, is admitted to the experimental GPU path. */
static inline bool ambient_tpb_wire_decode(const uint8_t *rpu,size_t n,
    unsigned format,unsigned nx,unsigned ny,struct ambient_tpb_wire *out)
{
    if(!out)return false;
    memset(out,0,sizeof(*out));
    if(!rpu || n<9 || n>65536 || nx!=1 || ny!=1 || format>2047)return false;
    while(n && !rpu[n-1])n--;
    if(n<9 || rpu[0]!=25 || rpu[1]>>2!=3 || rpu[n-1]!=0x80 ||
       (((unsigned)(rpu[1]&3)<<9)|((unsigned)rpu[2]<<1)|(rpu[3]>>7))!=format ||
       ambient_tpb_crc32(rpu+1,n-2))return false;
    size_t bits=(n-5)*8-25,bytes=(bits+7)/8;
    uint8_t *packed=calloc(bytes,1);
    struct ambient_tpb_payload *p=calloc(1,sizeof(*p));
    bool ok=false;
    if(!packed || !p)goto done;
    for(size_t i=0;i<bits;i++)
        packed[i/8]|=((rpu[(i+25)/8]>>(7-(i+25)%8))&1u)<<(7-i%8);
    if(!ambient_tpb_parse_bits(packed,bytes,bits,nx,ny,p,true) ||
        p->preferred || p->part[0].type!=3)goto done;
    for(unsigned c=0;c<3;c++){
        const struct ambient_tpb_component *src=&p->part[0].channel[c];
        struct ambient_tpb_wire_channel *ch=&out->channel[c];
        out->low[c]=src->lo/1023.0f;out->high[c]=src->hi/1023.0f;
        if(src->count>AMBIENT_TPB_WIRE_COUNT)goto done;
        ch->count=src->count;
        for(unsigned a=0;a<3;a++){
            if(src->dim[a]>AMBIENT_TPB_WIRE_AXIS)goto done;
            ch->knots[a]=src->knots[a];ch->degree[a]=src->degree[a];
        }
        for(unsigned i=0;i<ch->count;i++){
            double v=0;
            if(src->present[i] && !ambient_tpb_half(src->bits[i],&v))goto done;
            ch->coef[i]=(float)v;
        }
    }
    memcpy(out->magic,ambient_tpb_wire_magic,16);out->version=1;
    ok=ambient_tpb_wire_valid(out);
done:
    free(packed);free(p);
    if(!ok)memset(out,0,sizeof(*out));
    return ok;
}
#endif
