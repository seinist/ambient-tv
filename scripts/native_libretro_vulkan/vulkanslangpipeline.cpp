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

namespace libretrodroid {

namespace {
    constexpr const char* TAG = "AmbientLibretroSlang";
    constexpr size_t MAX_PRESET_PATH_BYTES = 4096;
    // Explicit built-in variants only. A 10-bit target alone never proves a
    // transfer, and unmodified SDR effects must not see HDR code values.
    uint32_t classifyPresetTransfer(std::string_view presetPath) noexcept {
        const auto ends = [&](std::string_view suffix) {
            return presetPath.size() >= suffix.size() &&
                presetPath.substr(presetPath.size() - suffix.size()) == suffix;
        };
        const bool pq = ends("/external-graph-pq.slangp") || ends("/sharp-bilinear-pq.slangp") || ends("/color-boost-pq.slangp") ||
            ends("/crt-light-pq.slangp") ||
            ends("/crt-geometry-pq.slangp") ||
            ends("/crt-aperture-pq.slangp") ||
            ends("/crt-glow-pq.slangp") ||
            ends("/ntsc-pq.slangp") ||
            ends("/sabr-pq.slangp") ||
            ends("/xbr-lv2-pq.slangp") ||
            ends("/xbrz-freescale-pq.slangp") ||
            ends("/super-eagle-pq.slangp") ||
            ends("/xsal-2x-pq.slangp") ||
            ends("/super-2xsai-pq.slangp") ||
            ends("/scalehq-2x-pq.slangp") || ends("/scalefx-pq.slangp") || ends("/gb-dmg-pq.slangp") || ends("/gbc-grid-pq.slangp");
        const bool hlg = ends("/external-graph-hlg.slangp") || ends("/sharp-bilinear-hlg.slangp") || ends("/color-boost-hlg.slangp") ||
            ends("/crt-light-hlg.slangp") ||
            ends("/crt-geometry-hlg.slangp") ||
            ends("/crt-aperture-hlg.slangp") ||
            ends("/crt-glow-hlg.slangp") ||
            ends("/ntsc-hlg.slangp") ||
            ends("/sabr-hlg.slangp") ||
            ends("/xbr-lv2-hlg.slangp") ||
            ends("/xbrz-freescale-hlg.slangp") ||
            ends("/super-eagle-hlg.slangp") ||
            ends("/xsal-2x-hlg.slangp") ||
            ends("/super-2xsai-hlg.slangp") ||
            ends("/scalehq-2x-hlg.slangp") || ends("/scalefx-hlg.slangp") || ends("/gb-dmg-hlg.slangp") || ends("/gbc-grid-hlg.slangp");
        const bool scrgb = ends("/external-graph-scrgb.slangp") || ends("/sharp-bilinear-scrgb.slangp") || ends("/color-boost-scrgb.slangp") ||
            ends("/crt-light-scrgb.slangp") ||
            ends("/crt-geometry-scrgb.slangp") ||
            ends("/crt-aperture-scrgb.slangp") ||
            ends("/crt-glow-scrgb.slangp") ||
            ends("/ntsc-scrgb.slangp") ||
            ends("/sabr-scrgb.slangp") ||
            ends("/xbr-lv2-scrgb.slangp") ||
            ends("/xbrz-freescale-scrgb.slangp") ||
            ends("/super-eagle-scrgb.slangp") ||
            ends("/xsal-2x-scrgb.slangp") ||
            ends("/super-2xsai-scrgb.slangp") ||
            ends("/scalehq-2x-scrgb.slangp") || ends("/scalefx-scrgb.slangp") || ends("/gb-dmg-scrgb.slangp") || ends("/gbc-grid-scrgb.slangp");
        return pq ? 1u : hlg ? 2u : scrgb ? 3u : 0u;
    }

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
    presetTransfer = classifyPresetTransfer(presetPath);
    geometryBudget = SlangGeometryPolicy::classify(presetPath);
    graphBudget.parse(presetPath);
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
    if (dynamicLibrary != nullptr) return true;
    dynamicLibrary = dlopen("liblibrashader_capi.so", RTLD_NOW | RTLD_LOCAL);
    if (dynamicLibrary == nullptr) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "Vulkan Slang runtime unavailable: %s", dlerror());
        return false;
    }
