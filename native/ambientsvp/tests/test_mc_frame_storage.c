/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include <assert.h>
#include <stdint.h>
#include "svp_mc_frame_storage.h"

static unsigned released,failed_ref,ref_calls;
#ifdef SVP_TEST_REF_FAILURE
AVBufferRef *__real_av_buffer_ref(const AVBufferRef *ref);
AVBufferRef *__wrap_av_buffer_ref(const AVBufferRef *ref)
{
    if(++ref_calls==failed_ref) return NULL;
    return __real_av_buffer_ref(ref);
}
#endif
static void release_owner(void *opaque,uint8_t *data)
{
    (void)data;
    unsigned expected=*(const unsigned *)opaque;
    assert(released++==expected);
}
int main(void)
{
    unsigned first=0,second=1;
    uint8_t bytes[2]={0};
    for(unsigned round=0;round<1000;round++) {
        released=failed_ref=ref_calls=0;
        AVFrame f={0};
        f.hw_frames_ctx=av_buffer_create(bytes,1,release_owner,&second,0);
        f.buf[0]=av_buffer_create(bytes+1,1,release_owner,&first,0);
        assert(f.hw_frames_ctx && f.buf[0]);
        f.data[0]=f.buf[0]->data;
        SvpMcFrameStorage storage={0};
        assert(!svp_mc_frame_storage_acquire(&storage,NULL,f.hw_frames_ctx));
        assert(!svp_mc_frame_storage_acquire(&storage,&f,NULL));
        assert(!svp_mc_frame_storage_acquire(&storage,&f,f.buf[0]));
        f.buf[1]=f.buf[0];
        assert(!svp_mc_frame_storage_acquire(&storage,&f,f.hw_frames_ctx));
        f.buf[1]=NULL;
        f.data[0]=bytes;
        assert(!svp_mc_frame_storage_acquire(&storage,&f,f.hw_frames_ctx));
        f.data[0]=f.buf[0]->data;
#ifdef SVP_TEST_REF_FAILURE
        for(unsigned n=1;n<=2;n++) {
            failed_ref=n;ref_calls=0;
            assert(!svp_mc_frame_storage_acquire(&storage,&f,f.hw_frames_ctx));
            assert(!storage.buffer && !storage.pool && !released);
            assert(av_buffer_get_ref_count(f.buf[0])==1 && av_buffer_get_ref_count(f.hw_frames_ctx)==1);
        }
        failed_ref=ref_calls=0;
#endif
        assert(svp_mc_frame_storage_acquire(&storage,&f,f.hw_frames_ctx));
        assert(!svp_mc_frame_storage_acquire(&storage,&f,f.hw_frames_ctx));
        assert(av_buffer_get_ref_count(f.buf[0])==2 && av_buffer_get_ref_count(f.hw_frames_ctx)==2);
        av_buffer_unref(&f.buf[0]);av_buffer_unref(&f.hw_frames_ctx);
        assert(!released && storage.buffer->data==bytes+1 && storage.pool->data==bytes);
        svp_mc_frame_storage_release(&storage);
        assert(released==2 && !storage.buffer && !storage.pool);
        svp_mc_frame_storage_release(&storage);
        assert(released==2);
    }
    return 0;
}
