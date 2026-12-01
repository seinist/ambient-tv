#include "frame_lease.h"
#include <cassert>
#include <cerrno>

using namespace ambient::vlc_ahb;
struct Image {
    int returned = 0;
    int fence = -2;
};
static void release(void *image, int fd) {
    auto &i = *static_cast<Image *>(image);
    ++i.returned;
    i.fence = fd;
    if (fd >= 0) close(fd);
}

int main() {
    // Drop before submission: original producer fence is returned, even after
    // duplicating it for a temporary Vulkan import which subsequently fails.
    int p[2];
    assert(pipe(p) == 0);
    Image discarded;
    {
        FrameLease lease(&discarded, p[0], release);
        UniqueFd duplicated;
        assert(lease.duplicate_acquire(duplicated));
        assert(duplicated.get() >= 0 && duplicated.get() != p[0]);
        assert(lease.discard());
        assert(lease.can_destroy_gpu_objects());
        assert(!lease.discard());
        assert(fcntl(p[0], F_GETFD) == -1 && errno == EBADF);
        assert(fcntl(duplicated.get(), F_GETFD) >= 0);
    }
    assert(discarded.returned == 1 && discarded.fence == p[0]);
    close(p[1]);

    // Decoder return with an exported fence is distinct from Vulkan retirement.
    Image rendered;
    {
        FrameLease lease(&rendered, -1, release);
        assert(lease.begin_submit());
        assert(!lease.begin_submit());
        assert(!lease.discard());
        assert(!lease.can_destroy_gpu_objects());
        UniqueFd fence;
        assert(!lease.return_with_fence(fence, false));
        assert(lease.return_with_fence(fence, true));
        assert(!lease.has_decoder_image());
        assert(!lease.can_destroy_gpu_objects());
        assert(!lease.complete(true, false));
        assert(!lease.complete(false, true));
        assert(lease.complete(true, true));
        assert(lease.can_destroy_gpu_objects());
    }
    assert(rendered.returned == 1 && rendered.fence == -1);

    // Failed export: hold image until both completion and ownership release.
    Image held;
    {
        FrameLease lease(&held, -1, release);
        assert(lease.begin_submit());
        assert(!lease.complete(false, false));
        assert(lease.has_decoder_image());
        assert(lease.complete(true, true));
        assert(lease.can_destroy_gpu_objects());
        assert(!lease.has_decoder_image());
    }
    assert(held.returned == 1);
    // VLC owns the AImage inside picture_t. Hold the picture until GPU completion;
    // never transfer an early fence to a callback that only releases a reference.
    Image vlc;
    {
        FrameLease lease(&vlc, -1, release, false);
        assert(!lease.allows_early_return());
        assert(lease.begin_submit());
        UniqueFd fence;
        assert(!lease.return_with_fence(fence, true));
        assert(vlc.returned == 0);
        assert(lease.complete(true, true));
        assert(vlc.returned == 1 && vlc.fence == -1);
    }
    // Terminal loss: do not invent a successful consumer fence; return the
    // original producer fence exactly once.
    Image lost;
    int lost_pipe[2];
    assert(pipe(lost_pipe) == 0);
    {
        FrameLease lease(&lost, lost_pipe[0], release, false);
        assert(!lease.abandon_device_lost());
        assert(lease.begin_submit());
        assert(lease.abandon_device_lost());
        assert(lease.can_destroy_gpu_objects());
        assert(!lease.has_decoder_image());
        assert(lost.returned == 1 && lost.fence == lost_pipe[0]);
    }
    close(lost_pipe[1]);
    // Borrowed VLC fences remain owned by the picture context. Exercise
    // rejection, submit failure/terminal retirement, successful retirement,
    // a ready image and a failed duplication without closing the original.
    for (int mode = 0; mode < 5; ++mode) {
        int fds[2];
        assert(pipe(fds) == 0);
        Image borrowed;
        const int source = mode == 3 ? -1 : fds[0];
        if (mode == 4) close(fds[0]);
        {
            FrameLease lease(&borrowed, source, release, true, true);
            assert(!lease.allows_early_return());
            UniqueFd duplicate;
            if (mode == 4) {
                assert(!lease.duplicate_acquire(duplicate));
                assert(lease.discard());
            } else {
                assert(lease.duplicate_acquire(duplicate));
                if (source >= 0) {
                    assert(duplicate.get() >= 0 && duplicate.get() != source);
                    assert(fcntl(duplicate.get(), F_GETFD) & FD_CLOEXEC);
                } else assert(duplicate.get() == -1);
                if (mode == 0) assert(lease.discard());
                else {
                    assert(lease.begin_submit());
                    UniqueFd early;
                    assert(!lease.return_with_fence(early, true));
                    assert(!lease.discard() && borrowed.returned == 0);
                    if (mode == 1) assert(lease.abandon_after_gpu_retired());
                    else {
                        assert(!lease.complete(true, false));
                        assert(lease.complete(true, true));
                    }
                }
            }
            assert(borrowed.returned == 1 && borrowed.fence == -1);
            if (mode != 4) assert(fcntl(fds[0], F_GETFD) >= 0);
        }
        if (mode != 4) {
            assert(fcntl(fds[0], F_GETFD) >= 0);
            close(fds[0]);
        }
        close(fds[1]);
    }
    // Unknown submission: never silently return the potentially in-use image.
    Image uncertain;
    {
        FrameLease lease(&uncertain, -1, release);
        assert(lease.begin_submit());
    }
    assert(uncertain.returned == 0);
}
