// Host regression test for patch 0008 through the public C API:
//  * projectm_opengl_render_frame_fbo draws into a caller-owned FBO (not the default framebuffer);
//  * the 10-bit final composite (HDR) shows the same picture as the 8-bit one, within rounding.
// Instances get identical PCM; the preset avoids time-based warp motion.
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <projectM-4/projectM.h>
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <vector>

static void check(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

static const char* kPreset = R"([preset00]
fDecay=0.96
fWarpAmount=0
fWarpAnimSpeed=0
fGammaAdj=1.7
fVideoEchoZoom=1.01
fVideoEchoAlpha=0.35
nVideoEchoOrientation=1
fWaveAlpha=1.0
fWaveScale=1.4
nWaveMode=6
bAdditiveWaves=1
bBrighten=0
wave_r=0.9
wave_g=0.4
wave_b=0.15
per_frame_1=zoom=1.012; rot=0.003;
)";

struct Target {
    GLuint texture{}, fbo{};
    Target(int w, int h, GLenum internal, GLenum type) {
        glGenTextures(1, &texture);
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexImage2D(GL_TEXTURE_2D, 0, static_cast<GLint>(internal), w, h, 0, GL_RGBA, type, nullptr);
        glGenFramebuffers(1, &fbo);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE, "incomplete target");
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }
};

static std::vector<unsigned char> readRgba8(GLuint fbo, int w, int h) {
    std::vector<unsigned char> data(static_cast<size_t>(w) * h * 4);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
    glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, data.data());
    glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
    return data;
}

static std::vector<float> read1010102(GLuint fbo, int w, int h) {
    std::vector<unsigned> packed(static_cast<size_t>(w) * h);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
    glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_INT_2_10_10_10_REV, packed.data());
    glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
    std::vector<float> rgb;
    rgb.reserve(packed.size() * 3);
    for (unsigned p : packed) {
        rgb.push_back(static_cast<float>(p & 1023u) / 1023.f);
        rgb.push_back(static_cast<float>((p >> 10) & 1023u) / 1023.f);
        rgb.push_back(static_cast<float>((p >> 20) & 1023u) / 1023.f);
    }
    return rgb;
}

