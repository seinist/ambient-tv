/* Host regression test for the pinned PrBoom core's in-game quit action.
 * Build: cc -std=c99 -Wall -Wextra -I<core>/libretro/libretro-common/include \
 *        prboom_quit_smoke.c -ldl -o prboom_quit_smoke
 * Run in an isolated directory: ./prboom_quit_smoke <core.so> <freedoom1.wad>
 * The IWAD must be a legitimately acquired Doom-compatible game.
 */
#include <dlfcn.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include "libretro.h"

static unsigned shutdowns, frames, audio_samples, polls, updates;
static unsigned pressed = UINT32_MAX;
static unsigned input_device = RETRO_DEVICE_JOYPAD;
static bool acknowledge = true;

static void logger(enum retro_log_level level, const char *fmt, ...)
{
    if (level >= RETRO_LOG_ERROR) {
        va_list args;
        va_start(args, fmt);
        vfprintf(stderr, fmt, args);
        va_end(args);
    }
}

static bool environment(unsigned cmd, void *data)
{
    switch (cmd) {
    case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
        ((struct retro_log_callback *)data)->log = logger; return true;
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
    case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
        *(const char **)data = "."; return true;
    case RETRO_ENVIRONMENT_GET_CAN_DUPE:
        *(bool *)data = true; return true;
    case RETRO_ENVIRONMENT_GET_VARIABLE:
        ((struct retro_variable *)data)->value = NULL; return false;
    case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
        ++updates; *(bool *)data = false; return true;
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
        return true;
    case RETRO_ENVIRONMENT_SHUTDOWN:
        ++shutdowns; return acknowledge;
    default:
        return false;
    }
}

static void video(const void *p, unsigned w, unsigned h, size_t pitch)
{
    (void)p; (void)w; (void)h; (void)pitch; ++frames;
}
static void audio(int16_t l, int16_t r) { (void)l; (void)r; ++audio_samples; }
static size_t batch(const int16_t *p, size_t n) { (void)p; audio_samples += (unsigned)n; return n; }
static void poll(void) { ++polls; }
static int16_t input(unsigned port, unsigned device, unsigned index, unsigned id)
{
    (void)index;
    return port == 0 && device == input_device && id == pressed;
}

#define LOAD(name) do { *(void **)(&name) = dlsym(lib, #name); if (!name) { fprintf(stderr, "Missing %s\n", #name); return 2; } } while (0)
#define CHECK(test, detail) do { if (!(test)) { fprintf(stderr, "FAIL: %s\n", detail); return 1; } } while (0)

int main(int argc, char **argv)
{
    void *lib;
    struct retro_game_info content;
    void (*retro_init)(void), (*retro_deinit)(void), (*retro_run)(void), (*retro_unload_game)(void);
    bool (*retro_load_game)(const struct retro_game_info *);
    void (*retro_set_environment)(retro_environment_t);
    void (*retro_set_video_refresh)(retro_video_refresh_t);
    void (*retro_set_audio_sample)(retro_audio_sample_t);
    void (*retro_set_audio_sample_batch)(retro_audio_sample_batch_t);
    void (*retro_set_input_poll)(retro_input_poll_t);
    void (*retro_set_input_state)(retro_input_state_t);
    void (*retro_set_controller_port_device)(unsigned, unsigned);
    unsigned session, i, f, a, p, u, s;
    if (argc != 3) { fprintf(stderr, "usage: %s core.so iwad.wad\n", argv[0]); return 2; }
    lib = dlopen(argv[1], RTLD_NOW);
    if (!lib) { fprintf(stderr, "%s\n", dlerror()); return 2; }
    LOAD(retro_init); LOAD(retro_deinit); LOAD(retro_run); LOAD(retro_unload_game); LOAD(retro_load_game);
    LOAD(retro_set_environment); LOAD(retro_set_video_refresh); LOAD(retro_set_audio_sample);
    LOAD(retro_set_audio_sample_batch); LOAD(retro_set_input_poll); LOAD(retro_set_input_state); LOAD(retro_set_controller_port_device);
    retro_set_environment(environment); retro_set_video_refresh(video);
    retro_set_audio_sample(audio); retro_set_audio_sample_batch(batch);
    retro_set_input_poll(poll); retro_set_input_state(input);
    memset(&content, 0, sizeof(content)); content.path = argv[2];
    retro_init();
    for (session = 0; session < 3; ++session) {
        /* A frontend that declines SHUTDOWN must not cause a native exit or busy
         * re-emission; one that accepts it tears down only outside retro_run. */
        acknowledge = session != 1;
        s = shutdowns; f = frames;
        CHECK(retro_load_game(&content), "content failed to load");
        for (i = 0; i < 60; ++i) retro_run();
        CHECK(frames > f && shutdowns == s, "new session did not render or inherited a quit");
        /* First session uses a controller. Later sessions use the keyboard's
         * menu shortcut since PrBoom remembers the last selected item. */
        if (session != 0) {
            input_device = RETRO_DEVICE_KEYBOARD;
            retro_set_controller_port_device(0, RETRO_DEVICE_KEYBOARD);
        }
        pressed = session == 0 ? RETRO_DEVICE_ID_JOYPAD_START : RETROK_ESCAPE;
        retro_run(); pressed = UINT32_MAX;
        for (i = 0; i < 19; ++i) retro_run();
        pressed = session == 0 ? RETRO_DEVICE_ID_JOYPAD_UP : RETROK_q;
        retro_run(); pressed = UINT32_MAX;
        for (i = 0; i < 19; ++i) retro_run();
        pressed = session == 0 ? RETRO_DEVICE_ID_JOYPAD_A : RETROK_RETURN;
        retro_run(); pressed = UINT32_MAX;
        for (i = 0; i < 30 && shutdowns == s; ++i) retro_run();
        CHECK(shutdowns == s + 1, "in-game Quit did not request shutdown once");
        f = frames; a = audio_samples; p = polls; u = updates;
        for (i = 0; i < 8; ++i) retro_run();
        CHECK(shutdowns == s + 1, "shutdown was sent repeatedly");
        CHECK(frames == f && audio_samples == a && polls == p && updates == u,
              "quit core continued polling/rendering/updating");
        retro_unload_game();
        CHECK(shutdowns == s + 1, "teardown requested shutdown again");
        printf("PASS: session %u, shutdown accepted=%d, single quit and clean unload\n", session + 1, acknowledge);
    }
    retro_deinit();
    CHECK(shutdowns == 3, "deinit emitted a shutdown request");
    dlclose(lib);
    return 0;
}