#define LOAD(name) do { name = reinterpret_cast<PFN_libra_##name>(dlsym(dynamicLibrary, "libra_" #name)); \
    if (name == nullptr) { __android_log_print(ANDROID_LOG_WARN, TAG, "Missing librashader symbol: %s", #name); \
        releaseLibrary(); return false; } } while(0)
    // Named function pointer members do not share the bare names of exported symbols.
#define LOAD_MEMBER(member, name) do { member = reinterpret_cast<PFN_libra_##name>(dlsym(dynamicLibrary, "libra_" #name)); \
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
    return true;
}

bool VulkanSlangPipeline::ensure(VkInstance instance, VkPhysicalDevice physicalDevice, VkDevice device,
                                 VkQueue graphicsQueue, PFN_vkGetInstanceProcAddr getInstanceProcAddr,
                                 const SlangFrameGeometry* geometry, uint32_t transfer) {
    if (!supportsTransfer(transfer) || (graphBudget.requested() && !geometry)) return false;
    if (chain != nullptr) return activeTransfer == transfer && (!geometry ||
        (SlangGeometryPolicy::allows(geometryBudget, *geometry, maxImageDimension) &&
         graphBudget.allows(*geometry, maxImageDimension)));
    if (!requested() || errorForThisPreset) return false;
    if (instance == VK_NULL_HANDLE || physicalDevice == VK_NULL_HANDLE || device == VK_NULL_HANDLE ||
        graphicsQueue == VK_NULL_HANDLE || getInstanceProcAddr == nullptr) {
        errorForThisPreset = true;
        return false;
    }
    const auto getProperties = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(
        getInstanceProcAddr(instance, "vkGetPhysicalDeviceProperties"));
    if (getProperties == nullptr) {
        errorForThisPreset = true;
        return false;
    }
    VkPhysicalDeviceProperties properties {};
    getProperties(physicalDevice, &properties);
    maxImageDimension = std::min(SlangGeometryPolicy::maxDimension, properties.limits.maxImageDimension2D);
    // Reject a known oversized or invalid frame before parsing, loading or
    // compiling its filter chain. Geometry rejection is not a preset failure.
    if (graphBudget.requested() && !geometry) return false;
    if (geometry && (!SlangGeometryPolicy::allows(geometryBudget, *geometry, maxImageDimension) ||
                     !graphBudget.allows(*geometry, maxImageDimension))) return false;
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
    activeTransfer = transfer;
    return true;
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
        input == VK_NULL_HANDLE || target == VK_NULL_HANDLE ||
        (!SlangGeometryPolicy::allows(geometryBudget, geometry, maxImageDimension) ||
         !graphBudget.allows(geometry, maxImageDimension))) return false;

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

    if (borrowed != VK_NULL_HANDLE && !renderBorrowed) return false;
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
    return true;
}

void VulkanSlangPipeline::releaseGpu() {
    if (chain != nullptr && freeChain != nullptr) {
        logError("Vulkan filter-chain cleanup", freeChain(&chain));
    }
    chain = nullptr;
    activeTransfer = 0;
    hasPreviousFrameTime = false;
}

void VulkanSlangPipeline::releaseLibrary() {
    // No GL, Vulkan device, or queue callbacks are accessed after the library is unloaded.
    if (dynamicLibrary != nullptr) dlclose(dynamicLibrary);
    dynamicLibrary = nullptr;
    abiVersion = nullptr;
    apiVersion = nullptr;
    createPreset = nullptr;
    presetColorSpace = nullptr;
    freePreset = nullptr;
    createChain = nullptr;
    render = nullptr;
    renderBorrowed = nullptr;
    freeChain = nullptr;
    freeError = nullptr;
    writeError = nullptr;
    freeErrorString = nullptr;
}
}
