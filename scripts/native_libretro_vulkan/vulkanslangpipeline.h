// Original Ambient TV glue to librashader 0.12.1 (MPL-2.0 / GPL-3.0), Android Vulkan only.
// The upstream librashader.h is vendored separately under the MIT license.
#pragma once

#define LIBRA_RUNTIME_VULKAN
#include "librashader.h"
#include "vulkanslanggeometry.h"
#include "vulkanslanggraphbudget.h"
#include <cstdint>
#include <chrono>
#include <string>
#include <string_view>

namespace libretrodroid {

class VulkanSlangPipeline {
public:
    VulkanSlangPipeline() = default;
    VulkanSlangPipeline(const VulkanSlangPipeline&) = delete;
    VulkanSlangPipeline& operator=(const VulkanSlangPipeline&) = delete;
    ~VulkanSlangPipeline();

    // All methods run on the emulation GL thread, except none: never share the chain across threads.
    // The path is app-private, selected from installed signed content or pinned built-in resources.
    void setPresetPath(const std::string& path);
    bool requested() const { return !presetPath.empty(); }
    // Explicit built-in variants only. A 10-bit target alone never proves a
    // transfer, and unmodified SDR effects must not see HDR code values.
    bool supportsTransfer(uint32_t transfer) const noexcept {
        const auto ends = [&](std::string_view suffix) {
            return presetPath.size() >= suffix.size() &&
                std::string_view(presetPath).substr(presetPath.size() - suffix.size()) == suffix;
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
        return transfer == 0 ? !pq && !hlg && !scrgb :
               transfer == 1 ? pq : transfer == 2 ? hlg : transfer == 3 && scrgb;
    }
    bool ready() const { return chain != nullptr; }
    bool failed() const { return errorForThisPreset; }
    bool supportsBorrowedSource() const { return renderBorrowed != nullptr; }
    // A mapped software view is sampled-only and can swizzle channels. A
    // compiled history-copy chain cannot consume it directly.
    bool supportsSampledOnlySource();
    uint32_t originalHistoryCount() const noexcept { return historyCount; }
    uint32_t passFeedbackMask() const noexcept { return feedbackMask; }

    // Called only after a real Vulkan VkDevice and presentation queue exist, outside recording.
    bool ensure(VkInstance instance, VkPhysicalDevice physicalDevice, VkDevice device,
                VkQueue graphicsQueue, PFN_vkGetInstanceProcAddr getInstanceProcAddr,
                const SlangFrameGeometry* geometry = nullptr, uint32_t transfer = 0);
    bool record(VkCommandBuffer commands, uint64_t frameCount,
                VkImage input, VkFormat inputFormat, uint32_t sourceWidth, uint32_t sourceHeight,
                VkImage target, VkFormat targetFormat, uint32_t targetWidth, uint32_t targetHeight,
                float viewportX, float viewportY, uint32_t viewportWidth, uint32_t viewportHeight,
                float sourceAspect, double coreFps, VkImageView borrowed = VK_NULL_HANDLE);
    void releaseGpu();   // Must be called after the queue/device is idle (also on resize/shutdown).

private:
    bool loadLibrary();
    void logError(const char* label, libra_error_t error);
    void releaseLibrary();

    std::string presetPath;
    SlangGeometryPolicy::Budget geometryBudget = SlangGeometryPolicy::Budget::Ordinary;
    SlangGraphBudget graphBudget;
    void* dynamicLibrary = nullptr;
    libra_vk_filter_chain_t chain = nullptr;
    bool errorForThisPreset = false;
    uint32_t maxImageDimension = 0;
    uint32_t activeTransfer = 0;
    uint32_t historyCount = 0;
    uint32_t feedbackMask = 0;
    // The compiled chain and its enabled passes are immutable until releaseGpu.
    bool sampledOnlyQueried = false;
    bool sampledOnlySupported = false;
    std::chrono::steady_clock::time_point previousFrameTime {};
    bool hasPreviousFrameTime = false;

    PFN_libra_instance_abi_version abiVersion = nullptr;
    PFN_libra_instance_api_version apiVersion = nullptr;
    PFN_libra_preset_create_with_options createPreset = nullptr;
    PFN_libra_preset_color_space presetColorSpace = nullptr;
    PFN_libra_preset_free freePreset = nullptr;
    PFN_libra_vk_filter_chain_create createChain = nullptr;
    PFN_libra_vk_filter_chain_frame render = nullptr;
    // Optional private extension; no ABI changes to the pinned upstream API.
    using RenderBorrowed = libra_error_t (*)(libra_vk_filter_chain_t*, VkCommandBuffer,
        size_t, libra_image_vk_t, VkImageView, libra_image_vk_t,
        const libra_viewport_t*, const float*, const frame_vk_opt_t*);
    RenderBorrowed renderBorrowed = nullptr;
    using QuerySampledOnly = libra_error_t (*)(const libra_vk_filter_chain_t*, bool*);
    QuerySampledOnly querySampledOnly = nullptr;
    using QueryHistoryCount = libra_error_t (*)(const libra_vk_filter_chain_t*, uint32_t*);
    QueryHistoryCount queryHistoryCount = nullptr;
    QueryHistoryCount queryFeedbackMask = nullptr;
    PFN_libra_vk_filter_chain_free freeChain = nullptr;
    PFN_libra_error_free freeError = nullptr;
    PFN_libra_error_write writeError = nullptr;
    PFN_libra_error_free_string freeErrorString = nullptr;
};
}
