#include <assert.h>
#include <stdint.h>
#include <string.h>
#include "svp_planes.h"

int main(void)
{
    assert(svp_stride_covers(16, 16));
    assert(svp_stride_covers(-16, 16));
    assert(!svp_stride_covers(-15, 16));
    assert(!svp_stride_covers(0, 1));
    assert(svp_window_fits(1920, 1088, 0, 8, 1920, 1080));
    assert(!svp_window_fits(1920, 1087, 0, 8, 1920, 1080));
    assert(!svp_window_fits(1920, 1088, 2, 0, 1920, 1080));
    assert(!svp_window_fits(1920, 1088, SIZE_MAX, 0, 1, 1));
    uint8_t uv[130], u[65], v[65], roundtrip[130];
    for (size_t i = 0; i < sizeof uv; ++i) uv[i] = (uint8_t)(i * 13 + 19);
    for (size_t n = 1; n <= 65; ++n) {
        memset(u, 0xee, sizeof u); memset(v, 0xee, sizeof v);
        memset(roundtrip, 0xee, sizeof roundtrip);
        svp_split_uv(u, v, uv, n);
        for (size_t i = 0; i < n; ++i) {
            assert(u[i] == uv[2*i]); assert(v[i] == uv[2*i+1]);
        }
        svp_join_uv(roundtrip, u, v, n);
        assert(memcmp(uv, roundtrip, n * 2) == 0);
        if (n < 65) {
            assert(u[n] == 0xee && v[n] == 0xee);
            assert(roundtrip[2*n] == 0xee);
        }
    }
    uint8_t src[24], dst[24];
    for (size_t i = 0; i < sizeof src; ++i) src[i] = (uint8_t)i;
    memset(dst, 0xee, sizeof dst);
    svp_copy_plane(dst, 6, src, 8, 4, 3);
    for (size_t y = 0; y < 3; ++y) {
        assert(memcmp(dst + y*6, src + y*8, 4) == 0);
        assert(dst[y*6 + 4] == 0xee);
    }
    svp_copy_plane(dst, 4, src + 16, -8, 4, 3);
    for (size_t y = 0; y < 3; ++y)
        assert(memcmp(dst + y*4, src + (2-y)*8, 4) == 0);
    svp_copy_plane(dst, 4, src, 4, 4, 3);
    assert(memcmp(dst, src, 12) == 0);
    /* The fast path must not write anything when the layout is ineligible.
     * Compare complete backing arrays, including padding and crop guards. */
    uint8_t pu[65*9], pv[65*9], actual[(65*2+7)*9+2], expected[sizeof actual];
    for (size_t i = 0; i < sizeof pu; ++i) {
        pu[i] = (uint8_t)(i * 29 + 3);
        pv[i] = (uint8_t)(i * 7 + 11);
    }
    for (size_t w = 1; w <= 65; ++w) {
        for (size_t h = 1; h <= 9; ++h) {
            for (size_t pad = 0; pad <= 7; ++pad) {
                for (int flip = 0; flip <= 1; ++flip) {
                    size_t stride = 2*w + pad;
                    ptrdiff_t pitch = flip ? -(ptrdiff_t)stride : (ptrdiff_t)stride;
                    size_t start = 1 + (flip ? (h-1)*stride : 0);
                    memset(actual, 0xee, sizeof actual);
                    memset(expected, 0xee, sizeof expected);
                    int used = svp_join_uv_tight(actual + start, pitch, pu, pv, w, h);
                    assert(used == (!flip && !pad && (w & 7u) != 0));
                    if (!used) {
                        assert(memcmp(actual, expected, sizeof actual) == 0);
                        for (size_t y = 0; y < h; ++y)
                            svp_join_uv(actual + start + (ptrdiff_t)y*pitch, pu+y*w, pv+y*w, w);
                    }
                    for (size_t y = 0; y < h; ++y)
                        for (size_t x = 0; x < w; ++x) {
                            uint8_t *row = expected + start + (ptrdiff_t)y*pitch;
                            row[2*x] = pu[y*w+x];
                            row[2*x+1] = pv[y*w+x];
                        }
                    assert(memcmp(actual, expected, sizeof actual) == 0);
                }
            }
        }
    }
    return 0;
}
