/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include <assert.h>
#include "svp_mc_submit_retry.h"

struct state { unsigned blocked,calls,reaps,waits,successes; int terminal; int locked; };
static int attempt(void *opaque)
{
    struct state *s=opaque;
    assert(!s->locked && !s->successes);
    s->locked=1;
    int rc=s->calls++<s->blocked?-2:s->terminal;
    if(!rc)s->successes++;
    s->locked=0;
    return rc;
}
static void reap(void *opaque)
{
    struct state *s=opaque;
    assert(!s->locked && !s->successes);
    s->reaps++;
}
static void wait_once(void *opaque)
{
    struct state *s=opaque;
    assert(!s->locked && !s->successes);
    s->waits++;
}
int main(void)
{
    const int terminal[]={0,-4,-1};
    unsigned scenarios=0;
    for(unsigned n=0;n<40;n++)for(unsigned blocked=0;blocked<40;blocked++)
        for(unsigned t=0;t<3;t++) {
            struct state s={.blocked=blocked,.terminal=terminal[t]};
            int rc=svp_mc_submit_retry(&s,attempt,reap,wait_once,n);
            unsigned calls=n<blocked+1?n:blocked+1;
            assert(s.calls==calls);
            assert(s.reaps==(calls?calls-1:0) && s.waits==s.reaps);
            assert(rc==(n>blocked?terminal[t]:-2));
            assert(s.successes==(unsigned)(n>blocked && terminal[t]==0));
            assert(!s.locked);
            scenarios++;
        }
    assert(scenarios==4800);
    return 0;
}
