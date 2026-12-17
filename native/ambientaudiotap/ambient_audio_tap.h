#pragma once
/*
 * libambientaudiotap.so: the in-process PCM tap of the native players, part of the APK.
 *
 * VLC (source 1) and MPV (source 2) hand their decoded output PCM to ambient_audio_pcm_v1;
 * visualizers (projectM, Shadertoy) attach as readers. The library belongs to neither: every
 * engine and visualizer module finds it with dlopen(AMBIENT_AUDIO_TAP_LIBRARY, RTLD_NOLOAD)
 * and dlsym, so no module depends on another. The audio thread never waits for a reader.
 */
#include <stddef.h>
#include <stdint.h>

#define AMBIENT_AUDIO_TAP_LIBRARY "libambientaudiotap.so"

#ifdef __cplusplus
extern "C" {
#endif

/* Producer: interleaved PCM of 1-32 channels; encoding 1 = unsigned 8 bit, 2 = signed 16 bit,
 * 4 = float. Dropped while no reader is attached or a reader holds the buffer. */
typedef void (*ambient_audio_pcm_v1_fn)(int source, const void* data, size_t frames, int channels, int encoding);
void ambient_audio_pcm_v1(int source, const void* data, size_t frames, int channels, int encoding);

/* Reader: attach once per reader; [cursor] starts at the newest frame. [max_frames] bounds the
 * frames kept per producer callback (0 = no bound beyond the ring). Returns 1 on success. */
typedef int (*ambient_audio_tap_attach_v1_fn)(int source, size_t max_frames, uint64_t* cursor);
int ambient_audio_tap_attach_v1(int source, size_t max_frames, uint64_t* cursor);

typedef void (*ambient_audio_tap_detach_v1_fn)(int source);
void ambient_audio_tap_detach_v1(int source);

/* Copies the stereo frames that arrived since [cursor] (newest last, at most [max_frames]) and
 * advances it. With [wait] 0 it returns 0 instead of waiting for a producer. */
typedef size_t (*ambient_audio_tap_read_v1_fn)(int source, float* stereo, size_t max_frames, uint64_t* cursor, int wait);
size_t ambient_audio_tap_read_v1(int source, float* stereo, size_t max_frames, uint64_t* cursor, int wait);

#ifdef __cplusplus
}
#endif
