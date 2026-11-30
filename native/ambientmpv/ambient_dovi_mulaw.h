/* SPDX-License-Identifier: LGPL-2.1-or-later
 * Residual companding reference, US9066070B2 equations (5), (6).
 * This is a mathematical reference using explicitly supplied parameters.
 * It does not interpret undocumented NLQ_MU_LAW bitstream fields.
 */
#ifndef AMBIENT_DOVI_MULAW_H
#define AMBIENT_DOVI_MULAW_H
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <math.h>
#include "ambient_dovi_tpb_reference.h"

struct ambient_mulaw {
    double mu, residual_max, offset, code_half_range;
};
static inline bool ambient_mulaw_valid(struct ambient_mulaw m)
{
    // Bounded normalized residual domain and up to 16-bit EL codewords.
    return isfinite(m.mu) && m.mu>=0 && m.mu<=1e9 &&
        isfinite(m.residual_max) && m.residual_max>0 && m.residual_max<=1 &&
        isfinite(m.offset) && m.offset>=0 && m.offset<=65535 &&
        isfinite(m.code_half_range) && m.code_half_range>0 && m.code_half_range<=65535;
}
static inline bool ambient_mulaw_expand(struct ambient_mulaw m,double code,
    bool half_step,double *residual)
{
    if(!residual || !ambient_mulaw_valid(m) || !isfinite(code) ||
        code<0 || code>65535)return false;
    double centered=code-m.offset;
    double distance=fabs(centered);
    if(half_step)distance=fmax(0,distance-0.5);
    double q=fmin(1.0,distance/m.code_half_range);
    // log1p/expm1 avoid loss of precision near zero. For tiny mu the
    // continuous limit is linear, without a division by zero.
    double v;
    if(!ambient_mu_law_inverse(q,0,m.mu<1e-12?0:m.mu,m.residual_max,1,&v))return false;
    *residual=copysign(fmin(m.residual_max,v),centered);
    return true;
}
static inline bool ambient_mulaw_compress(struct ambient_mulaw m,double residual,double *code)
{
    if(!code || !ambient_mulaw_valid(m) || !isfinite(residual))return false;
    double q=fmin(1.0,fabs(residual)/m.residual_max);
    double v=m.mu<1e-12?q:log1p(m.mu*q)/log1p(m.mu);
    *code=m.offset+copysign(v*m.code_half_range,residual);
    return isfinite(*code);
}
/* Dense float lookup table indexed by the original EL codeword. No inferred
 * parameters, input format conversion, or image readback. */
static inline bool ambient_mulaw_lut(struct ambient_mulaw m,unsigned bit_depth,
    bool half_step,float *table,size_t count)
{
    if(bit_depth<8 || bit_depth>16 || !table ||
        count!=(size_t)(1u<<bit_depth) || !ambient_mulaw_valid(m))return false;
    if(m.offset>=count || m.code_half_range>count)return false;
    for(size_t i=0;i<count;i++){
        double r;
        if(!ambient_mulaw_expand(m,(double)i,half_step,&r))return false;
        table[i]=(float)r;
    }
    return true;
}
#endif
