#include <jni.h>
#include <projectM-4/projectM.h>
#include <GLES3/gl3.h>
#include <algorithm>
#include <mutex>
#include <string>
#include <vector>
#include <array>
#include <atomic>
#include <cstring>
#include <cstdint>

#include <dlfcn.h>
#include "pcm_ring.h"
#include "ambient_audio_tap.h"

// The VLC/MPV PCM tap lives in the APK (libambientaudiotap.so), not in this module: projectM is
// one of its readers, found at run time so neither side links the other.
namespace {
struct AudioTapApi {
    ambient_audio_pcm_v1_fn pcm;
    ambient_audio_tap_attach_v1_fn attach;
    ambient_audio_tap_detach_v1_fn detach;
    ambient_audio_tap_read_v1_fn read;
};

const AudioTapApi* audioTap() {
    static std::atomic<const AudioTapApi*> resolved{nullptr};
    static AudioTapApi api{};
    static std::mutex lock;
    if (auto* ready = resolved.load(std::memory_order_acquire)) return ready;
    std::lock_guard<std::mutex> guard(lock);
    if (auto* ready = resolved.load(std::memory_order_acquire)) return ready;
    // The app loads the tap before any player; until then retry on the next call.
    void* library = dlopen(AMBIENT_AUDIO_TAP_LIBRARY, RTLD_NOW | RTLD_NOLOAD);
    if (!library) return nullptr;
    api.pcm = reinterpret_cast<ambient_audio_pcm_v1_fn>(dlsym(library, "ambient_audio_pcm_v1"));
    api.attach = reinterpret_cast<ambient_audio_tap_attach_v1_fn>(dlsym(library, "ambient_audio_tap_attach_v1"));
    api.detach = reinterpret_cast<ambient_audio_tap_detach_v1_fn>(dlsym(library, "ambient_audio_tap_detach_v1"));
    api.read = reinterpret_cast<ambient_audio_tap_read_v1_fn>(dlsym(library, "ambient_audio_tap_read_v1"));
    if (!api.pcm || !api.attach || !api.detach || !api.read) {
        dlclose(library);
        return nullptr;
    }
    // The handle stays open for the published pointers.
    resolved.store(&api, std::memory_order_release);
    return &api;
}
} // namespace

// Older VLC/MPV modules still look for their tap in this library: hand their audio on.
extern "C" __attribute__((visibility("default"))) void
ambient_projectm_pcm_v1(int source, const void* data, size_t frames, int channels, int encoding) {
    static std::atomic<ambient_audio_pcm_v1_fn> forward{nullptr};
    auto target = forward.load(std::memory_order_acquire);
    if (!target) {
        const AudioTapApi* api = audioTap();
        if (!api) return;
        target = api->pcm;
        forward.store(target, std::memory_order_release);
    }
    target(source, data, frames, channels, encoding);
}

struct AmbientProjectM {
    projectm_handle instance = nullptr;
    int audioSource = 0;
    uint64_t nativeCursor = 0;
    bool tapAttached = false;
    std::mutex mutex;
    PcmRing pcm;
    std::string pendingPreset;
    bool pendingSmooth = false;
    std::string pendingTexturePath;
    bool pendingLocked = false;
    bool pendingLockedDirty = false;
    int width = 0;
    int height = 0;
    // Direct HDR output: projectM renders into a 10-bit FBO and one pass converts it to BT.2020 PQ
    // on the window surface of this same context (no second GL context, no SurfaceTexture hop).
    // GL-thread only.
    bool hdr = false;
    float hdrPeakNits = 300.f;
    float hdrReferenceWhite = 203.f;
    float hdrVivid = 0.f;
    GLuint hdrFbo = 0;
    GLuint hdrTexture = 0;
    int hdrWidth = 0;
    int hdrHeight = 0;
    GLuint hdrProgram = 0;
    GLuint hdrVao = 0;
    GLint hdrImage = -1;
    GLint hdrPeak = -1;
    GLint hdrWhite = -1;
    GLint hdrSeed = -1;
    GLint hdrVividLocation = -1;
    uint32_t hdrFrame = 0;
};

