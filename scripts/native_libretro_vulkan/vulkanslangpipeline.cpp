// SPDX-License-Identifier: GPL-3.0-or-later
// FFI host for the pinned librashader Vulkan C API; no GL, Metal or D3D runtimes.
#include "vulkanslangpipeline.h"
#include <dlfcn.h>
#include <android/log.h>
#include <sys/stat.h>
#include <cstring>
#include <algorithm>
#include <cmath>
#include <utility>
#include <atomic>
#ifdef __ANDROID__
#include <jni.h>
#endif

namespace {
using HostShaderResolver = void *(*)(const char *);
std::atomic<HostShaderResolver> sharedResolver{nullptr};
std::atomic<bool> isolatedFrontend{false};
}
#ifdef __ANDROID__
extern "C" JNIEXPORT void JNICALL
Java_com_swordfish_libretrodroid_LibretroDroid_ambientBindSharedShader(JNIEnv *, jclass, jlong address) {
    sharedResolver.store(reinterpret_cast<HostShaderResolver>(static_cast<uintptr_t>(address)), std::memory_order_release);
    isolatedFrontend.store(true, std::memory_order_release);
}
#endif

namespace libretrodroid {

namespace {
    constexpr const char* TAG = "AmbientLibretroSlang";
    constexpr size_t MAX_PRESET_PATH_BYTES = 4096;
    bool isRegular(const std::string& path) {
        struct stat info {};
        return !path.empty() && path.size() < MAX_PRESET_PATH_BYTES &&
            path[0] == '/' && path.find("..") == std::string::npos &&
            lstat(path.c_str(), &info) == 0 && S_ISREG(info.st_mode) &&
            path.size() >= 7 && path.compare(path.size() - 7, 7, ".slangp") == 0 &&
            info.st_size > 0 && info.st_size <= 64 * 1024;
    }
}
VulkanSlangPipeline::~VulkanSlangPipeline() {
    // Native backend must call releaseGpu BEFORE destroying VkDevice, then this destructor.
    releaseGpu();
    releaseLibrary();
}

void VulkanSlangPipeline::setPresetPath(const std::string& path) {
    if (presetPath == path) return;
    releaseGpu();
    presetPath = path;
    selectedTransfer = SlangGeometryPolicy::presetTransfer(presetPath);
    geometryBudget = SlangGeometryPolicy::classify(presetPath);
    graphBudget.parse(presetPath);
    admissionCache.reset();
    probeAdmissionCache.reset();
    errorForThisPreset = false;
}

void VulkanSlangPipeline::logError(const char* label, libra_error_t error) {
    if (error == nullptr) return;
    char* description = nullptr;
    if (writeError != nullptr && freeErrorString != nullptr &&
        writeError(error, &description) == 0 && description != nullptr) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "%s: %.320s", label, description);
        freeErrorString(&description);
    } else {
        __android_log_print(ANDROID_LOG_WARN, TAG, "%s: librashader error", label);
    }
    if (freeError != nullptr) freeError(&error);
}

bool VulkanSlangPipeline::loadLibrary() {
    if (dynamicLibrary != nullptr || borrowedLibrary) return true;
    const bool isolated = isolatedFrontend.load(std::memory_order_acquire);
    const auto resolver = isolated ? sharedResolver.load(std::memory_order_acquire) : nullptr;
    if (isolated && !resolver) return false;
    if (!isolated) dynamicLibrary = dlopen("liblibrashader_capi.so", RTLD_NOW | RTLD_LOCAL);
    if (!isolated && dynamicLibrary == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "Vulkan Slang runtime unavailable: %s", dlerror());
        return false;
    }
    auto resolve = [&](const char *symbol) -> void * {
        return isolated ? resolver(symbol) : dlsym(dynamicLibrary, symbol);
    };
#define LOAD(name) do { name = reinterpret_cast<PFN_libra_##name>(resolve("libra_" #name)); \
    if (name == nullptr) { __android_log_print(ANDROID_LOG_WARN, TAG, "Missing librashader symbol: %s", #name); \
        releaseLibrary(); return false; } } while(0)
    // Named function pointer members do not share the bare names of exported symbols.
