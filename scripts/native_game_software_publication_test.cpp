// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdio>
#include <vulkan/vulkan.h>

namespace {
struct Source {
    bool releasable = false;
    unsigned retireCalls = 0;
    bool retireRead(bool retired) {
        assert(retired);
        ++retireCalls;
        return releasable;
    }
};
struct Fixture {
    bool fatal = false, shutdownReady = false, softwarePresentation = false;
    bool started = false, nativeSdrWindow = false, nativeSdrDisabled = false;
    bool waitSucceeds = false;
    unsigned invalidations = 0, waits = 0, errors = 0;
    int slot = 0;
    Source input;
    Source* source = &input;
    bool hasFatalError() const { return fatal; }
    bool isStarted() const { return started; }
    void invalidateNativeFrame() { ++invalidations; }
    bool waitForSlotFrame(int&) { ++waits; return waitSucceeds; }
    bool checkFrameResult(VkResult result, const char*) {
        assert(result == VK_ERROR_INITIALIZATION_FAILED);
        ++errors;
        fatal = true;
        return false;
    }
    // -1 means the actual publication gate permitted the native path.
    int enter() {
#include "software_present_entry_under_test.h"
        return -1;
    }
    bool retire() {
#include "software_present_retire_under_test.h"
        return true;
    }
};
}
int main() {
    for (unsigned bits = 0; bits < 64; ++bits) {
        Fixture f;
        f.fatal = bits & 1u;
        f.shutdownReady = bits & 2u;
        f.softwarePresentation = bits & 4u;
        f.started = bits & 8u;
        f.nativeSdrWindow = bits & 16u;
        f.nativeSdrDisabled = bits & 32u;
        const int expected = bits & 3u ? 0 :
            (bits & 60u) == 28u ? -1 : 1;
        assert(f.enter() == expected);
        assert(f.invalidations == 1 && !f.waits && !f.input.retireCalls && !f.errors);
    }
    for (unsigned bits = 0; bits < 8; ++bits) {
        Fixture f;
        f.fatal = bits & 1u;
        f.waitSucceeds = bits & 2u;
        f.input.releasable = bits & 4u;
        const bool waited = !(bits & 1u);
        const bool retired = waited && (bits & 2u);
        const bool failedProof = retired && !(bits & 4u);
        assert(f.retire() == (bits == 6u));
        assert(f.waits == unsigned(waited));
        assert(f.input.retireCalls == unsigned(retired));
        assert(f.errors == unsigned(failedProof));
        assert(f.fatal == (bool(bits & 1u) || failedProof));
    }
    std::puts("PASS 72 production software publication entry/retirement states");
}
