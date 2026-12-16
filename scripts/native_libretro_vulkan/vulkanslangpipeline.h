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
#include <tuple>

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
    bool supportsTransfer(uint32_t transfer) const noexcept { return transfer == selectedTransfer; }
    bool ready() const { return chain != nullptr; }
    bool failed() const { return errorForThisPreset; }
    // True only for the most recent ensure() geometry/budget rejection.
    bool retryableGeometryRejection() const noexcept { return geometryRejected; }
    // The tiny probe has no valid viewport smaller than 1x1. All budget
    // terms are monotonic in viewport size or independent of it. Reject
    // producer work only when even that lower bound fails; aspect/scaling
    // changes can therefore never prevent a newly admissible frame.
    bool rejectsProbeSource(uint32_t width, uint32_t height, uint32_t transfer) {
        if (!geometryRejected || errorForThisPreset || !supportsTransfer(transfer) ||
                !width || !height || !maxImageDimension) return false;
        const SlangFrameGeometry minimum {width,height,16,16,0,0,1,1};
        // A producer lower-bound query must not evict the actual frame's
        // admission proof (and vice versa) when the two geometries alternate.
        return !allowsGeometry(probeAdmissionCache, minimum,
            chain ? historyCount : rejectedReflection.history,
            chain ? feedbackMask : rejectedReflection.feedback);
    }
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
    bool allowsGeometry(SlangFrameAdmissionCache& cache, const SlangFrameGeometry& geometry,
                        uint32_t history, uint32_t feedback) {
        return cache.allows(geometry, maxImageDimension, history, feedback, [&] {
            return SlangGeometryPolicy::allows(geometryBudget, geometry, maxImageDimension) &&
                graphBudget.allows(geometry, maxImageDimension, history, feedback);
        });
    }
    bool allowsGeometry(const SlangFrameGeometry& geometry, uint32_t history, uint32_t feedback) {
        return allowsGeometry(admissionCache, geometry, history, feedback);
    }
    bool allowsGeometry(const SlangFrameGeometry& geometry) {
        return allowsGeometry(geometry, historyCount, feedbackMask);
    }
    bool loadLibrary();
    void logError(const char* label, libra_error_t error);
    void releaseLibrary();

    std::string presetPath;
    uint32_t selectedTransfer = 0;
    SlangGeometryPolicy::Budget geometryBudget = SlangGeometryPolicy::Budget::Ordinary;
    SlangGraphBudget graphBudget;
    SlangFrameAdmissionCache admissionCache, probeAdmissionCache;
    SlangRejectedReflection rejectedReflection;
    void* dynamicLibrary = nullptr;
    bool borrowedLibrary = false;
    libra_vk_filter_chain_t chain = nullptr;
    bool errorForThisPreset = false;
    bool geometryRejected = false;
    using DeviceLimitKey = std::tuple<VkInstance, VkPhysicalDevice, VkDevice, PFN_vkGetInstanceProcAddr>;
    SlangDeviceLimitCache<DeviceLimitKey> deviceLimits;
    uint32_t maxImageDimension = 0;
    VkQueue activeQueue = VK_NULL_HANDLE;
    uint32_t activeTransfer = 0;
    uint32_t historyCount = 0;
    uint32_t feedbackMask = 0;
    // The compiled chain and its enabled passes are immutable until releaseGpu.
    bool sampledOnlyQueried = false;
    bool sampledOnlySupported = false;
    std::chrono::steady_clock::time_point previousFrameTime {};
    bool hasPreviousFrameTime = false;
    bool historyNeedsClear = false;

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
