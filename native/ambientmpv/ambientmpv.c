#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <jni.h>
#include <stdint.h>
#include <math.h>
#include <stdlib.h>
#include <stdio.h>
#include <stdbool.h>
#include <string.h>
#include <strings.h>
#include <mpv/client.h>
#include <libavcodec/jni.h>
#include <libavcodec/avcodec.h>
#include <libavutil/opt.h>
#include <dlfcn.h>
#include <android/log.h>
#include <sys/system_properties.h>
#include "ambient_mc_woven_contract.h"
#include <errno.h>
#include <sys/eventfd.h>
#include <poll.h>
#include <unistd.h>
#include <pthread.h>
#include <stdatomic.h>

typedef struct {
    mpv_handle *mpv;
    jobject surface;
    int playback_error;
    int end_reason;
    int hard_ahb_reject_event; /* per-event, consumed only in packed LOG_MESSAGE */
    /* Counter signaled by mpv's callback; Java waits for readiness and the owner drains
     * mpv events. -1 when unavailable. No EFD_SEMAPHORE: one read consumes pending signals. */
    int wakeup_fd;
    /* Copy of the last MPV_EVENT_PROPERTY_CHANGE, read by Java right after nativePollEvent. */
    uint64_t prop_id;
    int prop_format;
    int prop_flag;
    double prop_double;
    char prop_string[512];
} ambient_mpv_context;

static ambient_mpv_context *ctx_from(jlong handle) {
    return (ambient_mpv_context *)(intptr_t)handle;
}

/*
 * libmpv log level forwarded to Logcat. Default "warn": verbose output floods the event queue
 * that is drained on the UI thread and prints stream URLs including X-Plex-Token/ApiKey.
 * Developers can restore it with: adb shell setprop debug.ambienttv.mpv.log v
 */
/* --- Diagnostic log capture (begin) -------------------------------------------------------
 * Some vendor builds never hand an app its own logcat lines, so while the in-app diagnostic
 * log is on, MPV's (already redacted) messages are also queued here and drained by Java.
 * Off: one relaxed atomic load per log message. Bounded: the oldest line is dropped. */
#define AMBIENT_MPV_CAPTURE_LINES 512
#define AMBIENT_MPV_CAPTURE_CHARS 512
static atomic_int ambient_mpv_capture_enabled;
/* 1 while the user's "detailed log" is on: new MPV instances request level "v". */
static atomic_int ambient_mpv_verbose;
static pthread_mutex_t ambient_mpv_capture_lock = PTHREAD_MUTEX_INITIALIZER;
static char ambient_mpv_capture_ring[AMBIENT_MPV_CAPTURE_LINES][AMBIENT_MPV_CAPTURE_CHARS];
static size_t ambient_mpv_capture_head, ambient_mpv_capture_count;
static unsigned long ambient_mpv_capture_dropped;

/* "P|prefix: text"; P is E, W or I. Non-ASCII becomes '?' (JNI modified UTF-8). */
static void ambient_mpv_capture(int mpv_level, const char *prefix, const char *text) {
    if (!atomic_load_explicit(&ambient_mpv_capture_enabled, memory_order_relaxed)) return;
    char letter = mpv_level <= 20 ? 'E' : (mpv_level <= 30 ? 'W' : 'I');
    char line[AMBIENT_MPV_CAPTURE_CHARS];
    snprintf(line, sizeof(line), "%c|%s: %s", letter, prefix ? prefix : "", text ? text : "");
    size_t length = strlen(line);
    while (length > 0 && (line[length - 1] == '\n' || line[length - 1] == '\r')) line[--length] = 0;
    for (size_t i = 0; i < length; ++i) {
        unsigned char c = (unsigned char)line[i];
        if (c >= 0x80 || (c < 0x20 && c != '\t')) line[i] = '?';
    }
    pthread_mutex_lock(&ambient_mpv_capture_lock);
    size_t slot = (ambient_mpv_capture_head + ambient_mpv_capture_count) % AMBIENT_MPV_CAPTURE_LINES;
    if (ambient_mpv_capture_count == AMBIENT_MPV_CAPTURE_LINES) {
        ambient_mpv_capture_head = (ambient_mpv_capture_head + 1) % AMBIENT_MPV_CAPTURE_LINES;
        ambient_mpv_capture_dropped++;
    } else {
        ambient_mpv_capture_count++;
    }
    memcpy(ambient_mpv_capture_ring[slot], line, length + 1);
    pthread_mutex_unlock(&ambient_mpv_capture_lock);
}

/* Copies and empties the queue; *dropped receives (and resets) the lines lost to overflow. */
static size_t ambient_mpv_capture_take(char (*out)[AMBIENT_MPV_CAPTURE_CHARS], unsigned long *dropped) {
    pthread_mutex_lock(&ambient_mpv_capture_lock);
    size_t count = ambient_mpv_capture_count;
    for (size_t i = 0; i < count; ++i)
        memcpy(out[i], ambient_mpv_capture_ring[(ambient_mpv_capture_head + i) % AMBIENT_MPV_CAPTURE_LINES], AMBIENT_MPV_CAPTURE_CHARS);
    ambient_mpv_capture_head = 0;
    ambient_mpv_capture_count = 0;
    *dropped = ambient_mpv_capture_dropped;
    ambient_mpv_capture_dropped = 0;
    pthread_mutex_unlock(&ambient_mpv_capture_lock);
    return count;
}
/* --- Diagnostic log capture (end) --------------------------------------------------------- */

/* --- Native thread stacks (begin) ----------------------------------------------------------
 * Where a stalled player's threads stand inside mpv, FFmpeg, MediaCodec or the GPU driver.
 * /proc only tells which kernel wait a thread sleeps in; this asks each thread itself: a
 * real-time signal makes it copy its registers and the top of its stack in a handler that
 * calls nothing but memcpy and atomics. The caller then names the program counter, the link
 * register and the return addresses found on that stack (each checked to follow a call
 * instruction) as library+offset, with the nearest exported symbol, for llvm-symbolizer.
 * Used only after a stall or a teardown timeout, when the player is already lost: a signal
 * can end a poll()/nanosleep() early with EINTR, which the waits involved tolerate. */
#include <inttypes.h>
#include <sched.h>
#include <signal.h>
#include <stdlib.h>
#include <ucontext.h>
#include <sys/syscall.h>
#include <time.h>

#define AMBIENT_STACK_BYTES 16384
/* An app with ART, codecs and GPU drivers maps several thousand regions; stacks sit high up. */
#define AMBIENT_STACK_REGIONS 32768
#define AMBIENT_STACK_FRAMES 14
#define AMBIENT_STACK_WAIT_MS 100
/* All threads together: callers may sit on the main thread right before the app restarts. */
#define AMBIENT_STACK_BUDGET_MS 800

typedef struct {
    uintptr_t start, end, offset;
    unsigned char readable, executable;
    char name[48];
} ambient_stack_region;

enum { AMBIENT_STACK_IDLE = 0, AMBIENT_STACK_ASKED = 1, AMBIENT_STACK_WRITING = 2, AMBIENT_STACK_DONE = 3 };

static pthread_mutex_t ambient_stack_lock = PTHREAD_MUTEX_INITIALIZER;
static int ambient_stack_signal; /* 0: not installed yet, -1: no free signal */
/* Allocated by the caller before any thread is asked; the handler only reads it. */
static ambient_stack_region *ambient_stack_regions;
static int ambient_stack_region_capacity;
static volatile int ambient_stack_region_count;
static struct {
    _Atomic int state;
    _Atomic int tid;
    uintptr_t pc, lr, sp;
    size_t copied;
    uintptr_t words[AMBIENT_STACK_BYTES / sizeof(uintptr_t)];
} ambient_stack_sample;

/* arm64 return addresses may carry a pointer-authentication code (or a tag) in the top bits;
 * user space addresses fit in 48 bits. */
static uintptr_t ambient_stack_code_address(uintptr_t address) {
#if defined(__aarch64__)
    return address & 0x0000FFFFFFFFFFFFull;
#else
    return address;
#endif
}

static const ambient_stack_region *ambient_stack_find(uintptr_t address) {
    if (!ambient_stack_regions) return NULL;
    int low = 0, high = ambient_stack_region_count - 1;
    while (low <= high) {
        int mid = (low + high) / 2;
        const ambient_stack_region *r = &ambient_stack_regions[mid];
        if (address < r->start) high = mid - 1;
        else if (address >= r->end) low = mid + 1;
        else return r;
    }
    return NULL;
}

