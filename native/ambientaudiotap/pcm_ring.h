#pragma once
#include <algorithm>
#include <array>
#include <cstring>
#include <cstdint>

// Bounded newest-frame queue of interleaved stereo float frames (L, R). Positions and counts are
// in frames. External synchronization is required; no allocation.
struct PcmRing {
    static constexpr size_t channels = 2;
    static constexpr size_t capacity = 2048; // frames
    static constexpr size_t sampleCapacity = capacity * channels;
    std::array<float, sampleCapacity> samples{};
    size_t end = 0;   // frame index
    size_t count = 0; // frames
    uint64_t sequence = 0;

    void clear() { end = count = 0; sequence = 0; }
    void append(const float* data, size_t frames) {
        if (frames > capacity) { data += (frames - capacity) * channels; frames = capacity; }
        const size_t first = std::min(frames, capacity - end);
        std::copy_n(data, first * channels, samples.data() + end * channels);
        std::copy_n(data + first * channels, (frames - first) * channels, samples.data());
        end = (end + frames) % capacity;
        count = std::min(count + frames, capacity);
        sequence += frames;
    }
    size_t copyLatest(float* output, size_t limit) const {
        const size_t size = std::min(count, limit);
        const size_t start = (end + capacity - size) % capacity;
        const size_t first = std::min(size, capacity - start);
        std::copy_n(samples.data() + start * channels, first * channels, output);
        std::copy_n(samples.data(), (size - first) * channels, output + first * channels);
        return size;
    }
    size_t drainLatest(float* output, size_t limit) {
        const size_t size = copyLatest(output, limit);
        count = 0;
        return size;
    }
    size_t readLatestSince(float* output, size_t limit, uint64_t& cursor) const {
        const size_t fresh = static_cast<size_t>(std::min<uint64_t>(sequence - cursor, capacity));
        cursor = sequence;
        return copyLatest(output, std::min(limit, fresh));
    }
};

// Format and common channel-count dispatch occur once per callback. The compiler can
// unroll/vectorize the fixed mono/stereo loops without changing floating-point semantics.
template<int Encoding>
inline float readPcmSample(const unsigned char* sample) {
    if constexpr (Encoding == 4) {
        float value;
        std::memcpy(&value, sample, sizeof(value));
        return value;
    } else if constexpr (Encoding == 2) {
        int16_t value;
        std::memcpy(&value, sample, sizeof(value));
        return value / 32768.f;
    } else {
        return (int(*sample) - 128) / 128.f;
    }
}

// MilkDrop draws several waveform modes (XY scope, spiral, double line) and custom waves from
// separate left/right channels, so keep stereo. Mono is duplicated. Front L/R stay on their
// sides; any further channels (centre, LFE, surround) are averaged and shared by both sides.
template<int Encoding, int FixedChannels>
inline void toStereo(const unsigned char* data, float* output, size_t count, int channelCount) {
    const int channels = FixedChannels ? FixedChannels : channelCount;
    const size_t stride = channels * Encoding;
    for (size_t frame = 0; frame < count; ++frame) {
        const unsigned char* in = data + frame * stride;
        float left, right;
        if (channels == 1) {
            left = right = readPcmSample<Encoding>(in);
        } else {
            left = readPcmSample<Encoding>(in);
            right = readPcmSample<Encoding>(in + Encoding);
            if (channels > 2) {
                float extra = 0.f;
                for (int ch = 2; ch < channels; ++ch) extra += readPcmSample<Encoding>(in + ch * Encoding);
                extra /= channels - 2;
                left = (left + extra) * .5f;
                right = (right + extra) * .5f;
            }
        }
        output[frame * 2] = left;
        output[frame * 2 + 1] = right;
    }
}

template<int Encoding>
inline void toStereoChannels(const unsigned char* data, float* output, size_t count, int channels) {
    if (channels == 1) toStereo<Encoding, 1>(data, output, count, channels);
    else if (channels == 2) toStereo<Encoding, 2>(data, output, count, channels);
    else toStereo<Encoding, 0>(data, output, count, channels);
}
