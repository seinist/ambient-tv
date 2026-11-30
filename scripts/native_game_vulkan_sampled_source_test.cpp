// SPDX-License-Identifier: GPL-3.0-or-later
#include "vulkanslanggeometry.h"
#include <cassert>
#include <cstdio>

namespace {
struct Fixture {
    bool errorForThisPreset = false;
    bool geometryRejected = true;
    bool sampledOnlyQueried = false, sampledOnlySupported = false;
    int* chain = nullptr;
    bool renderBorrowed = true;
    unsigned activeTransfer = 0, historyCount = 0, feedbackMask = 0;
    bool hasPreviousFrameTime = false;
    libretrodroid::SlangRejectedReflection rejectedReflection {2, 1};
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
        assert(!f.geometryRejected);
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
    std::puts("PASS 64 sampled-source chain/cache states (120 repeated frame queries each)");
}
