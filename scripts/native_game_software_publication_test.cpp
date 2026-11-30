// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdio>
#include <string>
#include <vulkan/vulkan.h>

#define LOGW(...) ((void)0)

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
struct NormalizerFixture {
    struct Shader {
        unsigned releases = 0, presets = 0;
        bool active = false;
        bool ready() const { return active; }
        std::string path;
        void releaseGpu() { ++releases; active=false; }
        void setPresetPath(const std::string& value) { path=value; ++presets; }
    } softwareNormalizer, nativeSlang;
    struct Canonical {
        unsigned closes = 0;
        bool allocated = false;
        int storage = 0;
        bool image() const { return allocated; }
        int format() const { return storage; }
        bool close(bool retired) { assert(retired); ++closes; allocated=false; return true; }
    } softwareCanonical;
    std::string softwareNormalizerPath = "/assets/software-pixel.slangp";
    unsigned softwareCanonicalWidth = 256, softwareCanonicalHeight = 384;
    unsigned nativeSlangFrame = 77, waits = 0, invalidations = 0;
    bool fatal = false, shutdownReady = false, idleSucceeds = true, fatalOnIdle = false;
    bool hasFatalError() const { return fatal; }
    bool waitForDeviceIdle() { ++waits; if (fatalOnIdle) fatal=true; return idleSucceeds; }
    void invalidateNativeFrame() { ++invalidations; }
    bool set(const std::string& path) {
#include "software_normalizer_under_test.h"
    }
    bool cleanup() {
#include "software_preset_cleanup_under_test.h"
        return true;
    }
    bool resize(unsigned width, unsigned height, int canonicalFormat) {
#include "software_canonical_resize_under_test.h"
        return true;
    }
};
struct Fixture {
    bool fatal = false, shutdownReady = false, softwarePresentation = false;
    bool started = false, nativeSdrWindow = false, nativeSdrDisabled = false;
    bool waitSucceeds = false;
    bool softwareWsiRecoveryAttempted = false, destructionSucceeds = true, fatalOnDestroy = false;
    unsigned destructions = 0;
    bool destroyNativeSdrSwapchain() {
        ++destructions;
        if (fatalOnDestroy) fatal = true;
        return destructionSucceeds;
    }
    bool recover() {
#include "software_wsi_recovery_under_test.h"
    }
    struct Shader {
        bool admitted = false, retryable = false;
        unsigned calls = 0;
        bool ensure(int, int, int, int, int, const int*, unsigned) {
            ++calls;
            return admitted;
        }
        bool retryableGeometryRejection() const { return retryable; }
        bool rejectSource = false;
        unsigned probeCalls = 0, lastWidth = 0, lastHeight = 0, lastTransfer = 0;
        bool rejectsProbeSource(unsigned width, unsigned height, unsigned transfer) {
            ++probeCalls;
            lastWidth = width; lastHeight = height; lastTransfer = transfer;
            return rejectSource;
        }
    } nativeSlang;
    VkExtent2D nativeSdrExtent {16,16};
    int instance = 0, gpu = 0, device = 0, queue = 0, geometry = 0;
    unsigned transfer = 0, disableCalls = 0, nativeOutputTransfer = 0;
    bool softwareCopyOutputActive() const noexcept {
        return softwarePresentation && !fatal && !shutdownReady &&
            nativeSdrWindow && !nativeSdrDisabled;
    }
    bool probeRejectsSource(unsigned width, unsigned height, unsigned transfer) noexcept {
#include "software_probe_preflight_under_test.h"
    }
    struct Dispatch { int getInstanceProcAddr = 0; } vk;
    bool fatalOnDisable = false;
    void disableNativeSdrSwapchain(const char*) {
        ++disableCalls;
        nativeSdrDisabled = true;
        if (fatalOnDisable) fatal = true;
    }
    int admitShader() {
#include "software_shader_admission_under_test.h"
        return -1;
    }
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
    for (unsigned bits = 0; bits < 32; ++bits) {
        Fixture f;
        f.fatal = bits & 1u;
        f.shutdownReady = bits & 2u;
        f.softwareWsiRecoveryAttempted = bits & 4u;
        f.destructionSucceeds = bits & 8u;
        f.fatalOnDestroy = bits & 16u;
        const bool admitted = !(bits & 3u);
        assert(f.recover() == (admitted && bool(bits & 8u) && !(bits & 16u)));
        assert(f.destructions == unsigned(admitted));
        assert(f.softwareWsiRecoveryAttempted == (admitted || bool(bits & 4u)));
        assert(f.nativeSdrDisabled == (admitted && bool(bits & 4u)));
    }
    Fixture stale;
    assert(stale.recover() && stale.softwareWsiRecoveryAttempted && !stale.nativeSdrDisabled);
    assert(stale.recover() && stale.nativeSdrDisabled && stale.destructions == 2);
    for (unsigned bits = 0; bits < 16; ++bits) {
        for (const std::string path : {"", "/assets/software-pixel.slangp",
                "/assets/sharp-bilinear-pq.slangp", "/assets/sharp-bilinear-hlg.slangp",
                "/assets/sharp-bilinear-scrgb.slangp", "/assets/invalid.slangp"}) {
            NormalizerFixture f;
            f.fatal = bits & 1u;
            f.shutdownReady = bits & 2u;
            f.idleSucceeds = bits & 4u;
            f.fatalOnIdle = bits & 8u;
            const bool valid = path != "/assets/invalid.slangp";
            const bool same = path == f.softwareNormalizerPath;
            const bool wait = !(bits & 3u) && valid && !same;
            const bool changed = wait && (bits & 4u) && !(bits & 8u);
            const bool expected = changed || (!(bits & 3u) && valid && same);
            assert(f.set(path) == expected);
            assert(f.waits == unsigned(wait));
            assert(f.softwareNormalizer.releases == unsigned(changed));
            assert(f.nativeSlang.releases == unsigned(changed));
            assert(f.softwareCanonical.closes == unsigned(changed));
            assert(f.softwareNormalizer.presets == unsigned(changed));
            assert(f.invalidations == unsigned(changed));
            assert(f.nativeSlangFrame == (changed ? 0u : 77u));
            assert(f.softwareCanonicalWidth == (changed ? 0u : 256u));
            assert(f.softwareCanonicalHeight == (changed ? 0u : 384u));
            assert(f.softwareNormalizerPath == (changed ? path : "/assets/software-pixel.slangp"));
        }
    }
    for (unsigned bits = 0; bits < 4; ++bits) {
        NormalizerFixture f;
        f.softwareCanonical.allocated = bits & 1u;
        f.softwareNormalizer.active = bits & 2u;
        assert(f.cleanup());
        assert(f.softwareNormalizer.releases == unsigned(bits != 0));
        assert(f.softwareCanonical.closes == unsigned(bits != 0));
        assert(!f.softwareCanonical.allocated && !f.softwareNormalizer.active);
        assert(f.softwareCanonicalWidth == (bits ? 0u : 256u));
        assert(f.softwareCanonicalHeight == (bits ? 0u : 384u));
        assert(f.cleanup());
        assert(f.softwareCanonical.closes == unsigned(bits != 0));
    }
    for (unsigned bits = 0; bits < 16; ++bits) {
        NormalizerFixture f;
        f.softwareCanonical.allocated = bits & 1u;
        f.softwareNormalizer.active = true;
        const bool changed = (bits & 1u) && (bits & 14u);
        assert(f.resize(bits & 2u ? 128u : 256u, bits & 4u ? 192u : 384u, bits & 8u ? 1 : 0));
        assert(f.nativeSlang.releases == unsigned(changed));
        assert(f.softwareNormalizer.releases == unsigned(changed));
        assert(f.softwareCanonical.closes == unsigned(changed));
        assert(f.nativeSlangFrame == (changed ? 0u : 77u));
        assert(f.softwareCanonicalWidth == (changed ? 0u : 256u));
        assert(f.softwareCanonicalHeight == (changed ? 0u : 384u));
    }
    for (unsigned bits = 0; bits < 64; ++bits) {
        Fixture f;
        f.nativeSlang.admitted = bits & 1u;
        f.nativeSlang.retryable = bits & 2u;
        f.nativeSdrExtent.width = bits & 4u ? 1920u : 16u;
        f.nativeSdrExtent.height = bits & 8u ? 1080u : 16u;
        f.fatal = bits & 16u;
        f.fatalOnDisable = bits & 32u;
        const bool admitted = bits & 1u;
        const bool retry = !admitted && (bits & 2u) && !(bits & 12u);
        const bool disable = !admitted && !retry;
        const bool fatal = (bits & 16u) || (disable && (bits & 32u));
        assert(f.admitShader() == (admitted ? -1 : !fatal));
        assert(f.nativeSlang.calls == 1 && f.disableCalls == unsigned(disable));
        assert(f.nativeSdrDisabled == disable);
        assert(f.fatal == fatal);
    }
    Fixture probe;
    probe.nativeSlang.retryable = true;
    for (unsigned frame = 0; frame < 120; ++frame) assert(probe.admitShader() == 1);
    assert(!probe.nativeSdrDisabled && probe.disableCalls == 0);
    probe.nativeSlang.admitted = true;
    assert(probe.admitShader() == -1 && probe.nativeSlang.calls == 121);
    for (unsigned bits = 0; bits < 512; ++bits) {
        Fixture f;
        f.softwarePresentation = bits & 1u;
        f.fatal = bits & 2u;
        f.shutdownReady = bits & 4u;
        f.nativeSdrWindow = bits & 8u;
        f.nativeSdrDisabled = bits & 16u;
        f.nativeOutputTransfer = bits & 32u ? 3u : 0u;
        f.nativeSdrExtent.width = bits & 64u ? 16u : 1920u;
        f.nativeSdrExtent.height = bits & 128u ? 16u : 1080u;
        f.nativeSlang.rejectSource = bits & 256u;
        const bool eligible = (bits & 255u) == 233u;
        assert(f.probeRejectsSource(2048,1024,3) == (eligible && f.nativeSlang.rejectSource));
        assert(f.nativeSlang.probeCalls == unsigned(eligible));
        if (eligible) {
            assert(f.nativeSlang.lastWidth == 2048 && f.nativeSlang.lastHeight == 1024);
            assert(f.nativeSlang.lastTransfer == 3);
        }
        assert(!f.disableCalls && !f.invalidations && !f.waits);
    }
    std::puts("PASS 285 production software publication, WSI recovery and normalizer states, 120 retryable probe frames and 512 producer preflight gates");
}
