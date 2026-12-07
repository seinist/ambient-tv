#include <jni.h>
#include <stdint.h>
#include <limits.h>
#include <string.h>
#include <libavcodec/avcodec.h>
#include <libavutil/audio_fifo.h>
#include <libavutil/opt.h>
#include <libswresample/swresample.h>

/* One context per decoder worker. JNI callers serialize access and recreate on seek. */
typedef struct Output {
    struct Output *next;
    int size;
    int64_t pts;
    uint8_t data[];
} Output;
enum { MAX_OUTPUT_BYTES = 4*1024*1024, MAX_INPUT_BYTES = 16*1024*1024, MAX_CHANNELS = 8 };
typedef struct {
    AVCodecContext *decoder, *encoder;
    AVFrame *decoded_frame, *encoder_frame;
    AVPacket *input_packet, *encoded_packet;
    uint8_t *scratch[MAX_CHANNELS];
    int scratch_capacity;
    SwrContext *swr;
    AVAudioFifo *fifo;
    AVChannelLayout layout, input_layout;
    enum AVSampleFormat input_format;
    int input_rate, channels, ac3, queued_bytes;
    int64_t base_us, samples, read_pts, last_packet_pts;
    /* Input clock is independent of queued/encoded output and resampler delay. */
    int64_t input_clock_base, input_clock_samples;
    int input_clock_rate;
    Output *head, *tail;
} Audio;
#define JNI(name) Java_com_ambient_tv_ui_player_audio_LocalAudioBridge_##name
static Audio *ctx(jlong h) { return (Audio *)(intptr_t)h; }
static void close_audio(Audio *a) {
    if (!a) return;
    while (a->head) { Output *o=a->head; a->head=o->next; av_free(o); }
    avcodec_free_context(&a->decoder); avcodec_free_context(&a->encoder);
    av_frame_free(&a->decoded_frame); av_frame_free(&a->encoder_frame);
    av_packet_free(&a->input_packet); av_packet_free(&a->encoded_packet);
    av_freep(&a->scratch[0]);
    swr_free(&a->swr); av_audio_fifo_free(a->fifo);
    av_channel_layout_uninit(&a->layout); av_channel_layout_uninit(&a->input_layout);
    av_free(a);
}
static int enqueue(Audio *a, const uint8_t *data, int size, int64_t pts) {
    if (size <= 0 || size > MAX_OUTPUT_BYTES - a->queued_bytes) return AVERROR(ENOMEM);
    /* The payload is only copied out, never passed to a codec or resampler.
     * One allocation owns the node and its immutable bytes; the size cap above
     * bounds the addition on both 32- and 64-bit ABIs. */
    Output *o=av_malloc(sizeof(*o)+(size_t)size);
    if (!o) return AVERROR(ENOMEM);
    o->next=NULL;
    memcpy(o->data,data,size);
    o->size=size; o->pts=pts;
    if (a->tail) a->tail->next=o; else a->head=o;
    a->tail=o; a->queued_bytes+=size;
    return 0;
}
static int open_encoder(Audio *a) {
    const AVCodec *enc=avcodec_find_encoder_by_name("ac3");
    if (!enc) return AVERROR_ENCODER_NOT_FOUND;
    a->encoder=avcodec_alloc_context3(enc);
    if (!a->encoder) return AVERROR(ENOMEM);
    a->encoder->sample_fmt=AV_SAMPLE_FMT_FLTP; a->encoder->sample_rate=48000;
    a->encoder->time_base=(AVRational){1,48000}; a->encoder->bit_rate=640000;
    int r=av_channel_layout_copy(&a->encoder->ch_layout,&a->layout);
    if (r<0) return r;
    return avcodec_open2(a->encoder,enc,NULL);
}
static int drain_encoder(Audio *a) {
    AVPacket *p=a->encoded_packet;
    int r;
    while ((r=avcodec_receive_packet(a->encoder,p))>=0) {
        int64_t time=a->base_us+av_rescale_q(p->pts+a->encoder->initial_padding,
            a->encoder->time_base,(AVRational){1,1000000});
        r=enqueue(a,p->data,p->size,time); av_packet_unref(p);
        if (r<0) break;
    }
    av_packet_unref(p);
    return r==AVERROR(EAGAIN)||r==AVERROR_EOF ? 0:r;
}
static int encode_fifo(Audio *a, int final) {
    int r=0, count=a->encoder->frame_size;
    if (count<=0) return AVERROR(EINVAL);
    while (av_audio_fifo_size(a->fifo)>=count || (final && av_audio_fifo_size(a->fifo)>0)) {
        AVFrame *f=a->encoder_frame;
        if (!f->buf[0] || f->nb_samples!=count) {
            av_frame_unref(f);
            f->format=a->encoder->sample_fmt; f->sample_rate=48000; f->nb_samples=count;
            r=av_channel_layout_copy(&f->ch_layout,&a->layout);
            if (r>=0) r=av_frame_get_buffer(f,0);
        } else {
            // The encoder may retain a reference. FFmpeg performs COW only
            // when needed; never overwrite storage still owned by the codec.
            r=av_frame_make_writable(f);
        }
        if (r>=0) {
            int n=FFMIN(count,av_audio_fifo_size(a->fifo));
            r=av_audio_fifo_read(a->fifo,(void **)f->extended_data,n);
            if (r>=0 && r!=n) r=AVERROR(EIO);
            // Full access units overwrite every sample, so only EOS padding
            // needs to be zeroed.
            if (r>=0 && n<count)
                r=av_samples_set_silence(f->extended_data,n,count-n,a->channels,f->format);
            f->pts=a->samples;
            if (r>=0) {
                r=avcodec_send_frame(a->encoder,f);
                if (r==AVERROR(EAGAIN)) {
                    r=drain_encoder(a);
                    if (r>=0) r=avcodec_send_frame(a->encoder,f);
                }
                if (r>=0) a->samples+=count;
            }
        }
        if (r<0) return r;
        if ((r=drain_encoder(a))<0) return r;
    }
    return r;
}
/* Reuse aligned conversion storage for the lifetime of the worker. The output
 * format/channel count is fixed by the sink contract, including rate switches.
 * Cap even malformed decoder frames before allocating or multiplying sizes. */
