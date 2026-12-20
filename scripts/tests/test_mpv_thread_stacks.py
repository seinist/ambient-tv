#!/usr/bin/env python3
"""Host test of the MPV shim's native thread stack sampler (no libmpv, no JNI).

A thread blocked in pthread_cond_wait must be named down to the function that waits; a thread
that masks the signal must time out (and its late delivery must not end the process); a gone
thread, the calling thread and a tiny output buffer must be handled.
"""
import pathlib
import platform
import shutil
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientmpv/ambientmpv.c"
BEGIN = "/* --- Native thread stacks (begin)"
END = "/* --- Native thread stacks (end)"

HARNESS = r'''
#define _GNU_SOURCE
#include <assert.h>
#include <dlfcn.h>
#include <errno.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
%s
static pthread_mutex_t m = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t c = PTHREAD_COND_INITIALIZER;
static _Atomic int waiter_tid, masked_tid, release;
__attribute__((noinline)) void ambient_test_blocked_waiter(void) {
    atomic_store(&waiter_tid, (int) syscall(SYS_gettid));
    pthread_mutex_lock(&m);
    while (!atomic_load(&release)) pthread_cond_wait(&c, &m);
    pthread_mutex_unlock(&m);
}
static void *waiter(void *arg) { (void) arg; ambient_test_blocked_waiter(); return NULL; }
static void *masked(void *arg) {
    (void) arg;
    sigset_t all; sigfillset(&all); pthread_sigmask(SIG_BLOCK, &all, NULL);
    atomic_store(&masked_tid, (int) syscall(SYS_gettid));
    while (!atomic_load(&release)) usleep(1000);
    sigset_t none; sigfillset(&none); pthread_sigmask(SIG_UNBLOCK, &none, NULL); /* late delivery now */
    usleep(20000);
    return NULL;
}
int main(void) {
    pthread_t a, b;
    pthread_create(&a, NULL, waiter, NULL);
    pthread_create(&b, NULL, masked, NULL);
    while (!atomic_load(&waiter_tid) || !atomic_load(&masked_tid)) usleep(1000);
    usleep(50000);
    int tids[] = { atomic_load(&waiter_tid), atomic_load(&masked_tid), 999999, (int) syscall(SYS_gettid) };
    const char *names[] = { "waiter", "masked", "ghost", "self" };
    /* Thousands of mappings (as in a real app) must not hide the thread stacks above them. */
    for (int i = 0; i < 6000; ++i) {
        void *page = mmap(NULL, 4096, (i & 1) ? PROT_READ : PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        assert(page != MAP_FAILED);
    }
    static char out[65536];
    size_t n = ambient_thread_stacks(tids, names, 4, out, sizeof(out));
    assert(ambient_stack_region_count > 4096);
    fputs(out, stdout);
    assert(n == strlen(out));
    assert(strstr(out, "waiter:\n"));
    assert(strstr(out, "ambient_test_blocked_waiter"));
    assert(strstr(out, "masked: no answer"));
    assert(strstr(out, "ghost: gone"));
    assert(!strstr(out, "self"));
    /* A tiny buffer truncates without overflow. */
    char small[40];
    ambient_thread_stacks(tids, names, 1, small, sizeof(small));
    assert(strlen(small) < sizeof(small));
    /* The time budget stops a long list of unresponsive threads. */
    int many[40]; const char *many_names[40];
    for (int i = 0; i < 40; ++i) { many[i] = atomic_load(&masked_tid); many_names[i] = "masked"; }
    struct timespec t0, t1; clock_gettime(CLOCK_MONOTONIC, &t0);
    ambient_thread_stacks(many, many_names, 40, out, sizeof(out));
    clock_gettime(CLOCK_MONOTONIC, &t1);
    long ms = (t1.tv_sec - t0.tv_sec) * 1000 + (t1.tv_nsec - t0.tv_nsec) / 1000000;
    assert(ms < AMBIENT_STACK_BUDGET_MS + 300);
    assert(strstr(out, "more threads not sampled"));
    atomic_store(&release, 1);
    pthread_mutex_lock(&m); pthread_cond_broadcast(&c); pthread_mutex_unlock(&m);
    pthread_join(a, NULL); pthread_join(b, NULL);
    puts("OK");
    return 0;
}
'''


class MpvThreadStacksTest(unittest.TestCase):
    def test_blocked_thread_is_named_and_failures_are_bounded(self):
        compiler = shutil.which("cc") or shutil.which("gcc") or shutil.which("clang")
        if not compiler or platform.system() != "Linux":
            self.skipTest("needs a Linux C compiler")
        text = SOURCE.read_text()
        start, end = text.index(BEGIN), text.index(END)
        for flags in (["-O0"], ["-O2"]):
            with self.subTest(flags=flags), tempfile.TemporaryDirectory() as tmp:
                c = pathlib.Path(tmp, "stacks.c")
                c.write_text(HARNESS % text[start:end])
                binary = pathlib.Path(tmp, "stacks")
                subprocess.run([compiler, "-std=gnu11", "-Wall", "-Wextra", "-Werror", "-rdynamic", "-pthread",
                                *flags, str(c), "-o", str(binary), "-ldl"], check=True)
                result = subprocess.run([str(binary)], capture_output=True, text=True, timeout=60)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertTrue(result.stdout.strip().endswith("OK"), result.stdout)


if __name__ == "__main__":
    unittest.main()
