/* SPDX-License-Identifier: Apache-2.0
 * SVP frame modes ("1m" / "2m") for the GPU-resident routes, which time their output pictures
 * themselves. Ports Open-SVPFlow's Rates::time_to_fixed: a picture between two originals is
 * snapped so fewer distinct in-between positions are synthesized (some land on an original).
 * Mode 0 (uniform) is never routed through here: callers keep their former phases unchanged. */
#ifndef SVP_FRAME_MODE_H
#define SVP_FRAME_MODE_H
#include <math.h>
#include <stdlib.h>

/* "2m" needs clearly more than twice the source rate: upstream rejects it below 2×, and up to
 * about 2.1× it synthesizes no or almost no picture (25 → 50, 30 → 60: none). Below 2.2× it runs
 * as "1m" (same rule as the engine's scene_frame_mode). */
static inline int svp_frame_mode_effective(int mode, double source_rate, double target_rate)
{
    if (mode < 1 || mode > 2 || !(source_rate > 0) || !(target_rate > source_rate)) return 0;
    return mode == 2 && target_rate < 2.2 * source_rate ? 1 : mode;
}

/* Fixed phase 0..256 for a raw phase 0..256 (256·(time − previous)/duration) and a scene
 * frame mode 1 ("1m") or 2 ("2m"). Upstream evaluates "1m" with its internal mode 0. */
static inline int svp_frame_mode_fixed(double raw, double source_rate, double target_rate, int scene_mode)
{
    int mode = scene_mode == 1 ? 0 : 2;
    double step = 256.0 * source_rate / target_rate;
    int left = (int)floor(raw / step);
    double rem = raw - (double)left * step;
    int right = (int)floor((256.0 - raw - 0.001) / step);
    int whole;
    if (mode <= 1) {
        left += (int)rem >= (int)fabs(rem - step);
        double tail = 256.0 - ((double)right * step + raw);
        if ((int)tail > (int)fabs(tail - step)) right++;
        whole = left << 8;
    } else {
        int shifted = left << 8;
        if ((int)rem <= 0) {
            if (left <= 0) { shifted = 0; left = 0; }
            else { left--; shifted = left << 8; }
        }
        if (fabs(256.0 - ((double)right * step + raw) - step) < 0.1) right++;
        whole = shifted;
    }
    int total = left + right;
    if (total == 0) return 0;
    int result = whole / total;
    if (mode & ~2) return right >= left ? result / 2 : 256 - (right << 7) / total;
    return result;
}

/* Phase 0..1 for [mode] ("1m"/"2m", already effective); returns [phase] for mode 0. */
static inline float svp_frame_mode_phase(double phase, double source_rate, double target_rate, int mode)
{
    if (mode < 1 || mode > 2) return (float)phase;
    int fixed = svp_frame_mode_fixed(fmax(0.0, fmin(1.0, phase)) * 256.0, source_rate, target_rate, mode);
    if (fixed < 0) fixed = 0;
    if (fixed > 256) fixed = 256;
    return (float)fixed / 256.0f;
}
#endif