static int reserve_scratch(Audio *a, int capacity) {
    enum AVSampleFormat format=a->ac3?AV_SAMPLE_FMT_FLTP:AV_SAMPLE_FMT_S16;
    int bytes=av_samples_get_buffer_size(NULL,a->channels,capacity,format,0);
    if (bytes<0) return bytes;
    if (bytes>MAX_OUTPUT_BYTES) return AVERROR(ENOMEM);
    if (capacity<=a->scratch_capacity) return 0;
    uint8_t *next[MAX_CHANNELS]={0};
    int r=av_samples_alloc(next,NULL,a->channels,capacity,format,0);
    if (r<0) return r;
    av_freep(&a->scratch[0]);
    memcpy(a->scratch,next,sizeof(next));
    a->scratch_capacity=capacity;
    return 0;
}

static int convert(Audio *a, AVFrame *input) {
    int r;
    if (input && a->swr && (a->input_rate!=input->sample_rate ||
        a->input_format!=input->format || av_channel_layout_compare(&a->input_layout,&input->ch_layout))) {
        /* Drain delayed samples with the OLD layout/rate before replacing its matrix.
         * On seek the entire Audio context is intentionally destroyed instead. */
        do { r=convert(a,NULL); } while (r>0);
        if (r<0) return r;
        swr_free(&a->swr); av_channel_layout_uninit(&a->input_layout);
    }
    if (!a->swr) {
        if (!input) return 0;
        a->input_rate=input->sample_rate; a->input_format=input->format;
        if ((r=av_channel_layout_copy(&a->input_layout,&input->ch_layout))<0) return r;
        r=swr_alloc_set_opts2(&a->swr,&a->layout,a->ac3?AV_SAMPLE_FMT_FLTP:AV_SAMPLE_FMT_S16,
            48000,&input->ch_layout,input->format,input->sample_rate,0,NULL);
        if (r<0 || (r=swr_init(a->swr))<0) return r;
    }
    int capacity=swr_get_out_samples(a->swr,input?input->nb_samples:0);
    if (capacity<=0) return capacity;
    r=reserve_scratch(a,capacity);
    if (r<0) return r;
    uint8_t **data=a->scratch;
    int n=swr_convert(a->swr,data,capacity,input?(const uint8_t **)input->extended_data:NULL,input?input->nb_samples:0);
    r=n;
    if (n>0) {
        if (a->ac3) {
            r=av_audio_fifo_write(a->fifo,(void **)data,n);
            if (r>=0 && r!=n) r=AVERROR(EIO);
            if (r>=0) r=encode_fifo(a,0);
        } else {
            r=enqueue(a,data[0],n*a->channels*2,a->base_us+av_rescale(a->samples,1000000,48000));
            a->samples+=n;
        }
    }
    /* A positive result tells the caller to keep draining. */
    return r<0?r:n;
}
/* Finish the old timestamp segment before changing its origin. AC3 requires
 * complete 1536-sample access units, so a partial last unit is zero padded.
 * Never mix samples from both sides of a discontinuity into one unit. */