int main() {
    try {
        EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        check(display != EGL_NO_DISPLAY && eglInitialize(display, nullptr, nullptr), "EGL initialize");
        check(eglBindAPI(EGL_OPENGL_ES_API), "EGL bind ES");
        const EGLint attrs[] = {EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
        EGLConfig config{};
        EGLint count = 0;
        check(eglChooseConfig(display, attrs, &config, 1, &count) && count == 1, "EGL config");
        const EGLint pb[] = {EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE};
        const EGLint ctx[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        EGLSurface surface = eglCreatePbufferSurface(display, config, pb);
        EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, ctx);
        check(surface != EGL_NO_SURFACE && context != EGL_NO_CONTEXT &&
              eglMakeCurrent(display, surface, surface, context), "EGL context");

        constexpr int w = 320, h = 180;
        projectm_handle reference = projectm_create();
        projectm_handle repeat = projectm_create();
        projectm_handle precise = projectm_create();
        check(reference && repeat && precise, "projectm_create");
        for (auto instance : {reference, repeat, precise}) {
            projectm_set_window_size(instance, w, h);
            projectm_set_mesh_size(instance, 32, 24);
            projectm_set_hard_cut_enabled(instance, false);
            projectm_set_preset_duration(instance, 3600);
            // projectM draws preset random values from the shared C rand(): seed identically.
            std::srand(4711);
            projectm_load_preset_data(instance, kPreset, false);
        }
        projectm_ambient_set_high_precision_composite(precise, true);
        Target eight(w, h, GL_RGBA8, GL_UNSIGNED_BYTE);
        Target eightAgain(w, h, GL_RGBA8, GL_UNSIGNED_BYTE);
        Target ten(w, h, GL_RGB10_A2, GL_UNSIGNED_INT_2_10_10_10_REV);

        // Marker in the default framebuffer; render_frame_fbo must leave it alone.
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glClearColor(1.f, 0.f, 1.f, 1.f);
        glClear(GL_COLOR_BUFFER_BIT);

        std::vector<float> pcm(576 * 2);
        const int frames = std::getenv("FRAMES") ? std::atoi(std::getenv("FRAMES")) : 12;
        for (int frame = 0; frame < frames; ++frame) {
            for (size_t i = 0; i < 576; ++i) {
                const float t = static_cast<float>(frame * 576 + i);
                pcm[2 * i] = 0.7f * std::sin(t * 0.031f);
                pcm[2 * i + 1] = 0.7f * std::sin(t * 0.047f + 1.f);
            }
            projectm_pcm_add_float(reference, pcm.data(), 576, PROJECTM_STEREO);
            projectm_pcm_add_float(precise, pcm.data(), 576, PROJECTM_STEREO);
            projectm_pcm_add_float(repeat, pcm.data(), 576, PROJECTM_STEREO);
            const unsigned seed = 1000u + static_cast<unsigned>(frame);
            std::srand(seed);
            projectm_opengl_render_frame_fbo(reference, eight.fbo);
            std::srand(seed);
            projectm_opengl_render_frame_fbo(repeat, eightAgain.fbo);
            std::srand(seed);
            projectm_opengl_render_frame_fbo(precise, ten.fbo);
            check(glGetError() == GL_NO_ERROR, "GL error while rendering");
        }

        // The default framebuffer must not have been drawn to.
        unsigned char corner[4]{};
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glReadPixels(0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, corner);
        check(corner[0] == 255 && corner[1] == 0 && corner[2] == 255, "render_frame_fbo touched the default framebuffer");

        const auto a = readRgba8(eight.fbo, w, h);
        const auto a2 = readRgba8(eightAgain.fbo, w, h);
        double baseline = 0.0;
        for (size_t i = 0; i < a.size(); ++i)
            if (i % 4 != 3) baseline += std::abs(int(a[i]) - int(a2[i]));
        baseline /= static_cast<double>(w) * h * 3;
        const auto b = read1010102(ten.fbo, w, h);
        double sum = 0.0, max = 0.0;
        int lit = 0, fine = 0;
        for (size_t p = 0; p < static_cast<size_t>(w) * h; ++p) {
            for (int c = 0; c < 3; ++c) {
                const double ref = a[p * 4 + c] / 255.0;
                const double hi = b[p * 3 + c];
                const double diff = std::fabs(ref - hi) * 255.0;
                sum += diff;
                if (diff > max) max = diff;
                if (ref > 0.1) ++lit;
                // Values between 8-bit steps exist only with the 10-bit composite.
                const double scaled = hi * 255.0;
                if (std::fabs(scaled - std::round(scaled)) > 0.2) ++fine;
            }
        }
        const double mean = sum / (static_cast<double>(w) * h * 3);
        // The same comparison against a vertically flipped picture: what an orientation error
        // would look like. The real difference must stay far below it.
        double flippedSum = 0.0;
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x)
                for (int c = 0; c < 3; ++c)
                    flippedSum += std::fabs(a[(static_cast<size_t>(y) * w + x) * 4 + c] / 255.0 -
                                            b[(static_cast<size_t>(h - 1 - y) * w + x) * 3 + c]) * 255.0;
        const double flipped = flippedSum / (static_cast<double>(w) * h * 3);
        std::printf("Target FBO comparison: lit=%d mean=%.4f (8-bit run-to-run %.4f, flipped %.4f) max=%.2f sub-8-bit=%d\n",
                    lit, mean, baseline, flipped, max, fine);
        check(lit > 5000, "degenerate output (nothing rendered into the target FBO)");
        // projectM is not bit-deterministic between instances (wall-clock timing), so compare
        // against the run-to-run spread. A wrong orientation, gamma or missing echo would be far
        // above this bound.
        check(mean <= std::max(3.0, 2.0 * baseline + 1.0) && mean < 0.35 * flipped,
              "10-bit composite differs from the 8-bit picture");
        check(fine > 5000, "10-bit composite carries no extra precision");

        projectm_destroy(reference);
        projectm_destroy(repeat);
        projectm_destroy(precise);
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroyContext(display, context);
        eglDestroySurface(display, surface);
        eglTerminate(display);
        return 0;
    } catch (const std::exception& e) {
        std::fprintf(stderr, "%s\n", e.what());
        return 1;
    }
}