static void ambient_stack_handler(int signal_number, siginfo_t *info, void *context) {
    (void) signal_number; (void) info;
    int saved_errno = errno;
    int expected = AMBIENT_STACK_ASKED;
    if (atomic_load(&ambient_stack_sample.tid) != (int) syscall(SYS_gettid) ||
        !atomic_compare_exchange_strong(&ambient_stack_sample.state, &expected, AMBIENT_STACK_WRITING)) {
        errno = saved_errno;
        return; /* A late or foreign delivery: nothing was asked of this thread now. */
    }
    const ucontext_t *uc = (const ucontext_t *) context;
    uintptr_t pc = 0, lr = 0, sp = 0;
#if defined(__aarch64__)
    pc = uc->uc_mcontext.pc; lr = uc->uc_mcontext.regs[30]; sp = uc->uc_mcontext.sp;
#elif defined(__arm__)
    pc = uc->uc_mcontext.arm_pc; lr = uc->uc_mcontext.arm_lr; sp = uc->uc_mcontext.arm_sp;
    /* A Thumb PC carries its mode in CPSR, a return address in its low bit. */
    if (uc->uc_mcontext.arm_cpsr & (1u << 5)) pc |= 1u;
#elif defined(__x86_64__)
    pc = (uintptr_t) uc->uc_mcontext.gregs[REG_RIP]; sp = (uintptr_t) uc->uc_mcontext.gregs[REG_RSP];
#elif defined(__i386__)
    pc = (uintptr_t) uc->uc_mcontext.gregs[REG_EIP]; sp = (uintptr_t) uc->uc_mcontext.gregs[REG_ESP];
#endif
    ambient_stack_sample.pc = pc;
    ambient_stack_sample.lr = ambient_stack_code_address(lr);
    ambient_stack_sample.sp = sp;
    size_t copied = 0;
    const ambient_stack_region *stack = ambient_stack_find(sp);
    if (stack && stack->readable) {
        copied = stack->end - sp;
        if (copied > sizeof(ambient_stack_sample.words)) copied = sizeof(ambient_stack_sample.words);
        copied -= copied % sizeof(uintptr_t);
        memcpy(ambient_stack_sample.words, (const void *) sp, copied);
    }
    ambient_stack_sample.copied = copied;
    atomic_store(&ambient_stack_sample.state, AMBIENT_STACK_DONE);
    errno = saved_errno;
}

/* One-time: a real-time signal nobody handles yet. The handler stays installed for good, so
 * a delivery that arrives after a timeout (a thread stuck in the kernel) is ignored instead of
 * meeting the default action, which would end the process. */
static int ambient_stack_install(void) {
    if (ambient_stack_signal != 0) return ambient_stack_signal;
    ambient_stack_signal = -1;
    for (int candidate = SIGRTMIN + 6; candidate <= SIGRTMAX - 2; ++candidate) {
        struct sigaction old;
        if (sigaction(candidate, NULL, &old) != 0) continue;
        if (!(old.sa_flags & SA_SIGINFO) && old.sa_handler == SIG_DFL) {
            struct sigaction action;
            memset(&action, 0, sizeof(action));
            action.sa_sigaction = ambient_stack_handler;
            action.sa_flags = SA_SIGINFO | SA_RESTART | SA_ONSTACK;
            sigemptyset(&action.sa_mask);
            if (sigaction(candidate, &action, NULL) == 0) {
                ambient_stack_signal = candidate;
                break;
            }
        }
    }
    return ambient_stack_signal;
}

/* Readable mappings from /proc/self/maps, sorted as the kernel lists them. */
static void ambient_stack_read_maps(void) {
    ambient_stack_region_count = 0;
    FILE *maps = fopen("/proc/self/maps", "re");
    if (!maps) return;
    char line[512];
    int count = 0;
    while (fgets(line, sizeof(line), maps)) {
        if (count == ambient_stack_region_capacity) {
            if (ambient_stack_region_capacity >= AMBIENT_STACK_REGIONS) break;
            int capacity = ambient_stack_region_capacity ? ambient_stack_region_capacity * 2 : 2048;
            ambient_stack_region *grown = realloc(ambient_stack_regions, (size_t) capacity * sizeof(*grown));
            if (!grown) break;
            ambient_stack_regions = grown;
            ambient_stack_region_capacity = capacity;
        }
        unsigned long long start, end, offset;
        char perms[8] = {0};
        int path_at = 0;
        if (sscanf(line, "%llx-%llx %7s %llx %*s %*s %n", &start, &end, perms, &offset, &path_at) < 4) continue;
        if (perms[0] != 'r' && perms[2] != 'x') continue;
        ambient_stack_region *r = &ambient_stack_regions[count++];
        r->start = (uintptr_t) start;
        r->end = (uintptr_t) end;
        r->offset = (uintptr_t) offset;
        r->readable = perms[0] == 'r';
        r->executable = perms[2] == 'x';
        const char *path = path_at > 0 ? line + path_at : "";
        const char *base = strrchr(path, '/');
        snprintf(r->name, sizeof(r->name), "%s", base ? base + 1 : path);
        r->name[strcspn(r->name, "\n")] = 0;
    }
    fclose(maps);
    ambient_stack_region_count = count;
}

/* Does a call instruction end right before this return address? */
static int ambient_stack_follows_call(uintptr_t address, const ambient_stack_region *r) {
#if defined(__aarch64__)
    if (address % 4 || address - 4 < r->start) return 0;
    uint32_t insn;
    memcpy(&insn, (const void *) (address - 4), sizeof(insn));
    return (insn & 0xFC000000u) == 0x94000000u /* BL */ ||
        (insn & 0xFFFFFC1Fu) == 0xD63F0000u /* BLR */ ||
        (insn & 0xFEFFF800u) == 0xD63F0800u /* BLRAA/BLRAB(Z) */;
#elif defined(__arm__)
    if (address & 1u) {
        uintptr_t at = address & ~(uintptr_t) 1;
        if (at - 4 < r->start) return 0;
        uint16_t h[2];
        memcpy(h, (const void *) (at - 4), sizeof(h));
        if ((h[0] & 0xF800u) == 0xF000u && (h[1] & 0xC000u) == 0xC000u) return 1; /* BL/BLX imm */
        return (h[1] & 0xFF87u) == 0x4780u; /* BLX register */
    }
    if (address % 4 || address - 4 < r->start) return 0;
    uint32_t insn;
    memcpy(&insn, (const void *) (address - 4), sizeof(insn));
    return ((insn & 0x0F000000u) == 0x0B000000u && (insn >> 28) != 0xFu) /* BL */ ||
        (insn & 0xFE000000u) == 0xFA000000u /* BLX imm */ ||
        (insn & 0x0FFFFFF0u) == 0x012FFF30u /* BLX register */;
#elif defined(__x86_64__) || defined(__i386__)
    if (address - 7 < r->start) return 0;
    unsigned char b[7];
    memcpy(b, (const void *) (address - 7), sizeof(b));
    if (b[2] == 0xE8) return 1; /* call rel32 */
    /* call r/m: FF /2 with a ModRM (and SIB/displacement) of 2, 3, 6 or 7 bytes. */
    for (int length = 2; length <= 7; ++length)
        if (b[7 - length] == 0xFF && ((b[8 - length] >> 3) & 7) == 2) return 1;
    return 0;
#else
    (void) address; (void) r;
    return 0;
#endif
}

static size_t ambient_stack_describe(char *out, size_t size, const char *label, uintptr_t address) {
    const ambient_stack_region *r = ambient_stack_find(address);
    Dl_info info;
    memset(&info, 0, sizeof(info));
    int named = address && dladdr((const void *) address, &info) && info.dli_fname;
    const char *library = named ? strrchr(info.dli_fname, '/') : NULL;
    library = library ? library + 1 : named ? info.dli_fname : r && r->name[0] ? r->name : "?";
    /* The file offset maps a frame to its ELF for llvm-symbolizer --obj=lib.so 0xoffset. */
    uintptr_t offset = named ? address - (uintptr_t) info.dli_fbase : r ? address - r->start + r->offset : address;
    int written;
    if (named && info.dli_sname && info.dli_saddr)
        written = snprintf(out, size, "  %s %s+0x%" PRIxPTR " (%s+0x%" PRIxPTR ")\n", label, library, offset,
            info.dli_sname, address - (uintptr_t) info.dli_saddr);
    else
        written = snprintf(out, size, "  %s %s+0x%" PRIxPTR "\n", label, library, offset);
    if (written < 0) return 0;
    return (size_t) written < size ? (size_t) written : size ? size - 1 : 0;
}

