// SPDX-License-Identifier: GPL-3.0-or-later
#include "audiostreamrecovery.h"
#include <atomic>
#include <cassert>
#include <iostream>
#include <memory>
#include <thread>

using libretrodroid::AudioCallbackGeneration;
using libretrodroid::AudioRouteRecovery;
using libretrodroid::AudioProcessingGate;
using namespace std::chrono_literals;

struct Owner { int blocks = 0; };

static void waitFor(const std::atomic<bool>& flag) {
    while (!flag.load(std::memory_order_acquire)) std::this_thread::yield();
}

static void testGeneration() {
    auto oldOwner = std::make_unique<Owner>();
    auto old = std::make_shared<AudioCallbackGeneration<Owner>>(*oldOwner);
    std::atomic<bool> active{false}, finish{false}, retiring{false}, retired{false};
    std::thread callback([&] {
        assert(old->dispatch([&](Owner& owner) {
            active.store(true, std::memory_order_release);
            waitFor(finish);
            ++owner.blocks;
        }));
    });
    waitFor(active);
    std::thread control([&] {
        retiring.store(true, std::memory_order_release);
        old->retire();
        assert(oldOwner->blocks == 1);
        oldOwner.reset();
        retired.store(true, std::memory_order_release);
    });
    waitFor(retiring);
    assert(!retired.load(std::memory_order_acquire));
    assert(!old->dispatch([](Owner&) { assert(false); }));
    finish.store(true, std::memory_order_release);
    callback.join();
    control.join();
    assert(retired.load(std::memory_order_acquire));
    Owner replacement;
    AudioCallbackGeneration<Owner> current(replacement);
    for (int i = 0; i < 100000; ++i) {
        assert(!old->dispatch([](Owner&) { assert(false); }));
        assert(current.dispatch([](Owner& owner) { ++owner.blocks; }));
    }
    assert(replacement.blocks == 100000);
    {
        AudioProcessingGate::ControlScope controlScope(current.processingGate());
        assert(!current.dispatch([](Owner&) { assert(false); }));
        replacement.blocks = 0;
    }
    assert(current.dispatch([](Owner& owner) { assert(owner.blocks == 0); }));
    old->retire(); // idempotent after owner destruction
    current.retire();
    assert(!current.dispatch([](Owner&) { assert(false); }));
}

static void testRecoveryCadence() {
    AudioRouteRecovery recovery;
    using TimePoint = AudioRouteRecovery::TimePoint;
    const auto start = TimePoint{};
    assert(!recovery.shouldProbe(false, start));
    assert(recovery.shouldProbe(true, start));
    for (int i = 1; i < 250; ++i) assert(!recovery.shouldProbe(true, start + i * 1ms));
    assert(recovery.shouldProbe(true, start + 250ms));
    recovery.retryLater(start + 250ms);
    for (int i = 251; i < 1250; ++i) assert(!recovery.shouldProbe(true, start + i * 1ms));
    assert(!recovery.shouldProbe(false, start + 1250ms));
    assert(recovery.shouldProbe(true, start + 1250ms));
    recovery.reset();
    assert(recovery.shouldProbe(true, start + 1251ms));
    assert(!recovery.shouldProbe(true, start + 1251ms));
    recovery.retryLater(start + 1251ms);
    recovery.reset(); // explicit resume/latency change can try immediately
    assert(recovery.shouldProbe(true, start + 1252ms));
}

static void testStartFailureRecovery() {
    AudioRouteRecovery recovery;
    using TimePoint = AudioRouteRecovery::TimePoint;
    const auto now = TimePoint{};
    // InvalidState may be transient; allow two settling attempts, then reopen.
    assert(!recovery.startFailed(true, now));
    assert(!recovery.shouldProbe(true, now + 999ms));
    assert(recovery.shouldProbe(true, now + 1s));
    assert(!recovery.startFailed(true, now + 1s));
    assert(recovery.startFailed(true, now + 2s));
    assert(!recovery.shouldProbe(true, now + 2999ms));
    assert(recovery.shouldProbe(true, now + 3s));
    // A hard error immediately retires the stream; the replacement is a fresh owner.
    assert(recovery.startFailed(false, now + 3s));
    assert(!recovery.startFailed(true, now + 4s));
    recovery.started();
    assert(!recovery.startFailed(true, now + 5s));
    assert(!recovery.startFailed(true, now + 6s));
    recovery.reset();
    assert(!recovery.startFailed(true, now + 7s));
}

static void testStalledStartWatchdog() {
    AudioRouteRecovery recovery;
    const auto now = AudioRouteRecovery::TimePoint{};
    // A successful requestStart does not prove that the callback is running.
    assert(!recovery.startTimedOut(now));
    for (int i = 250; i < 5000; i += 250)
        assert(!recovery.startTimedOut(now + i * 1ms));
    assert(recovery.startTimedOut(now + 5s));
    recovery.retryLater(now + 5s);
    assert(!recovery.shouldProbe(true, now + 5999ms));
    assert(recovery.shouldProbe(true, now + 6s));
    assert(!recovery.startTimedOut(now + 6s));
    recovery.started();
    assert(!recovery.startTimedOut(now + 20s));
    recovery.reset();
    assert(!recovery.startTimedOut(now + 30s));
    assert(!recovery.startTimedOut(now + 34999ms));
    assert(recovery.startTimedOut(now + 35s));
    recovery.retired();
    assert(!recovery.startTimedOut(now + 35s)); // fresh stream, fresh deadline
    recovery.retryLater(now + 36s);
    recovery.retired();
    assert(!recovery.shouldProbe(true, now + 36999ms));
    assert(recovery.shouldProbe(true, now + 37s));
}

int main() {
    testGeneration();
    testRecoveryCadence();
    testStartFailureRecovery();
    testStalledStartWatchdog();
    std::cout << "PASS: generation retirement, 100000 stale callback rejections, replacement isolation, control exclusion, route probe cadence and retry backoff\n";
}
