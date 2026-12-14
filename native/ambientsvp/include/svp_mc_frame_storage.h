/* SPDX-License-Identifier: LGPL-2.1-or-later */
#ifndef SVP_MC_FRAME_STORAGE_H
#define SVP_MC_FRAME_STORAGE_H
#include <stdbool.h>
#include <libavutil/frame.h>

/* The pinned FFmpeg internal Vulkan pool returns one AVVkFrame buffer
 * containing all image planes, and one hw_frames_ctx reference. Hold only
 * those owners until the GPU job retires, not another AVFrame or its props.
 * Release the buffer BEFORE the pool; the pool's free callback uses it. */
typedef struct { AVBufferRef *buffer,*pool; } SvpMcFrameStorage;
static inline void svp_mc_frame_storage_release(SvpMcFrameStorage *storage)
{
    av_buffer_unref(&storage->buffer);
    av_buffer_unref(&storage->pool);
}
static inline bool svp_mc_frame_storage_acquire(SvpMcFrameStorage *storage,
    const AVFrame *frame,const AVBufferRef *pool)
{
    if(storage->buffer || storage->pool || !frame || !pool || !frame->hw_frames_ctx ||
       frame->hw_frames_ctx->data!=pool->data || !frame->buf[0] || !frame->data[0] ||
       frame->buf[0]->data!=frame->data[0] || frame->extended_buf || frame->nb_extended_buf)
        return false;
    for(unsigned i=1;i<AV_NUM_DATA_POINTERS;i++) if(frame->buf[i]) return false;
    storage->pool=av_buffer_ref(frame->hw_frames_ctx);
    if(!storage->pool) return false;
    storage->buffer=av_buffer_ref(frame->buf[0]);
    if(!storage->buffer) {svp_mc_frame_storage_release(storage);return false;}
    return true;
}
#endif
