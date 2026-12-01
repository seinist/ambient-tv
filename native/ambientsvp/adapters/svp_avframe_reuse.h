/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifndef SVP_AVFRAME_REUSE_H
#define SVP_AVFRAME_REUSE_H
#include <libavutil/frame.h>

/* Caller owns the storage slot and must have retired all previous users before
 * resetting it. No GPU wait or pixel copy is hidden in these header helpers. */
static inline AVFrame *svp_avframe_empty(AVFrame **storage)
{
    if (!*storage) *storage=av_frame_alloc();
    return *storage;
}

static inline void svp_avframe_reset(AVFrame *frame)
{
    if (frame) av_frame_unref(frame);
}
#endif