static int finish_segment(Audio *a) {
    int r;
    do { r=convert(a,NULL); } while (r>0);
    if (r<0 || !a->ac3) return r;
    if ((r=encode_fifo(a,1))<0) return r;
    r=avcodec_send_frame(a->encoder,NULL);
    if (r==AVERROR(EAGAIN)) {
        r=drain_encoder(a);
        if (r>=0) r=avcodec_send_frame(a->encoder,NULL);
    }
    if (r<0 && r!=AVERROR_EOF) return r;
    return drain_encoder(a);
}

static int convert_timed(Audio *a, AVFrame *f, int64_t fallback) {
    if (f->sample_rate<=0 || f->nb_samples<0) return AVERROR(EINVAL);
    int64_t pts=f->pts!=AV_NOPTS_VALUE ? f->pts : f->best_effort_timestamp;
    int64_t expected=0;
    if (!a->input_clock_rate) {
        a->base_us=pts!=AV_NOPTS_VALUE ? pts : fallback!=AV_NOPTS_VALUE ? fallback : 0;
        a->input_clock_base=a->base_us;
        a->input_clock_rate=f->sample_rate;
    } else {
        expected=a->input_clock_base+av_rescale(a->input_clock_samples,1000000,a->input_clock_rate);
        /* Ignore container timestamp quantization (e.g. millisecond Matroska PTS),
         * but preserve real forward/backward discontinuities instead of accumulating drift. */
        if (pts!=AV_NOPTS_VALUE && (pts>expected+5000 || pts<expected-5000)) {
            int r=finish_segment(a);
            if (r<0) return r;
            swr_free(&a->swr); av_channel_layout_uninit(&a->input_layout);
            if (a->ac3) {
                avcodec_free_context(&a->encoder);
                av_frame_unref(a->encoder_frame);
                if ((r=open_encoder(a))<0) return r;
            }
            a->base_us=pts; a->samples=0;
            a->input_clock_base=pts; a->input_clock_samples=0;
            a->input_clock_rate=f->sample_rate;
        } else if (a->input_clock_rate!=f->sample_rate) {
            /* The previous rate's exact cumulative duration is the new anchor.
             * The resampler itself drains old samples in convert(). */
            a->input_clock_base=expected; a->input_clock_samples=0;
            a->input_clock_rate=f->sample_rate;
        }
    }
    int r=convert(a,f);
    if (r>=0) a->input_clock_samples+=f->nb_samples;
    return r;
}
/* Keep decoder backpressure distinct from errors returned by the resampler,
 * FIFO or encoder; a conversion failure must never be treated as decoder EAGAIN. */
