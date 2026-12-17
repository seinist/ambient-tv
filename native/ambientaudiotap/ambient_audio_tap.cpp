#include "ambient_audio_tap.h"
#include "pcm_ring.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>

#ifndef AMBIENT_AUDIO_TAP_NO_JNI
#include <jni.h>
#endif

#define AMBIENT_EXPORT extern "C" __attribute__((visibility("default")))

namespace {

// One tap per native player. Never wait on a reader from an audio-output thread.
struct NativeAudioTap {
    std::atomic<int> consumers{0};
    std::mutex mutex;
    PcmRing pcm;
    size_t maxFrames = PcmRing::capacity; // Largest bound any attached reader asked for.
};

NativeAudioTap nativeAudio[3]; // 1 = VLC, 2 = MPV

bool validSource(int source) { return source >= 1 && source <= 2; }

} // namespace

AMBIENT_EXPORT void ambient_audio_pcm_v1(int source, const void* data, size_t frames, int channels, int encoding) {
    if (!validSource(source) || !data || frames == 0 || channels < 1 || channels > 32 ||
        (encoding != 1 && encoding != 2 && encoding != 4)) return;
    auto& tap = nativeAudio[source];
    if (tap.consumers.load(std::memory_order_relaxed) == 0) return;
    std::unique_lock<std::mutex> lock(tap.mutex, std::try_to_lock);
    if (!lock.owns_lock()) return;
    if (tap.consumers.load(std::memory_order_relaxed) == 0) return;
    const size_t count = std::min(frames, tap.maxFrames);
    const auto* bytes = static_cast<const unsigned char*>(data);
    const size_t stride = static_cast<size_t>(channels) * static_cast<size_t>(encoding);
    if (frames > SIZE_MAX / stride || count == 0) return;
    bytes += (frames - count) * stride;
    std::array<float, PcmRing::sampleCapacity> converted;
    if (encoding == 4) toStereoChannels<4>(bytes, converted.data(), count, channels);
    else if (encoding == 2) toStereoChannels<2>(bytes, converted.data(), count, channels);
    else toStereoChannels<1>(bytes, converted.data(), count, channels);
    tap.pcm.append(converted.data(), count);
}

AMBIENT_EXPORT int ambient_audio_tap_attach_v1(int source, size_t max_frames, uint64_t* cursor) {
    if (!validSource(source) || !cursor) return 0;
    auto& tap = nativeAudio[source];
    std::lock_guard<std::mutex> lock(tap.mutex);
    const size_t wanted = max_frames == 0 ? PcmRing::capacity : std::min(max_frames, PcmRing::capacity);
    if (tap.consumers.load(std::memory_order_relaxed) == 0) {
        // Never replay audio from before the first reader.
        tap.pcm.clear();
        tap.maxFrames = wanted;
    } else {
        tap.maxFrames = std::max(tap.maxFrames, wanted);
    }
    *cursor = tap.pcm.sequence;
    tap.consumers.fetch_add(1);
    return 1;
}

AMBIENT_EXPORT void ambient_audio_tap_detach_v1(int source) {
    if (!validSource(source)) return;
    auto& tap = nativeAudio[source];
    std::lock_guard<std::mutex> lock(tap.mutex);
    if (tap.consumers.load(std::memory_order_relaxed) > 0 && tap.consumers.fetch_sub(1) == 1)
        tap.maxFrames = PcmRing::capacity;
}

AMBIENT_EXPORT size_t ambient_audio_tap_read_v1(int source, float* stereo, size_t max_frames, uint64_t* cursor, int wait) {
    if (!validSource(source) || !stereo || !cursor || max_frames == 0) return 0;
    auto& tap = nativeAudio[source];
    std::unique_lock<std::mutex> lock(tap.mutex, std::defer_lock);
    if (wait) lock.lock();
    else if (!lock.try_lock()) return 0;
    return tap.pcm.readLatestSince(stereo, std::min(max_frames, PcmRing::capacity), *cursor);
}

#ifndef AMBIENT_AUDIO_TAP_NO_JNI
// A cursor belongs to the attaching Kotlin reader, even if another surface uses the same source.
extern "C" JNIEXPORT jlong JNICALL
Java_com_ambient_tv_ui_player_backend_NativePcmTap_nativeAttach(JNIEnv*, jobject, jint source) {
    uint64_t cursor = 0;
    return ambient_audio_tap_attach_v1(source, 0, &cursor) ? static_cast<jlong>(cursor) : -1;
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_player_backend_NativePcmTap_nativeDetach(JNIEnv*, jobject, jint source) {
    ambient_audio_tap_detach_v1(source);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_NativePcmTap_nativeRead(
        JNIEnv* env, jobject, jint source, jfloatArray output, jlongArray position) {
    if (!validSource(source) || !output || !position || env->GetArrayLength(position) != 1) return 0;
    jlong start = 0;
    env->GetLongArrayRegion(position, 0, 1, &start);
    uint64_t cursor = static_cast<uint64_t>(start);
    const jsize length = env->GetArrayLength(output);
    std::array<float, PcmRing::sampleCapacity> frames;
    const size_t count = ambient_audio_tap_read_v1(source, frames.data(),
        std::min<size_t>(PcmRing::capacity, static_cast<size_t>(length) / PcmRing::channels), &cursor, 1);
    if (count) {
        const auto end = static_cast<jlong>(cursor);
        env->SetLongArrayRegion(position, 0, 1, &end);
        env->SetFloatArrayRegion(output, 0, static_cast<jsize>(count * PcmRing::channels), frames.data());
    }
    return static_cast<jint>(count);
}
#endif
