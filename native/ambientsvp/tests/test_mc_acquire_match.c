/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include <assert.h>
#include <stdint.h>
#include "../include/svp_mc_acquire_match.h"

struct Frame { AmbientSvpMediaInfo info; int info_result; unsigned discarded; };
struct Reader { int status[8]; struct Frame frames[8]; unsigned next,count,retire_budget; };
static unsigned waits,reaps;
static int acquire(const AmbientSvpMediaReader *reader,AmbientSvpMediaFrame **out)
{
    struct Reader *r=(struct Reader *)reader;
    if(r->next>=r->count) { *out=NULL;return 0; }
    unsigned i=r->next++;int status=r->status[i];
    *out=status==1?&r->frames[i]:NULL;return status;
}
static int info(const AmbientSvpMediaFrame *frame,AmbientSvpMediaInfo *out)
{ *out=frame->info;return frame->info_result; }
static void discard(AmbientSvpMediaFrame *frame) { assert(frame->discarded++==0); }
static bool reap(void *context)
{
    struct Reader *r=context;reaps++;
    if(!r->retire_budget) return false;
    r->retire_budget--;return true;
}
static void wait_once(void) { waits++; }
static struct Frame frame(int64_t pts,uint32_t crop,uint32_t w,uint32_t h)
{ return (struct Frame){.info={.timestamp_ns=pts,.crop_top=crop,.width=w,.height=h}}; }
static AmbientSvpMediaFrame *match(struct Reader *r,unsigned attempts,int64_t pts,int64_t tolerance,bool certified)
{
    waits=reaps=0;
    return svp_mc_acquire_match(r,acquire,info,discard,reap,r,wait_once,attempts,pts,tolerance,1920,1080,certified);
}
int main(void)
{
    for(unsigned i=0;i<1000;i++) {
        struct Reader r={.status={0,-2,1,1},.count=4};
        r.frames[2]=frame(1000,0,1920,1080);r.frames[3]=frame(3000,0,1920,1080);
        assert(match(&r,8,3000,0,true)==&r.frames[3]);
        assert(r.frames[2].discarded==1 && !r.frames[3].discarded && waits==2 && reaps==2);
        struct Reader b={.status={-2,-2,-2,1},.count=4};
        assert(!match(&b,3,3000,0,false) && b.next==3 && waits==2 && reaps==2);
        struct Reader p={.status={0,-2,1},.count=3,.retire_budget=2};
        p.frames[2]=frame(3000,0,1920,1080);
        assert(match(&p,3,3000,0,true)==&p.frames[2] && reaps==2 && !waits);
        struct Reader q={.status={0,-2,0,1},.count=4,.retire_budget=1};
        q.frames[3]=frame(3000,0,1920,1080);
        assert(match(&q,4,3000,0,true)==&q.frames[3] && reaps==3 && waits==2);
        struct Reader f={.status={-1,1},.count=2};
        assert(!match(&f,8,3000,0,false) && f.next==1 && !waits && !reaps);
        struct Reader s={.status={1,1},.count=2};
        s.frames[0]=frame(3001,0,1920,1080);s.frames[1]=frame(3000,0,1920,1080);
        assert(!match(&s,8,3000,0,true) && s.next==1 && s.frames[0].discarded==1);
        struct Reader t={.status={1},.count=1};t.frames[0]=frame(4000,0,1920,1080);
        assert(match(&t,8,3000,1000,false)==&t.frames[0]);
        struct Reader c={.status={1},.count=1};c.frames[0]=frame(3000,2,1920,1080);
        assert(!match(&c,8,3000,0,true) && c.frames[0].discarded==1);
        struct Reader w={.status={1},.count=1};w.frames[0]=frame(3000,0,1280,720);
        assert(!match(&w,8,3000,0,false) && w.frames[0].discarded==1);
        struct Reader e={.status={1},.count=1};e.frames[0]=frame(3000,0,1920,1080);e.frames[0].info_result=-1;
        assert(!match(&e,8,3000,0,false) && e.frames[0].discarded==1);
        struct Reader n={.status={1},.count=1};n.frames[0]=frame(-1,0,1920,1080);
        assert(!match(&n,8,3000,0,false) && n.frames[0].discarded==1);
        struct Reader max={.status={1},.count=1};max.frames[0]=frame(INT64_MAX,0,1920,1080);
        assert(match(&max,1,INT64_MAX-1,1,false)==&max.frames[0]);
    }
    return 0;
}
