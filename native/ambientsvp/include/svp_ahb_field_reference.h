/* SPDX-License-Identifier: Apache-2.0
 * Strict reference manifest for the isolated MediaCodec woven-field audit.
 * This is not a hardware allowlist, and does not certify other clips.
 */
#ifndef SVP_AHB_FIELD_REFERENCE_H
#define SVP_AHB_FIELD_REFERENCE_H
#include <stdbool.h>
#include <errno.h>
#include <stdint.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define SVP_FIELD_REFERENCE_MAX 4096
struct svp_field_entry {
    int64_t pts_us;
    bool top_first;
    uint8_t digest[32];
};
struct svp_field_reference {
    unsigned width,height,count;
    struct svp_field_entry entries[SVP_FIELD_REFERENCE_MAX];
};
static inline int svp_field_hex(unsigned char c)
{
    if(c>='0' && c<='9')return c-'0';
    if(c>='a' && c<='f')return c-'a'+10;
    return -1;
}
static inline bool svp_field_line_end(const char *p)
{
    return p[0]=='\n' && p[1]=='\0';
}
static inline struct svp_field_reference *svp_field_reference_read(FILE *f)
{
    char line[160],hash[65],order;
    unsigned width,height,count;
    int end=0;
    // Bound decimal widths before converting. Five digits are sufficient
    // for every supported dimension/count and cannot overflow unsigned.
    if(!f || !fgets(line,sizeof(line),f) ||
        sscanf(line,"ambient-ahb-fields-v1 %5u %5u %5u%n",&width,&height,&count,&end)!=3 ||
        !svp_field_line_end(line+end) || width<32 || height<32 ||
        width>3840 || height>2160 || (width&1) || (height&3) ||
        !count || count>SVP_FIELD_REFERENCE_MAX)return NULL;
    struct svp_field_reference *r=calloc(1,sizeof(*r));
    if(!r)return NULL;
    r->width=width;r->height=height;r->count=count;
    for(unsigned i=0;i<count;i++){
        struct svp_field_entry *e=&r->entries[i];
        // Parse the decimal PTS with strtoimax rather than scanf: overflowing
        // a signed scanf conversion has undefined behavior in C.
        if(!fgets(line,sizeof(line),f) || line[0]<'0' || line[0]>'9')goto fail;
        char *next;
        errno=0;
        intmax_t pts=strtoimax(line,&next,10);
        end=0;
        if(errno || pts<0 || pts>INT64_MAX/1000 || *next!=' ' ||
            sscanf(next," %c %64[0-9a-f]%n",&order,hash,&end)!=2 ||
            !svp_field_line_end(next+end) || strlen(hash)!=64 ||
            (order!='T' && order!='B') ||
            (i && pts<=r->entries[i-1].pts_us))goto fail;
        e->pts_us=(int64_t)pts;e->top_first=order=='T';
        for(unsigned j=0;j<32;j++){
            int hi=svp_field_hex(hash[2*j]),lo=svp_field_hex(hash[2*j+1]);
            if(hi<0 || lo<0)goto fail;
            e->digest[j]=(uint8_t)((hi<<4)|lo);
        }
    }
    if(fgetc(f)!=EOF || ferror(f))goto fail;
    return r;
fail:
    free(r);return NULL;
}
static inline const struct svp_field_entry *svp_field_reference_find(
    const struct svp_field_reference *r,int64_t pts_us,unsigned width,unsigned height)
{
    if(!r || r->width!=width || r->height!=height)return NULL;
    unsigned lo=0,hi=r->count;
    while(lo<hi){
        unsigned mid=lo+(hi-lo)/2;
        if(r->entries[mid].pts_us<pts_us)lo=mid+1;
        else hi=mid;
    }
    return lo<r->count && r->entries[lo].pts_us==pts_us?&r->entries[lo]:NULL;
}
#endif
