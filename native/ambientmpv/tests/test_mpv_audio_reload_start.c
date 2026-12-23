// Host regression test for mpv-audio-reload-stale-frame.patch.
//
// Build a host libmpv from the pinned revision with the project's mpv patches, then:
//   ffmpeg -f lavfi -i testsrc2=s=640x320:r=24000/1001:d=60 -f lavfi -i sine=r=48000:d=60
//       -ac 6 -c:v libx264 -preset ultrafast -g 600 -c:a eac3 clip.mkv   (one line)
//   cc test_mpv_audio_reload_start.c -o t $(pkg-config --cflags --libs mpv) && ./t clip.mkv 22.434
//
// Changes audio-channels at many moments after FILE_LOADED; every start must reach
// PLAYBACK_RESTART. Without the patch most moments before the first picture hang forever.
#include <mpv/client.h>
#include <stdio.h>
#include <time.h>

static double now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1e3 + t.tv_nsec / 1e6;
}

static int starts(const char *file, const char *start, int change_ms)
{
    mpv_handle *m = mpv_create();
    const char *options[][2] = {{"vo", "null"}, {"ao", "null"}, {"cache", "no"},
        {"audio-channels", "auto-safe"}, {"force-window", "yes"}, {"start", start}};
    for (int i = 0; i < 6; i++)
        mpv_set_option_string(m, options[i][0], options[i][1]);
    mpv_initialize(m);
    mpv_command(m, (const char *[]){"loadfile", file, NULL});
    double loaded = 0, begin = now_ms();
    int ok = 0, changed = change_ms < 0;
    while (now_ms() - (loaded ? loaded : begin) < 5000) {
        int event = mpv_wait_event(m, 0.002)->event_id;
        if (event == MPV_EVENT_FILE_LOADED)
            loaded = now_ms();
        if (loaded && !changed && now_ms() - loaded >= change_ms) {
            changed = 1;
            mpv_set_property_string(m, "audio-channels", "5.1");
        }
        if (loaded && event == MPV_EVENT_PLAYBACK_RESTART) {
            ok = 1;
            break;
        }
    }
    mpv_terminate_destroy(m);
    return ok;
}

int main(int argc, char **argv)
{
    if (argc < 3)
        return 2;
    static const int moments[] = {-1, 0, 2, 5, 10, 15, 20, 30, 40, 60, 90, 120, 160, 200, 300};
    int failed = 0;
    for (unsigned i = 0; i < sizeof(moments) / sizeof(moments[0]); i++) {
        if (starts(argv[1], argv[2], moments[i]))
            continue;
        failed++;
        printf("no playback start: audio-channels changed %d ms after FILE_LOADED\n", moments[i]);
    }
    printf("%d failed\n", failed);
    return failed != 0;
}
