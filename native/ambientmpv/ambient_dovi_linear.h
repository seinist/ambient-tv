/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Convert endpoint-coded normalized Dolby inverse mapping to the ordinary
 * first-order polynomial representation consumed by libplacebo.
 * US10701399B2, Annex A 2.4.2 (differential endpoint values).
 */
#ifndef AMBIENT_DOVI_LINEAR_H
#define AMBIENT_DOVI_LINEAR_H
#include <stdint.h>
#include <stdbool.h>
/* Accumulate original floating-point deltas before fixed-point conversion.
 * Reject an out-of-range sum even if rounding would conceal it. */
static inline bool ambient_dovi_linear_float_endpoint(double *sum, float delta,
    unsigned denom, uint64_t *out)
{
    if (!sum || !out || denom < 13 || denom > 32 ||
        !(*sum >= 0.0 && *sum < 1.0) ||
        !(delta > -1.0f && delta < 1.0f))
        return false;
    double next = *sum + (double)delta;
    if (!(next >= 0.0 && next < 1.0))
        return false;
    uint64_t unit = UINT64_C(1) << denom;
    *out = (uint64_t)(next * (double)unit);
    *sum = next;
    return true;
}

static inline bool ambient_dovi_linear_coeff(uint32_t p0,uint32_t p1,
    uint32_t max_code,uint64_t y0,uint64_t y1,unsigned denom,int64_t out[3])
{
    if(!out || denom>32 || denom<13 || !max_code || max_code>65535 ||
        p0>=p1 || p1>max_code ||
        y0>=(UINT64_C(1)<<denom) || y1>=(UINT64_C(1)<<denom))return false;
    // x is normalized to max_code, exactly as the libplacebo pivots.
    // Round magnitudes before restoring the sign; bounds avoid overflow.
    uint64_t delta=p1-p0;
    bool decreasing=y1<y0;
    uint64_t rise=decreasing?y0-y1:y1-y0;
    uint64_t slope=(rise*max_code+delta/2)/delta;
    uint64_t term=(slope*p0+max_code/2)/max_code;
    out[0]=(int64_t)y0+(decreasing?(int64_t)term:-(int64_t)term);
    out[1]=decreasing?-(int64_t)slope:(int64_t)slope;out[2]=0;
    return true;
}
#endif
