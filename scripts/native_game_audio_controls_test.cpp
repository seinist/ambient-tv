// SPDX-License-Identifier: GPL-3.0-or-later
#include "audiocallbackcontrols.h"
#include <array>
#include <cassert>
#include <cstdio>
#include <limits>
#include <thread>
#include <vector>

using libretrodroid::AudioCallbackControls;
using libretrodroid::applyAudioCallbackVolume;

static void testSnapshots() {
    AudioCallbackControls controls;
    auto initial = controls.snapshot();
    assert(initial.speed == 1.0 && initial.volume == 1.0f && !initial.preservePitch);
    controls.setSpeed(3.0);
    controls.setVolume(0.25f);
    controls.setPreservePitch(true);
    auto captured = controls.snapshot();
    controls.setSpeed(1.0);
    controls.setVolume(0.0f);
    controls.setPreservePitch(false);
    assert(captured.speed == 3.0 && captured.volume == 0.25f && captured.preservePitch);
    auto next = controls.snapshot();
    assert(next.speed == 1.0 && next.volume == 0.0f && !next.preservePitch);

    // Fields are independent controls, not an atomic multi-setting transaction.
    // Each snapshot must contain complete scalar values even while being updated.
    std::atomic<bool> start{false};
    std::thread producer([&] {
        while (!start.load(std::memory_order_acquire)) std::this_thread::yield();
        for (int i = 0; i < 200000; ++i) {
            controls.setSpeed(i % 2 ? 2.0 : 1.0);
            controls.setVolume(i % 2 ? 0.25f : 0.0f);
            controls.setPreservePitch(i % 2 != 0);
        }
    });
    start.store(true, std::memory_order_release);
    for (int i = 0; i < 200000; ++i) {
        auto value = controls.snapshot();
        assert(value.speed == 1.0 || value.speed == 2.0);
        assert(value.volume == 0.0f || value.volume == 0.25f);
    }
    producer.join();
    next = controls.snapshot();
    assert(next.speed == 2.0 && next.volume == 0.25f && next.preservePitch);
}

static void testVolume() {
    // All signed 16-bit sample codes, distinct channels and sentinel bounds.
    std::vector<int16_t> source(65536);
    for (int i = 0; i < 65536; ++i) source[i] = static_cast<int16_t>(i - 32768);
    constexpr int16_t sentinel = 12345;
    unsigned cases = 0;
    for (float volume : {0.0f, -0.0f, 0.001f, 0.1f, 0.25f, 0.5f, 0.75f, 0.99f,
                         1.0f, 1.01f, 1.5f, 2.0f, -1.0f}) {
        std::vector<int16_t> samples(source.size() + 2, sentinel);
        std::copy(source.begin(), source.end(), samples.begin() + 1);
        applyAudioCallbackVolume(samples.data() + 1, static_cast<int32_t>(source.size() / 2), volume);
        assert(samples.front() == sentinel && samples.back() == sentinel);
        for (std::size_t i = 0; i < source.size(); ++i) {
            float value = source[i] * volume;
            value = std::clamp(value, -32768.0f, 32767.0f);
            assert(samples[i + 1] == static_cast<int16_t>(std::lrintf(value)));
            ++cases;
        }
    }
    applyAudioCallbackVolume(nullptr, 0, 0.0f);
    applyAudioCallbackVolume(nullptr, -1, 0.5f);
    std::printf("PASS: %u PCM gain samples, 200000 concurrent control snapshots\n", cases);
}

static void testInvalidControls() {
    AudioCallbackControls controls;
    controls.setSpeed(2.0);
    controls.setVolume(0.25f);
    for (double invalid : {0.0, -1.0, std::numeric_limits<double>::quiet_NaN(),
                           std::numeric_limits<double>::infinity(), -std::numeric_limits<double>::infinity()}) {
        controls.setSpeed(invalid);
        assert(controls.snapshot().speed == 2.0);
    }
    const std::array<int16_t, 4> expected{32767, -32768, 0, 1234};
    for (float invalid : {std::numeric_limits<float>::quiet_NaN(),
                          std::numeric_limits<float>::infinity(), -std::numeric_limits<float>::infinity()}) {
        controls.setVolume(invalid);
        assert(controls.snapshot().volume == 0.25f);
        auto samples = expected;
        applyAudioCallbackVolume(samples.data(), 2, invalid);
        assert(samples == expected);
    }
    controls.setSpeed(0.5);
    controls.setVolume(-1.0f);
    assert(controls.snapshot().speed == 0.5 && controls.snapshot().volume == -1.0f);
    std::puts("PASS: invalid controls preserve last valid settings and PCM");
}

static void testTimingAndBounds() {
    using namespace libretrodroid;
    for (int rate : {44100, 48000, 96000, 192000})
        assert(std::abs(audioCallbackSeconds(rate / 100, rate) - 0.01) < 1e-12);
    assert(audioCallbackSeconds(192, 0) == 0.0);
    double phase = 0.0;
    int64_t total = 0;
    for (int i = 0; i < 10000; ++i)
        total += audioFrameBudget(phase, 192, 44100.0 / 48000.0, 2048);
    assert(total == 1764000);
    assert(std::abs(phase) < 1e-6);
    assert(audioFrameBudget(phase, 192, 1e100, 2048) == 2048);
    assert(audioFrameBudget(phase, 192, std::numeric_limits<double>::infinity(), 2048) == 0);
    assert(audioFrameBudget(phase, 192, -1.0, 2048) == 0);
    assert(audioFrameBudget(phase, 192, 1.0, 0) == 0);
    assert(boundedAudioFrameCount(1e100, 2048) == 2048);
    assert(boundedAudioFrameCount(-100.0, 2048) == 0);
    assert(boundedAudioFrameCount(std::numeric_limits<double>::quiet_NaN(), 2048) == 0);
    std::puts("PASS: audio callback duration and fractional frame budget");
}

int main() {
    testTimingAndBounds();
    testSnapshots();
    testVolume();
    testInvalidControls();
}
