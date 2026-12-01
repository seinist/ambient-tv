/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifndef SVP_MC_WEAVE_KEY_H
#define SVP_MC_WEAVE_KEY_H
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>

typedef struct {
    const void *pool;
    int width,height,format,space,range,sar_num,sar_den,tb_num,tb_den;
    int primaries,transfer,chroma;
    bool top;
} SvpMcWeaveKey;

static inline bool svp_mc_weave_key_equal(const SvpMcWeaveKey *a,const SvpMcWeaveKey *b)
{
    return a->pool==b->pool && a->width==b->width && a->height==b->height &&
        a->format==b->format && a->space==b->space && a->range==b->range &&
        a->sar_num==b->sar_num && a->sar_den==b->sar_den &&
        a->primaries==b->primaries && a->transfer==b->transfer && a->chroma==b->chroma &&
        a->top==b->top && a->tb_num>0 && a->tb_den>0 && b->tb_num>0 && b->tb_den>0 &&
        (int64_t)a->tb_num*b->tb_den==(int64_t)b->tb_num*a->tb_den;
}

/* 0 whole frame, 1 first field, 2 second field, -1 inconsistent metadata. */
static inline int svp_mc_weave_phase(const char *phase,const char *pair,int64_t frame_pts,
    bool pending,int64_t pending_pts,bool half_audit,int64_t *pair_pts)
{
    if(!phase && !pair) return pending || half_audit?-1:0;
    if(!phase || !pair) return -1;
    int p=!strcmp(phase,"1")?1:!strcmp(phase,"2")?2:0;
    char *end=NULL;errno=0;
    long long value=strtoll(pair,&end,10);
    if(!p || errno || end==pair || *end || value<0) return -1;
    int64_t pts=(int64_t)value;
    if(p==1 ? pending || pts!=frame_pts : !pending || pts!=pending_pts || pts>=frame_pts) return -1;
    *pair_pts=pts;
    return p;
}
#endif
