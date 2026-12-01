// SPDX-License-Identifier: Apache-2.0
#include <assert.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include "libavutil/imgutils.h"

// Original row-wise copy contract; compare the entire guarded destination.
static void oracle(uint8_t *dst, int ds, const uint8_t *src, int ss, int w, int h)
{
    for (int y = 0; y < h; ++y) {
        memcpy(dst, src, w);
        dst += ds;
        src += ss;
    }
}

static uint32_t seed = 613;
static uint32_t random_word(void)
{
    seed ^= seed << 13;
    seed ^= seed >> 17;
    seed ^= seed << 5;
    return seed;
}

int main(void)
{
    const size_t cap = 600000;
    uint8_t *src = malloc(cap), *a = malloc(cap), *b = malloc(cap);
    assert(src && a && b);
    for (size_t i = 0; i < cap; ++i)
        src[i] = (uint8_t)random_word();
    unsigned cases = 0;
    for (int t = 0; t < 3000; ++t) {
        int w = 1 + random_word() % 1024, h = 1 + random_word() % 256;
        int ds = w + (random_word() % 3 == 0 ? random_word() % 65 : 0);
        int ss = w + (random_word() % 3 == 0 ? random_word() % 65 : 0);
        int nd = random_word() % 2, ns = random_word() % 2;
        // Leave enough leading guard for the original final decrement
        // on negative strides to stay within the allocated object.
        int doff = 2048 + 11 + (nd ? (h - 1) * ds : 0);
        int soff = 2048 + 17 + (ns ? (h - 1) * ss : 0);
        size_t used = 4096 + (size_t)ds * h;
        memset(a, 0xa5, used);
        memset(b, 0xa5, used);
        oracle(a + doff, nd ? -ds : ds, src + soff, ns ? -ss : ss, w, h);
        av_image_copy_plane(b + doff, nd ? -ds : ds, src + soff, ns ? -ss : ss, w, h);
        assert(!memcmp(a, b, used));
        ++cases;
    }
    // Adjacent row ranges do not overlap individually, but whole planes
    // can alias and rely on the original sequential propagation.
    for (int w = 255; w <= 1024; w += 257) {
        for (int h = 128; h <= 256; h += 64) {
            for (int shift = 1; shift < h; shift += 17) {
                size_t used = (size_t)w * (h + shift);
                assert(used <= cap);
                memcpy(a, src, used);
                memcpy(b, src, used);
                oracle(a + shift * w, w, a, w, w, h);
                av_image_copy_plane(b + shift * w, w, b, w, w, h);
                assert(!memcmp(a, b, used));
                memcpy(a, src, used);
                memcpy(b, src, used);
                oracle(a, w, a + shift * w, w, w, h);
                av_image_copy_plane(b, w, b + shift * w, w, w, h);
                assert(!memcmp(a, b, used));
                cases += 2;
            }
        }
    }
    // Exactly below/at/above the threshold. Compare the UC fallback on
    // disjoint inputs as well (the host linked gate disables x86 asm).
    for (int h = 255; h <= 257; ++h) {
        size_t used = (size_t)256 * h + 32;
        memset(a, 0x71, used);
        memset(b, 0x71, used);
        oracle(a + 16, 256, src + 8, 256, 256, h);
        av_image_copy_plane(b + 16, 256, src + 8, 256, 256, h);
        assert(!memcmp(a, b, used));
        memset(b, 0x71, used);
        av_image_copy_plane_uc_from(b + 16, 256, src + 8, 256, 256, h);
        assert(!memcmp(a, b, used));
        cases += 2;
    }
    av_image_copy_plane(NULL, 256, src, 256, 256, 256);
    av_image_copy_plane(b, 256, NULL, 256, 256, 256);
    free(src);
    free(a);
    free(b);
    printf("FFmpeg image plane copy: %u parity cases passed\n", cases);
    return 0;
}