/* Samples each thread in turn; writes a text block per thread. Returns the length written. */
static size_t ambient_thread_stacks(const int *tids, const char *const *names, int count, char *out, size_t size) {
    if (!out || size == 0) return 0;
    out[0] = 0;
    size_t used = 0;
#define AMBIENT_STACK_APPEND(...) do { \
        if (used < size) { int n_ = snprintf(out + used, size - used, __VA_ARGS__); \
            if (n_ > 0) used += (size_t) n_ < size - used ? (size_t) n_ : size - used - 1; } } while (0)
    pthread_mutex_lock(&ambient_stack_lock);
    int signal_number = ambient_stack_install();
    if (signal_number <= 0) {
        AMBIENT_STACK_APPEND("Native stacks: no free real-time signal\n");
        pthread_mutex_unlock(&ambient_stack_lock);
        return used;
    }
    ambient_stack_read_maps();
    const int self = (int) syscall(SYS_gettid);
    const pid_t pid = getpid();
    struct timespec began;
    clock_gettime(CLOCK_MONOTONIC, &began);
    AMBIENT_STACK_APPEND("Native stacks (signal %d; library+offset, ~ = return address found on the stack):\n", signal_number);
    for (int i = 0; i < count; ++i) {
        const int tid = tids[i];
        const char *name = names && names[i] ? names[i] : "?";
        if (tid <= 0 || tid == self) continue;
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        const long spent = (long) (now.tv_sec - began.tv_sec) * 1000 + (now.tv_nsec - began.tv_nsec) / 1000000;
        if (spent >= AMBIENT_STACK_BUDGET_MS) {
            AMBIENT_STACK_APPEND("... %d more threads not sampled (%d ms budget)\n", count - i, AMBIENT_STACK_BUDGET_MS);
            break;
        }
        long wait_ms = AMBIENT_STACK_BUDGET_MS - spent;
        if (wait_ms > AMBIENT_STACK_WAIT_MS) wait_ms = AMBIENT_STACK_WAIT_MS;
        atomic_store(&ambient_stack_sample.state, AMBIENT_STACK_IDLE);
        atomic_store(&ambient_stack_sample.tid, tid);
        atomic_store(&ambient_stack_sample.state, AMBIENT_STACK_ASKED);
        if (syscall(SYS_tgkill, pid, tid, signal_number) != 0) {
            atomic_store(&ambient_stack_sample.state, AMBIENT_STACK_IDLE);
            AMBIENT_STACK_APPEND("%d %s: gone\n", tid, name);
            continue;
        }
        int state = AMBIENT_STACK_ASKED;
        for (long waited = 0; waited < wait_ms * 2; ++waited) {
            state = atomic_load(&ambient_stack_sample.state);
            if (state == AMBIENT_STACK_DONE) break;
            struct timespec half = { 0, 500000 };
            nanosleep(&half, NULL);
        }
        if (state != AMBIENT_STACK_DONE) {
            int asked = AMBIENT_STACK_ASKED;
            if (atomic_compare_exchange_strong(&ambient_stack_sample.state, &asked, AMBIENT_STACK_IDLE)) {
                AMBIENT_STACK_APPEND("%d %s: no answer within %ld ms (blocked in the kernel or the signal is masked)\n",
                    tid, name, wait_ms);
                continue;
            }
            /* The handler started just now: it only copies memory, so it finishes at once. */
            while (atomic_load(&ambient_stack_sample.state) != AMBIENT_STACK_DONE) sched_yield();
        }
        AMBIENT_STACK_APPEND("%d %s:\n", tid, name);
        char line[256];
        if (used < size) {
            ambient_stack_describe(line, sizeof(line), "pc", ambient_stack_sample.pc);
            AMBIENT_STACK_APPEND("%s", line);
        }
#if defined(__aarch64__) || defined(__arm__)
        {
            const ambient_stack_region *r = ambient_stack_find(ambient_stack_sample.lr);
            if (r && r->executable) {
                ambient_stack_describe(line, sizeof(line), "lr", ambient_stack_sample.lr);
                AMBIENT_STACK_APPEND("%s", line);
            }
        }
#endif
        int frames = 0;
        uintptr_t previous = 0;
        const size_t words = ambient_stack_sample.copied / sizeof(uintptr_t);
        for (size_t w = 0; w < words && frames < AMBIENT_STACK_FRAMES; ++w) {
            const uintptr_t value = ambient_stack_code_address(ambient_stack_sample.words[w]);
            if (value == previous || value == ambient_stack_sample.lr) continue;
            const ambient_stack_region *r = ambient_stack_find(value);
            if (!r || !r->executable || !r->readable || !ambient_stack_follows_call(value, r)) continue;
            ambient_stack_describe(line, sizeof(line), "~", value);
            AMBIENT_STACK_APPEND("%s", line);
            previous = value;
            ++frames;
        }
        atomic_store(&ambient_stack_sample.state, AMBIENT_STACK_IDLE);
    }
    atomic_store(&ambient_stack_sample.tid, 0);
    pthread_mutex_unlock(&ambient_stack_lock);
#undef AMBIENT_STACK_APPEND
    return used;
}
/* --- Native thread stacks (end) ----------------------------------------------------------- */

static const char *requested_log_level(void) {
    static char value[PROP_VALUE_MAX];
    static const char *allowed[] = { "no", "fatal", "error", "warn", "info", "status", "v", "debug", "trace" };
    if (__system_property_get("debug.ambienttv.mpv.log", value) > 0) {
        for (size_t i = 0; i < sizeof(allowed) / sizeof(allowed[0]); ++i)
            if (strcmp(value, allowed[i]) == 0) return allowed[i];
    }
    return atomic_load(&ambient_mpv_verbose) ? "v" : "warn";
}

/* Replaces the values of credential query parameters in place, e.g. X-Plex-Token=abc -> X-Plex-Token=***. */
static void redact_credentials(char *text, size_t capacity) {
    static const char *keys[] = { "x-plex-token=", "apikey=", "api_key=", "access_token=" };
    for (size_t k = 0; k < sizeof(keys) / sizeof(keys[0]); ++k) {
        size_t key_len = strlen(keys[k]);
        for (char *p = text; *p; ++p) {
            if (strncasecmp(p, keys[k], key_len) != 0) continue;
            char *value = p + key_len;
            char *end = value;
            while (*end && *end != '&' && *end != ' ' && *end != '\n' && *end != '"' && *end != '\'') ++end;
            if (end == value) continue;
            size_t tail = strlen(end) + 1;
            if ((size_t)(value - text) + 3 + tail > capacity) continue;
            memmove(value + 3, end, tail);
            memcpy(value, "***", 3);
            p = value + 2;
        }
    }
}

/* Replaces "tail" (up to "end") with "***" in place and returns the new end. */
static char *redact_tail(char *tail, char *end) {
    if (end - tail <= 3) return end;
    memmove(tail + 3, end, strlen(end) + 1);
    memcpy(tail, "***", 3);
    return tail + 3;
}

/* Drops URL queries: signed stream URLs carry the client IP, PoTokens and signatures there.
 * googlevideo also puts them into path segments (/ip/.../expire/...), so its path goes too.
 * Same rules as String.withoutUrlQueries() on the Kotlin side. */
static void redact_url_queries(char *text) {
    for (char *p = strstr(text, "://"); p; p = strstr(p, "://")) {
        char *end = p + 3;
        while (*end && *end != ' ' && *end != '\n' && *end != '"' && *end != '\'') ++end;
        char *path = memchr(p + 3, '/', (size_t)(end - p - 3));
        char *query = memchr(p, '?', (size_t)(end - p));
        char *host_end = path ? path : (query ? query : end);
        size_t host_len = (size_t)(host_end - p - 3);
        bool googlevideo = host_len >= 15 && strncasecmp(host_end - 15, "googlevideo.com", 15) == 0;
        if (googlevideo && host_end < end) end = redact_tail(host_end + 1, end);
        else if (query) end = redact_tail(query + 1, end);
        p = end;
    }
}

