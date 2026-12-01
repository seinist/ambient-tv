// SPDX-License-Identifier: GPL-3.0-or-later
#include "softwareframebufferscope.h"
#include "glesvulkansource.h"
#include "renderers/es3/softwareahbframes.h"
#include <cassert>
#include <cerrno>
#include <fcntl.h>
#include <unistd.h>
#include <cstdio>
#include <stdexcept>
#include <thread>
#include <type_traits>
#include <vector>
#include <cstring>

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

static void contiguousCopyContracts() {
    using Copy = libretrodroid::SoftwareCopyFrame;
    using Format = libretrodroid::SoftwareAhbPixelFormat;
    for (int format : {RETRO_PIXEL_FORMAT_RGB565, RETRO_PIXEL_FORMAT_XRGB8888,
            RETRO_PIXEL_FORMAT_HDR10_2101010, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F}) {
        for (unsigned w : {1u, 3u, 16u, 64u}) for (unsigned h : {1u, 2u, 7u}) {
            const size_t row = w * Format::bytesPerPixel(format);
            const size_t size = row*h;
            std::vector<uint8_t> in(size+2,0), out(size+2,0xa5);
            for (size_t i=0;i<size;++i) in[1+i]=uint8_t(i*17+9);
            assert(Copy::copy(in.data()+1,w,h,row,format,out.data()+1,row));
            assert(std::memcmp(in.data()+1,out.data()+1,size)==0);
            assert(out.front()==0xa5 && out.back()==0xa5);
            const auto prior=out;
            assert(!Copy::copy(out.data()+1,w,h,row,format,out.data()+1,row));
            assert(out==prior);
        }
    }
    const uint16_t legacy[]={0x7fff,0x7c00,0x03e0,0x001f};
    uint16_t target[4]{};
    assert(Copy::copy(legacy,2,2,4,RETRO_PIXEL_FORMAT_0RGB1555,target,4));
    assert(target[0]==0xffff && target[1]==0xf800 && target[2]==0x07e0 && target[3]==0x001f);
}

static void privateStagingReuseContracts() {
    using Copy = libretrodroid::SoftwareCopyFrame;
    for (unsigned bits = 0; bits < 64; ++bits) {
        const bool privateWriter = bits & 1u, locked = bits & 2u, sameContext = bits & 4u;
        const unsigned oldW = bits & 8u ? 3u : 4u;
        const unsigned oldH = bits & 16u ? 2u : 3u;
        const int oldFormat = bits & 32u ? RETRO_PIXEL_FORMAT_RGB565 : RETRO_PIXEL_FORMAT_XRGB8888;
        assert(Copy::reusable(privateWriter,locked,sameContext,3,2,RETRO_PIXEL_FORMAT_RGB565,
                              oldW,oldH,oldFormat) == (bits == 63u));
    }
    assert(!Copy::reusable(true,true,true,0,2,RETRO_PIXEL_FORMAT_RGB565,0,2,RETRO_PIXEL_FORMAT_RGB565));
    assert(!Copy::reusable(true,true,true,3,2,-1,3,2,-1));
    std::array<uint8_t,16> first{}, second{}, staging{};
    first.fill(0x11); second.fill(0x22); staging.fill(0xaa);
    assert(Copy::copy(first.data(),3,2,8,RETRO_PIXEL_FORMAT_RGB565,staging.data(),8));
    assert(Copy::copy(second.data(),3,2,8,RETRO_PIXEL_FORMAT_RGB565,staging.data(),8));
    for (unsigned y=0;y<2;++y) {
        for (unsigned x=0;x<6;++x) assert(staging[y*8+x]==0x22);
        for (unsigned x=6;x<8;++x) assert(staging[y*8+x]==0xaa);
    }
    const auto prior = staging;
    assert(!Copy::copy(staging.data(),3,2,8,RETRO_PIXEL_FORMAT_RGB565,staging.data(),8));
    assert(staging==prior);
}

