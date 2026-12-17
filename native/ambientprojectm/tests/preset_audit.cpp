// Host audit of MilkDrop presets on the pinned, patched projectM over Mesa GLES3 (surfaceless).
// For every preset of a list: does it load and compile on GLES, does it draw anything, and how
// long its frames take, all at the app's default quality (mesh 48x32). llvmpipe runs the GPU
// work on the CPU, so absolute times are not a TV's; relative cost ranks presets.
//
// usage: projectm_preset_audit <preset-root> <texture-dir> <list> <out.tsv> [width height frames]
// Output (one line per preset, flushed): path, status, load_ms, frame_ms, p90_ms, luma, spread, max luma
// (needs the failure names of scripts/build_projectm_audit.sh to tell "failed" from "shadererror")
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <projectM-4/projectM.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;

// "failed": preset code (equations) does not compile in projectm-eval, the same on every device.
// "shadererror": a shader failed on this driver only (Mesa); a TV's driver may accept it.
std::string g_failure;
void onFailed(const char*, const char* message, void*) {
    std::string text = message ? message : "";
    g_failure = text.rfind("shader:", 0) == 0 ? "shadererror" : "failed";
    for (char& c : text) if (c == '\n' || c == '\t') c = ' ';
    std::cerr << "FAILED " << text.substr(0, 400) << std::endl;
}

double ms(Clock::time_point a, Clock::time_point b) {
    return std::chrono::duration<double, std::milli>(b - a).count();
}

// Deterministic music-like PCM: a beat every ~0.5 s over a chord, so presets react.
void feed(projectm_handle pm, int frame, int fps) {
    constexpr int kRate = 44100;
    const int count = kRate / fps;
    std::vector<float> pcm(count * 2);
    for (int i = 0; i < count; ++i) {
        const double t = double(frame * count + i) / kRate;
        const double beat = std::exp(-std::fmod(t, 0.5) * 12.0);
        const double v = 0.35 * std::sin(2 * M_PI * 110 * t) + 0.2 * std::sin(2 * M_PI * 440 * t)
            + 0.15 * std::sin(2 * M_PI * 1760 * t) + 0.5 * beat * std::sin(2 * M_PI * 55 * t);
        pcm[i * 2] = pcm[i * 2 + 1] = float(v);
    }
    projectm_pcm_add_float(pm, pcm.data(), count, PROJECTM_STEREO);
}

std::string readFile(const std::string& path) {
    std::ifstream in(path, std::ios::binary);
    std::stringstream s;
    s << in.rdbuf();
    return s.str();
}
}  // namespace

int main(int argc, char** argv) {
    if (argc != 5 && argc != 8) {
        std::cerr << "usage: " << argv[0] << " <preset-root> <texture-dir> <list> <out.tsv> [width height frames]\n";
        return 2;
    }
    const std::string root = argv[1], textures = argv[2], list = argv[3], outPath = argv[4];
    const int width = argc == 8 ? std::stoi(argv[5]) : 480;
    const int height = argc == 8 ? std::stoi(argv[6]) : 270;
    const int frames = argc == 8 ? std::stoi(argv[7]) : 24;
    constexpr int kFps = 60;

    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) return 3;
    const EGLint configAttributes[] = {EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                                       EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_NONE};
    EGLConfig config;
    EGLint count = 0;
    if (!eglChooseConfig(display, configAttributes, &config, 1, &count) || count < 1) return 3;
    eglBindAPI(EGL_OPENGL_ES_API);
    const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, contextAttributes);
    const EGLint surfaceAttributes[] = {EGL_WIDTH, width, EGL_HEIGHT, height, EGL_NONE};
    EGLSurface surface = eglCreatePbufferSurface(display, config, surfaceAttributes);
    if (context == EGL_NO_CONTEXT || surface == EGL_NO_SURFACE || !eglMakeCurrent(display, surface, surface, context)) return 3;

    std::ofstream out(outPath, std::ios::app);
    std::ifstream names(list);
    std::vector<unsigned char> pixels(size_t(width) * height * 4);
    std::string name;
    while (std::getline(names, name)) {
        if (name.empty()) continue;
        // A fresh instance per preset: no state carried over, like a cold load in the app.
        projectm_handle pm = projectm_create();
        if (!pm) return 4;
        projectm_set_window_size(pm, width, height);
        projectm_set_mesh_size(pm, 48, 32);
        projectm_set_fps(pm, kFps);
        projectm_set_aspect_correction(pm, true);
        projectm_set_hard_cut_enabled(pm, false);
        projectm_set_preset_locked(pm, true);
        const char* paths[] = {textures.c_str()};
        projectm_set_texture_search_paths(pm, paths, 1);
        projectm_set_preset_switch_failed_event_callback(pm, onFailed, nullptr);
        g_failure.clear();
        const std::string data = readFile(root + "/" + name);
        // Announce the preset first: if it crashes the process, the driver knows which one.
        std::cerr << "AUDIT " << name << std::endl;

        const auto loadStart = Clock::now();
        projectm_load_preset_data(pm, data.c_str(), false);
        feed(pm, 0, kFps);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, width, height);
        projectm_opengl_render_frame(pm);
        glFinish();
        const double loadMs = ms(loadStart, Clock::now());

        std::vector<double> times;
        for (int f = 1; f <= frames; ++f) {
            feed(pm, f, kFps);
            const auto start = Clock::now();
            projectm_opengl_render_frame(pm);
            glFinish();
            if (f > 2) times.push_back(ms(start, Clock::now()));
        }
        glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels.data());
        double sum = 0, sumSq = 0, brightest = 0;
        for (size_t i = 0; i < pixels.size(); i += 4) {
            const double y = 0.2126 * pixels[i] + 0.7152 * pixels[i + 1] + 0.0722 * pixels[i + 2];
            sum += y;
            sumSq += y * y;
            brightest = std::max(brightest, y);
        }
        const double n = double(width) * height;
        const double mean = sum / n, spread = std::sqrt(std::max(0.0, sumSq / n - mean * mean));
        std::sort(times.begin(), times.end());
        double avg = 0;
        for (double t : times) avg += t;
        avg = times.empty() ? 0 : avg / times.size();
        const double p90 = times.empty() ? 0 : times[std::min(times.size() - 1, times.size() * 9 / 10)];
        const GLenum error = glGetError();
        const char* status = !g_failure.empty() ? g_failure.c_str() : error != GL_NO_ERROR ? "glerror" : "ok";
        char line[192];
        std::snprintf(line, sizeof line, "\t%s\t%.1f\t%.2f\t%.2f\t%.1f\t%.1f\t%.0f\n", status, loadMs, avg, p90, mean, spread, brightest);
        out << name << line << std::flush;
        projectm_destroy(pm);
    }
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroySurface(display, surface);
    eglDestroyContext(display, context);
    eglTerminate(display);
    return 0;
}
