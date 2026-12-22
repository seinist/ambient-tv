/* Host regression test for fatal engine startup. No copyrighted game data.
 * Build against the pinned Libretro header and a host EGL implementation.
 * The Python driver generates intentionally incomplete synthetic packages. */
#define _POSIX_C_SOURCE 200809L
#include <EGL/egl.h>
#include <dlfcn.h>
#include <libretro.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static struct retro_hw_render_callback hw;
static bool have_hw;
static unsigned shutdowns;
static const char *directory;
static EGLDisplay display = EGL_NO_DISPLAY;
static EGLContext context = EGL_NO_CONTEXT;
static EGLSurface surface = EGL_NO_SURFACE;

static uintptr_t framebuffer(void) { return 0; }
static retro_proc_address_t proc(const char *name) {
    return (retro_proc_address_t)eglGetProcAddress(name);
}
static void logger(enum retro_log_level level, const char *format, ...) {
    (void)level;
    va_list ap;
    va_start(ap, format);
    vfprintf(stderr, format, ap);
    va_end(ap);
}
static bool environment(unsigned cmd, void *data) {
    switch (cmd) {
    case RETRO_ENVIRONMENT_SHUTDOWN:
        ++shutdowns;
        return true;
    case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
        ((struct retro_log_callback *)data)->log = logger;
        return true;
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
    case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
        *(const char **)data = directory;
        return true;
    case RETRO_ENVIRONMENT_SET_HW_RENDER: {
        struct retro_hw_render_callback *request = data;
        if (request->context_type != RETRO_HW_CONTEXT_OPENGLES2 &&
            request->context_type != RETRO_HW_CONTEXT_OPENGLES3 &&
            request->context_type != RETRO_HW_CONTEXT_OPENGLES_VERSION)
            return false;
        request->get_current_framebuffer = framebuffer;
        request->get_proc_address = proc;
        hw = *request;
        have_hw = true;
        return true;
    }
    case RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER:
        *(enum retro_hw_context_type *)data = RETRO_HW_CONTEXT_OPENGLES2;
        return true;
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
    case RETRO_ENVIRONMENT_SET_VARIABLES:
    case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
    case RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK:
        return true;
    default:
        return false;
    }
}
static void video(const void *p, unsigned w, unsigned h, size_t pitch) {
    (void)p; (void)w; (void)h; (void)pitch;
}
static void audio(int16_t l, int16_t r) { (void)l; (void)r; }
static size_t batch(const int16_t *p, size_t n) { (void)p; return n; }
static void poll(void) {}
static int16_t input(unsigned p, unsigned d, unsigned i, unsigned k) {
    (void)p; (void)d; (void)i; (void)k; return 0;
}
static bool init_context(void) {
    EGLConfig cfg;
    EGLint count;
    const EGLint config[] = { EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_DEPTH_SIZE, 24, EGL_STENCIL_SIZE, 8, EGL_NONE };
    const EGLint pbuffer[] = { EGL_WIDTH, 640, EGL_HEIGHT, 480, EGL_NONE };
    const EGLint flags[] = { EGL_CONTEXT_CLIENT_VERSION,
        hw.context_type == RETRO_HW_CONTEXT_OPENGLES2 ? 2 : 3, EGL_NONE };
    display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, NULL, NULL) ||
        !eglBindAPI(EGL_OPENGL_ES_API) ||
        !eglChooseConfig(display, config, &cfg, 1, &count) || !count)
        return false;
    surface = eglCreatePbufferSurface(display, cfg, pbuffer);
    context = eglCreateContext(display, cfg, EGL_NO_CONTEXT, flags);
    return surface != EGL_NO_SURFACE && context != EGL_NO_CONTEXT &&
        eglMakeCurrent(display, surface, surface, context);
}

#define LOAD(symbol) do { *(void **)(&symbol) = dlsym(lib, #symbol); \
    if (!symbol) { fprintf(stderr, "Missing %s\n", #symbol); return 2; } } while (0)
int main(int argc, char **argv) {
    if (argc != 4 && (argc != 5 || strcmp(argv[4], "reject"))) return 2;
    bool expect_rejected = argc == 5;
    directory = argv[3];
    void *lib = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!lib) { fprintf(stderr, "%s\n", dlerror()); return 2; }
    void (*retro_set_environment)(retro_environment_t);
    void (*retro_set_video_refresh)(retro_video_refresh_t);
    void (*retro_set_audio_sample)(retro_audio_sample_t);
    void (*retro_set_audio_sample_batch)(retro_audio_sample_batch_t);
    void (*retro_set_input_poll)(retro_input_poll_t);
    void (*retro_set_input_state)(retro_input_state_t);
    void (*retro_init)(void), (*retro_run)(void), (*retro_unload_game)(void), (*retro_deinit)(void);
    bool (*retro_load_game)(const struct retro_game_info *);
    LOAD(retro_set_environment); LOAD(retro_set_video_refresh); LOAD(retro_set_audio_sample);
    LOAD(retro_set_audio_sample_batch); LOAD(retro_set_input_poll); LOAD(retro_set_input_state);
    LOAD(retro_init); LOAD(retro_run); LOAD(retro_load_game); LOAD(retro_unload_game); LOAD(retro_deinit);
    retro_set_environment(environment);
    retro_set_video_refresh(video); retro_set_audio_sample(audio); retro_set_audio_sample_batch(batch);
    retro_set_input_poll(poll); retro_set_input_state(input);
    retro_init();
    const struct retro_game_info game = { .path = argv[2] };
    bool loaded = retro_load_game(&game);
    if (loaded) {
        if (have_hw && !init_context()) { fprintf(stderr, "EGL setup failed\n"); return 2; }
        if (have_hw && hw.context_reset) hw.context_reset();
        for (unsigned i = 0; i < 500 && !shutdowns; ++i) {
            retro_run();
            nanosleep(&(struct timespec){ .tv_nsec = 10000000 }, NULL);
        }
        if (shutdowns == 1) {
            for (unsigned i = 0; i < 8; ++i) retro_run();
        }
        retro_unload_game();
        if (have_hw && hw.context_destroy) hw.context_destroy();
    }
    retro_deinit();
    if (display != EGL_NO_DISPLAY) {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroyContext(display, context); eglDestroySurface(display, surface); eglTerminate(display);
    }
    dlclose(lib);
    if (expect_rejected) {
        if (loaded || shutdowns != 0) {
            fprintf(stderr, "Expected clean load rejection, got loaded=%d shutdowns=%u\n", loaded, shutdowns);
            return 1;
        }
        printf("PASS engine rejected invalid content and returned to live host\n");
        return 0;
    }
    if (shutdowns != 1) { fprintf(stderr, "Expected one shutdown, got %u\n", shutdowns); return 1; }
    printf("PASS engine fatal startup requested shutdown exactly once and returned to live host\n");
    return 0;
}