static void on_mpv_wakeup(void *data) {
    /* Called from arbitrary mpv threads; never call back into mpv or block on the counter. */
    ambient_mpv_context *ctx = data;
    if (ctx && ctx->wakeup_fd >= 0) {
        const uint64_t one = 1;
        ssize_t n;
        do {
            n = write(ctx->wakeup_fd, &one, sizeof(one));
        } while (n < 0 && errno == EINTR);
        /* EAGAIN means the counter is already readable. The waiter needs readiness,
         * not a one-to-one mapping between notifications and mpv events. */
    }
}

static void close_wakeup_fd(ambient_mpv_context *ctx) {
    if (ctx->wakeup_fd >= 0) close(ctx->wakeup_fd);
    ctx->wakeup_fd = -1;
}

static jstring new_utf(JNIEnv *env, const char *value) {
    if (!value) return NULL;
    return (*env)->NewStringUTF(env, value);
}

static const AVOption *decoder_option(const char *decoder, const char *name) {
    const AVCodec *codec = avcodec_find_decoder_by_name(decoder);
    if (!codec || !codec->priv_class) return NULL;
    return av_opt_find2((void *)&codec->priv_class, name, NULL, 0, AV_OPT_SEARCH_FAKE_OBJ, NULL);
}

static const AVOption *mediacodec_option(const char *name) {
    const char *decoders[] = {"hevc_mediacodec", "h264_mediacodec"};
    for (size_t i = 0; i < sizeof(decoders) / sizeof(decoders[0]); ++i) {
        const AVCodec *codec = avcodec_find_decoder_by_name(decoders[i]);
        if (!codec || !codec->priv_class) continue;
        const AVOption *option = av_opt_find2((void *)&codec->priv_class, name, NULL, 0, AV_OPT_SEARCH_FAKE_OBJ, NULL);
        if (option) return option;
    }
    return NULL;
}

/*
 * Patch markers of the loaded libraries (Kotlin: MpvNativeFeatures). Each one is read from the
 * libraries themselves, never assumed from the sources: libavcodec options of the mediacodec
 * decoders and an exported marker symbol of the patched libmpv.
 */
