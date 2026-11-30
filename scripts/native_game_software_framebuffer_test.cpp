// SPDX-License-Identifier: GPL-3.0-or-later
#include "softwareframebufferscope.h"
#include "renderers/es3/softwareahbframes.h"
#include <cassert>
#include <cerrno>
#include <fcntl.h>
#include <unistd.h>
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
    using Format = libretrodroid::SoftwareAhbPixelFormat;
    static_assert(Format::bytesPerPixel(RETRO_PIXEL_FORMAT_RGB565) == 2);
    static_assert(Format::bytesPerPixel(RETRO_PIXEL_FORMAT_XRGB8888) == 4);
    static_assert(Format::bytesPerPixel(RETRO_PIXEL_FORMAT_SCRGB_RGBA16F) == 8);
    static_assert(Format::bytesPerPixel(RETRO_PIXEL_FORMAT_HDR10_2101010) == 4);
    static_assert(Format::swapsRedBlue(RETRO_PIXEL_FORMAT_HDR10_2101010));
    static_assert(Format::bytesPerPixel(RETRO_PIXEL_FORMAT_XRGB2101010) == 0);
    assert(SoftwareMappedFrame::classifyFormat(bytes, bytes, 8, 4, 32, 8, 4, 32,
        RETRO_PIXEL_FORMAT_HDR10_2101010, RETRO_PIXEL_FORMAT_XRGB8888) == -1);
    static_assert(!Format::swapsRedBlue(RETRO_PIXEL_FORMAT_SCRGB_RGBA16F));
    static_assert(Format::swapsRedBlue(RETRO_PIXEL_FORMAT_XRGB8888));
    // Exact mapped pointer AND negotiated format must agree. A switch
    // while a lease is outstanding cannot reinterpret binary16 as XRGB.
    assert(SoftwareMappedFrame::classifyFormat(bytes, bytes, 4, 4, 32, 4, 4, 32,
        RETRO_PIXEL_FORMAT_SCRGB_RGBA16F, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F) == 1);
    assert(SoftwareMappedFrame::classifyFormat(bytes, bytes, 4, 4, 32, 4, 4, 32,
        RETRO_PIXEL_FORMAT_XRGB8888, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F) == -1);
    assert(SoftwareMappedFrame::classifyFormat(unrelated, bytes, 4, 4, 32, 4, 4, 32,
        RETRO_PIXEL_FORMAT_XRGB8888, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F) == 0);
    using Fence = libretrodroid::SoftwareProducerFence;
    assert(Fence(-1).wait(0));
    assert(!Fence(-2).wait(0));
    int fds[2] = {-1, -1};
    assert(pipe(fds) == 0);
    {
        Fence producer(fds[0]);
        assert(!producer.wait(0));
        assert(write(fds[1], "x", 1) == 1);
        assert(producer.wait(0));
    }
    errno = 0;
    assert(fcntl(fds[0], F_GETFD) == -1 && errno == EBADF);
    close(fds[1]);
    assert(pipe(fds) == 0);
    {
        Fence abandoned(fds[0]);
        close(fds[1]);
        assert(!abandoned.wait(0)); // hangup without completion is not proof
    }
    using Pool = libretrodroid::SoftwareAhbPoolPolicy;
    std::array<Pool::State, Pool::count> slots {{{20, false, true}, {20, false, true}, {0, true, false}}};
    auto choice = Pool::choose(slots, 0, 20, 64);
    assert(choice.index == 2 && choice.trim == 0); // busy slot never blocks
    slots[1].ready = true;
    choice = Pool::choose(slots, 0, 20, 64);
    assert(choice.index == 1 && choice.trim == 0); // reuse exact allocation
    slots = {{{20, false, false}, {20, true, false}, {20, true, false}}};
    choice = Pool::choose(slots, 0, 32, 64);
    assert(choice.index == 1 && choice.trim == (1u << 2)); // resize trims only safe inactive allocation
    slots[2].ready = false;
    choice = Pool::choose(slots, 0, 32, 64);
    assert(choice.index == -1 && choice.trim == 0); // never reclaim GPU-owned storage
    slots = {{{20, true, true}, {20, false, true}, {20, false, true}}};
    assert(Pool::choose(slots, 0, 20, 64).index == -1); // active source is immutable
    libretrodroid::SoftwareAhbFrames host;
    assert(!host.request(&frame, RETRO_PIXEL_FORMAT_RGB565, false));
    assert(!host.request(&frame, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F, false));
    assert(!host.finish(true) && !host.texture());
    std::puts("PASS run-scoped framebuffer publication, nested/thread isolation and exact mapped-frame validation");
}
