/* SPDX-License-Identifier: Apache-2.0. Optional per-filter dynamic dependency. */
#ifndef AMBIENTSVP_LOADER_H
#define AMBIENTSVP_LOADER_H
#include "ambientsvp.h"
#include <dlfcn.h>
#include <string.h>
typedef struct {
    void *lib;
    AmbientSvp *(*create)(const AmbientSvpConfig *);
    void (*destroy)(AmbientSvp *);
    int (*reset)(AmbientSvp *);
    int (*push)(AmbientSvp *, const uint8_t *, size_t, int64_t);
    int (*push_fill)(AmbientSvp *, int64_t, void *, AmbientSvpFill);
    int (*receive)(AmbientSvp *, uint8_t *, size_t, int64_t *, int);
    int (*ready)(AmbientSvp *, int);
    int (*receive_visit)(AmbientSvp *, void *, AmbientSvpVisit, int64_t *, int);
    int (*push_ahardwarebuffer)(AmbientSvp *, struct AHardwareBuffer *, uint32_t, uint32_t, int, int64_t);
    int (*receive_ahardwarebuffer)(AmbientSvp *, struct AHardwareBuffer *, uint32_t, uint32_t, int, int *, int64_t *, int);
    int (*stats)(const AmbientSvp *, AmbientSvpStats *);
    int (*settled)(const AmbientSvp *);
    void (*bypass)(AmbientSvp *, uint32_t);
    int (*enabled)(void);
    int (*prepare_start)(const AmbientSvpConfig *, AmbientSvpPrepare **);
    int (*prepare_poll)(AmbientSvpPrepare *, AmbientSvp **);
    int (*prepare_start_warm)(const AmbientSvpConfig *, AmbientSvpPrepare **);
    int (*prepare_step)(AmbientSvpPrepare *, int64_t, void *, AmbientSvpFill, AmbientSvp **);
    void (*prepare_discontinuity)(AmbientSvpPrepare *);
    void (*prepare_cancel)(AmbientSvpPrepare *);
    /* Optional pipelined front end: all present or pipe_wrap is NULL. */
    AmbientSvpPipe *(*pipe_wrap)(AmbientSvp **, void (*)(void *), void *);
    void (*pipe_destroy)(AmbientSvpPipe *);
    int (*pipe_room)(const AmbientSvpPipe *);
    int (*pipe_push_fill)(AmbientSvpPipe *, int64_t, void *, AmbientSvpFill);
    int (*pipe_peek)(AmbientSvpPipe *);
    int (*pipe_take)(AmbientSvpPipe *, void *, AmbientSvpVisit, int64_t *, int *);
    int (*pipe_drain)(AmbientSvpPipe *);
    int (*pipe_reset)(AmbientSvpPipe *);
    int (*pipe_stats)(const AmbientSvpPipe *, AmbientSvpStats *, int *);
    /* Optional (seamless=3 warm-up); NULL with an older engine. */
    int (*pipe_peek_pts)(AmbientSvpPipe *, int64_t *);
    /* Optional parallel analysis; NULL with an older engine. */
    int (*set_parallel)(AmbientSvp *, int);
    /* Optional GPU motion search; NULL with an older engine. */
    int (*set_gpu_motion)(AmbientSvp *, int);
    /* Optional codec vectors; NULL with an older engine. */
    int (*push_hints)(AmbientSvp *, int64_t, const AmbientSvpMotionHint *, size_t);
    int (*pipe_push_hints)(AmbientSvpPipe *, int64_t, const AmbientSvpMotionHint *, size_t);
    uint64_t (*codec_vector_pairs)(void);
    /* Optional frame mode / scene blend bits in AmbientSvpConfig.scene; NULL with an older engine. */
    uint32_t (*scene_modes)(void);
} SvpApi;
/* AmbientSvpConfig.scene: sensitivity, plus frame mode and scene blend where the engine knows
 * them. An older engine rejects the extra bits, so they are only set with its marker. */
