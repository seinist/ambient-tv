/* SPDX-License-Identifier: Apache-2.0
 * Android compositor stream for players with their own AImageReader.
 * No Vulkan handles need to cross the player's module boundary.
 */
#ifndef AMBIENTSVP_ANDROID_STREAM_H
#define AMBIENTSVP_ANDROID_STREAM_H
#include <stdint.h>
#include "ambientsvp_quality.h"
#include <android/hardware_buffer.h>
typedef struct Stream AmbientSvpAndroidStream;
typedef struct { AHardwareBuffer *buffer; int fence_fd; } AmbientSvpDisplayOutput;
typedef void (*AmbientSvpSourceRelease)(void *context,int release_fd);
/* Owns a compatible Vulkan compute device. Preflights compositor RGBA
 * storage image import. Only explicit SDR8, <=1080p, nonprotected. */
AmbientSvpAndroidStream *ambient_svp_android_stream_create(uint32_t,uint32_t);
/* Optional format-specific stream: 4=BT2020 limited P010, 6=full.
 * Preflight actual RGBA16F compositor AHB before consuming input.
 * Fixed stream format; output structs and fence/lease ABI unchanged.
 * Caller sets full-range BT2020 PQ/HLG and static metadata on ASC. */
AmbientSvpAndroidStream *ambient_svp_android_stream_create_format(uint32_t,uint32_t,uint32_t);
/* Configured stream uses the same weighted motion/synthesis kernel as MPV.
 * For algorithm 23 (including preset 3 automatic), the FIRST TWO pushes
 * have count=0; subsequent pushes synthesize the earlier queued pair,
 * using the new input as future lookahead. On EOF, reset and present
 * the two caller-owned delayed originals in order instead of drain. */
AmbientSvpAndroidStream *ambient_svp_android_stream_create_quality(uint32_t,uint32_t,uint32_t,const AmbientSvpQuality *);
/* Optional preparation of an empty resident stream. Start: 1 queued,
 * 0 busy (retry), -1 failure. Poll: 1 claimed, 0 pending, -1 failure.
 * Cancel/release the job exactly once, including after a claim. No source
 * pictures or player callbacks are retained. The library must stay mapped
 * until a cancelled worker retires (Android RTLD_NODELETE). */
typedef struct StreamPrepare AmbientSvpAndroidPrepare;
int ambient_svp_android_stream_prepare_start(uint32_t,uint32_t,uint32_t,const AmbientSvpQuality *,AmbientSvpAndroidPrepare **);
int ambient_svp_android_stream_prepare_poll(AmbientSvpAndroidPrepare *,AmbientSvpAndroidStream **);
void ambient_svp_android_stream_prepare_cancel(AmbientSvpAndroidPrepare *);
/* Borrow the existing decoder buffer; acquire_fd remains caller-owned.
 * Transfer an ADDITIONAL source-picture token to the callback, even on
 * ordinary failure. Callback takes ownership of any returned sync_file.
 * The caller retains its original picture reference. First push has
 * count=0; later pushes have 1..8 phases for the previous/current pair.
 * Each successful output owns an independent AHB ref and acquire FD.
 * 0 success, -2 transient pre-submit backpressure (original acquire fence
 * returned; no GPU use, reset history and retry on the next picture),
 * -4 safe fallback (source handback fence published),
 * -5 source cannot safely be presented: drop original picture.
 * No cross-thread calls or callback reentry into the stream. */
int ambient_svp_android_stream_push(AmbientSvpAndroidStream *,AHardwareBuffer *,int,int64_t,
    uint32_t left,uint32_t top,uint32_t width,uint32_t height,void *,AmbientSvpSourceRelease,
    const float *phases,uint32_t count,AmbientSvpDisplayOutput *);
int ambient_svp_android_stream_drain(AmbientSvpAndroidStream *,const float *,uint32_t,AmbientSvpDisplayOutput *);
/* Optional allocation reuse extension, not a change to the original ABI.
 * Acquire once for a successful output before the next stream call.
 * The caller still owns its original AHB reference and producer fence.
 * The lease independently retains both; NULL means no recycling.
 * Release may run on a different thread after stream destruction.
 * Pass ownership of a positive/zero explicit consumer sync_file fd;
 * -1 discards the lease (including uncertain or repeated presentation).
 * Reuse requires both fences signaled and old Vulkan import retired.
 * Keep the library loaded until release returns. */
typedef struct OutputLease AmbientSvpOutputLease;
AmbientSvpOutputLease *ambient_svp_android_stream_lease_output(AmbientSvpAndroidStream *,AHardwareBuffer *,int);
void ambient_svp_android_output_release(AmbientSvpOutputLease *,int);
void ambient_svp_android_stream_reset(AmbientSvpAndroidStream *);
/* 1 destroyed, 0 still in flight: retain stream/library/callbacks. */
int ambient_svp_android_stream_destroy(AmbientSvpAndroidStream *);
#endif
