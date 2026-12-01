/* SPDX-License-Identifier: Apache-2.0
 * Syntax check of the native MPV Vulkan transport against the real pinned
 * FFmpeg Vulkan public structs and system Vulkan headers. MPV functions
 * are declarations only; a full renderer build and device test are separate.
 */
#include <stdint.h>
#include <stdbool.h>
#include <dlfcn.h>
#include <libavutil/hwcontext_vulkan.h>
#include <libavutil/frame.h>
#include <libavutil/hdr_dynamic_metadata.h>
enum { IMGFMT_VULKAN=1, MP_IMGFIELD_INTERLACED=1 };
#define MP_NOPTS_VALUE (-1e20)
enum { PL_COLOR_SYSTEM_BT_601=1,PL_COLOR_SYSTEM_BT_709,PL_COLOR_SYSTEM_RGB,PL_COLOR_SYSTEM_BT_2020_NC,PL_COLOR_SYSTEM_DOLBYVISION };
enum { PL_COLOR_LEVELS_LIMITED=1,PL_COLOR_LEVELS_FULL };
enum { PL_CHROMA_UNKNOWN=0,PL_CHROMA_LEFT,PL_CHROMA_CENTER,PL_CHROMA_TOP_LEFT };
enum { PL_COLOR_TRC_UNKNOWN=0,PL_COLOR_TRC_PQ,PL_COLOR_TRC_HLG };
enum { PL_COLOR_PRIM_BT_2020=1 };
enum { PL_ALPHA_NONE=3 };
struct pl_bit_encoding { int sample_depth,color_depth,bit_shift; };
struct mp_ff_side_data { int type; AVBufferRef *buf; };
struct pl_hdr_metadata { float min_luma,max_luma,scene_max[3],scene_avg,max_pq_y,avg_pq_y; struct { float target_luma; } ootf; };
struct pl_av_hdr_metadata { const AVDynamicHDRPlus *dhp; };
void pl_map_hdr_metadata(struct pl_hdr_metadata *,const struct pl_av_hdr_metadata *);
bool pl_hdr_metadata_equal(const struct pl_hdr_metadata *,const struct pl_hdr_metadata *);
struct mp_image {
    int imgfmt,w,h,fields;
    double pts,pkt_duration,nominal_fps;
    AVBufferRef *hwctx,*film_grain,*dovi;
    struct mp_ff_side_data *ff_side_data;
    int num_ff_side_data;
    struct mp_image *enhancement_layer;
    bool ambient_svp_hdr_generated;
    struct {
        struct { int x0,y0,x1,y1; } crop;
        struct { int sys,levels,alpha; struct pl_bit_encoding bits; } repr;
        struct { int transfer,primaries; struct pl_hdr_metadata hdr; } color;
        int chroma_location;
    } params;
};
void mp_image_unrefp(struct mp_image **);
struct mp_image *mp_image_new_ref(struct mp_image *);
AVFrame *mp_image_to_av_frame(struct mp_image *);
struct mp_image *mp_image_from_av_frame(AVFrame *);
void mp_image_set_size(struct mp_image *,int,int);
void mp_image_copy_attributes(struct mp_image *,struct mp_image *);
#include "../adapters/svp_mpv_vulkan.h"
// Keep entry points checked with the actual expected types.
void svp_mpv_compile_entrypoints(void *lib,struct mp_image *img)
{
    int mode;
    if(!svp_vk_eligible_mode(img,&mode))return;
    struct svp_vk_mpv *s=svp_vk_new_admitted(lib,img,mode,24,60,NULL);
    if (!s) return;
    if (svp_vk_feed_admitted(s,img,mode)) svp_vk_eof(s);
    struct mp_image *out=svp_vk_take_output(s);
    mp_image_unrefp(&out);
    svp_vk_destroy_state(s);
}