/* Native stacks of the given threads (see "Native thread stacks"); null when nothing was asked. */
JNIEXPORT jstring JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeThreadStacks(JNIEnv *env, jobject thiz, jintArray tids, jobjectArray names) {
    (void) thiz;
    enum { MAX_THREADS = 32, NAME_CHARS = 32, OUT_BYTES = 49152 };
    if (!tids) return NULL;
    jsize count = (*env)->GetArrayLength(env, tids);
    if (count <= 0) return NULL;
    if (count > MAX_THREADS) count = MAX_THREADS;
    jint ids[MAX_THREADS];
    (*env)->GetIntArrayRegion(env, tids, 0, count, ids);
    if ((*env)->ExceptionCheck(env)) return NULL;
    char name_text[MAX_THREADS][NAME_CHARS];
    const char *name_list[MAX_THREADS];
    int thread_ids[MAX_THREADS];
    jsize name_count = names ? (*env)->GetArrayLength(env, names) : 0;
    for (jsize i = 0; i < count; ++i) {
        thread_ids[i] = ids[i];
        name_text[i][0] = 0;
        jstring name = i < name_count ? (jstring) (*env)->GetObjectArrayElement(env, names, i) : NULL;
        if (name) {
            const char *utf = (*env)->GetStringUTFChars(env, name, NULL);
            if (utf) {
                snprintf(name_text[i], NAME_CHARS, "%s", utf);
                (*env)->ReleaseStringUTFChars(env, name, utf);
            }
            (*env)->DeleteLocalRef(env, name);
        }
        name_list[i] = name_text[i][0] ? name_text[i] : "?";
    }
    char *out = malloc(OUT_BYTES);
    if (!out) return NULL;
    ambient_thread_stacks(thread_ids, name_list, (int) count, out, OUT_BYTES);
    /* NewStringUTF wants modified UTF-8: a name cut inside a multibyte character would not be. */
    for (char *c = out; *c; ++c) if ((unsigned char) *c >= 0x80) *c = '?';
    jstring result = (*env)->NewStringUTF(env, out);
    free(out);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeFeatures(JNIEnv *env, jobject thiz) {
    (void)thiz;
    char features[768] = "";
    const AVOption *dv = mediacodec_option("dolbyvision");
    // ffmpeg-dolby-vision-routing.patch widens the 0..1 bool to an int 0..2.
    if (dv && dv->type == AV_OPT_TYPE_INT && dv->max >= 2) strncat(features, "ffmpeg-dv-routing,", sizeof(features) - strlen(features) - 1);
    if (mediacodec_option("hw_min_height")) strncat(features, "ffmpeg-sd-software,", sizeof(features) - strlen(features) - 1);
    if (mediacodec_option("color_info")) strncat(features, "ffmpeg-color-info,", sizeof(features) - strlen(features) - 1);
    // ffmpeg-mediacodec-source-colour.patch: colour from a codec string for a container without it.
    if (mediacodec_option("source_trc")) strncat(features, "ffmpeg-source-colour,", sizeof(features) - strlen(features) - 1);
    void *mpv = dlopen("libmpv.so", RTLD_NOW | RTLD_NOLOAD);
    const void *egl = mpv ? dlsym(mpv, "ambient_mpv_egl_hdr_surface") : NULL;
    if (!egl) egl = dlsym(RTLD_DEFAULT, "ambient_mpv_egl_hdr_surface");
    if (egl && *(const int *)egl == 1) strncat(features, "mpv-egl-hdr-surface,", sizeof(features) - strlen(features) - 1);
    const int *svp = mpv ? dlsym(mpv, "ambient_mpv_svp_resident") : NULL;
    if (!svp) svp = dlsym(RTLD_DEFAULT, "ambient_mpv_svp_resident");
    if (svp && *svp == 1) strncat(features, "mpv-svp-resident,", sizeof(features) - strlen(features) - 1);
    const int *planes = mpv ? dlsym(mpv, "ambient_mpv_planes_resident") : NULL;
    if (!planes) planes = dlsym(RTLD_DEFAULT, "ambient_mpv_planes_resident");
    void *svp_lib = dlopen("libambientsvp.so", RTLD_NOW | RTLD_LOCAL);
    if (planes && *planes == 1 && svp_lib && dlsym(svp_lib, "ambient_svp_ahb_submit_planes"))
        strncat(features, "mpv-planes-resident,", sizeof(features) - strlen(features) - 1);
    if (planes && *planes == 1 && svp_lib && dlsym(svp_lib, "ambient_svp_ahb_submit_planes") &&
        decoder_option("hevc_mediacodec", "ambient_raw_hdrplus"))
        strncat(features, "mpv-hdrplus-resident,", sizeof(features) - strlen(features) - 1);
    const int *seamless = mpv ? dlsym(mpv, "ambient_mpv_svp_seamless") : NULL;
    if (!seamless) seamless = dlsym(RTLD_DEFAULT, "ambient_mpv_svp_seamless");
    if (seamless && *seamless >= 1) strncat(features, "mpv-svp-seamless,", sizeof(features) - strlen(features) - 1);
    if (seamless && *seamless >= 2) strncat(features, "mpv-svp-seamless-warm,", sizeof(features) - strlen(features) - 1);
    const int *parallel = mpv ? dlsym(mpv, "ambient_mpv_svp_parallel") : NULL;
    if (!parallel) parallel = dlsym(RTLD_DEFAULT, "ambient_mpv_svp_parallel");
    if (parallel && *parallel == 1 && svp_lib && dlsym(svp_lib, "ambient_svp_set_parallel"))
        strncat(features, "mpv-svp-parallel,", sizeof(features) - strlen(features) - 1);
    const int *gpumotion = mpv ? dlsym(mpv, "ambient_mpv_svp_gpu_motion") : NULL;
    if (!gpumotion) gpumotion = dlsym(RTLD_DEFAULT, "ambient_mpv_svp_gpu_motion");
    if (gpumotion && *gpumotion == 1 && svp_lib && dlsym(svp_lib, "ambient_svp_set_gpu_motion"))
        strncat(features, "mpv-svp-gpu-motion,", sizeof(features) - strlen(features) - 1);
    const int *codecmv = mpv ? dlsym(mpv, "ambient_mpv_svp_codecmv") : NULL;
    if (!codecmv) codecmv = dlsym(RTLD_DEFAULT, "ambient_mpv_svp_codecmv");
    if (codecmv && *codecmv == 1 && svp_lib && dlsym(svp_lib, "ambient_svp_push_hints") &&
        mediacodec_option("h264_sw_max_height"))
        strncat(features, "mpv-svp-codec-vectors,", sizeof(features) - strlen(features) - 1);
    const int *frames = mpv ? dlsym(mpv, "ambient_mpv_svp_frame_mode") : NULL;
    if (!frames) frames = dlsym(RTLD_DEFAULT, "ambient_mpv_svp_frame_mode");
    if (frames && *frames >= 1 && svp_lib && dlsym(svp_lib, "ambient_svp_scene_modes"))
        strncat(features, "mpv-svp-frame-mode,", sizeof(features) - strlen(features) - 1);
    if (frames && *frames >= 2)
        strncat(features, "mpv-svp-frame-mode-resident,", sizeof(features) - strlen(features) - 1);
    const int *half = mpv ? dlsym(mpv, "ambient_mpv_svp_half_resident") : NULL;
    if (!half) half = dlsym(RTLD_DEFAULT, "ambient_mpv_svp_half_resident");
    if (half && *half == 1 && svp_lib && dlsym(svp_lib, "ambient_svp_ahb_half_output"))
        strncat(features, "mpv-svp-half-resident,", sizeof(features) - strlen(features) - 1);
    const int *dovi = mpv ? dlsym(mpv, "ambient_mpv_dovi_resident") : NULL;
    if (!dovi) dovi = dlsym(RTLD_DEFAULT, "ambient_mpv_dovi_resident");
    if (dovi && *dovi == 1 && svp_lib && dlsym(svp_lib, "ambient_svp_ahb_submit_planes") &&
        decoder_option("hevc_mediacodec", "ambient_raw_dovi")) {
        strncat(features, "mpv-dovi-resident,", sizeof(features) - strlen(features) - 1);
        if (decoder_option("hevc_mediacodec", "ambient_raw_el"))
            strncat(features, "mpv-dovi-fel-resident,", sizeof(features) - strlen(features) - 1);
    }
    if (dovi && *dovi == 1 && svp_lib && dlsym(svp_lib, "ambient_svp_ahb_submit_planes") &&
        decoder_option("av1_mediacodec", "ambient_raw_dovi"))
        strncat(features, "mpv-dovi-av1-resident,", sizeof(features) - strlen(features) - 1);
    const int *woven = mpv ? dlsym(mpv, "ambient_mpv_woven_resident") : NULL;
    if (!woven) woven = dlsym(RTLD_DEFAULT, "ambient_mpv_woven_resident");
    char fingerprint[256];
    if (woven && *woven == 1 && planes && *planes == 1 && svp_lib &&
        dlsym(svp_lib,"ambient_svp_ahb_submit_planes") &&
        (decoder_option("mpeg2_mediacodec","ambient_woven_fields") ||
          decoder_option("h264_mediacodec","ambient_woven_fields") ||
          decoder_option("hevc_mediacodec","ambient_woven_fields")) &&
        ambient_woven_fingerprint(fingerprint) && ambient_woven_firmware(fingerprint))
        strncat(features,"mpv-woven-resident,",sizeof(features)-strlen(features)-1);
    void *avfilter = dlopen("libavfilter.so", RTLD_NOW | RTLD_LOCAL);
    if (avfilter) {
        const void *(*get_filter)(const char *) = dlsym(avfilter, "avfilter_get_by_name");
        if (get_filter && get_filter("bwdif_vulkan"))
            strncat(features, "bwdif-vulkan,", sizeof(features) - strlen(features) - 1);
        dlclose(avfilter);
    }
    if (svp_lib) dlclose(svp_lib);
    if (mpv) dlclose(mpv);
    return new_utf(env, features);
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeVulkanSupport(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    mpv_handle *mpv = mpv_create();
    if (!mpv) return 0;
    int result = 0;
    if (mpv_set_option_string(mpv, "gpu-context", "androidvk") >= 0 &&
        mpv_set_option_string(mpv, "vo", "gpu-next") >= 0) result |= 1;
    mpv_terminate_destroy(mpv);
    const enum AVCodecID ids[] = {AV_CODEC_ID_H264, AV_CODEC_ID_HEVC, AV_CODEC_ID_AV1, AV_CODEC_ID_VP9};
    for (size_t c = 0; c < sizeof(ids) / sizeof(ids[0]); ++c) {
        const AVCodec *codec = avcodec_find_decoder(ids[c]);
        if (!codec) continue;
        const AVCodecHWConfig *config;
        for (int i = 0; (config = avcodec_get_hw_config(codec, i)); ++i)
            if (config->device_type == AV_HWDEVICE_TYPE_VULKAN) result |= 2;
    }
    return result;
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativePlaybackError(JNIEnv *env, jobject thiz, jlong handle) {
    (void)env; (void)thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    return ctx ? ctx->playback_error : 0;
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeEndReason(JNIEnv *env, jobject thiz, jlong handle) {
    (void)env; (void)thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    return ctx ? ctx->end_reason : -1;
}

JNIEXPORT jstring JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeVersion(JNIEnv *env, jobject thiz) {
    (void) thiz;
    unsigned long version = mpv_client_api_version();
    char buffer[64];
    snprintf(buffer, sizeof(buffer), "libmpv-client-api-%u.%u",
             (unsigned int)((version >> 16) & 0xffffu), (unsigned int)(version & 0xffffu));
    return new_utf(env, buffer);
}

JNIEXPORT jlong JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeCreate(JNIEnv *env, jobject thiz) {
    (void) thiz;
    // Both Android video output and MediaCodec obtain the VM through FFmpeg.
    JavaVM *vm = NULL;
    if ((*env)->GetJavaVM(env, &vm) != JNI_OK || av_jni_set_java_vm(vm, NULL) < 0)
        return 0;
    ambient_mpv_context *ctx = calloc(1, sizeof(*ctx));
    if (!ctx) return 0;
    ctx->wakeup_fd = -1;
    ctx->mpv = mpv_create();
    if (!ctx->mpv) { free(ctx); return 0; }
    // Atomic creation preserves the nonblocking callback and CLOEXEC contract.
    // Counter allocation failure leaves the existing Java polling fallback active.
    ctx->wakeup_fd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    if (ctx->wakeup_fd >= 0) {
        mpv_set_wakeup_callback(ctx->mpv, on_mpv_wakeup, ctx);
    }
    // Level and redaction: see requested_log_level()/redact_credentials(). HDR/AV diagnostics
    // that matter in the field are logged by the Kotlin controller (HDR-AUDIT/AV-AUDIT).
    mpv_request_log_messages(ctx->mpv, requested_log_level());
    return (jlong)(intptr_t)ctx;
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeInitialize(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env; (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    return ctx && ctx->mpv ? mpv_initialize(ctx->mpv) : MPV_ERROR_INVALID_PARAMETER;
}

JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeDestroy(JNIEnv *env, jobject thiz, jlong handle) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx) return;
    // Stop the renderer before releasing the Java Surface it may still use.
    if (ctx->mpv) {
        mpv_set_wakeup_callback(ctx->mpv, NULL, NULL);
        mpv_terminate_destroy(ctx->mpv);
    }
    // The Java owner joins the waiter before this call; do not close a still-polled fd.
    close_wakeup_fd(ctx);
    if (ctx->surface) {
        (*env)->DeleteGlobalRef(env, ctx->surface);
        ctx->surface = NULL;
    }
    free(ctx);
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeSetOptionString(JNIEnv *env, jobject thiz, jlong handle, jstring name, jstring value) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv || !name || !value) return MPV_ERROR_INVALID_PARAMETER;
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    const char *v = (*env)->GetStringUTFChars(env, value, NULL);
    int result = mpv_set_option_string(ctx->mpv, n, v);
    (*env)->ReleaseStringUTFChars(env, name, n);
    (*env)->ReleaseStringUTFChars(env, value, v);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeSetPropertyString(JNIEnv *env, jobject thiz, jlong handle, jstring name, jstring value) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv || !name || !value) return MPV_ERROR_INVALID_PARAMETER;
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    const char *v = (*env)->GetStringUTFChars(env, value, NULL);
    int result = mpv_set_property_string(ctx->mpv, n, v);
    (*env)->ReleaseStringUTFChars(env, name, n);
    (*env)->ReleaseStringUTFChars(env, value, v);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeSetPropertyDouble(JNIEnv *env, jobject thiz, jlong handle, jstring name, jdouble value) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv || !name) return MPV_ERROR_INVALID_PARAMETER;
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    double v = value;
    int result = mpv_set_property(ctx->mpv, n, MPV_FORMAT_DOUBLE, &v);
    (*env)->ReleaseStringUTFChars(env, name, n);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeGetPropertyString(JNIEnv *env, jobject thiz, jlong handle, jstring name) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv || !name) return NULL;
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    char *value = mpv_get_property_string(ctx->mpv, n);
    (*env)->ReleaseStringUTFChars(env, name, n);
    if (!value) return NULL;
    jstring result = new_utf(env, value);
    mpv_free(value);
    return result;
}

