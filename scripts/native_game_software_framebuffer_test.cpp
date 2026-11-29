// SPDX-License-Identifier: GPL-3.0-or-later
#include "softwareframebufferscope.h"
#include "renderers/es3/softwareahbframes.h"
#include <cassert>
#include <cstdio>
#include <stdexcept>
#include <thread>
#include <type_traits>

using libretrodroid::SoftwareFramebufferScope;
using libretrodroid::SoftwareMappedFrame;
struct Fixture {
    unsigned requests = 0, finishes = 0;
    bool committed = false;
    bool throwRequest = false;
    static bool request(void* owner, retro_framebuffer* frame) {
        auto& self = *static_cast<Fixture*>(owner);
        ++self.requests;
        if (self.throwRequest) throw std::runtime_error("controlled");
        frame->width = 320;
        return true;
    }
    static void finish(void* owner, bool completed) noexcept {
        auto& self = *static_cast<Fixture*>(owner);
        ++self.finishes;
        self.committed = completed;
        retro_framebuffer frame{};
        assert(!SoftwareFramebufferScope::provide(&frame));
    }
};

int main() {
    static_assert(!std::is_copy_constructible_v<SoftwareFramebufferScope>);
    retro_framebuffer frame{};
    Fixture outer, nested, deep;
    assert(!SoftwareFramebufferScope::provide(&frame));
    {
        SoftwareFramebufferScope scope(&outer, Fixture::request, Fixture::finish);
        assert(!SoftwareFramebufferScope::provide(nullptr));
        assert(SoftwareFramebufferScope::provide(&frame) && frame.width == 320);
        std::thread other([] {
            retro_framebuffer frame{};
            assert(!SoftwareFramebufferScope::provide(&frame));
        });
        other.join();
        {
            SoftwareFramebufferScope inner(&nested, Fixture::request, Fixture::finish);
            assert(!SoftwareFramebufferScope::provide(&frame));
            {
                SoftwareFramebufferScope third(&deep, Fixture::request, Fixture::finish);
                assert(!SoftwareFramebufferScope::provide(&frame));
                third.complete();
            }
            inner.complete();
        }
        assert(!nested.requests && !nested.finishes && !deep.requests && !deep.finishes);
        outer.throwRequest = true;
        assert(!SoftwareFramebufferScope::provide(&frame));
        outer.throwRequest = false;
        assert(SoftwareFramebufferScope::provide(&frame));
        scope.complete();
    }
    assert(outer.requests == 3 && outer.finishes == 1 && outer.committed);
    assert(!SoftwareFramebufferScope::provide(&frame));
    {
        SoftwareFramebufferScope aborted(&outer, Fixture::request, Fixture::finish);
        assert(SoftwareFramebufferScope::provide(&frame));
    }
    assert(outer.finishes == 2 && !outer.committed);
    {
        SoftwareFramebufferScope disabled(nullptr, Fixture::request, Fixture::finish);
        assert(!SoftwareFramebufferScope::provide(&frame));
        disabled.complete();
    }
    assert(outer.finishes == 2);

    unsigned char bytes[128]{}, unrelated[32]{};
    auto classify = [&](const void* ptr, unsigned w = 8, unsigned h = 4, size_t pitch = 32) {
        return SoftwareMappedFrame::classify(ptr, bytes, w, h, pitch, 8, 4, 32);
    };
    assert(classify(bytes) == 1);
    assert(classify(bytes, 7) == -1);
    assert(classify(bytes, 8, 3) == -1);
    assert(classify(bytes, 8, 4, 16) == -1);
    assert(classify(bytes + 1) == -1);
    assert(classify(bytes + 127) == -1);
    assert(classify(nullptr) == 0);
    assert(classify(unrelated) == 0);
    libretrodroid::SoftwareAhbFrames host;
    assert(!host.request(&frame, RETRO_PIXEL_FORMAT_RGB565, false));
    assert(!host.finish(true) && !host.texture());
    std::puts("PASS run-scoped framebuffer publication, nested/thread isolation and exact mapped-frame validation");
}
