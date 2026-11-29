/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Convert endpoint-coded normalized Dolby inverse mapping to the ordinary
 * first-order polynomial representation consumed by libplacebo.
 * US10701399B2, Annex A 2.4.2 (differential endpoint values).
 */
#ifndef AMBIENT_DOVI_LINEAR_H
#define AMBIENT_DOVI_LINEAR_H
#include <stdint.h>
#include <stdbool.h>
static inline bool ambient_dovi_linear_coeff(uint32_t p0,uint32_t p1,
    uint32_t max_code,uint64_t y0,uint64_t y1,unsigned denom,int64_t out[3])
{
    if(denom>32 || denom<13 || !max_code || max_code>65535 ||
        p0>=p1 || p1>max_code || y0>y1 ||
        y1>=(UINT64_C(1)<<denom))return false;
    // x is normalized to max_code, exactly as the libplacebo pivots.
    // Products are bounded by 2^48. Round to nearest fixed coefficient.
    uint64_t delta=p1-p0;
    uint64_t slope=((y1-y0)*max_code+delta/2)/delta;
    uint64_t intercept_term=(slope*p0+max_code/2)/max_code;
    out[0]=(int64_t)y0-(int64_t)intercept_term;
    out[1]=(int64_t)slope;out[2]=0;
    return true;
}
#endif
