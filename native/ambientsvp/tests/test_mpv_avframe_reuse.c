/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include <assert.h>
#include <libavutil/frame.h>
#include <libavutil/pixfmt.h>
#include "../adapters/svp_avframe_reuse.h"

int main(void)
{
    AVFrame *scratch=NULL,*slots[4]={0};
    AVFrame *consumer=av_frame_alloc();
    assert(consumer);
    AVFrame *out=svp_avframe_empty(&scratch);
    assert(out);
    for (int i=0;i<1000;i++) {
        unsigned slot=(unsigned)i%4;
        AVFrame *retained=svp_avframe_empty(&slots[slot]);
        assert(retained && out==svp_avframe_empty(&scratch));
        assert(!retained->buf[0] && !out->buf[0]);
        out->format=AV_PIX_FMT_YUV420P;
        out->width=64;out->height=32;out->pts=i;
        assert(av_frame_get_buffer(out,32)==0);
        out->data[0][0]=(unsigned char)i;
        assert(av_frame_ref(retained,out)==0);
        av_frame_move_ref(consumer,out);
        assert(!out->buf[0] && retained->data[0]==consumer->data[0]);
        av_frame_unref(consumer);
        // Model retirement: the retained frame owns the data even after the consumer drops it.
        assert(retained->buf[0] && retained->pts==i && retained->data[0][0]==(unsigned char)i);
        svp_avframe_reset(retained);
        assert(!retained->buf[0] && retained==svp_avframe_empty(&slots[slot]));
    }
    out->format=AV_PIX_FMT_YUV420P;out->width=64;out->height=32;
    assert(av_frame_get_buffer(out,32)==0);
    assert(av_frame_ref(slots[0],out)==0);
    // Pre-submit failure drops both references without discarding the reusable headers.
    svp_avframe_reset(slots[0]);svp_avframe_reset(out);svp_avframe_reset(NULL);
    assert(!slots[0]->buf[0] && !out->buf[0]);
    // Exercise the production order: retain storage before copying decoder props.
    AVFrame *metadata=av_frame_alloc();
    assert(metadata);
    for(int i=0;i<1000;i++) {
        out->format=AV_PIX_FMT_YUV420P;out->width=64;out->height=32;
        assert(av_frame_get_buffer(out,32)==0);
        metadata->pts=i;
        AVFrameSideData *side=av_frame_new_side_data(metadata,AV_FRAME_DATA_A53_CC,32);
        assert(side);
        side->data[0]=(unsigned char)i;
        assert(av_frame_ref(slots[0],out)==0);
        assert(av_frame_copy_props(out,metadata)==0);
        assert(!av_frame_get_side_data(slots[0],AV_FRAME_DATA_A53_CC));
        av_frame_move_ref(consumer,out);
        av_frame_unref(metadata);
        side=av_frame_get_side_data(consumer,AV_FRAME_DATA_A53_CC);
        assert(side && side->data[0]==(unsigned char)i && consumer->pts==i);
        assert(slots[0]->buf[0] && slots[0]->data[0]==consumer->data[0]);
        av_frame_unref(consumer);
        svp_avframe_reset(slots[0]);
    }
    av_frame_free(&metadata);
    for(unsigned i=0;i<4;i++) av_frame_free(&slots[i]);
    av_frame_free(&scratch);av_frame_free(&consumer);
    return 0;
}
