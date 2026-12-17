// Pixel fingerprints of presets on the deterministic audit build (scripts/build_projectm_audit.sh):
// every preset of a list is rendered from a fresh instance with a fixed clock, seeds and audio, and
// the frames at fixed checkpoints are hashed. Two preset trees with the same fingerprints render
// the same pixels; the optimizer keeps only such presets.
//
// usage: preset_render_hash <preset-root> <texture-dir> <list> <out.tsv> [width height frames]
// Output: path, status, FNV-1a hashes of the checkpoint frames (comma separated)
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <projectM-4/projectM.h>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

namespace {
bool g_failed = false;
void onFailed(const char*, const char*, void*) { g_failed = true; }

void feed(projectm_handle pm, int frame) {
    constexpr int kRate = 44100, kCount = kRate / 60;
    std::vector<float> pcm(kCount * 2);
    for (int i = 0; i < kCount; ++i) {
        const double t = double(frame * kCount + i) / kRate;
        const double beat = std::exp(-std::fmod(t, 0.5) * 12.0);
        const double v = 0.35 * std::sin(2 * M_PI * 110 * t) + 0.2 * std::sin(2 * M_PI * 440 * t)
            + 0.15 * std::sin(2 * M_PI * 1760 * t) + 0.5 * beat * std::sin(2 * M_PI * 55 * t);
        pcm[i * 2] = pcm[i * 2 + 1] = float(v);
    }
    projectm_pcm_add_float(pm, pcm.data(), kCount, PROJECTM_STEREO);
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
    const int width = argc == 8 ? std::stoi(argv[5]) : 320;
    const int height = argc == 8 ? std::stoi(argv[6]) : 180;
    const int frames = argc == 8 ? std::stoi(argv[7]) : 240;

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
        std::cerr << "AUDIT " << name << std::endl;
        // Same seeds for every preset: shader rand uniforms and noise come from rand().
        std::srand(1);
        projectm_handle pm = projectm_create();
        if (!pm) return 4;
        projectm_set_window_size(pm, width, height);
        projectm_set_mesh_size(pm, 48, 32);
        projectm_set_fps(pm, 60);
        projectm_set_aspect_correction(pm, true);
        projectm_set_hard_cut_enabled(pm, false);
        projectm_set_preset_locked(pm, true);
        const char* paths[] = {textures.c_str()};
        projectm_set_texture_search_paths(pm, paths, 1);
        projectm_set_preset_switch_failed_event_callback(pm, onFailed, nullptr);
        g_failed = false;
        const std::string data = readFile(root + "/" + name);
        std::srand(1);
        projectm_load_preset_data(pm, data.c_str(), false);
        std::string hashes;
        for (int f = 0; f < frames; ++f) {
            feed(pm, f);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glViewport(0, 0, width, height);
            projectm_opengl_render_frame(pm);
            if ((f + 1) % 60 == 0 || f + 1 == frames) {
                glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels.data());
                uint64_t hash = 1469598103934665603ull;
                for (unsigned char byte : pixels) hash = (hash ^ byte) * 1099511628211ull;
                char text[24];
                std::snprintf(text, sizeof text, "%s%016llx", hashes.empty() ? "" : ",", (unsigned long long) hash);
                hashes += text;
            }
        }
        out << name << '\t' << (g_failed ? "failed" : "ok") << '\t' << hashes << '\n' << std::flush;
        projectm_destroy(pm);
    }
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroySurface(display, surface);
    eglDestroyContext(display, context);
    eglTerminate(display);
    return 0;
}