static void copiedFrameContracts() {
    using Copy = libretrodroid::SoftwareCopyFrame;
    constexpr unsigned width=3, height=2;
    constexpr size_t sourcePitch=19, destPitch=24;
    std::array<uint8_t,sourcePitch*height> source{};
    std::array<uint8_t,destPitch*height> dest{};
    const int formats[] = {RETRO_PIXEL_FORMAT_RGB565, RETRO_PIXEL_FORMAT_XRGB8888,
        RETRO_PIXEL_FORMAT_HDR10_2101010, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F};
    // An FP16 row needs 24 bytes; use a larger pitch for the direct byte-copy cases.
    std::array<uint8_t,65> raw{}, mapped{};
    for (unsigned i=0;i<raw.size();++i) raw[i]=uint8_t(i*7+1);
    for (int format : formats) {
        const auto row = width*libretrodroid::SoftwareAhbPixelFormat::bytesPerPixel(format);
        mapped.fill(0x5a);
        assert(Copy::targetFormat(format)==format);
        assert(Copy::copy(raw.data()+1,width,height,31,format,mapped.data()+1,32));
        assert(mapped[0]==0x5a);
        for(unsigned y=0;y<height;++y) {
            assert(std::memcmp(raw.data()+1+31*y,mapped.data()+1+32*y,row)==0);
            for(unsigned x=row;x<32;++x) assert(mapped[1+32*y+x]==0x5a);
        }
    }
    const uint16_t legacy[]={0x0000,0x7fff,0x7c00,0x03e0,0x001f,0xffff};
    const uint16_t converted[]={0x0000,0xffff,0xf800,0x07e0,0x001f,0xffff};
    for(unsigned y=0;y<height;++y)
        std::memcpy(source.data()+1+y*sourcePitch,legacy+y*width,width*2);
    dest.fill(0x5a);
    assert(Copy::copy(source.data()+1,width,height,sourcePitch,RETRO_PIXEL_FORMAT_0RGB1555,
                      dest.data()+1,destPitch));
    assert(Copy::targetFormat(RETRO_PIXEL_FORMAT_0RGB1555)==RETRO_PIXEL_FORMAT_RGB565);
    for(unsigned y=0;y<height;++y)
        assert(std::memcmp(dest.data()+1+y*destPitch,converted+y*width,width*2)==0);
    const auto previous=dest;
    assert(!Copy::copy(source.data(),0,height,sourcePitch,RETRO_PIXEL_FORMAT_0RGB1555,dest.data(),destPitch));
    assert(!Copy::copy(source.data(),width,height,5,RETRO_PIXEL_FORMAT_0RGB1555,dest.data(),destPitch));
    assert(!Copy::copy(source.data(),width,height,sourcePitch,RETRO_PIXEL_FORMAT_XRGB2101010,dest.data(),destPitch));
    assert(!Copy::copy(source.data(),4097,height,sourcePitch,RETRO_PIXEL_FORMAT_RGB565,dest.data(),destPitch));
    assert(!Copy::copy(source.data(),width,height,SIZE_MAX,RETRO_PIXEL_FORMAT_RGB565,dest.data(),destPitch));
    assert(!Copy::copy(RETRO_HW_FRAME_BUFFER_VALID,width,height,sourcePitch,RETRO_PIXEL_FORMAT_RGB565,dest.data(),destPitch));
    assert(!Copy::copy(source.data(),width,height,sourcePitch,RETRO_PIXEL_FORMAT_RGB565,source.data()+1,destPitch));
    assert(dest==previous);
}