namespace {

constexpr const char* kHdrVertex = R"(#version 300 es
out vec2 uv;
void main() {
    // Full-screen triangle from gl_VertexID; no vertex buffer.
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    uv = p;
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
)";

// projectM output is sRGB-encoded BT.709. Darks/midtones stay at SDR reference white; highlights
// expand towards the peak. The highlight mask uses max(R,G,B) instead of luma so that saturated
// colours (most visualizer content: pure blue has a luma of 0.07) reach the HDR range as well,
// with one scale for all channels so hue is preserved. A triangular dither of one 10-bit step
// hides the banding the expansion would otherwise reveal in 8-bit feedback gradients.
constexpr const char* kHdrFragment = R"(#version 300 es
precision highp float;
uniform sampler2D image;
uniform float peakNits;
uniform float referenceWhite;
uniform vec2 seed;
uniform float vivid;
in vec2 uv;
out vec4 color;
float linearize(float v) { return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4); }
vec3 pq(vec3 nits) {
    vec3 p = pow(max(nits, vec3(0.0)) / 10000.0, vec3(2610.0 / 16384.0));
    return pow((vec3(3424.0 / 4096.0) + (2413.0 / 128.0) * p) /
               (vec3(1.0) + (2392.0 / 128.0) * p), vec3(2523.0 / 32.0));
}
float noise(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
void main() {
    vec3 s = clamp(texture(image, uv).rgb, 0.0, 1.0);
    vec3 linear = vec3(linearize(s.r), linearize(s.g), linearize(s.b));
    vec3 wide = mat3(0.627404, 0.069097, 0.016391,
                     0.329283, 0.919540, 0.088013,
                     0.043313, 0.011362, 0.895595) * linear;
    // Optional "vivid" look: read the BT.709 values partly as Display-P3 primaries. Neutral greys
    // are unchanged (rows sum to 1); saturated colours move outside the SDR gamut.
    vec3 p3 = mat3(0.753833, 0.045744, -0.001210,
                   0.198597, 0.941777, 0.017601,
                   0.047570, 0.012479, 0.983608) * linear;
    wide = mix(wide, max(p3, vec3(0.0)), vivid);
    float highlight = smoothstep(0.5, 1.0, max(max(linear.r, linear.g), linear.b));
    float scale = referenceWhite + max(peakNits - referenceWhite, 0.0) * highlight * highlight;
    vec2 p = gl_FragCoord.xy + seed;
    float dither = (noise(p) + noise(p + vec2(17.13, 5.71)) - 1.0) / 1023.0;
    color = vec4(clamp(pq(wide * scale) + dither, 0.0, 1.0), 1.0);
}
)";

GLuint compileHdrShader(GLenum type, const char* source) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint ok = GL_FALSE;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (ok != GL_TRUE) {
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

void releaseHdr(AmbientProjectM* state) {
    if (state->hdrFbo) glDeleteFramebuffers(1, &state->hdrFbo);
    if (state->hdrTexture) glDeleteTextures(1, &state->hdrTexture);
    if (state->hdrVao) glDeleteVertexArrays(1, &state->hdrVao);
    if (state->hdrProgram) glDeleteProgram(state->hdrProgram);
    state->hdrFbo = state->hdrTexture = state->hdrVao = state->hdrProgram = 0;
    state->hdrWidth = state->hdrHeight = 0;
}

bool ensureHdr(AmbientProjectM* state) {
    if (!state->hdrProgram) {
        GLuint vertex = compileHdrShader(GL_VERTEX_SHADER, kHdrVertex);
        GLuint fragment = compileHdrShader(GL_FRAGMENT_SHADER, kHdrFragment);
        if (!vertex || !fragment) {
            if (vertex) glDeleteShader(vertex);
            if (fragment) glDeleteShader(fragment);
            return false;
        }
        GLuint program = glCreateProgram();
        glAttachShader(program, vertex);
        glAttachShader(program, fragment);
        glLinkProgram(program);
        glDeleteShader(vertex);
        glDeleteShader(fragment);
        GLint linked = GL_FALSE;
        glGetProgramiv(program, GL_LINK_STATUS, &linked);
        if (linked != GL_TRUE) {
            glDeleteProgram(program);
            return false;
        }
        state->hdrProgram = program;
        state->hdrImage = glGetUniformLocation(program, "image");
        state->hdrPeak = glGetUniformLocation(program, "peakNits");
        state->hdrWhite = glGetUniformLocation(program, "referenceWhite");
        state->hdrSeed = glGetUniformLocation(program, "seed");
        state->hdrVividLocation = glGetUniformLocation(program, "vivid");
        glGenVertexArrays(1, &state->hdrVao);
    }
    if (state->hdrFbo && state->hdrWidth == state->width && state->hdrHeight == state->height) return true;
    if (!state->hdrTexture) glGenTextures(1, &state->hdrTexture);
    if (!state->hdrFbo) glGenFramebuffers(1, &state->hdrFbo);
    glBindTexture(GL_TEXTURE_2D, state->hdrTexture);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB10_A2, state->width, state->height, 0, GL_RGBA,
                 GL_UNSIGNED_INT_2_10_10_10_REV, nullptr);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glBindTexture(GL_TEXTURE_2D, 0);
    glBindFramebuffer(GL_FRAMEBUFFER, state->hdrFbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, state->hdrTexture, 0);
    const bool complete = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (!complete) return false;
    state->hdrWidth = state->width;
    state->hdrHeight = state->height;
    return true;
}