static int drain_decoder(Audio *a, int64_t fallback) {
    AVFrame *f=a->decoded_frame;
    int r;
    while ((r=avcodec_receive_frame(a->decoder,f))>=0) {
        int converted=convert_timed(a,f,fallback);
        av_frame_unref(f);
        if (converted<0) return converted;
    }
    av_frame_unref(f);
    return r==AVERROR(EAGAIN)||r==AVERROR_EOF ? 0:r;
}
JNIEXPORT jboolean JNICALL JNI(supports)(JNIEnv *env,jclass cls,jstring name) {
    if (!name) return JNI_FALSE;
    const char *s=(*env)->GetStringUTFChars(env,name,NULL);
    if (!s) return JNI_FALSE;
    int ok=avcodec_find_decoder_by_name(s)!=NULL;
    (*env)->ReleaseStringUTFChars(env,name,s); return ok;
}
JNIEXPORT jboolean JNICALL JNI(supportsAc3Encoder)(JNIEnv *env,jclass cls) {
    return avcodec_find_encoder_by_name("ac3")!=NULL;
}
JNIEXPORT jlong JNICALL JNI(create)(JNIEnv *env,jclass cls,jstring name,jbyteArray extra,jint channels,jboolean ac3) {
    if (!name || (channels!=2 && channels!=6 && channels!=8) || (ac3 && channels==8)) return 0;
    const char *s=(*env)->GetStringUTFChars(env,name,NULL); if (!s) return 0;
    const AVCodec *codec=avcodec_find_decoder_by_name(s);
    (*env)->ReleaseStringUTFChars(env,name,s); if (!codec) return 0;
    Audio *a=av_mallocz(sizeof(*a)); if (!a) return 0;
    a->channels=channels; a->ac3=ac3; a->base_us=AV_NOPTS_VALUE;
    a->last_packet_pts=AV_NOPTS_VALUE;
    av_channel_layout_default(&a->layout,channels);
    a->decoded_frame=av_frame_alloc(); a->input_packet=av_packet_alloc();
    if (!a->decoded_frame || !a->input_packet) goto fail;
    a->decoder=avcodec_alloc_context3(codec); if (!a->decoder) goto fail;
    a->decoder->pkt_timebase=(AVRational){1,1000000};
    a->decoder->thread_count=1;
    int size=extra?(*env)->GetArrayLength(env,extra):0;
    if (size>MAX_INPUT_BYTES) goto fail;
    if (size>0) {
        a->decoder->extradata=av_mallocz(size+AV_INPUT_BUFFER_PADDING_SIZE);
        if (!a->decoder->extradata) goto fail;
        a->decoder->extradata_size=size;
        (*env)->GetByteArrayRegion(env,extra,0,size,(jbyte *)a->decoder->extradata);
        if ((*env)->ExceptionCheck(env)) goto fail;
    }
    if (avcodec_open2(a->decoder,codec,NULL)<0) goto fail;
    if (ac3) {
        a->encoder_frame=av_frame_alloc(); a->encoded_packet=av_packet_alloc();
        if (!a->encoder_frame || !a->encoded_packet || open_encoder(a)<0) goto fail;
        a->fifo=av_audio_fifo_alloc(AV_SAMPLE_FMT_FLTP,channels,1536);
        if (!a->fifo) goto fail;
    }
    return (jlong)(intptr_t)a;
fail: close_audio(a); return 0;
}
JNIEXPORT jint JNICALL JNI(send)(JNIEnv *env,jclass cls,jlong handle,jobject buffer,jint size,jlong time) {
    Audio *a=ctx(handle); if (!a) return AVERROR(EINVAL);
    /* Media3 C.TIME_UNSET differs from FFmpeg AV_NOPTS_VALUE by one. */
    if (time==INT64_MIN+1) time=AV_NOPTS_VALUE;
    AVPacket *p=NULL; int r;
    if (buffer) {
        void *data=(*env)->GetDirectBufferAddress(env,buffer);
        if (size<0 || size>MAX_INPUT_BYTES || size>(*env)->GetDirectBufferCapacity(env,buffer)) return AVERROR(EINVAL);
        if (!size) return 0;
        if (!data) return AVERROR(EINVAL);
        p=a->input_packet;
        av_packet_unref(p);
        if ((r=av_new_packet(p,size))<0) return r;
        memcpy(p->data,data,size); p->pts=time;
    }
    r=avcodec_send_packet(a->decoder,p);
    if (r==AVERROR(EAGAIN)) {
        r=drain_decoder(a,a->last_packet_pts);
        if (r>=0) r=avcodec_send_packet(a->decoder,p);
    }
    if (p) av_packet_unref(p);
    if (r<0) return r;
    if (buffer) a->last_packet_pts=time;
    r=drain_decoder(a,a->last_packet_pts);
    if (r<0) return r;
    if (!buffer) return finish_segment(a);
    return 0;
}
static void consume_output(Audio *a) {
    Output *o=a->head;
    a->read_pts=o->pts; a->head=o->next; if (!a->head) a->tail=NULL;
    a->queued_bytes-=o->size; av_free(o);
}
JNIEXPORT jint JNICALL JNI(pendingOutputSize)(JNIEnv *env,jclass cls,jlong handle) {
    Audio *a=ctx(handle);
    if (!a) return AVERROR(EINVAL);
    return a->head?a->head->size:0;
}
JNIEXPORT jint JNICALL JNI(receiveInto)(JNIEnv *env,jclass cls,jlong handle,jobject destination,jint size) {
    Audio *a=ctx(handle);
    if (!a || !destination || size<0) return AVERROR(EINVAL);
    if (!a->head) return 0;
    Output *o=a->head;
    void *data=(*env)->GetDirectBufferAddress(env,destination);
    if (!data || size<o->size || size>(*env)->GetDirectBufferCapacity(env,destination))
        return AVERROR(EINVAL);
    int written=o->size;
    memcpy(data,o->data,written);
    consume_output(a);
    return written;
}
JNIEXPORT jbyteArray JNICALL JNI(receive)(JNIEnv *env,jclass cls,jlong handle) {
    Audio *a=ctx(handle); if (!a || !a->head) return NULL;
    Output *o=a->head;
    jbyteArray result=(*env)->NewByteArray(env,o->size); if (!result) return NULL;
    (*env)->SetByteArrayRegion(env,result,0,o->size,(jbyte *)o->data);
    if ((*env)->ExceptionCheck(env)) return NULL;
    consume_output(a);
    return result;
}
JNIEXPORT jlong JNICALL JNI(timestamp)(JNIEnv *env,jclass cls,jlong handle) { Audio *a=ctx(handle); return a ? a->read_pts : 0; }
JNIEXPORT void JNICALL JNI(destroy)(JNIEnv *env,jclass cls,jlong handle) { close_audio(ctx(handle)); }