int main() {
    contiguousCopyContracts();
    privateStagingReuseContracts();
    copiedFrameContracts();
    using BlitRect = libretrodroid::GlesVulkanBlitRect;
    constexpr auto top = BlitRect::source(240,false);
    constexpr auto bottom = BlitRect::source(240,true);
    static_assert(top.y0==0 && top.y1==240);
    static_assert(bottom.y0==240 && bottom.y1==0);
    // Geometry changes must crop only the current frame, not the full
    // maximum-size hardware allocation.
    constexpr auto resized = BlitRect::source(192,true);
    static_assert(resized.y0==192 && resized.y1==0);
    static_assert(!std::is_copy_constructible_v<SoftwareFramebufferScope>);
    retro_framebuffer frame{};
    Fixture outer, nested, deep;
    assert(!SoftwareFramebufferScope::active());
    assert(!SoftwareFramebufferScope::provide(&frame));
    {
        SoftwareFramebufferScope scope(&outer, Fixture::request, Fixture::finish);
        assert(SoftwareFramebufferScope::active());
        assert(!SoftwareFramebufferScope::provide(nullptr));
        assert(SoftwareFramebufferScope::provide(&frame) && frame.width == 320);
        std::thread other([] {
            retro_framebuffer frame{};
            assert(!SoftwareFramebufferScope::provide(&frame));
        });
        other.join();
        {
            SoftwareFramebufferScope inner(&nested, Fixture::request, Fixture::finish);
            assert(!SoftwareFramebufferScope::active());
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
    using Copy = libretrodroid::SoftwareCopyFrame;
    assert(!SoftwareFramebufferScope::active());
    {
        SoftwareFramebufferScope scope(&outer, Fixture::request, Fixture::finish);
        assert(SoftwareFramebufferScope::active());
        SoftwareFramebufferScope nestedScope(nullptr, Fixture::request, Fixture::finish);
        assert(!SoftwareFramebufferScope::active());
    }
    // Every 1555 input (including ignored high bit) must map exactly to
    // the existing GLES RGB565 expansion, with unaligned padded rows.
    std::vector<uint8_t> in(256*514+2,0xa5), out(256*518+2,0x5a);
    for (unsigned y=0;y<256;++y) for (unsigned x=0;x<256;++x) {
        const uint16_t p=uint16_t(y*256+x);
        std::memcpy(in.data()+1+y*514+x*2,&p,2);
    }
    assert(Copy::copy(in.data()+1,256,256,514,RETRO_PIXEL_FORMAT_0RGB1555,out.data()+1,518));
    for (unsigned y=0;y<256;++y) {
        for (unsigned x=0;x<256;++x) {
            uint16_t p;
            std::memcpy(&p,out.data()+1+y*518+x*2,2);
            const unsigned v=y*256+x, r=(v>>10)&31,g=(v>>5)&31,b=v&31;
            assert(p == ((r<<11)|(((g<<1)|(g>>4))<<5)|b));
        }
        for(unsigned x=512;x<518;++x) assert(out[1+y*518+x]==0x5a);
    }
    // Exercise runtime overlap rejection without folding the invalid pointers into memcpy.
    auto* volatile copyWithOverlap = &Copy::copy;
    for (int format : {RETRO_PIXEL_FORMAT_RGB565,RETRO_PIXEL_FORMAT_XRGB8888,
                      RETRO_PIXEL_FORMAT_HDR10_2101010,RETRO_PIXEL_FORMAT_SCRGB_RGBA16F}) {
        const unsigned n=Format::bytesPerPixel(format);
        unsigned char src[64], dst[64];
        for(unsigned i=0;i<64;++i) src[i]=uint8_t(i*3);
        std::memset(dst,0xcc,sizeof(dst));
        assert(Copy::copy(src+1,2,2,2*n+1,format,dst+1,2*n+3));
        assert(!std::memcmp(src+1,dst+1,2*n));
        assert(!std::memcmp(src+2+2*n,dst+4+2*n,2*n));
        assert(dst[1+2*n]==0xcc && dst[2+2*n]==0xcc && dst[3+2*n]==0xcc);
        assert(!Copy::copy(src,2,2,n,format,dst,2*n));
        assert(!copyWithOverlap(src,2,2,2*n,format,src+1,2*n));
    }
    assert(!Copy::sourceSpan(4097,1,8194,RETRO_PIXEL_FORMAT_RGB565));
    assert(!Copy::sourceSpan(1,2,SIZE_MAX,RETRO_PIXEL_FORMAT_RGB565));
    assert(!Copy::sourceSpan(1,1,4,RETRO_PIXEL_FORMAT_XRGB2101010));
    assert(!Copy::copy(RETRO_HW_FRAME_BUFFER_VALID,1,1,2,RETRO_PIXEL_FORMAT_RGB565,bytes,2));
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