void drawHdr(AmbientProjectM* state) {
    GLint program = 0, vao = 0, texture = 0, activeTexture = 0;
    glGetIntegerv(GL_CURRENT_PROGRAM, &program);
    glGetIntegerv(GL_VERTEX_ARRAY_BINDING, &vao);
    glGetIntegerv(GL_ACTIVE_TEXTURE, &activeTexture);
    glActiveTexture(GL_TEXTURE0);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &texture);
    const GLboolean blend = glIsEnabled(GL_BLEND);

    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
    GLenum back = GL_BACK;
    glDrawBuffers(1, &back);
    glViewport(0, 0, state->width, state->height);
    glDisable(GL_BLEND);
    glUseProgram(state->hdrProgram);
    glBindTexture(GL_TEXTURE_2D, state->hdrTexture);
    glUniform1i(state->hdrImage, 0);
    glUniform1f(state->hdrPeak, state->hdrPeakNits);
    glUniform1f(state->hdrWhite, state->hdrReferenceWhite);
    glUniform1f(state->hdrVividLocation, state->hdrVivid);
    const uint32_t frame = state->hdrFrame++;
    glUniform2f(state->hdrSeed, static_cast<float>(frame % 61u) * 7.31f, static_cast<float>(frame % 37u) * 3.17f);
    glBindVertexArray(state->hdrVao);
    glDrawArrays(GL_TRIANGLES, 0, 3);

    glBindVertexArray(static_cast<GLuint>(vao));
    glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(texture));
    glActiveTexture(static_cast<GLenum>(activeTexture));
    glUseProgram(static_cast<GLuint>(program));
    if (blend) glEnable(GL_BLEND);
}

} // namespace

