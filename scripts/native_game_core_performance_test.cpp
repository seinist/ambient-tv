// SPDX-License-Identifier: GPL-3.0-or-later
#include "coreperformancecounters.h"
#include <cassert>
#include <cstdio>
#include <thread>

int main() {
    using namespace libretrodroid;
    CoreIntervalHistory history;
    std::array<int64_t, CoreIntervalHistory::capacity> out {};
    history.add(100, 0);
    assert(history.snapshot(100, out.data()) == 0);
    history.add(200, 100);
    history.add(600, 400);
    assert(history.snapshot(600, out.data()) == 2 && out[0] == 100 && out[1] == 400);
    assert(history.snapshot(CoreIntervalHistory::windowNs + 601, out.data()) == 0);
    history.clear();
    for (size_t i = 0; i < CoreIntervalHistory::capacity + 5; ++i)
        history.add(i + 100, i + 1);
    assert(history.snapshot(CoreIntervalHistory::capacity + 105, out.data()) == CoreIntervalHistory::capacity);
    assert(out.front() == 6 && out.back() == CoreIntervalHistory::capacity + 5);
    history.clear();
    assert(history.snapshot(100, out.data()) == 0);
    auto& counters = corePerformanceCounters();
    { CorePerformanceScope scope("AmbientGame core run"); }
    assert(counters.frames.load() == 0);
    counters.enabled.store(true);
    { CorePerformanceScope scope("AmbientGame rewind core"); }
    assert(counters.frames.load() == 0);
    { CorePerformanceScope scope("AmbientGame core run"); }
    assert(counters.frames.load() == 1);
    { CorePerformanceScope scope("AmbientGame core run"); counters.epoch.fetch_add(1); }
    assert(counters.frames.load() == 1);
    recordGameGlesDraw();
    recordGameWsiPresent(true);
    recordGameWsiPresent(false);
    recordGameWsiAcquireUnavailable();
    assert(counters.glesDraws.load() == 1 && counters.wsiAccepted.load() == 1 &&
           counters.wsiRejected.load() == 1 && counters.wsiAcquireUnavailable.load() == 1);
    using namespace std::chrono;
    recordGamePacingCheck(milliseconds(-1), milliseconds(16));
    recordGamePacingCheck(milliseconds(15), milliseconds(16));
    recordGamePacingCheck(milliseconds(16), milliseconds(16));
    recordGamePacingCheck(milliseconds(48), milliseconds(16));
    recordGamePacingCheck(milliseconds(48), milliseconds(0));
    assert(counters.pacingChecks.load() == 4 && counters.pacingLateChecks.load() == 2 &&
           counters.pacingElapsedDeadlines.load() == 4);
    counters.enabled.store(false);
    recordGamePacingCheck(milliseconds(48), milliseconds(16));
    assert(counters.pacingChecks.load() == 4);
    recordGameGlesDraw();
    assert(counters.glesDraws.load() == 1);
    // Each observed pacing event contributes one coherent snapshot of checks, late checks and elapsed deadlines.
    counters.enabled.store(true);
    counters.pacingChecks.store(0);
    counters.pacingLateChecks.store(0);
    counters.pacingElapsedDeadlines.store(0);
    std::atomic<bool> done {false};
    std::thread producer([&] {
        for (int i = 0; i < 10000; ++i)
            recordGamePacingCheck(milliseconds(48), milliseconds(16));
        done.store(true, std::memory_order_release);
    });
    do {
        const std::lock_guard<std::mutex> lock(counters.coreMutex);
        const auto checks = counters.pacingChecks.load();
        assert(checks == counters.pacingLateChecks.load());
        assert(checks * 3 == counters.pacingElapsedDeadlines.load());
    } while (!done.load(std::memory_order_acquire));
    producer.join();
    assert(counters.pacingChecks.load() == 10000);
    counters.enabled.store(false);
    std::puts("PASS: core interval history, opt-in and epoch gating, coherent renderer counters");
}
