// SPDX-License-Identifier: GPL-3.0-or-later
#include "vulkanslanggeometry.h"
#include <cassert>
#include <cstdio>
#include <array>
#include <cstring>
#include <tuple>

namespace {
using libretrodroid::SlangFrameGeometry;
using libretrodroid::SlangRejectedReflection;
using libretrodroid::SlangGeometryPolicy;

// Only the Vulkan property dispatch is simulated; the admission fragment
// and cache implementation are the actual production code.
struct VkPhysicalDeviceProperties { struct { uint32_t maxImageDimension2D; } limits; };
using PFN_vkGetPhysicalDeviceProperties = void(*)(int,VkPhysicalDeviceProperties*);
using Proc = PFN_vkGetPhysicalDeviceProperties(*)(int,const char*);
unsigned lookups = 0, queries = 0, driverLimit = 8192;
bool missing = false;
void properties(int, VkPhysicalDeviceProperties* p) {
    ++queries;
    p->limits.maxImageDimension2D = driverLimit;
}
PFN_vkGetPhysicalDeviceProperties dispatch(int,const char* name) {
    assert(std::strcmp(name,"vkGetPhysicalDeviceProperties") == 0);
    ++lookups;
    return missing ? nullptr : properties;
}
PFN_vkGetPhysicalDeviceProperties otherDispatch(int instance,const char* name) {
    return dispatch(instance,name);
}
struct DeviceLimitFixture {
    using DeviceLimitKey = std::tuple<int,int,int,Proc>;
    libretrodroid::SlangDeviceLimitCache<DeviceLimitKey> deviceLimits;
    SlangRejectedReflection rejectedReflection;
    unsigned maxImageDimension = 0;
    bool errorForThisPreset = false;
    bool limit(int instance, int physicalDevice, int device, Proc getInstanceProcAddr) {
#include "slang_device_limit_under_test.h"
        return true;
    }
};
void deviceLimitContracts() {
    for (unsigned bits = 0; bits < 64; ++bits) {
        DeviceLimitFixture f;
        lookups = queries = 0;
        missing = false;
        driverLimit = 16384;
        assert(f.limit(1,2,3,dispatch));
        assert(f.maxImageDimension == 8192 && lookups == 1 && queries == 1);
        const int i = 1+bool(bits&1), p = 2+bool(bits&2), d = 3+bool(bits&4);
        const auto get = bits&8 ? otherDispatch : dispatch;
        missing = bits&16;
        driverLimit = bits&32 ? 0u : 4096u;
        const bool changed = bits&15;
        f.rejectedReflection = {1,1};
        const bool success = !changed || (!missing && driverLimit);
        for (unsigned n = 0; n < 120; ++n) assert(f.limit(i,p,d,get) == success);
        const unsigned expected = 1+(changed ? (success ? 1 : 120) : 0);
        assert(lookups == expected);
        assert(queries == 1+(missing ? 0 : expected-1));
        assert(f.maxImageDimension == (changed ? (success ? 4096u : 0u) : 8192u));
        assert(f.errorForThisPreset == !success);
        assert(f.rejectedReflection.history == (changed ? 0u : 1u));
        assert(f.rejectedReflection.feedback == (changed ? 0u : 1u));
        f.deviceLimits.reset();
        missing = false;
        driverLimit = 2048;
        f.errorForThisPreset = false;
        assert(f.limit(i,p,d,get) && f.maxImageDimension == 2048);
        assert(lookups == expected+1);
    }
    std::puts("PASS 7808 device-limit dispatch attempts across 64 state combinations");
}
struct RecordAdmission {
    static constexpr unsigned VK_NULL_HANDLE = 0;
    enum Format { VK_FORMAT_UNDEFINED, SDR, VK_FORMAT_A2B10G10R10_UNORM_PACK32,
        VK_FORMAT_R16G16B16A16_SFLOAT };
    int* chain = nullptr;
    bool errorForThisPreset = false, renderBorrowed = true, render = true;
    unsigned activeTransfer = 0, geometryCalls = 0;
    bool geometryAllowed = true;
    bool allowsGeometry(const SlangFrameGeometry&) {
        ++geometryCalls;
        return geometryAllowed;
    }
    bool admit(unsigned commands, unsigned input, Format inputFormat,
        unsigned target, Format targetFormat, unsigned borrowed) {
        const unsigned sourceWidth=320, sourceHeight=240, targetWidth=640, targetHeight=480;
        const float viewportX=0, viewportY=0;
        const unsigned viewportWidth=640, viewportHeight=480;
#include "slang_record_admission_under_test.h"
        return true;
    }
};
void recordAdmissionContracts() {
    int handle = 1;
    for (unsigned bits = 0; bits < 512; ++bits) {
        for (unsigned transfer = 0; transfer < 4; ++transfer) {
            for (unsigned in = 0; in < 4; ++in) for (unsigned out = 0; out < 4; ++out) {
                RecordAdmission f;
                f.chain = bits&1 ? &handle : nullptr;
                f.errorForThisPreset = bits&2;
                const unsigned commands = bits&4 ? 1 : 0, input = bits&8 ? 2 : 0;
                const unsigned target = bits&16 ? (bits&32 ? input : 3) : 0;
                const unsigned borrowed = bits&64 ? 4 : 0;
                f.renderBorrowed = bits&128;
                f.render = bits&256;
                f.activeTransfer = transfer;
                const bool validHandles = f.chain && !f.errorForThisPreset && commands &&
                    input && target && input != target && in && out &&
                    (borrowed ? f.renderBorrowed : f.render);
                const bool validTransfer = transfer == 0 ||
                    ((transfer == 1 || transfer == 2) && (in == 2 || in == 3) && out == 2) ||
                    (transfer == 3 && in == 3 && out == 3);
                for (bool allowed : {false,true}) {
                    f.geometryAllowed = allowed;
                    f.geometryCalls = 0;
                    assert(f.admit(commands,input,static_cast<RecordAdmission::Format>(in),
                        target,static_cast<RecordAdmission::Format>(out),borrowed) ==
                        (validHandles && validTransfer && allowed));
                    assert(f.geometryCalls == unsigned(validHandles));
                    assert(f.errorForThisPreset == bool(bits&2) && f.chain == (bits&1 ? &handle : nullptr));
                }
            }
        }
    }
    std::puts("PASS 65536 record admission states before GPU dispatch");
}
struct Fixture {
    bool errorForThisPreset = false;
    bool geometryRejected = true;
    bool sampledOnlyQueried = false, sampledOnlySupported = false;
    int* chain = nullptr;
    bool renderBorrowed = true;
    unsigned activeTransfer = 0, historyCount = 0, feedbackMask = 0;
    unsigned activeQueue = 0;
    static constexpr unsigned VK_NULL_HANDLE = 0;
    bool hasPreviousFrameTime = false;
    bool historyNeedsClear = false;
    libretrodroid::SlangRejectedReflection rejectedReflection {2, 1};
    bool presetRequested = true, geometryAllowed = true, reflectionAllowed = true;
    unsigned selectedTransfer = 1;
    unsigned maxImageDimension = 8192;
    libretrodroid::SlangFrameAdmissionCache probeAdmissionCache;
    libretrodroid::SlangDeviceLimitCache<std::array<unsigned,4>> deviceLimits;
    bool rejectsProbeSource(unsigned width, unsigned height, unsigned transfer) {
#include "slang_probe_rejection_under_test.h"
    }
    struct Graph {
        bool external = false, valid = true, reflectionValid = true;
        bool requested() const { return external; }
        bool validForAdmission() const { return !external || valid; }
        bool acceptsReflection(unsigned, unsigned) const { return reflectionValid; }
    } graphBudget;
    bool requested() const { return presetRequested; }
    bool supportsTransfer(unsigned transfer) const { return transfer == selectedTransfer; }
    bool allowsGeometry(const libretrodroid::SlangFrameGeometry&, unsigned history, unsigned feedback) const {
        return geometryAllowed && (!(history || feedback) || reflectionAllowed);
    }
    bool allowsGeometry(const libretrodroid::SlangFrameGeometry& geometry) const {
        return allowsGeometry(geometry, historyCount, feedbackMask);
    }
    bool allowsGeometry(libretrodroid::SlangFrameAdmissionCache& cache,
                        const libretrodroid::SlangFrameGeometry& geometry,
                        unsigned history, unsigned feedback) {
        return cache.allows(geometry,maxImageDimension,history,feedback,[&] {
            return allowsGeometry(geometry,history,feedback);
        });
    }
    // -1 denotes continuation to the real Vulkan device/chain construction.
    int admissionPrefix(const libretrodroid::SlangFrameGeometry* geometry, unsigned transfer,
                        unsigned instance = 1, unsigned physicalDevice = 2,
                        unsigned device = 3, unsigned getInstanceProcAddr = 4,
                        unsigned graphicsQueue = 5) {
#include "slang_admission_prefix_under_test.h"
        return -1;
    }
    int admissionPreflight(const libretrodroid::SlangFrameGeometry* geometry) {
#include "slang_admission_preflight_under_test.h"
        return -1;
    }
    bool admissionReflection(const libretrodroid::SlangFrameGeometry* geometry, unsigned transfer,
                             unsigned graphicsQueue = 5) {
#include "slang_admission_reflection_under_test.h"
    }
    void releaseGpu() { release(); }
    unsigned errors = 0, calls = 0, frees = 0;
    bool supported = false, fail = false;
    struct Query {
        Fixture* self;
        bool available = true;
        explicit operator bool() const { return available; }
        int operator()(int**, bool* out) const {
            ++self->calls;
            *out = self->supported;
            return self->fail ? 1 : 0;
        }
    } querySampledOnly{this};
    struct Free {
        Fixture* self;
        bool operator!=(std::nullptr_t) const { return true; }
        int operator()(int** ptr) const { ++self->frees; *ptr = nullptr; return 0; }
    } freeChain{this};
    void logError(const char*, int result) { if (result) ++errors; }
    bool supports() {
#include "sampled_source_under_test.h"
    }
    void release() {
#include "sampled_reset_under_test.h"
    }
};
}
int main() {
    deviceLimitContracts();
    recordAdmissionContracts();
    int handle = 1;
    for (unsigned bits = 0; bits < 64; ++bits) {
        Fixture f;
        f.chain = bits & 1u ? &handle : nullptr;
        f.renderBorrowed = bits & 2u;
        f.querySampledOnly.available = bits & 4u;
        f.errorForThisPreset = bits & 8u;
        f.supported = bits & 16u;
        f.fail = bits & 32u;
        const bool admitted = (bits & 15u) == 7u;
        const bool expected = admitted && f.supported && !f.fail;
        for (unsigned i = 0; i < 120; ++i) assert(f.supports() == expected);
        assert(f.calls == unsigned(admitted));
        assert(f.errors == unsigned(admitted && f.fail));
        // A live chain that encounters a frame error cannot use cached proof.
        f.errorForThisPreset = true;
        assert(!f.supports());
        f.release();
        assert(!f.chain && !f.sampledOnlyQueried && !f.sampledOnlySupported);
        assert(f.rejectedReflection.history == 0 && f.rejectedReflection.feedback == 0);
        assert(!f.geometryRejected && f.maxImageDimension == 0);
        assert(f.frees == unsigned(bool(bits & 1u)));
        assert(!f.supports());
        f.chain = &handle;
        f.renderBorrowed = f.querySampledOnly.available = true;
        f.errorForThisPreset = false;
        f.supported = !expected;
        f.fail = false;
        assert(f.supports() == !expected);
        assert(f.calls == unsigned(admitted)+1);
    }
    const libretrodroid::SlangFrameGeometry geometry {320,240,1920,1080,240,0,1440,1080};
    for (unsigned bits = 0; bits < 512; ++bits) {
        Fixture f;
        f.presetRequested = bits & 1u;
        f.errorForThisPreset = bits & 2u;
        f.selectedTransfer = bits & 4u ? 1u : 0u;
        f.graphBudget.external = bits & 8u;
        const auto* g = bits & 16u ? &geometry : nullptr;
        f.graphBudget.valid = bits & 32u;
        f.chain = bits & 64u ? &handle : nullptr;
        f.activeTransfer = bits & 128u ? 1u : 0u;
        f.activeQueue = 5;
        assert(f.deviceLimits.get({1,2,3,4}, [] { return 8192u; }) == 8192);
        f.geometryAllowed = bits & 256u;
        f.geometryRejected = true; // stale rejection must never leak to a new ensure.
        const bool eligible = (bits & 7u) == 5u && (!(bits & 8u) || g);
        const bool invalidGraph = eligible && (bits & 8u) && !(bits & 32u);
        const bool ready = eligible && !invalidGraph && f.chain;
        const bool retry = ready && f.activeTransfer == 1 && g && !f.geometryAllowed;
        const int expected = !eligible || invalidGraph ? 0 : !f.chain ? -1 :
            (f.activeTransfer == 1 && !retry);
        assert(f.admissionPrefix(g,1) == expected);
        assert(f.geometryRejected == retry);
        assert(f.errorForThisPreset == (bool(bits & 2u) || invalidGraph));
    }
    for (unsigned bits = 0; bits < 32; ++bits) {
        Fixture f;
        const unsigned history = bits & 1u ? 2u : 0u, feedback = bits & 2u ? 1u : 0u;
        const auto* g = bits & 4u ? &geometry : nullptr;
        f.geometryAllowed = bits & 8u;
        f.reflectionAllowed = bits & 16u;
        f.rejectedReflection = {history,feedback};
        f.geometryRejected = false;
        const bool fits = g ? f.geometryAllowed && (!(history || feedback) || f.reflectionAllowed) :
            !(history || feedback);
        assert(f.admissionPreflight(g) == (fits ? -1 : 0));
        assert(f.geometryRejected == (!fits && g));
        f.geometryRejected = false;
        f.chain = &handle;
        const std::array<unsigned,4> deviceKey {1,2,3,4};
        assert(f.deviceLimits.get(deviceKey, [] { return 8192u; }) == 8192);
        f.historyCount = history;
        f.feedbackMask = feedback;
        const bool rejected = (history || feedback) && !fits;
        assert(f.admissionReflection(g,1) == !rejected);
        assert(f.geometryRejected == (rejected && g));
        assert(f.frees == unsigned(rejected));
        assert(bool(f.chain) == !rejected);
        assert(!f.errorForThisPreset);
        assert(f.rejectedReflection.history == (rejected ? history : 0u));
        assert(f.rejectedReflection.feedback == (rejected ? feedback : 0u));
        assert(f.activeTransfer == (rejected ? 0u : 1u));
        // Every newly admitted chain clears its uninitialized history on first use.
        assert(f.historyNeedsClear == !rejected);
        assert(f.activeQueue == (rejected ? 0u : 5u));
        assert(f.maxImageDimension == 8192);
        assert(f.deviceLimits.get(deviceKey, [] { return 0u; }) == 8192);
    }
    for (unsigned bits = 0; bits < 16; ++bits) {
        Fixture f;
        f.chain = &handle;
        f.graphBudget.reflectionValid = false;
        f.historyCount = bits & 1u ? 1u : 0u;
        f.feedbackMask = bits & 2u ? 7u : 0u;
        f.geometryAllowed = bits & 4u;
        f.geometryRejected = false;
        const auto* g = bits & 8u ? &geometry : nullptr;
        assert(!f.admissionReflection(g,1));
        assert(f.errorForThisPreset && !f.geometryRejected && !f.chain && f.frees == 1);
        assert(!f.rejectedReflection.history && !f.rejectedReflection.feedback);
        assert(!f.activeQueue && !f.maxImageDimension);
        assert(f.admissionPrefix(g,1) == 0);
    }
    for (unsigned bits = 0; bits < 32; ++bits) {
        Fixture f;
        f.chain = &handle;
        f.activeQueue = 5;
        f.activeTransfer = 1;
        assert(f.deviceLimits.get({1,2,3,4}, [] { return 8192u; }) == 8192);
        for (unsigned frame = 0; frame < 120; ++frame) {
            assert(f.admissionPrefix(&geometry,1,1+bool(bits&1),2+bool(bits&2),
                3+bool(bits&4),4+bool(bits&8),5+bool(bits&16)) == (bits == 0));
            assert(!f.geometryRejected && !f.errorForThisPreset && f.chain == &handle && !f.frees);
        }
        // Incorrect identity cannot retire or poison the correct live chain.
        assert(f.admissionPrefix(&geometry,1) == 1);
        f.release();
        assert(f.activeQueue == 0 && !f.deviceLimits.matches({1,2,3,4}));
    }
    for (unsigned bits = 0; bits < 1024; ++bits) {
        Fixture f;
        f.geometryRejected = bits & 1u;
        f.errorForThisPreset = bits & 2u;
        f.selectedTransfer = bits & 4u ? 1u : 0u;
        const unsigned width = bits & 8u ? 320u : 0u;
        const unsigned height = bits & 16u ? 240u : 0u;
        f.maxImageDimension = bits & 32u ? 8192u : 0u;
        f.chain = bits & 64u ? &handle : nullptr;
        f.geometryAllowed = bits & 128u;
        f.reflectionAllowed = bits & 256u;
        const unsigned retained = bits & 512u ? 1u : 0u;
        f.historyCount = retained;
        f.rejectedReflection = {retained,0};
        const bool eligible = (bits & 63u) == 61u;
        const bool reject = eligible && (!f.geometryAllowed || (retained && !f.reflectionAllowed));
        assert(f.rejectsProbeSource(width,height,1) == reject);
        assert(f.geometryRejected == bool(bits & 1u));
        assert(f.errorForThisPreset == bool(bits & 2u));
        assert(f.frees == 0);
    }
    std::puts("PASS 64 sampled-source states (120 repeated frame queries each), 512 admission gates, 32 reflected rejection/recovery states and 1024 producer preflight states");
}