static AmbientProjectM* ptr(jlong handle) {
    return reinterpret_cast<AmbientProjectM*>(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeCreate(JNIEnv*, jobject) {
    auto* state = new AmbientProjectM();
    state->instance = projectm_create();
    if (!state->instance) {
        delete state;
        return 0;
    }
    projectm_set_fps(state->instance, 60);
    projectm_set_aspect_correction(state->instance, true);
    projectm_set_hard_cut_enabled(state->instance, false);
    return reinterpret_cast<jlong>(state);
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeDestroy(JNIEnv*, jobject, jlong handle) {
    auto* state = ptr(handle);
    if (!state) return;
    if (state->tapAttached) {
        if (const AudioTapApi* api = audioTap()) api->detach(state->audioSource);
    }
    releaseHdr(state);
    if (state->instance) projectm_destroy(state->instance);
    delete state;
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetAudioSource(JNIEnv*, jobject, jlong handle, jint source) {
    auto* state = ptr(handle);
    if (!state || source < 0 || source > 2) return;
    {
        std::lock_guard<std::mutex> guard(state->mutex);
        if (state->audioSource == source) return;
        if (state->tapAttached) {
            if (const AudioTapApi* api = audioTap()) api->detach(state->audioSource);
            state->tapAttached = false;
        }
        state->audioSource = source;
        // Never replay PCM from the old player after switching back to the JNI feed.
        state->pcm.clear();
    }
    if (source) {
        const AudioTapApi* api = audioTap();
        uint64_t cursor = 0;
        const bool attached = api && api->attach(source,
            std::min<size_t>(PcmRing::capacity, projectm_pcm_get_max_samples()), &cursor) == 1;
        std::lock_guard<std::mutex> guard(state->mutex);
        state->nativeCursor = cursor;
        state->tapAttached = attached;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeResize(JNIEnv*, jobject, jlong handle, jint width, jint height, jint meshX, jint meshY) {
    auto* state = ptr(handle);
    if (!state || !state->instance) return;
    state->width = std::max(1, width);
    state->height = std::max(1, height);
    projectm_set_window_size(state->instance, state->width, state->height);
    projectm_set_mesh_size(state->instance, std::max(8, meshX), std::max(8, meshY));
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeFeedPcm(JNIEnv* env, jobject, jlong handle, jfloatArray samples) {
    auto* state = ptr(handle);
    if (!state || !state->instance || !samples) return;
    // Interleaved stereo frames (AudioPcmSink contract).
    const jsize count = env->GetArrayLength(samples) & ~1;
    if (count <= 0) return;
    std::array<float, PcmRing::sampleCapacity> incoming;
    const jsize size = std::min(count, static_cast<jsize>(incoming.size()));
    env->GetFloatArrayRegion(samples, count - size, size, incoming.data());
    if (env->ExceptionCheck()) return;
    std::unique_lock<std::mutex> guard(state->mutex, std::try_to_lock);
    if (guard.owns_lock() && state->audioSource == 0) state->pcm.append(incoming.data(), static_cast<size_t>(size / 2));
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeLoadPreset(JNIEnv* env, jobject, jlong handle, jstring presetData, jboolean smooth) {
    auto* state = ptr(handle);
    if (!state || !presetData) return;
    const char* raw = env->GetStringUTFChars(presetData, nullptr);
    if (!raw) return;
    {
        std::lock_guard<std::mutex> guard(state->mutex);
        state->pendingPreset = raw;
        state->pendingSmooth = smooth == JNI_TRUE;
    }
    env->ReleaseStringUTFChars(presetData, raw);
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetTexturePath(JNIEnv* env, jobject, jlong handle, jstring path) {
    auto* state = ptr(handle);
    if (!state || !path) return;
    const char* raw = env->GetStringUTFChars(path, nullptr);
    if (!raw) return;
    {
        std::lock_guard<std::mutex> guard(state->mutex);
        state->pendingTexturePath = raw;
    }
    env->ReleaseStringUTFChars(path, raw);
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetFps(JNIEnv*, jobject, jlong handle, jint fps) {
    auto* state = ptr(handle);
    if (state && state->instance) projectm_set_fps(state->instance, std::clamp(fps, 1, 120));
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetPresetDuration(JNIEnv*, jobject, jlong handle, jdouble seconds) {
    auto* state = ptr(handle);
    if (state && state->instance) projectm_set_preset_duration(state->instance, std::max(1.0, seconds));
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetSoftCutDuration(JNIEnv*, jobject, jlong handle, jdouble seconds) {
    auto* state = ptr(handle);
    if (state && state->instance) projectm_set_soft_cut_duration(state->instance, std::max(0.0, seconds));
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetBeatSensitivity(JNIEnv*, jobject, jlong handle, jfloat sensitivity) {
    auto* state = ptr(handle);
    if (state && state->instance) projectm_set_beat_sensitivity(state->instance, std::clamp(sensitivity, 0.0f, 5.0f));
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetLocked(JNIEnv*, jobject, jlong handle, jboolean locked) {
    auto* state = ptr(handle);
    if (!state || !state->instance) return;
    std::lock_guard<std::mutex> guard(state->mutex);
    state->pendingLocked = locked == JNI_TRUE;
    state->pendingLockedDirty = true;
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetHdrOutput(JNIEnv*, jobject, jlong handle, jboolean enabled, jfloat peakNits, jfloat referenceWhiteNits, jfloat vivid) {
    auto* state = ptr(handle);
    if (!state || !state->instance) return;
    // GL thread only (same as nativeRender).
    state->hdr = enabled == JNI_TRUE;
    state->hdrPeakNits = std::clamp(peakNits, 100.f, 10000.f);
    state->hdrReferenceWhite = std::clamp(referenceWhiteNits, 80.f, state->hdrPeakNits);
    state->hdrVivid = std::clamp(vivid, 0.f, 1.f);
    projectm_ambient_set_high_precision_composite(state->instance, state->hdr);
    if (!state->hdr) releaseHdr(state);
}

extern "C" JNIEXPORT void JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeSetProgramCacheDir(JNIEnv* env, jobject, jstring path) {
    if (!path) {
        projectm_ambient_set_program_cache_dir(nullptr);
        return;
    }
    const char* raw = env->GetStringUTFChars(path, nullptr);
    if (!raw) return;
    projectm_ambient_set_program_cache_dir(raw);
    env->ReleaseStringUTFChars(path, raw);
}

/** Returns 0 on success, 1 if the direct HDR output could not be prepared (caller revokes HDR). */
extern "C" JNIEXPORT jint JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeRender(JNIEnv*, jobject, jlong handle) {
    auto* state = ptr(handle);
    if (!state || !state->instance) return 0;
    std::array<float, PcmRing::sampleCapacity> pcm;
    size_t pcmCount = 0;
    const size_t maxSamples = std::min<size_t>(PcmRing::capacity, projectm_pcm_get_max_samples()); // frames
    std::string preset;
    std::string texturePath;
    bool smooth = false;
    bool locked = false;
    bool lockedDirty = false;
    {
        std::lock_guard<std::mutex> guard(state->mutex);
        if (state->audioSource == 0) pcmCount = state->pcm.drainLatest(pcm.data(), maxSamples);
        preset.swap(state->pendingPreset);
        texturePath.swap(state->pendingTexturePath);
        smooth = state->pendingSmooth;
        locked = state->pendingLocked;
        lockedDirty = state->pendingLockedDirty;
        state->pendingLockedDirty = false;
    }
    if (state->audioSource && state->tapAttached) {
        if (const AudioTapApi* api = audioTap())
            pcmCount = api->read(state->audioSource, pcm.data(), maxSamples, &state->nativeCursor, 0);
    }
    if (!texturePath.empty()) {
        const char* paths[] = { texturePath.c_str() };
        projectm_set_texture_search_paths(state->instance, paths, 1);
    }
    if (!preset.empty()) projectm_load_preset_data(state->instance, preset.c_str(), smooth);
    if (lockedDirty) projectm_set_preset_locked(state->instance, locked);
    if (pcmCount) projectm_pcm_add_float(state->instance, pcm.data(), static_cast<unsigned>(pcmCount), PROJECTM_STEREO);
    if (state->hdr && state->width > 0 && state->height > 0) {
        if (!ensureHdr(state)) {
            releaseHdr(state);
            projectm_opengl_render_frame(state->instance);
            return 1;
        }
        projectm_opengl_render_frame_fbo(state->instance, state->hdrFbo);
        drawHdr(state);
        return 0;
    }
    projectm_opengl_render_frame(state->instance);
    return 0;
}

#if defined(AMBIENT_PROJECTM_PGO_GENERATE)
extern "C" int ambient_projectm_write_profile(const char* path);
#endif

extern "C" JNIEXPORT jboolean JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeWriteProfile(JNIEnv* env, jobject, jstring path) {
#if defined(AMBIENT_PROJECTM_PGO_GENERATE)
    if (!path) return JNI_FALSE;
    const char* raw = env->GetStringUTFChars(path, nullptr);
    if (!raw) return JNI_FALSE;
    const int result = ambient_projectm_write_profile(raw);
    env->ReleaseStringUTFChars(path, raw);
    return result == 0 ? JNI_TRUE : JNI_FALSE;
#else
    (void)env;
    (void)path;
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_ambient_tv_ui_common_projectm_ProjectMNativeBridge_nativeVersion(JNIEnv* env, jobject) {
    char* version = projectm_get_version_string();
    if (!version) return env->NewStringUTF("");
    jstring result = env->NewStringUTF(version);
    projectm_free_string(version);
    return result;
}