static inline uint32_t svp_scene_field(const SvpApi *api, int scene, int frames, int blend) {
    uint32_t field = (uint32_t)scene;
    if (api->scene_modes && api->scene_modes() >= 1 && frames >= 0 && frames <= 2)
        field |= (uint32_t)frames << AMBIENTSVP_SCENE_FRAME_MODE_SHIFT | (blend ? AMBIENTSVP_SCENE_BLEND : 0u);
    return field;
}
static inline int svp_load(SvpApi *api) {
    int flags = RTLD_NOW | RTLD_LOCAL;
#if defined(__ANDROID__) && defined(RTLD_NODELETE)
    // A cancelled async worker may still be compiling a driver pipeline.
    // Keep only the library mapping, not the player or its engine, alive.
    flags |= RTLD_NODELETE;
#endif
    api->lib = dlopen("libambientsvp.so", flags);
    if (!api->lib) return 0;
    uint32_t (*abi)(void) = dlsym(api->lib, "ambient_svp_abi");
#define SVP_LOAD(name) api->name = dlsym(api->lib, "ambient_svp_" #name); if (!api->name) goto fail
    SVP_LOAD(create); SVP_LOAD(destroy); SVP_LOAD(push); SVP_LOAD(receive);
    SVP_LOAD(reset);
    SVP_LOAD(stats); SVP_LOAD(bypass); SVP_LOAD(enabled);
#undef SVP_LOAD
    if (!abi || abi() != AMBIENTSVP_ABI) goto fail;
    /* Optional on older ABI-compatible engines; retain legacy packed path. */
    api->push_fill = dlsym(api->lib, "ambient_svp_push_fill");
    api->ready = dlsym(api->lib, "ambient_svp_ready");
    api->settled = dlsym(api->lib, "ambient_svp_settled");
    api->receive_visit = dlsym(api->lib, "ambient_svp_receive_visit");
    api->push_ahardwarebuffer = dlsym(api->lib, "ambient_svp_push_ahardwarebuffer");
    api->receive_ahardwarebuffer = dlsym(api->lib, "ambient_svp_receive_ahardwarebuffer");
    api->pipe_wrap = dlsym(api->lib, "ambient_svp_pipe_wrap");
    api->pipe_destroy = dlsym(api->lib, "ambient_svp_pipe_destroy");
    api->pipe_room = dlsym(api->lib, "ambient_svp_pipe_room");
    api->pipe_push_fill = dlsym(api->lib, "ambient_svp_pipe_push_fill");
    api->pipe_peek = dlsym(api->lib, "ambient_svp_pipe_peek");
    api->pipe_take = dlsym(api->lib, "ambient_svp_pipe_take");
    api->pipe_drain = dlsym(api->lib, "ambient_svp_pipe_drain");
    api->pipe_reset = dlsym(api->lib, "ambient_svp_pipe_reset");
    api->pipe_stats = dlsym(api->lib, "ambient_svp_pipe_stats");
    api->pipe_peek_pts = dlsym(api->lib, "ambient_svp_pipe_peek_pts");
    api->set_parallel = dlsym(api->lib, "ambient_svp_set_parallel");
    api->set_gpu_motion = dlsym(api->lib, "ambient_svp_set_gpu_motion");
    api->push_hints = dlsym(api->lib, "ambient_svp_push_hints");
    api->pipe_push_hints = dlsym(api->lib, "ambient_svp_pipe_push_hints");
    api->codec_vector_pairs = dlsym(api->lib, "ambient_svp_codec_vector_pairs");
    api->scene_modes = dlsym(api->lib, "ambient_svp_scene_modes");
    if (!api->pipe_destroy || !api->pipe_room || !api->pipe_push_fill || !api->pipe_peek ||
        !api->pipe_take || !api->pipe_drain || !api->pipe_reset || !api->pipe_stats)
        api->pipe_wrap = NULL;
#if defined(__ANDROID__) && defined(RTLD_NODELETE)
    api->prepare_start = dlsym(api->lib, "ambient_svp_prepare_start");
    api->prepare_poll = dlsym(api->lib, "ambient_svp_prepare_poll");
    api->prepare_cancel = dlsym(api->lib, "ambient_svp_prepare_cancel");
    api->prepare_start_warm = dlsym(api->lib, "ambient_svp_prepare_start_warm");
    api->prepare_step = dlsym(api->lib, "ambient_svp_prepare_step");
    api->prepare_discontinuity = dlsym(api->lib, "ambient_svp_prepare_discontinuity");
    if (!api->prepare_start_warm || !api->prepare_step || !api->prepare_cancel ||
        !api->prepare_start || !api->prepare_poll) {
        api->prepare_start_warm = NULL;
        api->prepare_step = NULL;
    }
    if (!api->prepare_start || !api->prepare_poll || !api->prepare_cancel) {
        api->prepare_start = NULL;
        api->prepare_poll = NULL;
        api->prepare_cancel = NULL;
    }
#endif
    return 1;
fail:
    dlclose(api->lib); memset(api, 0, sizeof(*api)); return 0;
}
static inline void svp_cancel_preparation(SvpApi *api, AmbientSvpPrepare **job) {
    if (*job) { api->prepare_cancel(*job); *job = NULL; }
}
/* 1 ready, 0 pending, -1 error. Older engines retain synchronous creation. */
static inline int svp_prepare_engine(SvpApi *api, const AmbientSvpConfig *cfg,
        AmbientSvpPrepare **job, AmbientSvp **engine, int64_t pts, void *context, AmbientSvpFill fill) {
    if (api->prepare_start_warm && api->prepare_step && fill) {
        if (!*job) {
            int rc = api->prepare_start_warm(cfg, job);
            if (rc <= 0) return rc;
        }
        int rc = api->prepare_step(*job, pts, context, fill, engine);
        if (rc != 0) svp_cancel_preparation(api, job);
        return rc;
    }
    if (!api->prepare_start) {
        *engine = api->create(cfg);
        return *engine ? 1 : -1;
    }
    if (!*job) {
        int rc = api->prepare_start(cfg, job);
        if (rc <= 0) return rc;
    }
    int rc = api->prepare_poll(*job, engine);
    if (rc != 0) svp_cancel_preparation(api, job);
    return rc;
}
#endif