#ifdef SVP_METADATA_TEST
#include <assert.h>
#include <stddef.h>
static unsigned header_allocs,header_frees,header_unrefs;
AVFrame *av_frame_alloc(void)
{
    header_allocs++;
    return calloc(1,sizeof(AVFrame));
}
void av_frame_unref(AVFrame *frame)
{
    assert(frame);
    header_unrefs++;
    memset(frame,0,sizeof(*frame));
}
void av_frame_free(AVFrame **frame)
{
    if (!*frame) return;
    av_frame_unref(*frame);
    free(*frame);*frame=NULL;header_frees++;
}
static void test_output_headers(void)
{
    struct svp_vk_mpv s={0};
    AVFrame *frames[SVP_VK_JOBS*SVP_VK_PHASES+1];
    const unsigned capacity=SVP_VK_JOBS*SVP_VK_PHASES;
    for (unsigned i=0;i<=capacity;i++) {
        frames[i]=svp_vk_output_header_get(&s);
        assert(frames[i]);
        frames[i]->width=1920;
        frames[i]->data[0]=(uint8_t *)&s;
    }
    AVFrame *last=frames[capacity-1];
    for (unsigned i=0;i<=capacity;i++) {
        svp_vk_output_header_put(&s,&frames[i]);
        assert(!frames[i]);
    }
    assert(s.output_header_count==capacity&&header_allocs==capacity+1&&header_frees==1);
    AVFrame *reused=svp_vk_output_header_get(&s);
    assert(reused==last&&!reused->data[0]&&!reused->width);
    assert(s.output_header_count==capacity-1&&!s.output_headers[capacity-1]);
    svp_vk_output_header_put(&s,&reused);
    svp_vk_output_header_put(&s,&reused);
    assert(s.output_header_count==capacity&&header_allocs==capacity+1);
    svp_vk_output_headers_clear(&s);
    svp_vk_output_headers_clear(&s);
    assert(!s.output_header_count&&header_frees==header_allocs);
    for (unsigned i=0;i<capacity;i++) assert(!s.output_headers[i]);
}
static struct mp_image *fixture_images[2];
static AVVkFrame fixture_vkframes[2];
static unsigned fixture_conversions,fixture_views;
static void fixture_lock(AVHWFramesContext *fc,AVVkFrame *frame){(void)fc;(void)frame;}
AVFrame *mp_image_to_av_frame(struct mp_image *img)
{
    unsigned i=img==fixture_images[0]?0:1;
    assert(img==fixture_images[i]);
    AVFrame *frame=av_frame_alloc();
    if (frame) {
        fixture_conversions++;
        frame->hw_frames_ctx=img->hwctx;
        frame->data[0]=(uint8_t *)&fixture_vkframes[i];
    }
    return frame;
}
static VKAPI_ATTR VkResult VKAPI_CALL fixture_create_view(VkDevice device,
    const VkImageViewCreateInfo *info,const VkAllocationCallbacks *allocator,VkImageView *view)
{
    (void)device;(void)allocator;
    assert(info->format==VK_FORMAT_R8G8B8A8_UNORM);
    *view=(VkImageView)(uintptr_t)(++fixture_views);
    return VK_SUCCESS;
}
static void test_input_pair(void)
{
    AVVulkanFramesContext vfc={0};
    vfc.format[0]=VK_FORMAT_R8G8B8A8_UNORM;
    vfc.lock_frame=fixture_lock;vfc.unlock_frame=fixture_lock;
    AVHWFramesContext fc={.sw_format=AV_PIX_FMT_RGBA,.hwctx=&vfc};
    AVBufferRef hw={.data=(uint8_t *)&fc};
    struct mp_image a={.hwctx=&hw},b={.hwctx=&hw};
    a.params.repr.sys=b.params.repr.sys=PL_COLOR_SYSTEM_RGB;
    fixture_images[0]=&a;fixture_images[1]=&b;
    fixture_vkframes[0].img[0]=(VkImage)(uintptr_t)1;
    fixture_vkframes[1].img[0]=(VkImage)(uintptr_t)2;
    struct svp_vk_mpv s={.create_view=fixture_create_view};
    struct svp_vk_job j={0};
    struct svp_vk_ref refs[SVP_VK_FRAMES];
    AmbientSvpVkPicture src[4];
    struct mp_image *inputs[4]={&a,&a,&b,&a};
    assert(svp_vk_input_slot(&s,&j,inputs,refs,src,0));
    assert(svp_vk_input_slot(&s,&j,inputs,refs,src,1));
    assert(j.nframes==1&&j.nviews==1&&fixture_conversions==1&&fixture_views==1);
    assert(src[0].y==src[1].y);
    av_frame_free(&j.frames[0]);
    j=(struct svp_vk_job){0};
    inputs[1]=&b;inputs[2]=&a;inputs[3]=&b;
    for(unsigned i=0;i<4;i++)assert(svp_vk_input_slot(&s,&j,inputs,refs,src,i));
    assert(j.nframes==2&&j.nviews==2&&fixture_conversions==3&&fixture_views==3);
    assert(src[0].y!=src[1].y&&refs[0].frame!=refs[1].frame);
    assert(src[2].y==src[0].y&&src[3].y==src[1].y);
    assert(!svp_vk_input_slot(&s,&j,inputs,refs,src,4));
    for(unsigned i=0;i<j.nframes;i++)av_frame_free(&j.frames[i]);
    fixture_images[0]=fixture_images[1]=NULL;
}
static unsigned prefetch_waits;
static VkResult prefetch_status;
static VKAPI_ATTR VkResult VKAPI_CALL fixture_prefetch_wait(VkDevice device,uint32_t count,
    const VkFence *fences,VkBool32 all,uint64_t timeout)
{
    (void)device;
    assert(count==1&&fences&&all==VK_TRUE&&timeout==0);
    prefetch_waits++;
    return prefetch_status;
}
static void test_admission(void)
{
    AVVulkanFramesContext vfc={0};
    vfc.nb_layers=1;vfc.tiling=VK_IMAGE_TILING_OPTIMAL;
    vfc.usage=VK_IMAGE_USAGE_SAMPLED_BIT;
    vfc.lock_frame=fixture_lock;vfc.unlock_frame=fixture_lock;
    AVHWDeviceContext dev={.type=AV_HWDEVICE_TYPE_VULKAN},other={0};
    AVBufferRef devref={0};
    AVHWFramesContext fc={.sw_format=AV_PIX_FMT_RGBA,.format=AV_PIX_FMT_VULKAN,
        .hwctx=&vfc,.device_ctx=&dev,.device_ref=&devref,.width=128,.height=64};
    AVBufferRef hw={.data=(uint8_t *)&fc};
    struct mp_image img={.imgfmt=IMGFMT_VULKAN,.w=128,.h=64,.hwctx=&hw};
    img.params.repr.sys=PL_COLOR_SYSTEM_RGB;img.params.repr.levels=PL_COLOR_LEVELS_FULL;
    img.params.color.transfer=3; // SDR, distinct from unknown/PQ/HLG fixture values
    struct svp_vk_mpv s={.avdev=&dev,.width=128,.height=64,.mode=0,.wait_fences=fixture_prefetch_wait};
    int mode=-1;
    assert(svp_vk_eligible_mode(&img,&mode)&&mode==0);
    assert(svp_vk_matches_admitted(&s,&img,mode)&&svp_vk_matches(&s,&img));
    s.avdev=&other;assert(!svp_vk_matches_admitted(&s,&img,mode));s.avdev=&dev;
    s.width++;assert(!svp_vk_matches_admitted(&s,&img,mode));s.width--;
    s.mode=1;assert(!svp_vk_matches_admitted(&s,&img,mode));s.mode=0;
    img.params.crop.x0=1;assert(!svp_vk_matches(&s,&img));img.params.crop.x0=0;
    assert(svp_vk_matches(&s,&img));
    // A compatible new generation is retried only after the old history
    // and all outputs are drained; failures must retain the existing fallback.
    struct mp_image previous=img;
    s.previous=&previous;
    assert(!svp_vk_can_drain_transition(&s,&img,mode));
    s.width++;
    assert(svp_vk_can_drain_transition(&s,&img,mode));
    s.gpu_stalled=true;assert(!svp_vk_can_drain_transition(&s,&img,mode));s.gpu_stalled=false;
    s.capture_failed=true;assert(!svp_vk_can_drain_transition(&s,&img,mode));s.capture_failed=false;
    s.scene_pass=(AmbientSvpHdrPass *)&s;
    assert(!svp_vk_can_drain_transition(&s,&img,mode));s.scene_pass=NULL;
    s.output_count=1;assert(!svp_vk_can_drain_transition(&s,&img,mode));s.output_count=0;
    s.queued_count=1;assert(!svp_vk_can_drain_transition(&s,&img,mode));s.queued_count=0;
    struct svp_vk_job pending={0};
    s.metadata_job=&pending;assert(!svp_vk_can_drain_transition(&s,&img,mode));s.metadata_job=NULL;
    s.previous=NULL;assert(!svp_vk_can_drain_transition(&s,&img,mode));
    s.width--;
    // Full job budget must not enter the driver, even with pending metadata.
    struct svp_vk_job jobs[SVP_VK_JOBS]={0};
    s.previous=&img;s.metadata_job=&jobs[0];
    for(unsigned i=0;i<SVP_VK_JOBS;i++)s.jobs[i]=&jobs[i];
    prefetch_status=VK_TIMEOUT;
    assert(!svp_vk_can_prefetch(&s)&&!prefetch_waits);
    s.jobs[SVP_VK_JOBS-1]=NULL;
    assert(svp_vk_can_prefetch(&s)&&prefetch_waits==1);
    prefetch_status=VK_SUCCESS;
    assert(!svp_vk_can_prefetch(&s)&&prefetch_waits==2);
    prefetch_status=VK_ERROR_DEVICE_LOST;
    assert(!svp_vk_can_prefetch(&s)&&prefetch_waits==3);
    assert(s.gpu_stalled&&s.device_lost);
    assert(!svp_vk_can_prefetch(&s)&&prefetch_waits==3);
}
static unsigned loss_destroyed;
static VKAPI_ATTR void VKAPI_CALL fixture_loss_destroy(VkDevice device,VkImageView view,const VkAllocationCallbacks *allocator)
{
    (void)device;(void)allocator;
    assert(view);loss_destroyed++;
}
static void test_device_loss(void)
{
    SvpVkPoolView entries[2]={
        {.key={.view=(VkImageView)(uintptr_t)1},.current=true},
        {.key={.view=(VkImageView)(uintptr_t)2},.users=1,.current=true}
    };
    SvpVkViewLease live={entries[1].key.view,&entries[1]};
    struct svp_vk_mpv s={.output_views={.entries=entries,.capacity=2},.destroy_view=fixture_loss_destroy};
    assert(svp_vk_record_result(&s,VK_TIMEOUT)==VK_TIMEOUT&&!s.gpu_stalled);
    assert(svp_vk_record_result(&s,VK_ERROR_OUT_OF_HOST_MEMORY)==VK_ERROR_OUT_OF_HOST_MEMORY&&!s.gpu_stalled);
    s.gpu_stalled=true; // A prior bounded wait may have timed out.
    assert(svp_vk_record_result(&s,VK_ERROR_DEVICE_LOST)==VK_ERROR_DEVICE_LOST);
    assert(s.device_lost&&s.gpu_stalled&&loss_destroyed==1);
    assert(!entries[0].key.view&&!entries[1].current&&entries[1].users==1&&entries[1].key.view);
    assert(svp_vk_record_result(&s,VK_ERROR_DEVICE_LOST)==VK_ERROR_DEVICE_LOST&&loss_destroyed==1);
    svp_vk_pool_view_release(s.device,s.destroy_view,&live);
    assert(loss_destroyed==2&&!entries[1].key.view&&!live.view);
    assert(svp_vk_record_result(&s,VK_SUCCESS)==VK_SUCCESS&&s.gpu_stalled&&s.device_lost);
}
static unsigned created,destroyed;
static bool alive[100000],fail;
static VKAPI_ATTR VkResult VKAPI_CALL fixture_output_create(VkDevice device,
    const VkImageViewCreateInfo *info,const VkAllocationCallbacks *allocator,VkImageView *view)
{
    (void)device;assert(info->image && !allocator);
    if(fail)return VK_ERROR_OUT_OF_HOST_MEMORY;
    assert(++created<sizeof(alive)/sizeof(*alive));
    alive[created]=true;*view=(VkImageView)(uintptr_t)created;return VK_SUCCESS;
}
static VKAPI_ATTR void VKAPI_CALL fixture_output_destroy(VkDevice device,VkImageView view,const VkAllocationCallbacks *allocator)
{
    (void)device;assert(!allocator && alive[(uintptr_t)view]);
    alive[(uintptr_t)view]=false;destroyed++;
}
static void test_output_views(void)
{
    AVHWFramesContext own={0},foreign={0};
    AVBufferRef pool={.data=(uint8_t *)&own};
    struct svp_vk_ref writable={.fc=&own,.write=true},reader={.fc=&foreign},wrong={.fc=&foreign,.write=true};
    for(unsigned round=0;round<1000;round++){
        SvpVkPoolView storage[4]={0};
        struct svp_vk_mpv s={.output_hwframes=&pool,.output_views={.entries=storage,.capacity=4},
            .create_view=fixture_output_create,.destroy_view=fixture_output_destroy};
        struct svp_vk_job a={0},b={0};
        VkImage img=(VkImage)(uintptr_t)1;
        unsigned start=created;
        assert(!svp_vk_view(&s,&a,&wrong,img,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT));
        assert(!a.noutput_views && created==start);
        fail=true;
        assert(!svp_vk_view(&s,&a,&writable,img,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT));
        assert(!a.noutput_views && created==start);fail=false;
        VkImageView out=svp_vk_view(&s,&a,&writable,img,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
        assert(out && a.noutput_views==1 && !a.nviews);
        VkImageView in=svp_vk_view(&s,&a,&reader,img,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
        assert(in && in!=out && a.nviews==1);
        svp_vk_job_clear_views(&s,&a);
        assert(alive[(uintptr_t)out] && !alive[(uintptr_t)in] && !a.nviews && !a.noutput_views);
        assert(svp_vk_view(&s,&b,&writable,img,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT)==out);
        VkImageView in2=svp_vk_view(&s,&b,&reader,img,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT);
        assert(in2 && in2!=in && in2!=out);
        for(unsigned i=1;i<3*SVP_VK_PHASES;i++)
            assert(svp_vk_view(&s,&b,&writable,img,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT)==out);
        assert(!svp_vk_view(&s,&b,&writable,img,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT));
        assert(b.noutput_views==3*SVP_VK_PHASES && created==start+3);
        assert(svp_vk_record_result(&s,VK_ERROR_DEVICE_LOST)==VK_ERROR_DEVICE_LOST);
        assert(alive[(uintptr_t)out]);
        assert(!svp_vk_view(&s,&a,&writable,img,VK_FORMAT_R8_UNORM,VK_IMAGE_ASPECT_COLOR_BIT));
        svp_vk_job_clear_views(&s,&b);svp_vk_job_clear_views(&s,&b);
        assert(!alive[(uintptr_t)out] && !alive[(uintptr_t)in2] && created==destroyed);
    }
}
static unsigned metadata_allocs,metadata_frees;
static bool metadata_fail_alloc;
AVBufferRef *av_buffer_alloc(size_t size)
{
    if(metadata_fail_alloc)return NULL;
    AVBufferRef *ref=calloc(1,sizeof(*ref));
    if(!ref)return NULL;
    ref->data=malloc(size);
    if(!ref->data){free(ref);return NULL;}
    ref->size=size;metadata_allocs++;
    return ref;
}
void av_buffer_unref(AVBufferRef **ref)
{
    if(!*ref)return;
    free((*ref)->data);free(*ref);*ref=NULL;metadata_frees++;
}
int av_buffer_is_writable(const AVBufferRef *ref){return ref&&ref->data;}
void pl_map_hdr_metadata(struct pl_hdr_metadata *hdr,const struct pl_av_hdr_metadata *meta){
    if(meta&&meta->dhp)hdr->scene_avg=(float)meta->dhp->params[0].average_maxrgb.num/meta->dhp->params[0].average_maxrgb.den;
}
bool pl_hdr_metadata_equal(const struct pl_hdr_metadata *a,const struct pl_hdr_metadata *b)
{
    return a->min_luma==b->min_luma && a->max_luma==b->max_luma;
}
static void test_hdrplus_apply(struct mp_image *a,struct mp_image *b,
    const AVDynamicHDRPlus *expected)
{
    const AVBufferRef *source=svp_vk_hdr10plus(a);
    const AVBufferRef *other=svp_vk_hdr10plus(b);
    AVDynamicHDRPlus source_before,other_before;
    memcpy(&source_before,source->data,sizeof(source_before));
    memcpy(&other_before,other->data,sizeof(other_before));
    AVBufferRef *initial=av_buffer_alloc(sizeof(*expected));
    assert(initial);
    memcpy(initial->data,source->data,initial->size);
    struct mp_ff_side_data side={AV_FRAME_DATA_DYNAMIC_HDR_PLUS,initial};
    struct mp_image out={.ff_side_data=&side,.num_ff_side_data=1};
    out.params.color.hdr.scene_avg=.25f;
    unsigned allocs=metadata_allocs,frees=metadata_frees;
    metadata_fail_alloc=true;
    assert(!svp_vk_hdrplus_apply(&out,a,b,.5f));
    metadata_fail_alloc=false;
    assert(side.buf==initial&&out.params.color.hdr.scene_avg==.25f);
    assert(metadata_allocs==allocs&&metadata_frees==frees);
    // Fail at the late peak-grid check after partially writing the new buffer.
    AVDynamicHDRPlus *other_data=(AVDynamicHDRPlus *)other->data;
    unsigned cols=other_data->num_cols_targeted_system_display_actual_peak_luminance;
    other_data->num_cols_targeted_system_display_actual_peak_luminance=cols+1;
    assert(!svp_vk_hdrplus_apply(&out,a,b,.5f));
    other_data->num_cols_targeted_system_display_actual_peak_luminance=cols;
    assert(side.buf==initial&&out.params.color.hdr.scene_avg==.25f);
    assert(!memcmp(initial->data,&source_before,sizeof(source_before)));
    assert(metadata_allocs==allocs+1&&metadata_frees==frees+1);
    // Successful publication replaces precisely one buffer.
    assert(svp_vk_hdrplus_apply(&out,a,b,.5f));
    assert(side.buf&&side.buf->size==sizeof(*expected));
    const AVDynamicHDRPlus *actual=(const AVDynamicHDRPlus *)side.buf->data;
    assert(actual->num_windows==expected->num_windows);
    assert(actual->params[1].maxscl[0].num==expected->params[1].maxscl[0].num);
    assert(actual->params[2].center_of_ellipse_x==expected->params[2].center_of_ellipse_x);
    assert(actual->params[2].bezier_curve_anchors[0].num==expected->params[2].bezier_curve_anchors[0].num);
    assert(actual->targeted_system_display_actual_peak_luminance[1][1].num==
        expected->targeted_system_display_actual_peak_luminance[1][1].num);
    assert(out.params.color.hdr.scene_avg==(float)expected->params[0].average_maxrgb.num/
        expected->params[0].average_maxrgb.den);
    assert(metadata_allocs==allocs+2&&metadata_frees==frees+2);
    assert(!memcmp(source->data,&source_before,sizeof(source_before)));
    assert(!memcmp(other->data,&other_before,sizeof(other_before)));
    out.num_ff_side_data=0;
    assert(!svp_vk_hdrplus_apply(&out,a,b,.5f));
    assert(metadata_allocs==allocs+2&&metadata_frees==frees+2);
    av_buffer_unref(&side.buf);
}
struct dovi_fixture {
    AVDOVIMetadata metadata;
    AVDOVIRpuDataHeader header;
    AVDOVIDataMapping mapping;
    AVDOVIColorMetadata color;
};
static struct dovi_fixture make_dovi(void)
{
    struct dovi_fixture f={0};
    f.metadata.header_offset=offsetof(struct dovi_fixture,header);
    f.metadata.mapping_offset=offsetof(struct dovi_fixture,mapping);
    f.metadata.color_offset=offsetof(struct dovi_fixture,color);
    f.header.bl_bit_depth=10;f.header.disable_residual_flag=1;
    f.mapping.nlq_method_idc=AV_DOVI_NLQ_NONE;
    return f;
}
int main(void)
{
    test_output_headers();
    test_input_pair();
    test_admission();
    test_device_loss();
    test_output_views();
    SvpHdrCurve low,high,bright;
    assert(svp_hdr_curve(5000,1000,4000,1000,&low)&&low.count==0);
    assert(svp_hdr_curve(40000,1000,30000,1000,&high)&&high.count==9);
    assert(svp_hdr_curve(40000,20000,30000,1000,&bright)&&bright.count==9);
    assert(high.knee_x!=bright.knee_x&&high.knee_y!=bright.knee_y);
    for(unsigned j=1;j<high.count;j++)assert(high.anchors[j]>=high.anchors[j-1]);
    assert(!svp_hdr_curve(1000,2000,900,1000,&low));
    AVDynamicHDRPlus h={.num_windows=1},h2;
    memcpy(&h2,&h,sizeof(h));
    AVBufferRef x={.data=(uint8_t *)&h,.size=sizeof(h)},y={.data=(uint8_t *)&h2,.size=sizeof(h2)};
    struct mp_ff_side_data ax={AV_FRAME_DATA_DYNAMIC_HDR_PLUS,&x},ay={AV_FRAME_DATA_DYNAMIC_HDR_PLUS,&y};
    struct mp_image a={.ff_side_data=&ax,.num_ff_side_data=1},b={.ff_side_data=&ay,.num_ff_side_data=1};
    assert(svp_vk_hdr_metadata_same(&a,&b));
    h2.num_windows=2;assert(!svp_vk_hdr_metadata_same(&a,&b));
    h2=h;h2.targeted_system_display_actual_peak_luminance_flag=1;
    assert(!svp_vk_hdr_metadata_same(&a,&b));
    h2=h;y.size--;assert(!svp_vk_hdr_metadata_same(&a,&b));y.size++;
    b.num_ff_side_data=0;assert(!svp_vk_hdr_metadata_same(&a,&b));b.num_ff_side_data=1;
    // Three valid windows with matched topology, local geometry,
    // percentiles, OOTF anchors, saturation and peak grids.
    memset(&h,0,sizeof(h));h.itu_t_t35_country_code=0xb5;
    h.num_windows=3;h.targeted_system_display_maximum_luminance=(AVRational){1000,1};
    for(unsigned w=0;w<3;w++){
        AVHDRPlusColorTransformParams *p=&h.params[w];
        for(unsigned c=0;c<3;c++)p->maxscl[c]=(AVRational){10000,100000};
        p->average_maxrgb=(AVRational){5000,100000};
        p->fraction_bright_pixels=(AVRational){100,1000};
        p->num_distribution_maxrgb_percentiles=1;
        p->distribution_maxrgb[0]=(AVHDRPlusPercentile){99,{8000,100000}};
        p->tone_mapping_flag=1;p->knee_point_x=(AVRational){1000,4095};
        p->knee_point_y=(AVRational){1200,4095};p->num_bezier_curve_anchors=1;
        p->bezier_curve_anchors[0]=(AVRational){500,1023};
        p->color_saturation_mapping_flag=1;p->color_saturation_weight=(AVRational){8,8};
        if(w){
            p->window_upper_left_corner_x=(AVRational){20*w,127};
            p->window_upper_left_corner_y=(AVRational){8,63};
            p->window_lower_right_corner_x=(AVRational){20*w+30,127};
            p->window_lower_right_corner_y=(AVRational){50,63};
            p->center_of_ellipse_x=20*w+15;p->center_of_ellipse_y=29;
            p->semimajor_axis_internal_ellipse=10;p->semimajor_axis_external_ellipse=15;
            p->semiminor_axis_external_ellipse=8;
        }
    }
    h.targeted_system_display_actual_peak_luminance_flag=1;
    h.num_rows_targeted_system_display_actual_peak_luminance=2;
    h.num_cols_targeted_system_display_actual_peak_luminance=2;
    for(unsigned j=0;j<2;j++)for(unsigned k=0;k<2;k++)
        h.targeted_system_display_actual_peak_luminance[j][k]=(AVRational){4,15};
    memcpy(&h2,&h,sizeof(h));
    h2.params[1].maxscl[0]=(AVRational){30000,100000};
    h2.params[2].center_of_ellipse_x+=4;
    h2.params[2].bezier_curve_anchors[0]=(AVRational){700,1023};
    h2.targeted_system_display_actual_peak_luminance[1][1]=(AVRational){10,15};
    AVDynamicHDRPlus mid;
    assert(svp_hdrplus_lerp(&mid,&x,&y,.5,128,64));
    assert(!svp_hdrplus_lerp(NULL,&x,&y,.5,128,64));
    // The validation path uses exactly the same geometry, rational and
    // curve checks without materializing the full result.
    AVDynamicHDRPlus validation_out;
    for(unsigned i=0;i<=256;i++){
        double phase=i/256.0;
        assert(svp_hdrplus_can_lerp(&x,&y,phase,128,64)==
            svp_hdrplus_lerp(&validation_out,&x,&y,phase,128,64));
    }
    assert(!svp_hdrplus_can_lerp(&x,&y,NAN,128,64));
    assert(!svp_hdrplus_can_lerp(&x,&y,.5,1,64));
    assert(mid.num_windows==3 && mid.params[1].maxscl[0].num==20000);
    assert(mid.params[2].center_of_ellipse_x==h.params[2].center_of_ellipse_x+2);
    assert(mid.params[2].bezier_curve_anchors[0].num==600);
    assert(mid.targeted_system_display_actual_peak_luminance[1][1].num==7);
    a.w=b.w=128;a.h=b.h=64;
    test_hdrplus_apply(&a,&b,&mid);
    // Geometry belongs to this source pair; the output ellipse is per phase.
    struct svp_vk_hdr_track_cache cache={0};
    AVBufferRef mid_ref={.data=(uint8_t *)&mid,.size=sizeof(mid)};
    struct mp_ff_side_data mid_side={AV_FRAME_DATA_DYNAMIC_HDR_PLUS,&mid_ref};
    struct mp_image track_out={.ff_side_data=&mid_side,.num_ff_side_data=1};
    AmbientSvpHdrTrack tracks[3],expected_tracks[3];
    AmbientSvpHdrWindow aw[3],bw[3];uint32_t ac,bc;
    assert(svp_vk_hdrplus_windows(&a,aw,&ac)&&svp_vk_hdrplus_windows(&b,bw,&bc));
    assert(svp_vk_hdrplus_tracks(&cache,&a,&b,true,&track_out,tracks,3));
    assert(cache.ac==3&&!cache.bc&&!memcmp(tracks[2].a,tracks[2].b,sizeof(tracks[2].a)));
    assert(svp_vk_hdrplus_tracks(&cache,&a,&b,false,&track_out,tracks,3));
    assert(cache.bc==3);
    memset(expected_tracks,0,sizeof(expected_tracks));
    for(unsigned w=1;w<3;w++){
        memcpy(expected_tracks[w].a,aw[w].rect,sizeof(aw[w].rect));
        memcpy(expected_tracks[w].b,bw[w].rect,sizeof(bw[w].rect));
        expected_tracks[w].ellipse[0]=mid.params[w].center_of_ellipse_x;
        expected_tracks[w].ellipse[1]=mid.params[w].center_of_ellipse_y;
    }
    assert(!memcmp(tracks,expected_tracks,sizeof(tracks)));
    mid.params[2].center_of_ellipse_x++;
    assert(svp_vk_hdrplus_tracks(&cache,&a,&b,false,&track_out,tracks,3));
    assert(tracks[2].ellipse[0]==mid.params[2].center_of_ellipse_x);
    mid.params[2].center_of_ellipse_x--;
    assert(!svp_vk_hdrplus_tracks(&cache,&a,&b,false,&track_out,tracks,2));
    // A held phase must not validate the unused second source; a failed
    // partial conversion must never publish a cached count.
    cache=(struct svp_vk_hdr_track_cache){0};
    const int saved_den=h2.params[2].window_upper_left_corner_x.den;
    h2.params[2].window_upper_left_corner_x.den=0;
    assert(svp_vk_hdrplus_tracks(&cache,&a,&b,true,&track_out,tracks,3));
    assert(!svp_vk_hdrplus_tracks(&cache,&a,&b,false,&track_out,tracks,3)&&!cache.bc);
    h2.params[2].window_upper_left_corner_x.den=saved_den;
    assert(svp_vk_hdrplus_tracks(&cache,&a,&b,false,&track_out,tracks,3));
    cache=(struct svp_vk_hdr_track_cache){0};
    assert(svp_vk_hdrplus_tracks(&cache,&a,&a,false,&track_out,tracks,3)&&!cache.bc);
    h2.params[1].overlap_process_option=AV_HDR_PLUS_OVERLAP_PROCESS_LAYERING;
    assert(!svp_hdrplus_lerp(&mid,&x,&y,.5,128,64));
    h2.params[1].overlap_process_option=h.params[1].overlap_process_option;
    h2.num_cols_targeted_system_display_actual_peak_luminance=3;
    assert(!svp_hdrplus_lerp(&mid,&x,&y,.5,128,64));
    assert(!svp_hdrplus_can_lerp(&x,&y,.5,128,64));
    // Version-zero two-pass replay preserves all selected geometries and
    // old optional display descriptors, while measuring every window.
    a.w=128;a.h=64;a.params.color.transfer=PL_COLOR_TRC_PQ;a.params.color.primaries=PL_COLOR_PRIM_BT_2020;
    assert(svp_vk_scene_compatible(&a));
    AmbientSvpHdrLegacyScene legacy={.first=0,.end=2,.count=3};
    for(unsigned w=0;w<3;w++){
        legacy.windows[w].count=1;legacy.windows[w].percentages[0]=99;
        legacy.windows[w].maxscl[0]=legacy.windows[w].maxscl[1]=legacy.windows[w].maxscl[2]=1000+100*w;
        legacy.windows[w].average=500+100*w;legacy.windows[w].percentiles[0]=900+100*w;
    }
    const unsigned center=h.params[1].center_of_ellipse_x;
    // Both scene operations must preserve authored grid bytes, even on a
    // late validation failure after writing an earlier window to scratch.
    unsigned char grid_before[sizeof(h.targeted_system_display_actual_peak_luminance)];
    unsigned char mastering_before[sizeof(h.mastering_display_actual_peak_luminance)];
    memcpy(grid_before,h.targeted_system_display_actual_peak_luminance,sizeof(grid_before));
    memcpy(mastering_before,h.mastering_display_actual_peak_luminance,sizeof(mastering_before));
    assert(svp_vk_scene_legacy_metadata(&a,&legacy));
    assert(!memcmp(grid_before,h.targeted_system_display_actual_peak_luminance,sizeof(grid_before)));
    assert(!memcmp(mastering_before,h.mastering_display_actual_peak_luminance,sizeof(mastering_before)));
    assert(h.num_windows==3&&h.application_version==0&&h.targeted_system_display_actual_peak_luminance_flag);
    assert(h.params[1].center_of_ellipse_x==center&&h.params[2].average_maxrgb.num==700);
    assert(h.params[0].fraction_bright_pixels.num==0&&h.params[1].fraction_bright_pixels.num==0);
    unsigned char before[sizeof(h)];
    memcpy(before,&h,sizeof(before));
    legacy.windows[0].average=321;
    legacy.windows[1].fraction=1;
    assert(!svp_vk_scene_legacy_metadata(&a,&legacy));
    assert(!memcmp(before,&h,sizeof(before)));
    AmbientSvpHdrResult geometry_results[3]={0};
    uint32_t boxes[3][4]={{0},{2,2,16,16},{4,4,24,24}};
    unsigned char global_before[sizeof(h.params[0])];
    memcpy(global_before,&h.params[0],sizeof(global_before));
    boxes[2][2]=boxes[2][0];
    assert(!svp_vk_scene_geometry(&a,geometry_results,NULL,boxes,NULL,3));
    assert(!memcmp(before,&h,sizeof(before)));
    boxes[2][2]=24;
    boxes[2][0]=UINT32_MAX;
    assert(!svp_vk_scene_geometry(&a,geometry_results,NULL,boxes,NULL,3));
    assert(!memcmp(before,&h,sizeof(before)));
    boxes[2][0]=4;
    int32_t invalid_shifts[3][2]={{0},{0},{INT32_MIN,0}};
    assert(!svp_vk_scene_geometry(&a,geometry_results,invalid_shifts,boxes,NULL,3));
    assert(!memcmp(before,&h,sizeof(before)));
    invalid_shifts[2][0]=0;invalid_shifts[2][1]=INT32_MIN;
    assert(!svp_vk_scene_geometry(&a,geometry_results,invalid_shifts,boxes,NULL,3));
    assert(!memcmp(before,&h,sizeof(before)));
    AVHDRPlusColorTransformParams extreme=h.params[1];
    extreme.semimajor_axis_internal_ellipse=UINT16_MAX;
    extreme.semimajor_axis_external_ellipse=1;
    const uint32_t huge_ellipse[3]={UINT16_MAX,1,0};
    assert(!svp_vk_hdrplus_geometry(&extreme,128,64,1,NULL,NULL,huge_ellipse,true));
    assert(svp_vk_scene_geometry(&a,geometry_results,NULL,boxes,NULL,3));
    assert(h.params[1].window_upper_left_corner_x.num==2);
    assert(h.params[2].window_lower_right_corner_x.num==23);
    assert(!memcmp(global_before,&h.params[0],sizeof(global_before)));
    assert(!memcmp(grid_before,h.targeted_system_display_actual_peak_luminance,sizeof(grid_before)));
    assert(!memcmp(mastering_before,h.mastering_display_actual_peak_luminance,sizeof(mastering_before)));
    const uint16_t nonascending[]={600,400};
    const uint16_t invalid[]={1023,0,0,0,0,0,0,0,0,0,0,0,0,0,0};
    assert(svp_hdr_anchors_monotone(nonascending,2));
    assert(!svp_hdr_anchors_monotone(invalid,15));
    h.params[0].tone_mapping_flag=1;h.params[0].num_bezier_curve_anchors=2;
    h.params[0].bezier_curve_anchors[0]=(AVRational){600,1023};
    h.params[0].bezier_curve_anchors[1]=(AVRational){400,1023};
    h.params[0].knee_point_x=(AVRational){0,4095};
    h.params[0].knee_point_y=(AVRational){0,4095};
    assert(svp_vk_scene_compatible(&a));
    // Actual second-pass metadata mapping, including reserved values
    // and a Profile-A-style absent tone mapping target.
    memset(&h,0,sizeof(h));h.itu_t_t35_country_code=0xb5;
    h.application_version=1;h.num_windows=1;
    h.targeted_system_display_maximum_luminance=(AVRational){0,1};
    AVHDRPlusColorTransformParams *scene=&h.params[0];
    static const unsigned percentages[]={1,5,10,25,50,75,90,95,99};
    scene->num_distribution_maxrgb_percentiles=9;
    for(unsigned j=0;j<3;j++)scene->maxscl[j]=(AVRational){1000,100000};
    scene->average_maxrgb=(AVRational){500,100000};scene->fraction_bright_pixels=(AVRational){0,1000};
    for(unsigned j=0;j<9;j++)scene->distribution_maxrgb[j]=(AVHDRPlusPercentile){
        percentages[j],{j==1?0:j==2?255:500,100000}};
    a.w=128;a.h=64;a.params.color.transfer=PL_COLOR_TRC_PQ;a.params.color.primaries=PL_COLOR_PRIM_BT_2020;
    assert(svp_vk_scene_compatible(&a));
    struct svp_vk_mpv policy={.mode=1,.scene_version=1};
    policy.scene_pass=(AmbientSvpHdrPass *)&policy; /* identity only; never dereferenced */
    assert(svp_vk_dynamic_pair(&policy,&a,&a));
    policy.scene_version=0;
    assert(!svp_vk_dynamic_pair(&policy,&a,&a));
    policy.scene_version=1;policy.mode=4;
    assert(!svp_vk_dynamic_pair(&policy,&a,&a));
    policy.mode=0;assert(!svp_vk_dynamic_pair(&policy,&a,&a));
    AmbientSvpHdrSceneResult measured={.first=0,.end=2,.brightest_frame=1,
        .maxscl={1200,1100,1000},.average=600,.percentiles={100,0,255,200,400,600,800,900,1100},.fraction=321};
    assert(svp_vk_scene_metadata(&a,&measured));
    assert(scene->maxscl[0].num==1200&&scene->average_maxrgb.num==600&&scene->fraction_bright_pixels.num==321);
    assert(scene->distribution_maxrgb[2].percentile.num==255&&!scene->tone_mapping_flag&&a.ambient_svp_hdr_generated);
    scene->distribution_maxrgb[3].percentage=26;
    assert(svp_vk_scene_compatible(&a));
    assert(svp_vk_scene_metadata(&a,&measured));
    scene->distribution_maxrgb[3].percentage=10;
    assert(!svp_vk_scene_compatible(&a));
    assert(!svp_vk_scene_metadata(&a,&measured));
    struct dovi_fixture d=make_dovi(),d2;
    memcpy(&d2,&d,sizeof(d));
    x.data=(uint8_t *)&d;x.size=sizeof(d);y.data=(uint8_t *)&d2;y.size=sizeof(d2);
    ax.type=ay.type=AV_FRAME_DATA_DOVI_METADATA;
    a.dovi=&x;b.dovi=&y;
    a.params.repr.sys=b.params.repr.sys=PL_COLOR_SYSTEM_DOLBYVISION;
    assert(svp_vk_dovi_valid(&a));
    assert(svp_vk_image_mode(&a,AV_PIX_FMT_P010)==4);
    assert(svp_vk_image_mode(&a,AV_PIX_FMT_YUV420P10)==5);
    assert(svp_vk_image_mode(&a,AV_PIX_FMT_RGBAF16)==-1);
    assert(svp_vk_hdr_metadata_same(&a,&b));
    d2.header.disable_residual_flag=0;
    assert(!svp_vk_dovi_valid(&b));assert(!svp_vk_hdr_metadata_same(&a,&b));
    d2=d;d2.metadata.header_offset=SIZE_MAX;assert(!svp_vk_dovi_valid(&b));
    d2=d;d2.mapping.nlq_method_idc=AV_DOVI_NLQ_LINEAR_DZ;assert(!svp_vk_dovi_valid(&b));
    d2=d;b.enhancement_layer=&a;assert(!svp_vk_dovi_valid(&b));
    b.enhancement_layer=NULL;b.dovi=NULL;assert(!svp_vk_dovi_valid(&b));
    return 0;
}
#endif