JNIEXPORT jdouble JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeGetPropertyDouble(JNIEnv *env, jobject thiz, jlong handle, jstring name, jdouble fallback) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv || !name) return fallback;
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    double value = fallback;
    if (mpv_get_property(ctx->mpv, n, MPV_FORMAT_DOUBLE, &value) < 0) value = fallback;
    (*env)->ReleaseStringUTFChars(env, name, n);
    return value;
}

JNIEXPORT jboolean JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeReadGeometry(JNIEnv *env, jobject thiz, jlong handle, jboolean display, jdoubleArray out) {
    (void) thiz;
    if (!out || (*env)->GetArrayLength(env, out) < 2) return JNI_FALSE;
    ambient_mpv_context *ctx = ctx_from(handle);
    jdouble values[2] = {0.0, 0.0};
    if (ctx && ctx->mpv) {
        const char *width = display ? "video-params/dw" : "width";
        const char *height = display ? "video-params/dh" : "height";
        if (mpv_get_property(ctx->mpv, width, MPV_FORMAT_DOUBLE, &values[0]) < 0) values[0] = 0.0;
        if (mpv_get_property(ctx->mpv, height, MPV_FORMAT_DOUBLE, &values[1]) < 0) values[1] = 0.0;
    }
    (*env)->SetDoubleArrayRegion(env, out, 0, 2, values);
    return JNI_TRUE;
}

/* Mode 0: drops; mode 1: drops and SVP cost; mode 2: SVP runtime reason. */
JNIEXPORT jboolean JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeReadRenderSample(JNIEnv *env, jobject thiz, jlong handle, jint mode, jdoubleArray out) {
    (void) thiz;
    if (mode < 0 || mode > 2 || !out || (*env)->GetArrayLength(env, out) < 6) return JNI_FALSE;
    static const char *const names[6] = {
        "frame-drop-count", "decoder-frame-drop-count", "vf-metadata/plex-svp/bypass",
        "vf-metadata/plex-svp/analysis-us", "vf-metadata/plex-svp/synthesis-us", "vf-metadata/plex-svp/passthrough",
    };
    static const unsigned masks[] = {0x03, 0x1f, 0x24};
    ambient_mpv_context *ctx = ctx_from(handle);
    jdouble values[6] = {0};
    for (unsigned i = 0; i < 6; ++i) {
        if (!(masks[mode] & (1u << i))) continue;
        const double fallback = i < 2 ? NAN : 0.0;
        values[i] = fallback;
        if (ctx && ctx->mpv && mpv_get_property(ctx->mpv, names[i], MPV_FORMAT_DOUBLE, &values[i]) < 0)
            values[i] = fallback;
    }
    (*env)->SetDoubleArrayRegion(env, out, 0, 6, values);
    return JNI_TRUE;
}

/* Fixed live string groups: transfer, GPU route, decoder/codec, HDR target. */
JNIEXPORT jboolean JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeReadTextSample(JNIEnv *env, jobject thiz, jlong handle, jint mode, jobjectArray out) {
    (void) thiz;
    if (mode < 0 || mode > 3 || !out || (*env)->GetArrayLength(env, out) < 3) return JNI_FALSE;
    static const char *const names[4][3] = {
        {"video-params/gamma", "video-dec-params/gamma", NULL},
        {"current-vo", "gpu-api", NULL},
        {"hwdec-current", "video-codec-name", NULL},
        {"video-target-params/gamma", "video-target-params/primaries", "video-target-params/pixelformat"},
    };
    ambient_mpv_context *ctx = ctx_from(handle);
    for (unsigned i = 0; i < 3; ++i) {
        jstring value = NULL;
        if (ctx && ctx->mpv && names[mode][i]) {
            char *text = mpv_get_property_string(ctx->mpv, names[mode][i]);
            if (text) {
                value = new_utf(env, text);
                mpv_free(text);
                if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
            }
        }
        (*env)->SetObjectArrayElement(env, out, (jsize)i, value);
        if (value) (*env)->DeleteLocalRef(env, value);
        if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    }
    return JNI_TRUE;
}

/* The pinned MPV path-list option accepts a node array of strings. Submit the
 * complete ordered chain once; no separator escaping or intermediate chains.
 * Large lists and older binaries keep the existing command-by-command fallback.
 */
JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeSetShaderList(JNIEnv *env, jobject thiz, jlong handle, jobjectArray paths) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv || !paths) return MPV_ERROR_INVALID_PARAMETER;
    enum { MAX_SHADER_LIST = 32 };
    jsize count = (*env)->GetArrayLength(env, paths);
    if (count > MAX_SHADER_LIST) return MPV_ERROR_INVALID_PARAMETER;
    mpv_node values[MAX_SHADER_LIST] = {0};
    jstring refs[MAX_SHADER_LIST] = {0};
    jint result = MPV_ERROR_INVALID_PARAMETER;
    jsize filled = 0;
    for (; filled < count; ++filled) {
        jstring ref = (jstring)(*env)->GetObjectArrayElement(env, paths, filled);
        if (!ref) goto cleanup;
        const char *path = (*env)->GetStringUTFChars(env, ref, NULL);
        if (!path) {
            (*env)->DeleteLocalRef(env, ref);
            result = MPV_ERROR_NOMEM;
            goto cleanup;
        }
        refs[filled] = ref;
        values[filled].format = MPV_FORMAT_STRING;
        values[filled].u.string = (char *)path;
    }
    // MPV's option cache does not notify the renderer when values are equal.
    // If the actual native list is identical (including aliased Java keys),
    // or cannot be inspected, retain the legacy explicit reload behavior.
    mpv_node current = {0};
    result = mpv_get_property(ctx->mpv, "glsl-shaders", MPV_FORMAT_NODE, &current);
    if (result < 0) goto cleanup;
    bool known = current.format == MPV_FORMAT_NODE_ARRAY && current.u.list;
    bool same = known && current.u.list->num == count;
    for (jsize i = 0; same && i < count; ++i) {
        mpv_node *entry = &current.u.list->values[i];
        same = entry->format == MPV_FORMAT_STRING && entry->u.string &&
            strcmp(entry->u.string, values[i].u.string) == 0;
    }
    mpv_free_node_contents(&current);
    if (!known || same) {
        result = MPV_ERROR_INVALID_PARAMETER;
        goto cleanup;
    }
    mpv_node_list list = {.num = count, .values = values, .keys = NULL};
    mpv_node node = {.format = MPV_FORMAT_NODE_ARRAY, .u.list = &list};
    result = mpv_set_property(ctx->mpv, "glsl-shaders", MPV_FORMAT_NODE, &node);
cleanup:
    for (jsize i = 0; i < filled; ++i) {
        (*env)->ReleaseStringUTFChars(env, refs[i], values[i].u.string);
        (*env)->DeleteLocalRef(env, refs[i]);
    }
    return result;
}

/* Track metadata stays live. Fixed native field names avoid repeated Java string conversion. */
static bool mpv_track_put_text(JNIEnv *env, ambient_mpv_context *ctx, const char *name,
                               jobjectArray out, jsize slot, bool *present) {
    char *value = ctx && ctx->mpv && name ? mpv_get_property_string(ctx->mpv, name) : NULL;
    if (present) *present = value != NULL;
    jstring text = value ? new_utf(env, value) : NULL;
    if (value) mpv_free(value);
    if ((*env)->ExceptionCheck(env)) return false;
    (*env)->SetObjectArrayElement(env, out, slot, text);
    if (text) (*env)->DeleteLocalRef(env, text);
    return !(*env)->ExceptionCheck(env);
}

