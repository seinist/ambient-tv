/* SPDX-License-Identifier: LGPL-2.1-or-later
 * HEVC HDR10+ access-unit extraction before hardware decode.
 * Keep unrelated SEI messages and rebuild EBSP only for edited NALs.
 * A missing or ambiguous picture association fails closed.
 */
#ifndef AMBIENT_MPV_HDR10PLUS_MC_H
#define AMBIENT_MPV_HDR10PLUS_MC_H
#include "libavutil/hdr_dynamic_metadata.h"
#define AMBIENT_SEI_LIMIT (1024u*1024u)

static inline bool ambient_mc_sei_unescape(const uint8_t *src,size_t n,uint8_t *dst,size_t *written)
{
    size_t out=0;unsigned zeroes=0;
    for(size_t i=0;i<n;i++){
        uint8_t b=src[i];
        if(zeroes>=2 && b==3){
            if(i+1==n || src[i+1]>3)return false;
            zeroes=0;continue;
        }
        dst[out++]=b;zeroes=b?0:zeroes+1;
    }
    *written=out;return true;
}
static inline bool ambient_mc_sei_number(const uint8_t *p,size_t n,size_t *pos,size_t *value)
{
    size_t v=0;
    while(*pos<n){
        unsigned x=p[(*pos)++];
        if(v>AMBIENT_SEI_LIMIT-x)return false;
        v+=x;
        if(x!=255){*value=v;return true;}
    }
    return false;
}
static inline bool ambient_mc_sei_emit(uint8_t *dst,size_t cap,size_t *out,const uint8_t *rbsp,size_t n)
{
    unsigned zeroes=0;
    for(size_t i=0;i<n;i++){
        uint8_t b=rbsp[i];
        if(zeroes>=2 && b<=3){
            if(*out>=cap)return false;
            dst[(*out)++]=3;zeroes=0;
        }
        if(*out>=cap)return false;
        dst[(*out)++]=b;zeroes=b?0:zeroes+1;
    }
    return true;
}
/* Parse one SEI RBSP, remove only Samsung ST2094-40 registered payloads.
 * The metadata owner is returned only after complete AU validation. */
static inline int ambient_mc_sei_edit(uint8_t *rbsp,size_t n,size_t *kept,AVBufferRef **metadata)
{
    static const uint8_t signature[]={0xb5,0,0x3c,0,1,4};
    size_t pos=0,write=0;bool changed=false,stop=false;
    while(pos<n){
        if(rbsp[pos]==0x80){
            bool trailing=true;
            for(size_t j=pos+1;j<n;j++)if(rbsp[j]){trailing=false;break;}
            if(trailing){stop=true;break;}
        }
        size_t start=pos,type,len;
        if(!ambient_mc_sei_number(rbsp,n,&pos,&type) ||
            !ambient_mc_sei_number(rbsp,n,&pos,&len) || len>n-pos)
            return AVERROR_INVALIDDATA;
        bool hdr=type==4 && len>=sizeof(signature) &&
            !memcmp(rbsp+pos,signature,sizeof(signature));
        if(hdr){
            if(*metadata || len==sizeof(signature) ||
                len-sizeof(signature)>AV_HDR_PLUS_MAX_PAYLOAD_SIZE)
                return AVERROR_INVALIDDATA;
            size_t bytes=0;
            AVDynamicHDRPlus *m=av_dynamic_hdr_plus_alloc(&bytes);
            if(!m)return AVERROR(ENOMEM);
            if(av_dynamic_hdr_plus_from_t35(m,rbsp+pos+sizeof(signature),len-sizeof(signature))<0 ||
                m->application_version>1){
                av_free(m);return AVERROR_INVALIDDATA;
            }
            m->itu_t_t35_country_code=0xb5;
            *metadata=av_buffer_create((uint8_t *)m,bytes,NULL,NULL,0);
            if(!*metadata){av_free(m);return AVERROR(ENOMEM);}
            changed=true;
        }else{
            size_t size=pos+len-start;
            memmove(rbsp+write,rbsp+start,size);write+=size;
        }
        pos+=len;
    }
    if(!stop)return AVERROR_INVALIDDATA;
    if(changed && write)rbsp[write++]=0x80;
    *kept=write;
    return changed?1:0;
}
static inline int ambient_mc_hdr10plus_edit(AVPacket *pkt,AVBufferRef **metadata)
{
    if(!pkt || pkt->size<=0 || pkt->size>AMBIENT_FEL_AU_LIMIT || !metadata || *metadata)
        return AVERROR_INVALIDDATA;
    AVPacket edited={0};
    int rc=av_new_packet(&edited,pkt->size);
    if(rc<0)return rc;
    size_t out=0;unsigned pictures=0,count=0;
    for(size_t cursor=0;cursor<(size_t)pkt->size;){
        size_t data,end;
        if(++count>4096 || !ambient_fel_nal_bounds(pkt->data,pkt->size,cursor,0,&data,&end)){
            rc=AVERROR_INVALIDDATA;goto done;
        }
        unsigned type=(pkt->data[data]>>1)&63;
        if(type>=62){rc=AVERROR_INVALIDDATA;goto done;}
        if(type<=31){
            if(end-data<3){rc=AVERROR_INVALIDDATA;goto done;}
            if(pkt->data[data+2]&0x80){
                if(++pictures!=1){rc=AVERROR_INVALIDDATA;goto done;}
            }else if(!pictures){rc=AVERROR_INVALIDDATA;goto done;}
        }
        bool copy=true;
        if(type==39 || type==40){
            size_t payload=end-data-2,n=0,kept=0;
            if(!payload || payload>AMBIENT_SEI_LIMIT){rc=AVERROR_INVALIDDATA;goto done;}
            uint8_t *rbsp=av_malloc(payload);
            if(!rbsp){rc=AVERROR(ENOMEM);goto done;}
            rc=ambient_mc_sei_unescape(pkt->data+data+2,payload,rbsp,&n)
                ?ambient_mc_sei_edit(rbsp,n,&kept,metadata):AVERROR_INVALIDDATA;
            if(rc>0){
                copy=false;
                if(kept){
                    const uint8_t prefix[]={0,0,0,1};
                    if((size_t)pkt->size-out<6){av_free(rbsp);rc=AVERROR_INVALIDDATA;goto done;}
                    memcpy(edited.data+out,prefix,4);out+=4;
                    memcpy(edited.data+out,pkt->data+data,2);out+=2;
                    if(!ambient_mc_sei_emit(edited.data,pkt->size,&out,rbsp,kept))rc=AVERROR_INVALIDDATA;
                }
            }
            av_free(rbsp);
            if(rc<0)goto done;
        }
        if(copy){
            size_t bytes=end-cursor;
            if(bytes>(size_t)pkt->size-out){rc=AVERROR_INVALIDDATA;goto done;}
            memcpy(edited.data+out,pkt->data+cursor,bytes);out+=bytes;
        }
        cursor=end;
    }
    if((pictures==1)!=(*metadata!=NULL) || !out){rc=AVERROR_INVALIDDATA;goto done;}
    if(!pictures){rc=0;goto done;}
    av_shrink_packet(&edited,out);
    rc=av_packet_copy_props(&edited,pkt);
    if(rc<0)goto done;
    av_packet_unref(pkt);av_packet_move_ref(pkt,&edited);
    rc=1;
done:
    av_packet_unref(&edited);
    if(rc<0)av_buffer_unref(metadata);
    return rc;
}
#endif