#define LOAD_MEMBER(member, name) do { member = reinterpret_cast<PFN_libra_##name>(resolve("libra_" #name)); \
    if (member == nullptr) { __android_log_print(ANDROID_LOG_WARN, TAG, "Missing librashader symbol: %s", #name); \
        releaseLibrary(); return false; } } while(0)
    LOAD_MEMBER(abiVersion, instance_abi_version);
    LOAD_MEMBER(apiVersion, instance_api_version);
    LOAD_MEMBER(createPreset, preset_create_with_options);
    LOAD_MEMBER(presetColorSpace, preset_color_space);
    LOAD_MEMBER(freePreset, preset_free);
    LOAD_MEMBER(createChain, vk_filter_chain_create);
    LOAD_MEMBER(render, vk_filter_chain_frame);
    renderBorrowed = reinterpret_cast<RenderBorrowed>(dlsym(dynamicLibrary, "libra_vk_filter_chain_frame_borrowed_view"));
    querySampledOnly = reinterpret_cast<QuerySampledOnly>(dlsym(dynamicLibrary, "libra_vk_filter_chain_accepts_sampled_only_input"));
    queryHistoryCount = reinterpret_cast<QueryHistoryCount>(dlsym(dynamicLibrary, "libra_vk_filter_chain_original_history_count"));
    queryFeedbackMask = reinterpret_cast<QueryHistoryCount>(dlsym(dynamicLibrary, "libra_vk_filter_chain_pass_feedback_mask"));
    LOAD_MEMBER(freeChain, vk_filter_chain_free);
    LOAD_MEMBER(freeError, error_free);
    LOAD_MEMBER(writeError, error_write);
    LOAD_MEMBER(freeErrorString, error_free_string);
#undef LOAD_MEMBER
#undef LOAD
    if (abiVersion() != LIBRASHADER_CURRENT_ABI || apiVersion() < LIBRASHADER_CURRENT_VERSION) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "Incompatible librashader ABI or API");
        releaseLibrary();
        return false;
    }
    borrowedLibrary = isolated;
    return true;
}

