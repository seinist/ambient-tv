// Host test for the direct HDR pass of the JNI bridge (ambientprojectm.cpp): a known RGB10_A2
// input is converted by the real shader and compared with a CPU reference of the same mapping
// (sRGB -> linear -> BT.2020, max(R,G,B) highlight expansion, optional vivid P3 look, PQ).
// Also renders real projectM frames through nativeRender with HDR enabled.
#include "ambientprojectm.cpp"
#include <EGL/egl.h>
#include <cmath>
#include <cstdio>
#include <stdexcept>

static void check(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

static double linearize(double v) { return v <= 0.04045 ? v / 12.92 : std::pow((v + 0.055) / 1.055, 2.4); }
static double pq(double nits) {
    const double p = std::pow(std::max(nits, 0.0) / 10000.0, 2610.0 / 16384.0);
    return std::pow((3424.0 / 4096.0 + 2413.0 / 128.0 * p) / (1.0 + 2392.0 / 128.0 * p), 2523.0 / 32.0);
}
static double smooth(double e0, double e1, double x) {
    const double t = std::clamp((x - e0) / (e1 - e0), 0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
}

static void reference(const double rgb[3], double peak, double white, double vivid, double out[3]) {
    const double l[3] = {linearize(rgb[0]), linearize(rgb[1]), linearize(rgb[2])};
    const double bt[3] = {
        0.627404 * l[0] + 0.329283 * l[1] + 0.043313 * l[2],
        0.069097 * l[0] + 0.919540 * l[1] + 0.011362 * l[2],
        0.016391 * l[0] + 0.088013 * l[1] + 0.895595 * l[2]};
    const double p3[3] = {
        std::max(0.0, 0.753833 * l[0] + 0.198597 * l[1] + 0.047570 * l[2]),
        std::max(0.0, 0.045744 * l[0] + 0.941777 * l[1] + 0.012479 * l[2]),
        std::max(0.0, -0.001210 * l[0] + 0.017601 * l[1] + 0.983608 * l[2])};
    const double h = smooth(0.5, 1.0, std::max({l[0], l[1], l[2]}));
    const double scale = white + std::max(peak - white, 0.0) * h * h;
    for (int c = 0; c < 3; ++c) out[c] = pq((bt[c] * (1.0 - vivid) + p3[c] * vivid) * scale);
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
        constexpr int w = 8, h = 1;
        const EGLint pb[] = {EGL_WIDTH, w, EGL_HEIGHT, h, EGL_NONE};
        const EGLint ctx[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        EGLSurface surface = eglCreatePbufferSurface(display, config, pb);
        EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, ctx);
        check(surface != EGL_NO_SURFACE && context != EGL_NO_CONTEXT &&
              eglMakeCurrent(display, surface, surface, context), "EGL context");

        // 1) Shader against the CPU reference on known colours.
        const double colours[w][3] = {{0, 0, 0}, {0.5, 0.5, 0.5}, {1, 1, 1}, {0, 0, 1},
                                      {1, 0, 0}, {0.2, 0.8, 0.3}, {0.9, 0.6, 0.1}, {0.05, 0.05, 0.05}};
        AmbientProjectM state;
        state.width = w;
        state.height = h;
        state.hdrPeakNits = 600.f;
        state.hdrReferenceWhite = 203.f;
        for (float vivid : {0.f, 0.7f}) {
            state.hdrVivid = vivid;
            check(ensureHdr(&state), "HDR target/program");
            unsigned packed[w];
            for (int x = 0; x < w; ++x) {
                auto q = [](double v) { return static_cast<unsigned>(std::lround(v * 1023.0)); };
                packed[x] = q(colours[x][0]) | (q(colours[x][1]) << 10) | (q(colours[x][2]) << 20) | (3u << 30);
            }
            glBindTexture(GL_TEXTURE_2D, state.hdrTexture);
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_INT_2_10_10_10_REV, packed);
            drawHdr(&state);
            unsigned char out[w * h * 4];
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, out);
            check(glGetError() == GL_NO_ERROR, "GL error in HDR pass");
            double worst = 0.0;
            for (int x = 0; x < w; ++x) {
                const double input[3] = {std::lround(colours[x][0] * 1023.0) / 1023.0,
                                         std::lround(colours[x][1] * 1023.0) / 1023.0,
                                         std::lround(colours[x][2] * 1023.0) / 1023.0};
                double expected[3];
                reference(input, 600.0, 203.0, vivid, expected);
                for (int c = 0; c < 3; ++c) worst = std::max(worst, std::fabs(out[x * 4 + c] / 255.0 - expected[c]) * 255.0);
            }
            std::printf("HDR pass vivid=%.1f: max deviation %.2f/255 (8-bit readback, 10-bit dither)\n", vivid, worst);
            check(worst <= 1.6, "HDR pass differs from the reference mapping");
            // Neutral greys are unchanged by the vivid look; black stays black.
            check(out[0] == 0 && out[1] == 0 && out[2] == 0, "black is not black");
            check(std::abs(int(out[4]) - int(out[5])) <= 1 && std::abs(int(out[5]) - int(out[6])) <= 1, "grey is tinted");
        }
        // Saturated blue reaches the HDR range (max(R,G,B) mask), unlike a luma mask.
        {
            const double blue[3] = {0, 0, 1};
            double expected[3];
            reference(blue, 600.0, 203.0, 0.0, expected);
            check(expected[2] > pq(0.895595 * 203.0) + 0.05, "max(R,G,B) mask does not lift saturated blue");
        }

        // 2) Real projectM frames through the JNI render entry with HDR on and off.
        auto handle = Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeCreate(nullptr, nullptr);
        check(handle != 0, "nativeCreate");
        Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeResize(nullptr, nullptr, handle, w, h, 8, 8);
        Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetHdrOutput(nullptr, nullptr, handle, JNI_TRUE, 600.f, 203.f, 0.7f);
        for (int i = 0; i < 5; ++i)
            check(Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeRender(nullptr, nullptr, handle) == 0, "HDR render");
        Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetHdrOutput(nullptr, nullptr, handle, JNI_FALSE, 600.f, 203.f, 0.f);
        check(ptr(handle)->hdrFbo == 0, "HDR resources not released when HDR is switched off");
        for (int i = 0; i < 3; ++i)
            check(Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeRender(nullptr, nullptr, handle) == 0, "SDR render");
        check(glGetError() == GL_NO_ERROR, "GL error while rendering projectM");
        Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeDestroy(nullptr, nullptr, handle);
        releaseHdr(&state);
        std::printf("HDR pass: projectM renders with HDR on/off through nativeRender\n");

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