JNIEXPORT jboolean JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeReadTrackSelection(JNIEnv *env, jobject thiz, jlong handle, jobjectArray out) {
    (void)thiz;
    static const char *const names[] = {"vid", "aid", "sid", "secondary-sid",
        "current-tracks/video/id", "current-tracks/audio/id", "current-tracks/sub/id"};
    if (!out || (*env)->GetArrayLength(env, out) < 7) return JNI_FALSE;
    ambient_mpv_context *ctx = ctx_from(handle);
    for (jsize i = 0; i < 7; ++i)
        if (!mpv_track_put_text(env, ctx, names[i], out, i, NULL)) return JNI_FALSE;
    return JNI_TRUE;
}

static double mpv_track_double(ambient_mpv_context *ctx, const char *name, double fallback) {
    double value = fallback;
    if (ctx && ctx->mpv && mpv_get_property(ctx->mpv, name, MPV_FORMAT_DOUBLE, &value) < 0)
        value = fallback;
    return value;
}

JNIEXPORT jboolean JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeReadTrackEntry(JNIEnv *env, jobject thiz, jlong handle, jint index, jobjectArray text, jdoubleArray numbers) {
    (void)thiz;
    if (index < 0 || !text || !numbers || (*env)->GetArrayLength(env, text) < 6 ||
        (*env)->GetArrayLength(env, numbers) < 2) return JNI_FALSE;
    ambient_mpv_context *ctx = ctx_from(handle);
    char name[96];
    jdouble values[2] = {-1.0, 0.0};
    bool present = false;
    snprintf(name, sizeof(name), "track-list/%d/type", (int)index);
    if (!mpv_track_put_text(env, ctx, name, text, 0, &present)) return JNI_FALSE;
    if (present) {
        snprintf(name, sizeof(name), "track-list/%d/id", (int)index);
        values[0] = mpv_track_double(ctx, name, -1.0);
    }
    /* Kotlin Double.toInt truncates negative fractions toward zero and maps NaN to zero. */
    bool valid = present && !(values[0] <= -1.0);
    if (valid) {
        snprintf(name, sizeof(name), "track-list/%d/title", (int)index);
        if (!mpv_track_put_text(env, ctx, name, text, 1, NULL)) return JNI_FALSE;
        snprintf(name, sizeof(name), "track-list/%d/demux-channel-count", (int)index);
        values[1] = mpv_track_double(ctx, name, 0.0);
    } else if (!mpv_track_put_text(env, ctx, NULL, text, 1, NULL)) return JNI_FALSE;
    static const char *const fields[] = {"codec", "lang", "selected", "forced"};
    for (jsize i = 0; i < 4; ++i) {
        snprintf(name, sizeof(name), "track-list/%d/%s", (int)index, fields[i]);
        if (!mpv_track_put_text(env, ctx, valid ? name : NULL, text, i + 2, NULL)) return JNI_FALSE;
    }
    (*env)->SetDoubleArrayRegion(env, numbers, 0, 2, values);
    return !(*env)->ExceptionCheck(env);
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeCommand(JNIEnv *env, jobject thiz, jlong handle, jobjectArray args) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv || !args) return MPV_ERROR_INVALID_PARAMETER;
    jsize count = (*env)->GetArrayLength(env, args);
    // Typical playback commands have only a handful of arguments. Avoid two heap
    // allocations per JNI command while retaining a bounded stack and arbitrary long commands.
    enum { LOCAL_ARGS = 16 };
    const char *local_argv[LOCAL_ARGS + 1] = {0};
    jstring local_refs[LOCAL_ARGS] = {0};
    const bool heap = count > LOCAL_ARGS;
    const char **argv = heap ? calloc((size_t)count + 1, sizeof(char *)) : local_argv;
    jstring *refs = heap ? calloc((size_t)count, sizeof(jstring)) : local_refs;
    if (!argv || !refs) { if (heap) { free(argv); free(refs); } return MPV_ERROR_NOMEM; }
    int result = 0;
    jsize filled = 0;
    for (; filled < count; ++filled) {
        refs[filled] = (jstring)(*env)->GetObjectArrayElement(env, args, filled);
        if (!refs[filled]) { argv[filled] = ""; continue; }
        argv[filled] = (*env)->GetStringUTFChars(env, refs[filled], NULL);
        // NULL means out of memory (an OutOfMemoryError is pending): a NULL entry would end
        // mpv's argument list early and must never reach ReleaseStringUTFChars.
        if (!argv[filled]) {
            (*env)->DeleteLocalRef(env, refs[filled]);
            refs[filled] = NULL;
            result = MPV_ERROR_NOMEM;
            break;
        }
    }
    if (result == 0) {
        argv[count] = NULL;
        result = mpv_command(ctx->mpv, argv);
    }
    for (jsize i = 0; i < filled; ++i) {
        if (refs[i]) {
            (*env)->ReleaseStringUTFChars(env, refs[i], argv[i]);
            (*env)->DeleteLocalRef(env, refs[i]);
        }
    }
    if (heap) { free(argv); free(refs); }
    return result;
}

/* Keep the existing void JNI ABI: failures are Java exceptions, not ignored mpv errors.
 * Never remove a global reference while the native VO may still use its wid. */
static void surface_failure(JNIEnv *env, const char *message) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass type = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (type) {
        (*env)->ThrowNew(env, type, message);
        (*env)->DeleteLocalRef(env, type);
    }
}

JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeAttachSurface(JNIEnv *env, jobject thiz, jlong handle, jobject surface) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv || !surface || ctx->surface) {
        surface_failure(env, "MPV surface attach requires a retired previous surface");
        return;
    }
    jobject next = (*env)->NewGlobalRef(env, surface);
    if (!next) {
        surface_failure(env, "MPV surface reference allocation failed");
        return;
    }
    int64_t wid = (int64_t)(intptr_t)next;
    if (mpv_set_option(ctx->mpv, "wid", MPV_FORMAT_INT64, &wid) < 0) {
        (*env)->DeleteGlobalRef(env, next);
        surface_failure(env, "MPV rejected surface window");
        return;
    }
    ctx->surface = next;
}

JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeDetachSurface(JNIEnv *env, jobject thiz, jlong handle) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv) {
        surface_failure(env, "MPV surface detach has no native owner");
        return;
    }
    if (!ctx->surface) return;
    if (mpv_set_property_string(ctx->mpv, "force-window", "no") < 0 ||
        mpv_set_property_string(ctx->mpv, "vo", "null") < 0) {
        surface_failure(env, "MPV rejected video output retirement");
        return;
    }
    int64_t wid = 0;
    if (mpv_set_option(ctx->mpv, "wid", MPV_FORMAT_INT64, &wid) < 0) {
        surface_failure(env, "MPV rejected window reset");
        return;
    }
    (*env)->DeleteGlobalRef(env, ctx->surface);
    ctx->surface = NULL;
}

/* These failures concern submission/pool/queue resources shared by raw-plane and RGB
 * imports. Do not retry the same interop on the RGB route after such a rejection.
 * Warnings are enabled by default even if in-app diagnostics are off. Match the exact
 * native diagnostic and reason, not arbitrary mentions of GPU errors. */