bool VulkanSlangPipeline::ensure(VkInstance instance, VkPhysicalDevice physicalDevice, VkDevice device,
                                 VkQueue graphicsQueue, PFN_vkGetInstanceProcAddr getInstanceProcAddr,
                                 const SlangFrameGeometry* geometry, uint32_t transfer) {
    geometryRejected = false;
    if (!requested() || errorForThisPreset || !supportsTransfer(transfer) ||
        (graphBudget.requested() && !geometry)) return false;
    if (!graphBudget.validForAdmission()) {
        errorForThisPreset = true;
        return false;
    }
    if (chain != nullptr) {
        // A live filter chain owns device/queue resources. Never authorize
        // recording through another dispatch or queue without explicit retirement.
        if (activeTransfer != transfer || activeQueue != graphicsQueue ||
                !deviceLimits.matches({instance, physicalDevice, device, getInstanceProcAddr})) return false;
        geometryRejected = geometry && !allowsGeometry(*geometry);
        return !geometryRejected;
    }
    if (instance == VK_NULL_HANDLE || physicalDevice == VK_NULL_HANDLE || device == VK_NULL_HANDLE ||
        graphicsQueue == VK_NULL_HANDLE || getInstanceProcAddr == nullptr) {
        errorForThisPreset = true;
        return false;
    }
    const DeviceLimitKey deviceKey {instance, physicalDevice, device, getInstanceProcAddr};
    // Reflected allocation metadata was measured for the previous device.
    if (!deviceLimits.matches(deviceKey)) rejectedReflection.reset();
    maxImageDimension = deviceLimits.get(deviceKey, [&]() -> uint32_t {
        const auto getProperties = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(
            getInstanceProcAddr(instance, "vkGetPhysicalDeviceProperties"));
        if (!getProperties) return 0;
        VkPhysicalDeviceProperties properties {};
        getProperties(physicalDevice, &properties);
        return std::min(SlangGeometryPolicy::maxDimension, properties.limits.maxImageDimension2D);
    });
    if (!maxImageDimension) {
        errorForThisPreset = true;
        return false;
    }
    // Reject a known oversized or invalid frame before parsing, loading or
    // compiling its filter chain. Geometry rejection is not a preset failure.
    if (!rejectedReflection.allows(geometry, [&](const SlangFrameGeometry& g, uint32_t history, uint32_t feedback) {
            return allowsGeometry(g, history, feedback);
        })) {
        geometryRejected = geometry != nullptr;
        return false;
    }
    if (!isRegular(presetPath) || !loadLibrary()) {
        errorForThisPreset = true;
        return false;
    }
    libra_shader_preset_t preset = nullptr;
    libra_preset_opt_t parseOptions {};
    parseOptions.version = LIBRASHADER_CURRENT_VERSION;
    parseOptions.original_aspect_uniforms = true;
    parseOptions.frametime_uniforms = true;
    libra_error_t error = createPreset(presetPath.c_str(), nullptr, &parseOptions, &preset);
    if (error != nullptr || preset == nullptr) {
        logError("preset parsing", error);
        errorForThisPreset = true;
        return false;
    }

    LIBRA_COLOR_SPACE sourceColor = LIBRA_COLOR_SPACE_SDR;
    error = presetColorSpace(&preset, &sourceColor);
    // The pinned runtime derives this enum from the final pass storage
    // format. Its ABI has no HLG enum. Our HLG shaders explicitly implement
    // HLG and never consume the runtime's HDRMode uniform.
    const auto expectedColor = transfer == 3 ? LIBRA_COLOR_SPACE_SC_RGB :
        transfer != 0 ? LIBRA_COLOR_SPACE_HDR10 : LIBRA_COLOR_SPACE_SDR;
    if (error != nullptr || sourceColor != expectedColor) {
        logError("preset color-space query", error);
        __android_log_print(ANDROID_LOG_WARN, TAG,
                            "Vulkan Slang preset output transfer does not match the surface");
        freePreset(&preset);
        errorForThisPreset = true;
        return false;
    }
    filter_chain_vk_opt_t options {};
    options.version = LIBRASHADER_CURRENT_VERSION;
    // Keep one temporal chain across both bridge slots. The backend's history
    // ownership ledger waits the last shader submission before recording again.
    options.frames_in_flight = 1;
    options.force_no_mipmaps = graphBudget.requested(); // signed graphs have no mipmap budget
    options.use_dynamic_rendering = false;  // Vulkan 1.0 renderpass-compatible devices
    options.disable_cache = true;           // no writable executable shader cache

    libra_device_vk_t vkDevice { physicalDevice, instance, device, graphicsQueue, getInstanceProcAddr };
    error = createChain(&preset, vkDevice, &options, &chain);
    // Preset is consumed by createChain, including error handling in its C API contract.
    if (error != nullptr || chain == nullptr) {
        logError("Vulkan filter-chain creation", error);
        if (preset != nullptr) freePreset(&preset);
        errorForThisPreset = true;
        return false;
    }
    // External packs must not reach frame recording on an old runtime that
    // cannot report the actual compiled history count. The bundled presets
    // are independently verified to contain no temporal textures.
    historyCount = 0;
    if (queryHistoryCount) {
        error = queryHistoryCount(&chain, &historyCount);
        if (error || historyCount > 2) {
            logError("Vulkan original history count", error);
            releaseGpu();
            errorForThisPreset = true;
            return false;
        }
    } else if (graphBudget.requested()) {
        releaseGpu();
        errorForThisPreset = true;
        return false;
    }
    feedbackMask = 0;
    if (queryFeedbackMask) {
        error = queryFeedbackMask(&chain, &feedbackMask);
        if (error) {
            logError("Vulkan pass feedback mask", error);
            releaseGpu();
            errorForThisPreset = true;
            return false;
        }
    } else if (graphBudget.requested()) {
        releaseGpu();
        errorForThisPreset = true;
        return false;
    }
    if (!graphBudget.acceptsReflection(historyCount, feedbackMask)) {
        // An impossible temporal contract is not a resize-retryable budget
        // miss. Retire this chain and keep the conservative fallback latched.
        releaseGpu();
        errorForThisPreset = true;
        return false;
    }
    if ((historyCount || feedbackMask) && (!geometry || !allowsGeometry(*geometry))) {
        // Release all GPU resources, but remember why the graph was rejected.
        // Otherwise unchanged frames repeatedly compile and discard the chain.
        const SlangRejectedReflection rejected {historyCount, feedbackMask};
        // Only this chain is being discarded; its device remains live.
        const auto limits = deviceLimits;
        const auto dimension = maxImageDimension;
        releaseGpu();
        deviceLimits = limits;
        maxImageDimension = dimension;
        rejectedReflection = rejected;
        geometryRejected = geometry != nullptr;
        return false;
    }
    rejectedReflection.reset();
    activeQueue = graphicsQueue;
    activeTransfer = transfer;
    // librashader creates original-history images uninitialized (UNDEFINED).
    // The first frame of every new chain must clear them before sampling.
    historyNeedsClear = true;
    return true;
}

bool VulkanSlangPipeline::supportsSampledOnlySource() {
    if (!chain || !renderBorrowed || !querySampledOnly || errorForThisPreset) return false;
    if (sampledOnlyQueried) return sampledOnlySupported;
    bool supported = false;
    const auto error = querySampledOnly(&chain, &supported);
    // Cache even a rejected/failed query for this immutable chain. A new
    // chain gets a fresh query; a failure cannot authorize borrowed sampling.
    sampledOnlyQueried = true;
    sampledOnlySupported = !error && supported;
    if (error) logError("Vulkan sampled-only source query", error);
    return sampledOnlySupported;
}

