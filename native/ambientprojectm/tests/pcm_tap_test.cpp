#include "../native_audio_tap.h"
#include <cassert>
#include <cmath>
#include <thread>

int main() {
    const int16_t stereo[] = {32767, -32768, 16384, 16384};
    std::array<float, PcmRing::sampleCapacity> output{};
    auto& pcm = nativeAudio[1].pcm;
    ambient_projectm_pcm_v1(1, stereo, 2, 2, 2);
    assert(pcm.count == 0);
    nativeAudio[1].consumers = 1;
    ambient_projectm_pcm_v1(1, stereo, 2, 2, 2);
    assert(pcm.drainLatest(output.data(), PcmRing::capacity) == 2);
    // Left and right stay separate (no mono downmix).
    assert(std::abs(output[0] - 32767.f / 32768.f) < .0001f);
    assert(output[1] == -1.f);
    assert(output[2] == .5f && output[3] == .5f);
    assert(nativeAudio[2].pcm.count == 0);

    float ramp[3000];
    for (int i = 0; i < 3000; ++i) ramp[i] = i / 3000.f;
    ambient_projectm_pcm_v1(1, ramp, 3000, 1, 4);
    assert(pcm.count == PcmRing::capacity);
    assert(pcm.drainLatest(output.data(), 576) == 576);
    // Mono is duplicated to both channels.
    assert(output[0] == ramp[3000 - 576] && output[1] == ramp[3000 - 576]);
    assert(output[2 * 575] == ramp[2999] && output[2 * 575 + 1] == ramp[2999]);
    assert(pcm.count == 0);

    const unsigned char pcm8[] = {0, 128, 255};
    ambient_projectm_pcm_v1(1, pcm8, 3, 1, 1);
    ambient_projectm_pcm_v1(1, stereo, 2, 2, 2);
    assert(pcm.count == 5); // Accumulate across callbacks.
    nativeAudio[1].mutex.lock();
    std::thread producer([&] { ambient_projectm_pcm_v1(1, stereo, 2, 2, 2); });
    producer.join();
    nativeAudio[1].mutex.unlock();
    assert(pcm.count == 5);
    ambient_projectm_pcm_v1(1, stereo, 2, 0, 2);
    ambient_projectm_pcm_v1(1, stereo, 2, 2, 3);
    ambient_projectm_pcm_v1(5, stereo, 2, 2, 2);
    assert(pcm.drainLatest(output.data(), PcmRing::capacity) == 5);
    assert(output[0] == -1.f && output[1] == -1.f);
    assert(output[2] == 0.f && output[4] == 127.f / 128.f);
    assert(output[9] == .5f);

    // Surround: front L/R kept, remaining channels shared by both sides.
    const float surround[] = {1.f, 0.f, .5f, .5f, .5f, .5f};
    ambient_projectm_pcm_v1(1, surround, 1, 6, 4);
    assert(pcm.drainLatest(output.data(), PcmRing::capacity) == 1);
    assert(output[0] == .75f && output[1] == .25f);

    // Ring semantics in frames.
    float stereoRamp[6000];
    for (int i = 0; i < 3000; ++i) { stereoRamp[2 * i] = ramp[i]; stereoRamp[2 * i + 1] = -ramp[i]; }
    PcmRing ring;
    ring.append(stereoRamp, 2000);
    ring.append(stereoRamp + 4000, 1000);
    assert(ring.drainLatest(output.data(), PcmRing::capacity) == PcmRing::capacity);
    for (size_t i = 0; i < PcmRing::capacity; ++i) {
        assert(output[2 * i] == ramp[3000 - PcmRing::capacity + i]);
        assert(output[2 * i + 1] == -ramp[3000 - PcmRing::capacity + i]);
    }
    assert(ring.drainLatest(output.data(), PcmRing::capacity) == 0);

    // Independent renderers can read the same latest frames without consuming each other's history.
    ring.clear();
    uint64_t firstCursor = 0, secondCursor = 0;
    ring.append(stereoRamp, 1000);
    assert(ring.readLatestSince(output.data(), 576, firstCursor) == 576);
    assert(output[0] == ramp[424] && output[1] == -ramp[424]);
    assert(ring.readLatestSince(output.data(), 576, firstCursor) == 0);
    assert(ring.readLatestSince(output.data(), 576, secondCursor) == 576);
    ring.append(stereoRamp + 2000, 100);
    assert(ring.readLatestSince(output.data(), 576, firstCursor) == 100);
    assert(output[0] == ramp[1000] && output[2 * 99] == ramp[1099]);
    assert(ring.readLatestSince(output.data(), 576, secondCursor) == 100);

    pcm.clear();
    nativeAudio[1].maxFrames = 576;
    ambient_projectm_pcm_v1(1, ramp, 3000, 1, 4);
    assert(pcm.count == 576);
    assert(pcm.drainLatest(output.data(), 576) == 576);
    assert(output[0] == ramp[2424] && output[2 * 575] == ramp[2999]);
}