static int hard_ahb_import_rejection(const char *text) {
    const char *prefix = "Ambient AHB import rejected: ";
    const char *reason = text ? strstr(text, prefix) : NULL;
    if (!reason) return 0;
    reason += strlen(prefix);
    static const char *hard[] = {
        "gpu submit", "no free job slot", "vulkan frame pool init", "vulkan output frame",
        "frame storage", "mediacodec release to surface", "aimage acquire (no matching timestamp)",
    };
    for (size_t i = 0; i < sizeof(hard) / sizeof(hard[0]); ++i)
        if (strncmp(reason, hard[i], strlen(hard[i])) == 0 &&
            strncmp(reason + strlen(hard[i]), " (", 2) == 0) return 1;
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativePollEvent(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env; (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv) return MPV_EVENT_NONE;
    ctx->hard_ahb_reject_event = 0;
    mpv_event *event = mpv_wait_event(ctx->mpv, 0.0);
    if (event && event->event_id == MPV_EVENT_PROPERTY_CHANGE) {
        mpv_event_property *property = event->data;
        ctx->prop_id = event->reply_userdata;
        ctx->prop_format = property ? property->format : MPV_FORMAT_NONE;
        ctx->prop_string[0] = '\0';
        if (property && property->data) {
            if (property->format == MPV_FORMAT_FLAG) ctx->prop_flag = *(int *) property->data;
            else if (property->format == MPV_FORMAT_DOUBLE) ctx->prop_double = *(double *) property->data;
            else if (property->format == MPV_FORMAT_STRING) {
                const char *text = *(char **) property->data;
                snprintf(ctx->prop_string, sizeof(ctx->prop_string), "%s", text ? text : "");
            }
        } else {
            ctx->prop_format = MPV_FORMAT_NONE;
        }
    }
    if (event && event->event_id == MPV_EVENT_START_FILE) ctx->playback_error = 0;
    if (event && event->event_id == MPV_EVENT_END_FILE) {
        mpv_event_end_file *end = event->data;
        ctx->end_reason = end->reason;
        ctx->playback_error = end->reason == MPV_END_FILE_REASON_ERROR ? end->error : 0;
    }
    if (event && event->event_id == MPV_EVENT_LOG_MESSAGE) {
        mpv_event_log_message *message = event->data;
        ctx->hard_ahb_reject_event = message && hard_ahb_import_rejection(message->text);
        char text[2048];
        snprintf(text, sizeof(text), "%s", message->text ? message->text : "");
        redact_credentials(text, sizeof(text));
        redact_url_queries(text);
        __android_log_print(ANDROID_LOG_INFO, "AmbientMPV", "%s: %s", message->prefix, text);
        ambient_mpv_capture(message->log_level, message->prefix, text);
    }
    return event ? event->event_id : MPV_EVENT_NONE;
}

/* The owner drains and consumes one event at a time. Pack the event type and
 * property header and flag value into the poll result; leave the legacy JNI ABI intact.
 * Observers use small positive IDs. Reject out-of-range IDs instead of aliasing.
 */
JNIEXPORT jlong JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativePollEventPacked(JNIEnv *env, jobject thiz, jlong handle) {
    jint event = Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativePollEvent(env, thiz, handle);
    uint64_t word = (uint32_t)event & UINT64_C(0x7fff);
    if (event == MPV_EVENT_PROPERTY_CHANGE) {
        ambient_mpv_context *ctx = ctx_from(handle);
        uint64_t id = ctx->prop_id <= INT32_MAX ? ctx->prop_id : 0;
        word |= ((uint64_t)(uint32_t)ctx->prop_format & UINT64_C(0xffff)) << 16;
        word |= id << 32;
        if (ctx->prop_format == MPV_FORMAT_FLAG && ctx->prop_flag) word |= UINT64_C(0x8000);
    } else if (event == MPV_EVENT_LOG_MESSAGE) {
        ambient_mpv_context *ctx = ctx_from(handle);
        if (ctx->hard_ahb_reject_event) word |= UINT64_C(0x8000);
    }
    return (jlong)word;
}

/* --- Event-driven playback state ------------------------------------------------------------ */

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeObserveProperty(JNIEnv *env, jobject thiz, jlong handle, jlong id, jstring name, jint format) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    if (!ctx || !ctx->mpv || !name) return MPV_ERROR_INVALID_PARAMETER;
    if (format != MPV_FORMAT_FLAG && format != MPV_FORMAT_DOUBLE && format != MPV_FORMAT_STRING) return MPV_ERROR_INVALID_PARAMETER;
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    int result = mpv_observe_property(ctx->mpv, (uint64_t) id, n, (mpv_format) format);
    (*env)->ReleaseStringUTFChars(env, name, n);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeWakeupFd(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env; (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    return ctx ? ctx->wakeup_fd : -1;
}

/* Blocks up to timeout_ms for mpv activity on [fd]. 1 = woken (counter consumed), 0 = timeout,
 * -1 = fd closed or invalid (the player was destroyed). Touches only the fd, never the context. */
JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeWaitWakeup(JNIEnv *env, jobject thiz, jint fd, jint timeout_ms) {
    (void) env; (void) thiz;
    if (fd < 0) return -1;
    struct pollfd pfd = { .fd = fd, .events = POLLIN, .revents = 0 };
    int ready = poll(&pfd, 1, timeout_ms);
    if (ready < 0) return errno == EINTR ? 0 : -1;
    if (ready == 0) return 0;
    if (pfd.revents & (POLLNVAL | POLLERR | POLLHUP)) return -1;
    // A non-semaphore eventfd consumes all pending notifications in one read.
    // A write racing after the read leaves the fd readable for the next poll.
    uint64_t count;
    ssize_t n = read(fd, &count, sizeof(count));
    if (n == (ssize_t)sizeof(count)) return 1;
    if (n < 0 && (errno == EINTR || errno == EAGAIN)) return 0;
    return -1;
}

/* Wakes the Java waiter immediately (used before destroy so it can exit). */
JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeInterruptWakeup(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env; (void) thiz;
    on_mpv_wakeup(ctx_from(handle));
}

JNIEXPORT jlong JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeEventPropertyId(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env; (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    return ctx ? (jlong) ctx->prop_id : 0;
}

JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeEventPropertyFormat(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env; (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    return ctx ? ctx->prop_format : MPV_FORMAT_NONE;
}

JNIEXPORT jboolean JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeEventPropertyFlag(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env; (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    return ctx && ctx->prop_flag ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jdouble JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeEventPropertyDouble(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env; (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    return ctx ? ctx->prop_double : 0.0;
}

JNIEXPORT jstring JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeEventPropertyString(JNIEnv *env, jobject thiz, jlong handle) {
    (void) thiz;
    ambient_mpv_context *ctx = ctx_from(handle);
    return ctx ? new_utf(env, ctx->prop_string) : NULL;
}

/* --- Diagnostic log capture JNI ------------------------------------------------------------ */

JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeSetDiagnosticCapture(JNIEnv *env, jobject thiz, jboolean enabled, jboolean verbose) {
    (void) env; (void) thiz;
    atomic_store(&ambient_mpv_verbose, verbose ? 1 : 0);
    atomic_store(&ambient_mpv_capture_enabled, enabled ? 1 : 0);
    if (!enabled) {
        pthread_mutex_lock(&ambient_mpv_capture_lock);
        ambient_mpv_capture_head = 0;
        ambient_mpv_capture_count = 0;
        ambient_mpv_capture_dropped = 0;
        pthread_mutex_unlock(&ambient_mpv_capture_lock);
    }
}

/* Queued lines ("P|prefix: text"), plus "W|ambient: N lines dropped" after an overflow. */
JNIEXPORT jobjectArray JNICALL
Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeDrainDiagnosticLog(JNIEnv *env, jobject thiz) {
    (void) thiz;
    static char lines[AMBIENT_MPV_CAPTURE_LINES][AMBIENT_MPV_CAPTURE_CHARS];
    static pthread_mutex_t drain_lock = PTHREAD_MUTEX_INITIALIZER;
    pthread_mutex_lock(&drain_lock);
    unsigned long dropped = 0;
    size_t count = ambient_mpv_capture_take(lines, &dropped);
    jclass string_class = (*env)->FindClass(env, "java/lang/String");
    jobjectArray result = string_class ? (*env)->NewObjectArray(env, (jsize)(count + (dropped ? 1 : 0)), string_class, NULL) : NULL;
    if (result) {
        jsize index = 0;
        if (dropped) {
            char note[64];
            snprintf(note, sizeof(note), "W|ambient: %lu lines dropped", dropped);
            jstring value = (*env)->NewStringUTF(env, note);
            if (value) { (*env)->SetObjectArrayElement(env, result, index, value); (*env)->DeleteLocalRef(env, value); }
            index++;
        }
        for (size_t i = 0; i < count && !(*env)->ExceptionCheck(env); ++i, ++index) {
            jstring value = (*env)->NewStringUTF(env, lines[i]);
            if (!value) break;
            (*env)->SetObjectArrayElement(env, result, index, value);
            (*env)->DeleteLocalRef(env, value);
        }
    }
    pthread_mutex_unlock(&drain_lock);
    return result;
}
