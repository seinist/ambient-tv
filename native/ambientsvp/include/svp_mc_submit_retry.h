/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifndef SVP_MC_SUBMIT_RETRY_H
#define SVP_MC_SUBMIT_RETRY_H
#include <stdbool.h>

/* -2 is the importer's documented no-consumption backpressure status.
 * attempt must release all frame/queue locks before returning. Other
 * failures are terminal, and a successful submit must never be repeated. */
static inline int svp_mc_submit_retry(void *context,int (*attempt)(void *),
    bool (*reap)(void *),void (*wait)(void *),unsigned attempts)
{
    for(unsigned i=0;i<attempts;i++) {
        int rc=attempt(context);
        if(rc!=-2 || i+1==attempts) return rc;
        if(!reap(context)) wait(context);
    }
    return -2;
}
#endif