bool VulkanSlangPipeline::record(VkCommandBuffer commands, uint64_t frameCount,
                                  VkImage input, VkFormat inputFormat,
                                  uint32_t sourceWidth, uint32_t sourceHeight,
                                  VkImage target, VkFormat targetFormat,
                                  uint32_t targetWidth, uint32_t targetHeight,
                                  float viewportX, float viewportY,
                                  uint32_t viewportWidth, uint32_t viewportHeight,
                                  float sourceAspect, double coreFps, VkImageView borrowed) {
    const SlangFrameGeometry geometry {sourceWidth, sourceHeight, targetWidth, targetHeight,
        viewportX, viewportY, viewportWidth, viewportHeight};
    if (chain == nullptr || errorForThisPreset || commands == VK_NULL_HANDLE ||
        input == VK_NULL_HANDLE || target == VK_NULL_HANDLE || input == target ||
        inputFormat == VK_FORMAT_UNDEFINED || targetFormat == VK_FORMAT_UNDEFINED ||
        (borrowed != VK_NULL_HANDLE ? !renderBorrowed : !render) ||
        !allowsGeometry(geometry)) return false;

    if ((activeTransfer == 1 || activeTransfer == 2) &&
        ((inputFormat != VK_FORMAT_A2B10G10R10_UNORM_PACK32 &&
          inputFormat != VK_FORMAT_R16G16B16A16_SFLOAT) ||
         targetFormat != VK_FORMAT_A2B10G10R10_UNORM_PACK32)) return false;
    if (activeTransfer == 3 && (inputFormat != VK_FORMAT_R16G16B16A16_SFLOAT ||
                               targetFormat != VK_FORMAT_R16G16B16A16_SFLOAT)) return false;
    libra_image_vk_t source { input, inputFormat, sourceWidth, sourceHeight };
    libra_image_vk_t output { target, targetFormat, targetWidth, targetHeight };
    libra_viewport_t viewport { viewportX, viewportY, viewportWidth, viewportHeight };
    frame_vk_opt_t options {};
    options.version = LIBRASHADER_CURRENT_VERSION;
    options.frame_direction = 1;
    options.clear_history = historyNeedsClear;
    options.total_subframes = 1;
    options.current_subframe = 1;
    options.aspect_ratio = sourceAspect;
    // Read libretro core timing instead of hardcoding 60 fps for the Slang uniforms.
    options.frames_per_second = std::isfinite(coreFps) && coreFps >= 1.0 &&
        coreFps <= 240.0 ? static_cast<float>(coreFps) : 60.0f;
    const auto now = std::chrono::steady_clock::now();
    if (hasPreviousFrameTime) {
        const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
            now - previousFrameTime).count();
        options.frametime_delta = static_cast<uint32_t>(std::clamp<int64_t>(elapsed, 0, 250));
    }
    previousFrameTime = now;
    hasPreviousFrameTime = true;
    // HLG uses its explicit shader transfer, not HDRMode. Do not label
    // HLG pixels PQ in the runtime uniform.
    options.color_space = activeTransfer == 3 ? LIBRA_COLOR_SPACE_SC_RGB :
        activeTransfer == 1 ? LIBRA_COLOR_SPACE_HDR10 : LIBRA_COLOR_SPACE_SDR;
    options.brightness_nits = 200.0f;

    libra_error_t error = borrowed != VK_NULL_HANDLE
        ? renderBorrowed(&chain, commands, static_cast<size_t>(frameCount),
                         source, borrowed, output, &viewport, nullptr, &options)
        : render(&chain, commands, static_cast<size_t>(frameCount),
                 source, output, &viewport, nullptr, &options);
    if (error != nullptr) {
        logError("Vulkan frame shader", error);
        errorForThisPreset = true;
        return false;
    }
    historyNeedsClear = false;
    return true;
}

void VulkanSlangPipeline::releaseGpu() {
    if (chain != nullptr && freeChain != nullptr) {
        logError("Vulkan filter-chain cleanup", freeChain(&chain));
    }
    chain = nullptr;
    activeQueue = VK_NULL_HANDLE;
    activeTransfer = 0;
    historyNeedsClear = false;
    historyCount = 0;
    feedbackMask = 0;
    rejectedReflection.reset();
    deviceLimits.reset();
    maxImageDimension = 0;
    geometryRejected = false;
    sampledOnlyQueried = false;
    sampledOnlySupported = false;
    hasPreviousFrameTime = false;
}

void VulkanSlangPipeline::releaseLibrary() {
    // No GL, Vulkan device, or queue callbacks are accessed after the library is unloaded.
    if (dynamicLibrary != nullptr) dlclose(dynamicLibrary);
    dynamicLibrary = nullptr;
    borrowedLibrary = false;
    abiVersion = nullptr;
    apiVersion = nullptr;
    createPreset = nullptr;
    presetColorSpace = nullptr;
    freePreset = nullptr;
    createChain = nullptr;
    render = nullptr;
    renderBorrowed = nullptr;
    querySampledOnly = nullptr;
    queryHistoryCount = nullptr;
    queryFeedbackMask = nullptr;
    freeChain = nullptr;
    freeError = nullptr;
    writeError = nullptr;
    freeErrorString = nullptr;
}
}
