#!/usr/bin/env python3
"""Host Linux regression of the production MPV JNI wakeup functions."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientmpv/ambientmpv.c"


def function(source, signature):
    start = source.index(signature)
    return source[start:source.index("\n}", start) + 2]


class MpvWakeupCounterTest(unittest.TestCase):
    def test_native_counter_contract(self):
        source = SOURCE.read_text()
        code = """#define _POSIX_C_SOURCE 200809L
#include <assert.h>
#include <stdint.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <sys/eventfd.h>
#include <unistd.h>
#include <stddef.h>
#include <pthread.h>
#define JNIEXPORT
#define JNICALL
typedef void JNIEnv;
typedef void *jobject;
typedef int jint;
typedef struct { int wakeup_fd; } ambient_mpv_context;
"""
        for signature in (
            "static void on_mpv_wakeup(",
            "static void close_wakeup_fd(",
            "JNIEXPORT jint JNICALL\nJava_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeWaitWakeup(",
        ):
            code += function(source, signature) + "\n"
        code += """
static int wait_fd(int fd, int timeout) {
    return Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeWaitWakeup(NULL, NULL, fd, timeout);
}
static void *producer(void *p) {
    for (int i = 0; i < 10000; ++i) on_mpv_wakeup(p);
    return NULL;
}
int main(void) {
    ambient_mpv_context ctx = { eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC) };
    assert(ctx.wakeup_fd >= 0);
    assert(fcntl(ctx.wakeup_fd, F_GETFL) & O_NONBLOCK);
    assert(fcntl(ctx.wakeup_fd, F_GETFD) & FD_CLOEXEC);
    assert(wait_fd(-1, 0) == -1);
    assert(wait_fd(ctx.wakeup_fd, 0) == 0);
    pthread_t writers[4];
    for (int i = 0; i < 4; ++i)
        assert(pthread_create(&writers[i], NULL, producer, &ctx) == 0);
    for (int i = 0; i < 4; ++i)
        assert(pthread_join(writers[i], NULL) == 0);
    uint64_t count = 0;
    assert(read(ctx.wakeup_fd, &count, sizeof(count)) == sizeof(count));
    assert(count == 40000);
    for (int i = 0; i < 20000; ++i) on_mpv_wakeup(&ctx);
    assert(wait_fd(ctx.wakeup_fd, 0) == 1);
    assert(wait_fd(ctx.wakeup_fd, 0) == 0);
    assert(pthread_create(&writers[0], NULL, producer, &ctx) == 0);
    assert(wait_fd(ctx.wakeup_fd, 1000) == 1);
    assert(pthread_join(writers[0], NULL) == 0);
    int pending = wait_fd(ctx.wakeup_fd, 0);
    assert(pending == 0 || pending == 1);
    assert(wait_fd(ctx.wakeup_fd, 0) == 0);
    count = UINT64_MAX - 1;
    assert(write(ctx.wakeup_fd, &count, sizeof(count)) == sizeof(count));
    on_mpv_wakeup(&ctx);
    assert(wait_fd(ctx.wakeup_fd, 0) == 1);
    assert(wait_fd(ctx.wakeup_fd, 0) == 0);
    int old_fd = ctx.wakeup_fd;
    close_wakeup_fd(&ctx);
    assert(ctx.wakeup_fd == -1);
    assert(wait_fd(old_fd, 0) == -1);
    close_wakeup_fd(&ctx);
    on_mpv_wakeup(&ctx);
    return 0;
}
"""
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(code)
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-pthread",
                            str(p / "test.c"), "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=5)


if __name__ == "__main__":
    unittest.main()
