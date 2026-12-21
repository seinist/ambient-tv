// SPDX-License-Identifier: GPL-3.0-or-later
// Real backend policy and declarations, with only Vulkan/Android dispatch and
// unrelated shader/color implementations controlled by this fault fixture.
#include <algorithm>
#include <atomic>
#include <cassert>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <deque>
#include <limits>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <type_traits>
#include <vector>
#include <cerrno>
#include <fcntl.h>
#include <unistd.h>
#define private public
#include "vulkan/vulkanbackend.h"
#undef private
#include "utils/libretrodroidexception.h"
#include "ambientgametrace.h"
#include "vulkan/softwarevulkanimport.h"
#include "vulkan/softwaretransfercontract.h"
#include "vulkan/softwarevulkancanonicalimage.h"

using libretrodroid::VulkanBackend;
template<class T> T object(uintptr_t value) { return reinterpret_cast<T>(value); }

struct Driver {
    std::deque<VkResult> waits, idles, acquires;
    uint32_t requestedImages = 2, maxImages = 3, driverExtraImages = 0;
    unsigned adaptiveFencesCreated = 0;
    VkResult reset = VK_SUCCESS, commandReset = VK_SUCCESS, begin = VK_SUCCESS,
             end = VK_SUCCESS, submit = VK_SUCCESS, present = VK_SUCCESS;
    bool pending = false;
    bool slangRecordAccepted = true;
    VkImage slangInput = VK_NULL_HANDLE;
    VkImageView slangBorrowed = VK_NULL_HANDLE;
    std::vector<VkCommandBuffer> submittedCommands;
    std::vector<VkSemaphore> submittedWaits, submittedSignals;
    std::vector<VkPipelineStageFlags> submittedStages;
    unsigned waitCalls = 0, resets = 0, idleCalls = 0, commandResets = 0,
             begins = 0, ends = 0, submits = 0, presents = 0, warnings = 0,
             imageFrees = 0, memoryFrees = 0, bufferFrees = 0, windowReleases = 0,
             cachePrepares = 0, bridgeRecords = 0, cacheReleases = 0, slangReleases = 0,
             allocations = 0, deviceFrees = 0, coreDestroys = 0, swapchainCreates = 0,
             swapchainFrees = 0, commandPoolFrees = 0, fenceFrees = 0, colorClears = 0,
             wsiSemaphoreCreates = 0, wsiSemaphoreFrees = 0;
    VkSurfaceFormatKHR surfaceFormat{VK_FORMAT_R8G8B8A8_UNORM, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR};
    VkCompositeAlphaFlagsKHR alpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
    VkCompositeAlphaFlagBitsKHR chosenAlpha = VK_COMPOSITE_ALPHA_FLAG_BITS_MAX_ENUM_KHR;
    VkSurfaceTransformFlagsKHR transforms = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    VkSurfaceTransformFlagBitsKHR chosenTransform = VK_SURFACE_TRANSFORM_FLAG_BITS_MAX_ENUM_KHR;
    VkResult next(std::deque<VkResult>& values) {
        if (values.empty()) return VK_SUCCESS;
        const auto value = values.front();
        values.pop_front();
        return value;
    }
} driver;

struct BridgeAllocationMock {
    unsigned failure = 0, ahbAllocations = 0, propertyQueries = 0, imageCreates = 0,
             memoryAllocations = 0, binds = 0;
    VkDeviceSize allocationBytes = 4096;
} bridgeAllocation;

#define LOGI(...) ((void)0)
#define LOGE(...) ((void)0)
#define LOGW(...) (++driver.warnings)
int AHardwareBuffer_allocate(const AHardwareBuffer_Desc* desc, AHardwareBuffer** buffer) {
    assert(desc && desc->width && desc->height && desc->layers == 1);
    ++bridgeAllocation.ahbAllocations;
    *buffer = object<AHardwareBuffer*>(101);
    return bridgeAllocation.failure == 1 ? -1 : 0;
}
static AHardwareBuffer_Desc sourceDesc{};
static unsigned sourceAcquires = 0;
void AHardwareBuffer_describe(const AHardwareBuffer*, AHardwareBuffer_Desc* desc) { *desc = sourceDesc; }
void AHardwareBuffer_acquire(AHardwareBuffer*) { ++sourceAcquires; }
void AHardwareBuffer_release(AHardwareBuffer*) { assert(!driver.pending); ++driver.bufferFrees; }
void ANativeWindow_release(ANativeWindow*) { ++driver.windowReleases; }
int ANativeWindow_getWidth(ANativeWindow*) { return 640; }
int ANativeWindow_getHeight(ANativeWindow*) { return 480; }

namespace libretrodroid {
constexpr uint64_t FENCE_TIMEOUT_NS = 5'000'000'000ULL;
struct Environment {
    // Model only the callback's observable shutdown latch; production
    // runCoreFrame/checkCoreShutdown own ordering and managed errors.
    bool shutdownRequested = false;
    bool isCoreShutdownRequested() const { return shutdownRequested; }

    static Environment& getInstance() { static Environment value; return value; }
    float getScreenRotation() const { return 0.0F; }
    double getGameTimingFps() const { return 60.0; }
};
// These subsystems have separate real Mesa tests. Here they expose whether the
// production backend touched or freed them before the frame lifetime permitted it.
VulkanSlangPipeline::~VulkanSlangPipeline() = default;
void VulkanSlangPipeline::releaseGpu() { assert(!driver.pending); ++driver.slangReleases; }
void VulkanSlangPipeline::setPresetPath(const std::string& value) { presetPath = value; }
bool VulkanSlangPipeline::ensure(VkInstance, VkPhysicalDevice, VkDevice, VkQueue, PFN_vkGetInstanceProcAddr,
                                 const SlangFrameGeometry*, uint32_t) {
    return true;
}
bool VulkanSlangPipeline::record(VkCommandBuffer, uint64_t, VkImage input, VkFormat, uint32_t, uint32_t,
    VkImage, VkFormat, uint32_t, uint32_t, float, float, uint32_t, uint32_t, float, double, VkImageView borrowed) {
    driver.slangInput = input;
    driver.slangBorrowed = borrowed;
    return driver.slangRecordAccepted;
}
bool VulkanColorCopy::validSubresource(const Source&) { return true; }
bool VulkanColorCopy::initialize(VkInstance, VkPhysicalDevice, VkDevice, PFN_vkGetInstanceProcAddr) {
    return true;
}
bool VulkanColorCopy::prepare(const Source& source, VkFormat, uint32_t, uint32_t, bool, bool) {
    assert(!driver.pending);
    ++driver.cachePrepares;
    width = source.width; height = source.height;
    return true;
}
VkFormatFeatureFlags VulkanColorCopy::optimalFeatures(VkFormat) {
    return VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT |
           VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
}
VulkanColorCopy::Image VulkanColorCopy::preparedImage(VkImage bridge) const {
    return {bridge, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, width, height, true};
}
VulkanColorCopy::Image VulkanColorCopy::record(VkCommandBuffer, VkImage, VkImageLayout,
    const Source&, VkImage bridge) { ++driver.bridgeRecords; return preparedImage(bridge); }
void VulkanColorCopy::release() { assert(!driver.pending); ++driver.cacheReleases; }
bool VulkanBackend::createFrameBuffer(unsigned width, unsigned height, bool fp16) {
    assert(!driver.pending);
    ++driver.allocations;
    auto& bridge = frameSlot.bridgeImage;
    assert(!bridge.image && !bridge.memory && !bridge.buffer);
    // Model actual allocation identities rather than only dimensions. The
    // retained-source materializer must be able to submit to the new image.
    bridge.image = object<VkImage>(9000 + driver.allocations * 3);
    bridge.memory = object<VkDeviceMemory>(9001 + driver.allocations * 3);
    bridge.buffer = object<AHardwareBuffer*>(9002 + driver.allocations * 3);
    bridge.width = width; bridge.height = height; bridge.fp16 = fp16;
    bridge.allocationBytes = uint64_t(width) * height * (fp16 ? 8u : 4u);
    return true;
}
void VulkanBackend::destroyPresentationSurface() { assert(!driver.pending); }

// The runner extracts these complete bodies without editing their implementation.
#include "vulkan_sync_under_test.h"

struct Video {
    unsigned mainBinds = 0;
    bool isHWAccelerated() const { return true; }
    void bindMainContext() { ++mainBinds; }
};
struct TestCore {
    unsigned calls = 0;
    uint32_t index = 0, mask = 0;
    bool quitDuringRun = false;
    void retro_run() {
        ++calls;
        auto& backend = VulkanBackend::getInstance();
        index = VulkanBackend::callbackGetSyncIndex(&backend);
        mask = VulkanBackend::callbackGetSyncIndexMask(&backend);
        assert(VulkanBackend::callbackGetSyncIndex(&backend) == index);
        if (quitDuringRun) Environment::getInstance().shutdownRequested = true;
    }
};
struct LibretroDroid {
    Video* video;
    TestCore* core = nullptr;
    void runCoreFrame();
    void checkVulkanFrameError();
    void checkCoreShutdown();
};
int ERROR_GENERIC = -1;
int ERROR_CORE_SHUTDOWN = 5;
#include "vulkan_error_boundary_under_test.h"
} // namespace libretrodroid

void setup(VulkanBackend& backend) {
    driver = {};
    backend.device = object<VkDevice>(1);
    backend.instance = object<VkInstance>(2);
    backend.gpu = object<VkPhysicalDevice>(3);
    backend.queue = object<VkQueue>(4);
    backend.frameSlot.command = object<VkCommandBuffer>(5);
    backend.frameSlot.fence = object<VkFence>(6);
    backend.frameSlot.pool = object<VkCommandPool>(7);
    backend.frameSlot.bridgeImage.image = object<VkImage>(8);
    backend.frameSlot.bridgeImage.memory = object<VkDeviceMemory>(9);
    backend.frameSlot.bridgeImage.buffer = object<AHardwareBuffer*>(10);
    backend.frameSlot.bridgeImage.width = 256; backend.frameSlot.bridgeImage.height = 240;
    backend.frameSlot.bridgeImage.allocationBytes = 256 * 240 * 4;
    backend.pendingImage.image = object<VkImage>(11);
    backend.pendingImage.format = VK_FORMAT_R8G8B8A8_UNORM;
    backend.pendingImage.layout = VK_IMAGE_LAYOUT_GENERAL;
    backend.pendingImage.srcQueueFamily = VK_QUEUE_FAMILY_IGNORED;
    backend.surface = object<VkSurfaceKHR>(12);
    backend.surfaceExtensionsEnabled = true;
    auto& vk = backend.vk;
    vk.waitForFences = [](VkDevice, uint32_t, const VkFence*, VkBool32, uint64_t) {
        ++driver.waitCalls;
        const auto value = driver.next(driver.waits);
        if (value == VK_SUCCESS || value == VK_ERROR_DEVICE_LOST) driver.pending = false;
        return value;
    };
    vk.resetFences = [](VkDevice, uint32_t, const VkFence*) {
        assert(!driver.pending); ++driver.resets; return driver.reset;
    };
    vk.deviceWaitIdle = [](VkDevice) {
        ++driver.idleCalls;
        const auto value = driver.next(driver.idles);
        if (value == VK_SUCCESS || value == VK_ERROR_DEVICE_LOST) driver.pending = false;
        return value;
    };
    vk.resetCommandBuffer = [](VkCommandBuffer, VkCommandBufferResetFlags) {
        assert(!driver.pending); ++driver.commandResets; return driver.commandReset;
    };
    vk.beginCommandBuffer = [](VkCommandBuffer, const VkCommandBufferBeginInfo*) {
        assert(!driver.pending); ++driver.begins; return driver.begin;
    };
    vk.endCommandBuffer = [](VkCommandBuffer) { ++driver.ends; return driver.end; };
    vk.queueSubmit = [](VkQueue, uint32_t count, const VkSubmitInfo* info, VkFence) {
        assert(!driver.pending); ++driver.submits;
        assert(count == 1 && info != nullptr);
        driver.submittedCommands.clear();
        driver.submittedWaits.clear();
        driver.submittedStages.clear();
        driver.submittedSignals.clear();
        if (info->commandBufferCount != 0)
            driver.submittedCommands.assign(info->pCommandBuffers, info->pCommandBuffers + info->commandBufferCount);
        if (info->waitSemaphoreCount != 0) {
            driver.submittedWaits.assign(info->pWaitSemaphores, info->pWaitSemaphores + info->waitSemaphoreCount);
            driver.submittedStages.assign(info->pWaitDstStageMask, info->pWaitDstStageMask + info->waitSemaphoreCount);
        }
        if (info->signalSemaphoreCount != 0)
            driver.submittedSignals.assign(info->pSignalSemaphores, info->pSignalSemaphores + info->signalSemaphoreCount);
        if (driver.submit == VK_SUCCESS) driver.pending = true;
        return driver.submit;
    };
    vk.cmdPipelineBarrier = [](VkCommandBuffer, VkPipelineStageFlags, VkPipelineStageFlags,
        VkDependencyFlags, uint32_t, const VkMemoryBarrier*, uint32_t, const VkBufferMemoryBarrier*,
        uint32_t, const VkImageMemoryBarrier*) {};
    vk.cmdClearColorImage = [](VkCommandBuffer, VkImage, VkImageLayout, const VkClearColorValue*,
        uint32_t, const VkImageSubresourceRange*) { ++driver.colorClears; };
    vk.cmdBlitImage = [](VkCommandBuffer, VkImage, VkImageLayout, VkImage, VkImageLayout,
        uint32_t, const VkImageBlit*, VkFilter) {};
    vk.destroyImage = [](VkDevice, VkImage, const VkAllocationCallbacks*) {
        assert(!driver.pending); ++driver.imageFrees;
    };
    vk.freeMemory = [](VkDevice, VkDeviceMemory, const VkAllocationCallbacks*) {
        assert(!driver.pending); ++driver.memoryFrees;
    };
    vk.destroyFence = [](VkDevice, VkFence, const VkAllocationCallbacks*) {
        assert(!driver.pending); ++driver.fenceFrees;
    };
    vk.destroyCommandPool = [](VkDevice, VkCommandPool, const VkAllocationCallbacks*) {
        assert(!driver.pending); ++driver.commandPoolFrees;
    };
    vk.destroyDevice = [](VkDevice, const VkAllocationCallbacks*) {
        assert(!driver.pending); ++driver.deviceFrees;
    };
    vk.destroyInstance = [](VkInstance, const VkAllocationCallbacks*) {};
    vk.createAndroidSurface = [](VkInstance, const VkAndroidSurfaceCreateInfoKHR*,
        const VkAllocationCallbacks*, VkSurfaceKHR* surface) {
        *surface = object<VkSurfaceKHR>(13); return VK_SUCCESS;
    };
    vk.destroySurface = [](VkInstance, VkSurfaceKHR, const VkAllocationCallbacks*) { assert(!driver.pending); };
    vk.getPhysicalDeviceSurfaceSupport = [](VkPhysicalDevice, uint32_t, VkSurfaceKHR, VkBool32* supported) {
        *supported = VK_TRUE; return VK_SUCCESS;
    };
    vk.getPhysicalDeviceSurfaceCapabilities = [](VkPhysicalDevice, VkSurfaceKHR, VkSurfaceCapabilitiesKHR* caps) {
        *caps = {};
        caps->supportedUsageFlags = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        caps->supportedTransforms = driver.transforms;
        caps->currentTransform = VK_SURFACE_TRANSFORM_ROTATE_90_BIT_KHR;
        caps->currentExtent = {640,480};
        caps->supportedCompositeAlpha = driver.alpha;
        caps->minImageCount = 2; caps->maxImageCount = driver.maxImages;
        return VK_SUCCESS;
    };
    vk.getPhysicalDeviceSurfaceFormats = [](VkPhysicalDevice, VkSurfaceKHR, uint32_t* count,
        VkSurfaceFormatKHR* formats) {
        *count = 1;
        if (formats) *formats = driver.surfaceFormat;
        return VK_SUCCESS;
    };
    vk.getPhysicalDeviceFormatProperties = [](VkPhysicalDevice, VkFormat, VkFormatProperties* properties) {
        *properties = {};
        properties->optimalTilingFeatures = VK_FORMAT_FEATURE_BLIT_DST_BIT |
            VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
    };
    vk.createSwapchain = [](VkDevice, const VkSwapchainCreateInfoKHR* info, const VkAllocationCallbacks*,
        VkSwapchainKHR* swapchain) {
        assert(info->minImageCount >= 2 && info->minImageCount <= 3);
        assert(!driver.maxImages || info->minImageCount <= driver.maxImages);
        driver.requestedImages = info->minImageCount;
        ++driver.swapchainCreates; driver.chosenAlpha = info->compositeAlpha;
        driver.chosenTransform = info->preTransform;
        *swapchain = object<VkSwapchainKHR>(14); return VK_SUCCESS;
    };
    vk.destroySwapchain = [](VkDevice, VkSwapchainKHR, const VkAllocationCallbacks*) {
        assert(!driver.pending); ++driver.swapchainFrees;
    };
    vk.getSwapchainImages = [](VkDevice, VkSwapchainKHR, uint32_t* count, VkImage* images) {
        *count = driver.requestedImages + driver.driverExtraImages;
        if (images) for (uint32_t i = 0; i < *count; ++i) images[i] = object<VkImage>(15 + i);
        return VK_SUCCESS;
    };
    vk.createSemaphore = [](VkDevice, const VkSemaphoreCreateInfo*, const VkAllocationCallbacks*, VkSemaphore* value) {
        *value = object<VkSemaphore>(1000 + ++driver.wsiSemaphoreCreates); return VK_SUCCESS;
    };
    vk.destroySemaphore = [](VkDevice, VkSemaphore, const VkAllocationCallbacks*) {
        assert(!driver.pending); ++driver.wsiSemaphoreFrees;
    };
    vk.acquireNextImage = [](VkDevice, VkSwapchainKHR, uint64_t, VkSemaphore, VkFence, uint32_t* index) {
        *index = 0; return driver.next(driver.acquires);
    };
    vk.queuePresent = [](VkQueue, const VkPresentInfoKHR* info) {
        // WSI consumes the submitted per-image semaphore before displaying,
        // so host fence completion need not precede queuing presentation.
        assert(driver.pending && info && info->waitSemaphoreCount == 1 &&
               info->swapchainCount == 1 && info->pImageIndices);
        assert(std::find(driver.submittedSignals.begin(), driver.submittedSignals.end(),
                         *info->pWaitSemaphores) != driver.submittedSignals.end());
        ++driver.presents;
        return driver.present;
    };
}

void pendingFrame(VulkanBackend& backend) {
    backend.frameSlot.inFlight = true;
    driver.pending = true;
}
void window(VulkanBackend& backend) { backend.nativeSdrWindow = object<ANativeWindow*>(18); }

void dualSlotRetirementContracts() {
    static unsigned semaphoreFrees;
    for (unsigned mode = 0; mode < 5; ++mode) {
        VulkanBackend backend;
        setup(backend);
        auto& spare = backend.spareFrameSlot;
        spare.pool = object<VkCommandPool>(301);
        spare.command = object<VkCommandBuffer>(302);
        spare.fence = object<VkFence>(303);
        spare.bridgeImage.image = object<VkImage>(304);
        spare.bridgeImage.memory = object<VkDeviceMemory>(305);
        spare.bridgeImage.buffer = object<AHardwareBuffer*>(306);
        spare.bridgeImage.width = spare.bridgeImage.height = 32;
        spare.bridgeImage.allocationBytes = 4096;
        backend.frameSlot.bridgeSync.readSemaphore = object<VkSemaphore>(307);
        spare.bridgeSync.writeSemaphore = object<VkSemaphore>(308);
        semaphoreFrees = 0;
        backend.vk.destroySemaphore = [](VkDevice, VkSemaphore semaphore, const VkAllocationCallbacks*) {
            assert(!driver.pending && (semaphore == object<VkSemaphore>(307) ||
                                       semaphore == object<VkSemaphore>(308)));
            ++semaphoreFrees;
        };
        backend.frameSlot.inFlight = spare.inFlight = driver.pending = true;
        window(backend);
        backend.nativeSdrSwapchain = object<VkSwapchainKHR>(19);
        if (mode == 0) {
            driver.idles = {VK_ERROR_OUT_OF_HOST_MEMORY};
            backend.shutdown();
            assert(backend.frameSlot.inFlight && spare.inFlight && driver.pending);
        } else if (mode == 1) {
            spare.bridgeSync.writeSemaphore = backend.frameSlot.bridgeSync.readSemaphore;
            backend.shutdown();
            assert(!backend.frameSlot.inFlight && !spare.inFlight && !driver.pending);
            spare.bridgeSync.writeSemaphore = object<VkSemaphore>(308);
        } else if (mode == 2) {
            spare.pool = VK_NULL_HANDLE; // only the spare has an invalid ownership record
            backend.shutdown();
            assert(!backend.frameSlot.inFlight && !spare.inFlight);
            spare.pool = object<VkCommandPool>(301);
        } else if (mode == 3) {
            const auto destroyDevice = backend.vk.destroyDevice;
            backend.vk.destroyDevice = nullptr;
            backend.shutdown();
            assert(!backend.frameSlot.inFlight && !spare.inFlight);
            backend.vk.destroyDevice = destroyDevice;
        } else {
            const auto device = backend.device;
            backend.device = VK_NULL_HANDLE;
            assert(!backend.prepareForShutdown());
            assert(backend.frameSlot.inFlight && spare.inFlight && driver.pending);
            backend.device = device;
        }
        assert(backend.device && !backend.shutdownReady && backend.nativeSdrSwapchain);
        assert(backend.frameSlot.bridgeImage.buffer && spare.bridgeImage.buffer);
        assert(driver.imageFrees == 0 && driver.memoryFrees == 0 && driver.bufferFrees == 0 &&
               driver.fenceFrees == 0 && driver.commandPoolFrees == 0 && driver.cacheReleases == 0 &&
               driver.swapchainFrees == 0 && driver.slangReleases == 0 && driver.deviceFrees == 0 &&
               semaphoreFrees == 0);
        driver.idles = {mode == 4 ? VK_ERROR_DEVICE_LOST : VK_SUCCESS};
        backend.shutdown();
        assert(!backend.device && !backend.shutdownReady && !backend.hasFatalError());
        assert(!backend.frameSlot.inFlight && !spare.inFlight);
        assert(backend.frameSlot.bridgeImage.empty() && spare.bridgeImage.empty());
        assert(backend.frameSlot.bridgeSync.empty() && spare.bridgeSync.empty());
        assert(!backend.frameSlot.pool && !spare.pool && !backend.frameSlot.fence && !spare.fence);
        assert(driver.imageFrees == 2 && driver.memoryFrees == 2 && driver.bufferFrees == 2 &&
               driver.fenceFrees == 2 && driver.commandPoolFrees == 2 && driver.cacheReleases == 2 &&
               driver.swapchainFrees == 1 && driver.deviceFrees == 1 && semaphoreFrees == 2);
    }
    for (bool failure : {false, true}) {
        VulkanBackend backend;
        setup(backend);
        backend.spareFrameSlot.fence = object<VkFence>(401);
        backend.spareFrameSlot.inFlight = driver.pending = true;
        backend.vk.waitForFences = [](VkDevice, uint32_t count, const VkFence* fences, VkBool32, uint64_t) {
            assert(count == 1 && *fences == object<VkFence>(401));
            ++driver.waitCalls;
            auto result = driver.next(driver.waits);
            if (result == VK_SUCCESS || result == VK_ERROR_DEVICE_LOST) driver.pending = false;
            return result;
        };
        if (failure) {
            driver.waits = {VK_ERROR_OUT_OF_HOST_MEMORY};
            driver.idles = {VK_ERROR_DEVICE_LOST};
        }
        VulkanBackend::callbackWaitSyncIndex(&backend);
        assert(driver.waitCalls == 1 && !backend.spareFrameSlot.inFlight && !driver.pending);
        assert(backend.hasFatalError() == failure && driver.idleCalls == (failure ? 1u : 0u));
        assert(driver.resets == (failure ? 0u : 1u));
    }
    std::puts("PASS dual-slot shutdown preflight, exact retirement and sync-index-zero drain");
}

void slotFenceAndClearContracts() {
    using Slot = VulkanBackend::FrameSlot;
    static VkFence expectedFence;
    static VkCommandBuffer expectedCommand;
    static VkImage expectedImage;
    static unsigned clears;
    for (unsigned mode = 0; mode < 7; ++mode) {
        VulkanBackend backend;
        setup(backend);
        Slot second;
        second.pool = object<VkCommandPool>(201);
        second.command = expectedCommand = object<VkCommandBuffer>(202);
        second.fence = expectedFence = object<VkFence>(203);
        second.bridgeImage.image = expectedImage = object<VkImage>(204);
        second.bridgeImage.memory = object<VkDeviceMemory>(205);
        second.bridgeImage.buffer = object<AHardwareBuffer*>(206);
        second.bridgeImage.width = second.bridgeImage.height = 32;
        second.bridgeImage.allocationBytes = 4096;
        const auto primaryFence = backend.frameSlot.fence;
        const auto primaryImage = backend.frameSlot.bridgeImage.image;
        auto& vk = backend.vk;
        clears = 0;
        vk.waitForFences = [](VkDevice, uint32_t count, const VkFence* fences, VkBool32 all, uint64_t) {
            assert(count == 1 && *fences == expectedFence && all == VK_TRUE);
            ++driver.waitCalls;
            auto result = driver.next(driver.waits);
            if (result == VK_SUCCESS || result == VK_ERROR_DEVICE_LOST) driver.pending = false;
            return result;
        };
        vk.resetFences = [](VkDevice, uint32_t count, const VkFence* fences) {
            assert(!driver.pending && count == 1 && *fences == expectedFence);
            ++driver.resets;
            return driver.reset;
        };
        vk.resetCommandBuffer = [](VkCommandBuffer command, VkCommandBufferResetFlags) {
            assert(command == expectedCommand && !driver.pending);
            ++driver.commandResets;
            return VK_SUCCESS;
        };
        vk.cmdClearColorImage = [](VkCommandBuffer command, VkImage image, VkImageLayout layout,
                const VkClearColorValue*, uint32_t count, const VkImageSubresourceRange*) {
            assert(command == expectedCommand && image == expectedImage &&
                   layout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL && count == 1);
            ++clears;
        };
        vk.queueSubmit = [](VkQueue, uint32_t count, const VkSubmitInfo* info, VkFence fence) {
            assert(!driver.pending && count == 1 && fence == expectedFence &&
                   info->commandBufferCount == 1 && *info->pCommandBuffers == expectedCommand);
            ++driver.submits;
            driver.pending = true;
            return VK_SUCCESS;
        };
        if (mode == 0 || mode == 1) {
            driver.waits = mode == 0 ? std::deque<VkResult>{VK_TIMEOUT, VK_TIMEOUT, VK_SUCCESS}
                                    : std::deque<VkResult>{VK_ERROR_DEVICE_LOST};
            assert(backend.clearSlotImage(second) == (mode == 0));
            assert(clears == 1 && driver.submits == 1 && driver.commandResets == 1);
            assert(second.inFlight == (mode == 1));
            assert(driver.waitCalls == (mode == 0 ? 3u : 1u) && driver.resets == (mode == 0 ? 1u : 0u));
        } else if (mode == 2 || mode == 3 || mode == 4) {
            // The synthetic primary's flag must not be modified by the other slot's wait.
            backend.frameSlot.inFlight = true;
            second.inFlight = true;
            driver.pending = true;
            if (mode == 3) driver.reset = VK_ERROR_OUT_OF_HOST_MEMORY;
            if (mode == 4) second.fence = VK_NULL_HANDLE;
            assert(backend.waitForSlotFrame(second) == (mode == 2));
            assert(second.inFlight == (mode != 2) && backend.frameSlot.inFlight);
            assert(driver.waitCalls == (mode == 4 ? 0u : 1u));
            assert(driver.resets == (mode == 4 ? 0u : 1u));
        } else if (mode == 5) {
            second.bridgeImage.image = VK_NULL_HANDLE;
            assert(!backend.clearSlotImage(second) && backend.hasFatalError());
            assert(!second.inFlight && driver.commandResets == 0 && driver.submits == 0);
        } else {
            assert(backend.waitForSlotFrame(second));
            assert(driver.waitCalls == 0 && driver.resets == 0);
        }
        assert(backend.frameSlot.fence == primaryFence && backend.frameSlot.bridgeImage.image == primaryImage);
        assert(backend.frameSlot.inFlight == (mode >= 2 && mode <= 4));
        assert(driver.imageFrees == 0 && driver.memoryFrees == 0 && driver.bufferFrees == 0);
        // These are mock handles. Simulate device-idle before retiring the
        // unowned test slot; production still has only its single frameSlot.
        driver.pending = false;
        second.inFlight = false;
        assert(second.bridgeImage.retire(false, true, true, true,
            [&](VkImage image) { vk.destroyImage(backend.device, image, nullptr); },
            [&](VkDeviceMemory memory) { vk.freeMemory(backend.device, memory, nullptr); },
            [](AHardwareBuffer* buffer) { AHardwareBuffer_release(buffer); }));
        assert(second.retire(vk, backend.device));
    }
    std::puts("PASS explicit slot clear/wait uses only the target command, image and fence");
}

void configureBridgeAllocationMocks(VulkanBackend& backend) {
    auto& vk = backend.vk;
    vk.getAndroidHardwareBufferProperties = [](VkDevice, const AHardwareBuffer* buffer,
            VkAndroidHardwareBufferPropertiesANDROID* props) {
        assert(buffer == object<AHardwareBuffer*>(101));
        ++bridgeAllocation.propertyQueries;
        props->allocationSize = bridgeAllocation.allocationBytes;
        props->memoryTypeBits = bridgeAllocation.failure == 3 ? 0 : 1;
        if (bridgeAllocation.failure == 9) return VK_ERROR_DEVICE_LOST;
        return bridgeAllocation.failure == 2 ? VK_ERROR_OUT_OF_DEVICE_MEMORY : VK_SUCCESS;
    };
    vk.createImage = [](VkDevice, const VkImageCreateInfo*, const VkAllocationCallbacks*, VkImage* image) {
        ++bridgeAllocation.imageCreates;
        *image = object<VkImage>(102);
        return bridgeAllocation.failure == 4 ? VK_ERROR_OUT_OF_DEVICE_MEMORY : VK_SUCCESS;
    };
    vk.allocateMemory = [](VkDevice, const VkMemoryAllocateInfo* info,
            const VkAllocationCallbacks*, VkDeviceMemory* memory) {
        assert(info->allocationSize == bridgeAllocation.allocationBytes);
        ++bridgeAllocation.memoryAllocations;
        *memory = object<VkDeviceMemory>(103);
        return bridgeAllocation.failure == 5 ? VK_ERROR_OUT_OF_DEVICE_MEMORY : VK_SUCCESS;
    };
    vk.bindImageMemory = [](VkDevice, VkImage image, VkDeviceMemory memory, VkDeviceSize offset) {
        assert(image == object<VkImage>(102) && memory == object<VkDeviceMemory>(103) && offset == 0);
        ++bridgeAllocation.binds;
        return bridgeAllocation.failure == 6 ? VK_ERROR_OUT_OF_DEVICE_MEMORY : VK_SUCCESS;
    };
}

void bridgeBudgetAdmissionContracts() {
    using Budget = libretrodroid::VulkanBridgeAllocationBudget;
    for (unsigned failure = 0; failure <= 8; ++failure) {
        VulkanBackend backend;
        setup(backend);
        bridgeAllocation = {};
        bridgeAllocation.failure = failure;
        if (failure == 7) bridgeAllocation.allocationBytes = 4097;
        if (failure == 8) bridgeAllocation.allocationBytes = 0;
        configureBridgeAllocationMocks(backend);
        auto& vk = backend.vk;
        const auto primaryBytes = backend.getFrameBufferAllocationBytes();
        const auto primary = backend.getFrameBuffer();
        const auto status = backend.getFrameStatus();
        const auto budget = backend.additionalBridgeAllocationBudget(Budget::maximum - primaryBytes - 4096);
        assert(budget.available() == 4096);
        assert(!backend.additionalBridgeAllocationBudget(std::numeric_limits<uint64_t>::max()).available());
        decltype(backend.frameSlot.bridgeImage) secondary;
        assert(!backend.allocateBridgeImage(secondary, 64, 64, false, budget));
        assert(secondary.empty() && bridgeAllocation.ahbAllocations == 0);
        const bool accepted = backend.allocateBridgeImage(secondary, 32, 32, false, budget);
        assert(accepted == (failure == 0));
        assert(bridgeAllocation.ahbAllocations == 1);
        assert(backend.getFrameBuffer() == primary && backend.getFrameBufferAllocationBytes() == primaryBytes);
        assert(backend.getFrameStatus() == status && !backend.hasFatalError() && driver.submits == 0);
        if (accepted) {
            assert(secondary.allocationBytes == 4096 && secondary.buffer != primary && secondary.width == 32);
            assert(!backend.allocateBridgeImage(secondary, 32, 32, false, budget));
            assert(bridgeAllocation.ahbAllocations == 1);
            assert(secondary.retire(false, true, true, true,
                [&](VkImage image) { vk.destroyImage(backend.device, image, nullptr); },
                [&](VkDeviceMemory memory) { vk.freeMemory(backend.device, memory, nullptr); },
                [](AHardwareBuffer* buffer) { AHardwareBuffer_release(buffer); }));
        }
        assert(secondary.empty());
        assert(driver.bufferFrees == (failure == 1 ? 0u : 1u));
        assert(driver.imageFrees == (failure == 0 || failure == 3 || failure == 5 || failure == 6 ? 1u : 0u));
        assert(driver.memoryFrees == (failure == 0 || failure == 6 ? 1u : 0u));
        if (failure == 7 || failure == 8) {
            assert(bridgeAllocation.imageCreates == 0 && bridgeAllocation.memoryAllocations == 0);
        }
    }
    std::puts("PASS production optional bridge budget admission and isolated rollback");
}

void lazySpareAllocationContracts() {
    using Budget = libretrodroid::VulkanBridgeAllocationBudget;
    static unsigned commandAllocations, commandFailure;
    for (unsigned mode = 0; mode < 10; ++mode) {
        VulkanBackend backend;
        setup(backend);
        bridgeAllocation = {};
        commandAllocations = commandFailure = 0;
        backend.frameSlot.bridgeImage.width = backend.frameSlot.bridgeImage.height = 32;
        backend.frameSlot.bridgeImage.allocationBytes = 4096;
        const auto primary = backend.getFrameBuffer();
        const auto status = backend.getFrameStatus();
        auto& vk = backend.vk;
        configureBridgeAllocationMocks(backend);
        vk.createCommandPool = [](VkDevice, const VkCommandPoolCreateInfo* info,
                const VkAllocationCallbacks*, VkCommandPool* out) {
            assert(info->flags == VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
            ++commandAllocations;
            *out = object<VkCommandPool>(201);
            return commandFailure == 1 ? VK_ERROR_OUT_OF_HOST_MEMORY : VK_SUCCESS;
        };
        vk.allocateCommandBuffers = [](VkDevice, const VkCommandBufferAllocateInfo* info,
                VkCommandBuffer* out) {
            assert(info->commandPool == object<VkCommandPool>(201) && info->commandBufferCount == 1);
            ++commandAllocations;
            *out = object<VkCommandBuffer>(202);
            return commandFailure == 2 ? VK_ERROR_OUT_OF_HOST_MEMORY : VK_SUCCESS;
        };
        vk.createFence = [](VkDevice, const VkFenceCreateInfo* info, const VkAllocationCallbacks*, VkFence* out) {
            assert(info->flags == 0);
            ++commandAllocations;
            *out = object<VkFence>(203);
            return commandFailure == 3 ? VK_ERROR_OUT_OF_HOST_MEMORY : VK_SUCCESS;
        };
        if (mode == 1) commandFailure = 1;
        if (mode == 2) commandFailure = 2;
        if (mode == 3) commandFailure = 3;
        if (mode == 4) bridgeAllocation.failure = 5;
        if (mode == 5) bridgeAllocation.allocationBytes = 4097;
        if (mode == 6) driver.submit = VK_ERROR_DEVICE_LOST;
        if (mode == 7) driver.waits = {VK_ERROR_OUT_OF_HOST_MEMORY};
        if (mode == 9) bridgeAllocation.failure = 9;
        const auto retained = Budget::maximum - 8192;
        assert(backend.ensureSpareFrameBuffer(mode == 8 ? std::numeric_limits<uint64_t>::max() : retained) == (mode == 0));
        assert(backend.getFrameBuffer() == primary && backend.getFrameBufferAllocationBytes() == 4096 &&
               backend.getFrameStatus() == status && backend.frameSlot.pool == object<VkCommandPool>(7));
        auto& spare = backend.spareFrameSlot;
        if (mode == 0) {
            assert(backend.spareFramePrepared && !spare.inFlight && backend.getSpareFrameBuffer() != primary &&
                   backend.getSpareFrameBufferAllocationBytes() == 4096);
            assert(commandAllocations == 3 && bridgeAllocation.ahbAllocations == 1 &&
                   driver.submits == 1 && driver.waitCalls == 1 && driver.resets == 1);
            assert(backend.ensureSpareFrameBuffer(retained));
            assert(!backend.ensureSpareFrameBuffer(retained + 1));
            assert(commandAllocations == 3 && bridgeAllocation.ahbAllocations == 1 && driver.submits == 1);
            backend.frameSlot.bridgeImage.width = 64;
            assert(!backend.ensureSpareFrameBuffer(retained));
            backend.frameSlot.bridgeImage.width = 32;
            assert(backend.releaseSpareFrameBuffer() && backend.releaseSpareFrameBuffer());
            assert(!backend.spareFramePrepared && spare.bridgeImage.empty() && !spare.pool);
            assert(driver.imageFrees == 1 && driver.fenceFrees == 1 && driver.commandPoolFrees == 1);
            // A resize/format/context-generation change retires the prepared
            // spare before replacing the primary, without allocating another.
            assert(backend.ensureSpareFrameBuffer(retained));
            assert(backend.destroyFrameBuffer());
            assert(!backend.spareFramePrepared && spare.bridgeImage.empty() && !spare.pool &&
                   backend.frameSlot.bridgeImage.empty());
            assert(driver.imageFrees == 3 && driver.bufferFrees == 3 && driver.fenceFrees == 2);
        } else if (mode == 6 || mode == 7 || mode == 9) {
            assert(backend.hasFatalError() && !backend.spareFramePrepared && spare.pool);
            assert(!backend.releaseSpareFrameBuffer());
            assert(driver.commandPoolFrees == 0 && driver.fenceFrees == 0);
            if (mode == 7) assert(spare.inFlight && driver.pending);
            if (mode == 9) assert(backend.getFatalError() == VK_ERROR_DEVICE_LOST && spare.bridgeImage.empty());
            driver.idles = {VK_ERROR_DEVICE_LOST};
            backend.shutdown();
            assert(!backend.device && !backend.spareFramePrepared && spare.bridgeImage.empty() && !spare.pool);
        } else {
            assert(!backend.hasFatalError() && !backend.spareFramePrepared && !spare.pool &&
                   !spare.command && !spare.fence && spare.bridgeImage.empty());
            assert(driver.submits == 0 && driver.waitCalls == 0);
            if (mode == 8) assert(commandAllocations == 0 && bridgeAllocation.ahbAllocations == 0);
            if (mode == 4 || mode == 5) assert(driver.commandPoolFrees == 1 && driver.fenceFrees == 1);
        }
    }
    std::puts("PASS lazy spare allocation, bounded reuse, rollback, resize retirement and fatal retention");
}

void frameSlotAllocationContracts() {
    using Slot = VulkanBackend::FrameSlot;
    static_assert(!std::is_copy_constructible_v<Slot> && !std::is_copy_assignable_v<Slot>);
    static unsigned failure, allocations;
    static std::vector<VkCommandPool> pools;
    static std::vector<VkFence> fences;
    VulkanBackend backend;
    backend.device = object<VkDevice>(1);
    backend.queueFamily = 7;
    auto& vk = backend.vk;
    driver = {};
    vk.createCommandPool = [](VkDevice device, const VkCommandPoolCreateInfo* info,
                              const VkAllocationCallbacks*, VkCommandPool* out) {
        assert(device == object<VkDevice>(1) &&
               info->sType == VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO &&
               info->flags == VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT &&
               info->queueFamilyIndex == 7);
        ++allocations;
        *out = object<VkCommandPool>(failure == 1 ? 999 : 100 + allocations);
        if (failure == 1) return VK_ERROR_OUT_OF_HOST_MEMORY;
        pools.push_back(*out);
        return VK_SUCCESS;
    };
    vk.allocateCommandBuffers = [](VkDevice device, const VkCommandBufferAllocateInfo* info,
                                   VkCommandBuffer* out) {
        assert(device == object<VkDevice>(1) && !pools.empty() &&
               info->sType == VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO &&
               info->commandPool == pools.back() &&
               info->level == VK_COMMAND_BUFFER_LEVEL_PRIMARY && info->commandBufferCount == 1);
        ++allocations;
        *out = object<VkCommandBuffer>(failure == 2 ? 999 : 200 + allocations);
        return failure == 2 ? VK_ERROR_OUT_OF_HOST_MEMORY : VK_SUCCESS;
    };
    vk.createFence = [](VkDevice device, const VkFenceCreateInfo* info,
                         const VkAllocationCallbacks*, VkFence* out) {
        assert(device == object<VkDevice>(1) && info->sType == VK_STRUCTURE_TYPE_FENCE_CREATE_INFO &&
               info->flags == 0);
        ++allocations;
        *out = object<VkFence>(failure == 3 ? 999 : 300 + allocations);
        if (failure == 3) return VK_ERROR_OUT_OF_HOST_MEMORY;
        fences.push_back(*out);
        return VK_SUCCESS;
    };
    vk.destroyCommandPool = [](VkDevice device, VkCommandPool pool, const VkAllocationCallbacks*) {
        assert(device == object<VkDevice>(1) && !pools.empty() && pool == pools.back());
        pools.pop_back();
        ++driver.commandPoolFrees;
    };
    vk.destroyFence = [](VkDevice device, VkFence fence, const VkAllocationCallbacks*) {
        assert(device == object<VkDevice>(1) && !fences.empty() && fence == fences.back());
        fences.pop_back();
        ++driver.fenceFrees;
    };
    for (failure = 1; failure <= 3; ++failure) {
        allocations = 0;
        driver.commandPoolFrees = driver.fenceFrees = 0;
        assert(!backend.createFrameResources());
        assert(allocations == failure && driver.commandPoolFrees == (failure == 1 ? 0u : 1u) &&
               !driver.fenceFrees);
        assert(!backend.frameSlot.pool && !backend.frameSlot.command &&
               !backend.frameSlot.fence && !backend.frameSlot.inFlight);
        assert(pools.empty() && fences.empty() && backend.frameSlot.retire(vk, backend.device));
    }
    failure = allocations = 0;
    driver.commandPoolFrees = driver.fenceFrees = 0;
    const auto destroyFence = vk.destroyFence;
    vk.destroyFence = nullptr;
    assert(!backend.createFrameResources() && !allocations);
    vk.destroyFence = destroyFence;
    assert(backend.createFrameResources());
    Slot second;
    assert(second.create(vk, backend.device, backend.queueFamily));
    assert(backend.frameSlot.pool != second.pool && backend.frameSlot.command != second.command &&
           backend.frameSlot.fence != second.fence && allocations == 6);
    libretrodroid::VulkanColorCopy::Source firstSource {}, secondSource {};
    firstSource.width = 320; firstSource.height = 240;
    secondSource.width = 640; secondSource.height = 480;
    assert(backend.frameSlot.colorCopy.prepare(firstSource, VK_FORMAT_R8G8B8A8_UNORM, 320, 240));
    assert(second.colorCopy.prepare(secondSource, VK_FORMAT_R8G8B8A8_UNORM, 640, 480));
    second.colorCopyRejected = true;
    assert(backend.frameSlot.colorCopy.preparedImage(VK_NULL_HANDLE).width == 320);
    assert(second.colorCopy.preparedImage(VK_NULL_HANDLE).width == 640);
    assert(!backend.createFrameResources() && allocations == 6);
    second.inFlight = true;
    assert(!second.retire(vk, backend.device));
    second.inFlight = false;
    vk.destroyFence = nullptr;
    assert(!second.retire(vk, backend.device));
    vk.destroyFence = destroyFence;
    assert(!second.retire(vk, VK_NULL_HANDLE));
    assert(!driver.commandPoolFrees && !driver.fenceFrees && !driver.cacheReleases);
    assert(second.colorCopyRejected && second.colorCopy.preparedImage(VK_NULL_HANDLE).width == 640);
    assert(second.retire(vk, backend.device) && second.retire(vk, backend.device));
    assert(driver.commandPoolFrees == 1 && driver.fenceFrees == 1 && driver.cacheReleases == 1);
    assert(!second.colorCopyRejected && backend.frameSlot.colorCopy.preparedImage(VK_NULL_HANDLE).width == 320);
    assert(backend.frameSlot.pool && backend.frameSlot.command && backend.frameSlot.fence);
    assert(backend.frameSlot.retire(vk, backend.device));
    assert(driver.commandPoolFrees == 2 && driver.fenceFrees == 2 && driver.cacheReleases == 2 &&
           pools.empty() && fences.empty());
    std::puts("PASS frame-slot transactional creation, independent handles and safe retirement");
}

void slotRetirementPreflightContracts() {
    VulkanBackend backend;
    setup(backend);
    assert(backend.presentFrame(256, 224, 4.0F / 3.0F, true));
    assert(backend.frameSlot.colorCopy.preparedImage(VK_NULL_HANDLE).width == 256);
    backend.frameSlot.colorCopyRejected = true;
    window(backend);
    backend.nativeSdrSwapchain = object<VkSwapchainKHR>(19);
    backend.frameSlot.bridgeSync.readSemaphore = object<VkSemaphore>(20);
    backend.frameSlot.bridgeSync.writeSemaphore = object<VkSemaphore>(21);
    backend.frameSlot.bridgeSync.readPending = true;
    static unsigned semaphoreFrees;
    semaphoreFrees = 0;
    backend.vk.destroySemaphore = [](VkDevice, VkSemaphore semaphore, const VkAllocationCallbacks*) {
        assert(semaphore == object<VkSemaphore>(20) || semaphore == object<VkSemaphore>(21));
        ++semaphoreFrees;
    };
    const auto destroyFence = backend.vk.destroyFence;
    backend.vk.destroyFence = nullptr;
    backend.shutdown();
    assert(backend.getFatalError() == VK_ERROR_INITIALIZATION_FAILED && !backend.shutdownReady);
    assert(backend.device && backend.nativeSdrSwapchain && backend.frameSlot.bridgeImage.buffer && backend.frameSlot.pool);
    assert(backend.frameSlot.bridgeSync.readSemaphore && backend.frameSlot.bridgeSync.writeSemaphore && backend.frameSlot.colorCopyRejected);
    assert(driver.cacheReleases == 0 && driver.slangReleases == 0 && driver.swapchainFrees == 0 &&
           driver.imageFrees == 0 && driver.bufferFrees == 0 && driver.commandPoolFrees == 0 &&
           driver.fenceFrees == 0 && driver.deviceFrees == 0 && semaphoreFrees == 0);
    backend.vk.destroyFence = destroyFence;
    const auto destroySemaphore = backend.vk.destroySemaphore;
    backend.vk.destroySemaphore = nullptr;
    backend.shutdown();
    assert(backend.device && !backend.shutdownReady && backend.frameSlot.bridgeSync.readPending);
    assert(driver.imageFrees == 0 && driver.swapchainFrees == 0 && semaphoreFrees == 0);
    backend.vk.destroySemaphore = destroySemaphore;
    const auto destroyImage = backend.vk.destroyImage;
    backend.vk.destroyImage = nullptr;
    backend.shutdown();
    assert(backend.device && !backend.shutdownReady && backend.frameSlot.bridgeImage.allocationBytes == 256 * 240 * 4);
    assert(driver.imageFrees == 0 && driver.swapchainFrees == 0 && semaphoreFrees == 0);
    backend.vk.destroyImage = destroyImage;
    backend.shutdown();
    assert(!backend.device && !backend.hasFatalError() && !backend.frameSlot.colorCopyRejected);
    assert(backend.frameSlot.bridgeSync.empty() && backend.frameSlot.bridgeImage.empty());
    assert(driver.cacheReleases == 1 && driver.swapchainFrees == 1 && driver.imageFrees == 1 &&
           driver.bufferFrees == 1 && driver.commandPoolFrees == 1 && driver.fenceFrees == 1 &&
           driver.deviceFrees == 1 && semaphoreFrees == 2);
    std::puts("PASS slot retirement preflight retains all resources on failure, retries exactly once");
}

void timeoutsPreserveWork() {
    VulkanBackend backend;
    setup(backend); pendingFrame(backend);
    driver.waits = {VK_TIMEOUT, VK_TIMEOUT, VK_SUCCESS};
    assert(backend.waitForFrame());
    assert(driver.waitCalls == 3 && driver.warnings == 1 && driver.resets == 1);
    assert(!backend.frameSlot.inFlight && !backend.hasFatalError());
    assert(driver.commandResets == 0 && driver.imageFrees == 0);
    assert(backend.waitForFrame() && driver.waitCalls == 3);
    VulkanBackend stalled;
    setup(stalled); pendingFrame(stalled);
    driver.waits = {VK_TIMEOUT, VK_TIMEOUT, VK_TIMEOUT, VK_SUCCESS};
    assert(!stalled.waitForFrame());
    assert(driver.waitCalls == 3 && driver.resets == 0 && stalled.frameSlot.inFlight &&
           stalled.getFatalError() == VK_TIMEOUT && driver.pending);
    assert(!stalled.waitForFrame() && driver.waitCalls == 3 && !driver.imageFrees);
    driver.idles = {VK_ERROR_UNKNOWN};
    stalled.shutdown();
    assert(stalled.device && stalled.frameSlot.inFlight && !driver.imageFrees);
    driver.idles = {VK_SUCCESS};
    stalled.shutdown();
    assert(!stalled.device && driver.imageFrees == 1 && !stalled.frameSlot.inFlight);
    std::puts("PASS Vulkan bounded returned timeouts preserve pending resources; safe retirement on retry");
}

void errorsStopWorkAndResize() {
    for (VkResult failure : {VK_ERROR_DEVICE_LOST, VK_ERROR_OUT_OF_HOST_MEMORY,
                              VK_ERROR_OUT_OF_DEVICE_MEMORY, VK_ERROR_UNKNOWN}) {
        VulkanBackend backend;
        setup(backend); pendingFrame(backend); window(backend);
        backend.nativePresentation.setFullscreenActive(true);
        backend.nativePresentation.didPresentFrame();
        driver.waits = {failure};
        assert(!backend.waitForFrame());
        assert(backend.frameSlot.inFlight && backend.getFatalError() == failure && driver.resets == 0);
        assert(backend.getNativeSdrStatus() == 9);
        assert(backend.primaryDraw(false, true) != libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
        assert(!backend.waitForFrame() && driver.waitCalls == 1);
        assert(!backend.presentFrame(256,224,4.0F/3.0F,true));
        assert(!backend.clearFrameImage());
        assert(!backend.ensureFrameBuffer(512,480));
        assert(!backend.destroyFrameBuffer());
        backend.setNativeShaderPresetPath("changed");
        backend.setNativeOutputTransfer(1);
        backend.setNativeCoreSourceTransfer(1);
        assert(driver.cachePrepares == 0 && driver.allocations == 0 &&
               driver.commandResets == 0 && driver.submits == 0 &&
               driver.imageFrees == 0 && driver.cacheReleases == 0);
    }
    std::puts("PASS Vulkan wait failures latch once and stop present/clear/resize/filter changes");
}

void bridgeContextReplacementRetires() {
    {
        VulkanBackend backend;
        setup(backend); pendingFrame(backend); window(backend);
        backend.frameStatus.store(7u);
        backend.nativePresentation.setFullscreenActive(true);
        backend.nativePresentation.didPresentFrame();
        driver.waits = {VK_TIMEOUT, VK_SUCCESS};
        assert(backend.retireBridgeForContextReplacement());
        assert(driver.waitCalls == 2 && driver.resets == 1 && !driver.pending);
        assert(driver.imageFrees == 1 && driver.memoryFrees == 1 && driver.bufferFrees == 1);
        assert(!backend.frameSlot.bridgeImage.buffer && backend.frameSlot.bridgeImage.image == VK_NULL_HANDLE &&
               backend.frameSlot.bridgeImage.memory == VK_NULL_HANDLE && backend.getFrameStatus() == 0);
        assert(backend.getFrameBufferWidth() == 0 && backend.getFrameBufferHeight() == 0);
        assert(backend.primaryDraw(false, true) != libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
        // Even identical dimensions require a new allocation for the new EGL generation.
        assert(backend.ensureFrameBuffer(256, 240));
        assert(driver.allocations == 1 && driver.imageFrees == 1 && driver.bufferFrees == 1);
    }
    for (VkResult failure : {VK_ERROR_DEVICE_LOST, VK_ERROR_OUT_OF_DEVICE_MEMORY}) {
        VulkanBackend backend;
        setup(backend); pendingFrame(backend); window(backend);
        backend.nativePresentation.setFullscreenActive(true);
        backend.nativePresentation.didPresentFrame();
        driver.waits = {failure};
        assert(!backend.retireBridgeForContextReplacement());
        assert(backend.getFatalError() == failure && backend.frameSlot.inFlight);
        assert(driver.pending == (failure != VK_ERROR_DEVICE_LOST));
        assert(backend.frameSlot.bridgeImage.buffer && backend.frameSlot.bridgeImage.image != VK_NULL_HANDLE &&
               backend.frameSlot.bridgeImage.memory != VK_NULL_HANDLE);
        assert(driver.imageFrees == 0 && driver.memoryFrees == 0 && driver.bufferFrees == 0);
        assert(backend.primaryDraw(false, true) != libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
        assert(!backend.retireBridgeForContextReplacement() && driver.waitCalls == 1);
        assert(!backend.ensureFrameBuffer(256, 240) && driver.allocations == 0);
        assert(backend.prepareForShutdown());
        backend.shutdown();
        assert(driver.imageFrees == 1 && driver.bufferFrees == 1 && !driver.pending);
        assert(backend.frameSlot.pool == VK_NULL_HANDLE && backend.frameSlot.command == VK_NULL_HANDLE &&
               backend.frameSlot.fence == VK_NULL_HANDLE && !backend.frameSlot.inFlight);
    }
    std::puts("PASS Vulkan context generation retirement requires completion and forces a fresh same-size allocation");
}

void bridgeImportFailureLatches() {
    VulkanBackend backend;
    setup(backend); pendingFrame(backend); window(backend);
    backend.frameStatus.store(7u);
    backend.nativePresentation.setFullscreenActive(true);
    backend.nativePresentation.didPresentFrame();
    backend.rejectBridgeImport();
    assert(backend.getFatalError() == VK_ERROR_INITIALIZATION_FAILED);
    assert(backend.getFrameStatus() == 0 && backend.getNativeSdrStatus() == 9u);
    assert(backend.primaryDraw(false, true) != libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
    assert(backend.frameSlot.inFlight && driver.pending);
    assert(!backend.presentFrame(256, 224, 4.0F / 3.0F, true));
    assert(!backend.ensureFrameBuffer(512, 480));
    assert(driver.submits == 0 && driver.imageFrees == 0 && driver.bufferFrees == 0);
    backend.fatalFrameError = VK_ERROR_DEVICE_LOST;
    backend.rejectBridgeImport();
    assert(backend.getFatalError() == VK_ERROR_DEVICE_LOST);
    assert(backend.prepareForShutdown());
    backend.shutdown();
    assert(driver.imageFrees == 1 && driver.bufferFrees == 1 && !driver.pending);
    std::puts("PASS production bridge rejection latches first error and retires only after safe idle");
}

void resetAndSubmitFailures() {
    for (unsigned operation = 0; operation != 3; ++operation) {
        VulkanBackend backend;
        setup(backend); pendingFrame(backend);
        driver.waits = {VK_ERROR_OUT_OF_HOST_MEMORY};
        const bool result = operation == 0 ? backend.presentFrame(256,224,4.0F/3.0F,true) :
            operation == 1 ? backend.clearFrameImage() : backend.ensureFrameBuffer(512,480);
        assert(!result && backend.hasFatalError() && backend.frameSlot.inFlight);
        assert(driver.cachePrepares == 0 && driver.commandResets == 0 &&
               driver.allocations == 0 && driver.imageFrees == 0 && driver.submits == 0);
    }
    for (bool clear : {false,true}) {
        for (unsigned phase = 0; phase != 5; ++phase) {
            VulkanBackend backend;
            setup(backend); window(backend);
            backend.nativePresentation.setFullscreenActive(true);
            const VkResult failure = VK_ERROR_OUT_OF_HOST_MEMORY;
            if (phase == 0) driver.commandReset = failure;
            if (phase == 1) driver.begin = failure;
            if (phase == 2) driver.end = failure;
            if (phase == 3) driver.submit = failure;
            if (phase == 4) driver.reset = failure;
            const bool result = clear ? backend.clearFrameImage() :
                backend.presentFrame(256,224,4.0F/3.0F,true);
            assert(!result && backend.getFatalError() == failure);
            // Fence reset failure can occur after WSI was queued; it must
            // still invalidate the frontend gate and retain unretired work.
            assert(driver.presents == (!clear && phase == 4 ? 1u : 0u));
            assert(backend.primaryDraw(false, true) != libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
            assert(driver.submits == (phase >= 3 ? 1u : 0u));
            assert(driver.resets == (phase == 4 ? 1u : 0u));
            assert(backend.frameSlot.inFlight == (phase == 4));
            const unsigned previous = driver.commandResets;
            assert(!backend.presentFrame(256,224,4.0F/3.0F,true));
            assert(!backend.clearFrameImage() && driver.commandResets == previous);
        }
    }
    std::puts("PASS Vulkan real clear/present command, submit and fence-reset failures abort safely");
}

void safeCallbackAndTeardown() {
    for (VkResult completed : {VK_SUCCESS,VK_ERROR_DEVICE_LOST}) {
        VulkanBackend backend;
        setup(backend); pendingFrame(backend);
        driver.waits = {VK_ERROR_OUT_OF_HOST_MEMORY};
        driver.idles = {VK_ERROR_OUT_OF_DEVICE_MEMORY, VK_ERROR_UNKNOWN, completed};
        VulkanBackend::callbackWaitSyncIndex(&backend);
        assert(driver.idleCalls == 3 && driver.resets == 0 && !driver.pending);
        assert(!backend.frameSlot.inFlight && backend.getFatalError() == VK_ERROR_OUT_OF_HOST_MEMORY);
        assert(!backend.waitForFrame()); // safe retirement never clears the fatal latch
    }
    {
        VulkanBackend backend;
        setup(backend); pendingFrame(backend); window(backend);
        backend.nativeSdrSwapchain = object<VkSwapchainKHR>(19);
        driver.waits = {VK_ERROR_UNKNOWN};
        assert(!backend.waitForFrame());
        driver.idles = {VK_ERROR_OUT_OF_HOST_MEMORY, VK_ERROR_OUT_OF_HOST_MEMORY,
                        VK_ERROR_UNKNOWN, VK_ERROR_UNKNOWN};
        assert(!backend.prepareForShutdown());
        assert(!backend.destroyNativeSdrSwapchain());
        backend.destroyCoreDevice();
        backend.shutdown();
        assert(driver.idleCalls == 4 && backend.device != VK_NULL_HANDLE &&
               backend.frameSlot.bridgeImage.image != VK_NULL_HANDLE && backend.frameSlot.bridgeImage.buffer != nullptr);
        assert(driver.imageFrees == 0 && driver.bufferFrees == 0 &&
               driver.cacheReleases == 0 && driver.slangReleases == 0 &&
               driver.deviceFrees == 0 && driver.swapchainFrees == 0);
        driver.idles = {VK_SUCCESS};
        assert(backend.prepareForShutdown());
        backend.shutdown();
        assert(backend.device == VK_NULL_HANDLE && !backend.hasFatalError() && !backend.shutdownReady);
        assert(driver.deviceFrees == 1 && driver.imageFrees == 1 && driver.bufferFrees == 1 &&
               driver.cacheReleases == 1 && driver.swapchainFrees == 1 &&
               driver.fenceFrees == 1 && driver.commandPoolFrees == 1);
    }
    {
        VulkanBackend backend;
        setup(backend); pendingFrame(backend);
        driver.waits = {VK_ERROR_DEVICE_LOST};
        assert(!backend.waitForFrame());
        driver.idles = {VK_ERROR_DEVICE_LOST};
        assert(backend.prepareForShutdown());
        assert(backend.hasFatalError());
        backend.shutdown();
        assert(driver.deviceFrees == 1 && !backend.hasFatalError());
    }
    std::puts("PASS Vulkan void callback retains ownership until idle; teardown retains unsafe resources");
}

void nativeSurfacePolicyAndSuccess() {
    for (bool filtered : {false,true}) {
        for (VkCompositeAlphaFlagBitsKHR alpha : {VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR,
            VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR, VK_COMPOSITE_ALPHA_POST_MULTIPLIED_BIT_KHR,
            VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR}) {
            VulkanBackend backend;
            setup(backend); window(backend); driver.alpha = alpha;
            if (filtered) backend.nativeSlang.setPresetPath("preset");
            const bool allowed = alpha == VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
            assert(backend.ensureNativeSdrSwapchain() == allowed);
            assert(driver.swapchainCreates == (allowed ? 1u : 0u));
            if (allowed) {
                assert(driver.requestedImages == 2);
                assert(driver.chosenAlpha == VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR);
                assert(driver.chosenTransform == VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR);
            }
        }
    }
    {
        VulkanBackend backend;
        setup(backend); window(backend);
        driver.transforms = VK_SURFACE_TRANSFORM_ROTATE_90_BIT_KHR;
        assert(!backend.ensureNativeSdrSwapchain() && driver.swapchainCreates == 0);
    }
    {
        VulkanBackend backend;
        setup(backend); window(backend);
        backend.nativePresentation.setFullscreenActive(true);
        driver.waits = {VK_TIMEOUT, VK_SUCCESS};
        assert(backend.presentFrame(256,224,4.0F/3.0F,true));
        assert(driver.submits == 1 && driver.waitCalls == 2 && driver.resets == 1 && driver.presents == 1);
        assert(backend.primaryDraw(false,true) == libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
    }
    {
        VulkanBackend backend;
        setup(backend); window(backend);
        driver.present = VK_ERROR_DEVICE_LOST;
        assert(!backend.presentFrame(256,224,4.0F/3.0F,true));
        assert(backend.getFatalError() == VK_ERROR_DEVICE_LOST);
    }
    std::puts("PASS raw/filtered WSI requires opaque identity surfaces; confirmation requires completed work");
}

void adaptiveWsiDepthContracts() {
    using libretrodroid::AdaptiveNativeWsiDepth;
    for (unsigned mode = 0; mode < 4; ++mode) {
        AdaptiveNativeWsiDepth policy;
        const uint32_t maximum = mode == 1 ? 2 : 3;
        const uint32_t actual = mode == 2 ? 3 : 2;
        const bool eligible = mode != 3;
        assert(policy.requestedCount(2, maximum, eligible) == 2);
        policy.created(2, maximum, 2, actual, eligible);
        policy.observe(true, false, eligible);
        policy.observe(false, true, eligible);
        policy.observe(false, true, eligible);
        for (int i = 0; i < 5; ++i) policy.observe(true, false, eligible);
        assert(!policy.shouldGrow());
        policy.observe(true, false, eligible);
        assert(policy.shouldGrow() == (mode == 0));
        if (policy.shouldGrow()) policy.commitGrowth();
        assert(policy.requestedCount(2, maximum, eligible) == (mode == 0 ? 3u : 2u));
        for (int i = 0; i < 20; ++i) policy.observe(true, false, eligible);
        assert(!policy.shouldGrow());
        policy.reset();
        assert(policy.requestedCount(2, maximum, eligible) == 2);
    }
    assert(!AdaptiveNativeWsiDepth::allowsExtra(UINT32_MAX, 0));
    assert(AdaptiveNativeWsiDepth::allowsExtra(2, 0));
#if defined(VK_EXT_swapchain_maintenance1)
    // Extracted production backend: a raw, fullscreen, explicitly fenced WSI
    // generation grows once through the real retirement and allocation methods.
    for (unsigned mode = 0; mode < 5; ++mode) {
        VulkanBackend b;
        setup(b); window(b);
        b.nativePresentFencesEnabled = mode != 3;
        b.nativePresentation.setFullscreenActive(true);
        if (mode == 1) driver.maxImages = 2;
        if (mode == 2) driver.driverExtraImages = 1;
        b.vk.createFence = [](VkDevice, const VkFenceCreateInfo*, const VkAllocationCallbacks*, VkFence* out) {
            *out = object<VkFence>(2000 + ++driver.adaptiveFencesCreated);
            return VK_SUCCESS;
        };
        assert(b.ensureNativeSdrSwapchain() && driver.requestedImages == 2);
        assert(b.presentFrame(256,224,4.0F/3.0F,true));
        driver.acquires = {VK_NOT_READY, VK_SUCCESS, VK_SUCCESS};
        for (int i = 0; i < 3; ++i) assert(b.presentFrame(256,224,4.0F/3.0F,true));
        assert(driver.swapchainCreates == 1);
        driver.acquires = {VK_NOT_READY,VK_TIMEOUT,VK_NOT_READY,VK_TIMEOUT,VK_NOT_READY,VK_TIMEOUT};
        for (int i = 0; i < 6; ++i) assert(b.presentFrame(256,224,4.0F/3.0F,true));
        assert(driver.swapchainCreates == 1);
        if (mode == 4) {
            assert(b.nativeWsiDepth.shouldGrow());
            driver.idles = {VK_ERROR_OUT_OF_HOST_MEMORY};
            assert(!b.ensureNativeSdrSwapchain() && b.hasFatalError());
            assert(driver.swapchainCreates == 1 && driver.swapchainFrees == 0 && b.nativeSdrSwapchain);
            continue;
        }
        assert(b.presentFrame(256,224,4.0F/3.0F,true));
        assert(driver.swapchainCreates == (mode == 0 ? 2u : 1u));
        assert(driver.requestedImages == (mode == 0 ? 3u : 2u));
        for (int i = 0; i < 12; ++i) {
            driver.acquires = {VK_NOT_READY};
            assert(b.presentFrame(256,224,4.0F/3.0F,true));
        }
        assert(driver.swapchainCreates == (mode == 0 ? 2u : 1u));
        b.shutdown();
    }
#endif
    std::puts("PASS bounded adaptive FIFO depth, capability/driver limits and failed retirement");
}

void earlyNativePresentContracts() {
    for (bool filtered : {false, true}) {
        for (VkResult outcome : {VK_SUCCESS, VK_SUBOPTIMAL_KHR, VK_ERROR_OUT_OF_DATE_KHR, VK_ERROR_DEVICE_LOST}) {
            for (bool waitFails : {false, true}) {
                VulkanBackend backend;
                setup(backend); window(backend);
                if (filtered) backend.nativeSlang.setPresetPath("preset");
                backend.nativePresentation.setFullscreenActive(true);
                driver.present = outcome;
                driver.waits = {waitFails ? VK_ERROR_OUT_OF_HOST_MEMORY : VK_SUCCESS};
                const bool result = backend.presentFrame(256,224,4.0F/3.0F,true);
                const bool fatal = outcome == VK_ERROR_DEVICE_LOST || waitFails;
                assert(driver.submits == 1 && driver.presents == 1);
                assert(driver.waitCalls == (outcome == VK_ERROR_DEVICE_LOST ? 0u : 1u));
                assert(result == !fatal && backend.hasFatalError() == fatal);
                const bool confirmed = !fatal && (outcome == VK_SUCCESS || outcome == VK_SUBOPTIMAL_KHR);
                assert((backend.primaryDraw(false,true) == libretrodroid::NativePresentationGate::PrimaryDraw::Skip) == confirmed);
                if (fatal) {
                    assert(backend.frameSlot.inFlight && driver.swapchainFrees == 0 && driver.cacheReleases == 0);
                    assert(!backend.presentFrame(256,224,4.0F/3.0F,true) && driver.submits == 1);
                } else {
                    assert(!backend.frameSlot.inFlight);
                    if (outcome == VK_ERROR_OUT_OF_DATE_KHR) assert(driver.swapchainFrees == 1);
                }
                backend.shutdown();
            }
        }
    }
    {
        VulkanBackend backend;
        setup(backend); window(backend);
        backend.nativeSlang.setPresetPath("preset");
        backend.nativePresentation.setFullscreenActive(true);
        driver.slangRecordAccepted = false;
        assert(backend.presentFrame(256,224,4.0F/3.0F,true));
        assert(driver.submits == 1 && driver.presents == 0 && driver.waitCalls == 1);
        assert(driver.swapchainFrees == 1 && !backend.frameSlot.inFlight);
        assert(backend.primaryDraw(false,true) != libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
        backend.shutdown();
    }
    std::puts("PASS WSI queues before host fence, confirms after completion, and safely handles failures");
}

void nativePresentFenceContracts() {
#if defined(VK_EXT_swapchain_maintenance1)
    static unsigned creates, waits, resets, frees;
    static VkResult presentWaitResult;
    static bool pendingPresent;
    static unsigned failCreate;
    for (unsigned mode = 0; mode < 6; ++mode) {
        VulkanBackend backend;
        setup(backend);
        window(backend);
        backend.nativePresentation.setFullscreenActive(true);
        backend.nativePresentFencesEnabled = true;
        creates = waits = resets = frees = 0;
        failCreate = mode == 5 ? 2 : 0;
        pendingPresent = false;
        presentWaitResult = VK_SUCCESS;
        backend.vk.createFence = [](VkDevice, const VkFenceCreateInfo* info,
                const VkAllocationCallbacks*, VkFence* out) {
            assert(info && info->flags == 0);
            ++creates;
            *out = object<VkFence>(creates == failCreate ? 9999 : 600 + creates);
            return creates == failCreate ? VK_ERROR_OUT_OF_HOST_MEMORY : VK_SUCCESS;
        };
        backend.vk.waitForFences = [](VkDevice, uint32_t count, const VkFence* fence, VkBool32, uint64_t) {
            assert(count == 1);
            if (*fence == object<VkFence>(6)) {
                ++driver.waitCalls;
                const auto result = driver.next(driver.waits);
                if (result == VK_SUCCESS || result == VK_ERROR_DEVICE_LOST) driver.pending = false;
                return result;
            }
            assert(*fence == object<VkFence>(601) && pendingPresent);
            ++waits;
            if (presentWaitResult == VK_SUCCESS || presentWaitResult == VK_ERROR_DEVICE_LOST)
                pendingPresent = false;
            return presentWaitResult;
        };
        backend.vk.resetFences = [](VkDevice, uint32_t count, const VkFence* fence) {
            assert(count == 1 && !driver.pending);
            if (*fence == object<VkFence>(6)) {
                ++driver.resets;
                return driver.reset;
            }
            assert(*fence == object<VkFence>(601) && !pendingPresent);
            ++resets;
            return VK_SUCCESS;
        };
        backend.vk.destroyFence = [](VkDevice, VkFence fence, const VkAllocationCallbacks*) {
            assert(!driver.pending);
            if (fence == object<VkFence>(6)) { ++driver.fenceFrees; return; }
            assert(!pendingPresent && (fence == object<VkFence>(601) || fence == object<VkFence>(602)));
            ++frees;
        };
        backend.vk.queuePresent = [](VkQueue, const VkPresentInfoKHR* present) {
            assert(driver.pending && !pendingPresent && present->pNext);
            const auto* fence = static_cast<const VkSwapchainPresentFenceInfoEXT*>(present->pNext);
            assert(fence->sType == VK_STRUCTURE_TYPE_SWAPCHAIN_PRESENT_FENCE_INFO_EXT &&
                   fence->swapchainCount == 1 && *fence->pFences == object<VkFence>(601));
            ++driver.presents;
            pendingPresent = driver.present == VK_SUCCESS || driver.present == VK_SUBOPTIMAL_KHR ||
                driver.present == VK_ERROR_OUT_OF_DATE_KHR || driver.present == VK_ERROR_SURFACE_LOST_KHR;
            return driver.present;
        };
        if (mode == 5) {
            assert(!backend.ensureNativeSdrSwapchain() && !backend.hasFatalError());
            assert(creates == 2 && frees == 1 && backend.nativePresentFences.empty());
            continue;
        }
        assert(backend.ensureNativeSdrSwapchain() && creates == 2);
        if (mode == 2) driver.present = VK_ERROR_OUT_OF_DATE_KHR;
        if (mode == 3) driver.present = VK_ERROR_OUT_OF_HOST_MEMORY;
        if (mode == 4) driver.present = VK_ERROR_DEVICE_LOST;
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true) == (mode != 4));
        assert(driver.presents == 1);
        if (mode <= 1) {
            assert(pendingPresent && waits == 0 && driver.waitCalls == 1);
            assert(backend.nativePresentFences.get(0)->phase ==
                   libretrodroid::VulkanPresentFences<VkFence>::Phase::Pending);
            if (mode == 0) {
                assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
                assert(waits == 1 && resets == 1 && pendingPresent && driver.waitCalls == 2);
            } else {
                presentWaitResult = VK_TIMEOUT;
                backend.shutdown();
                assert(backend.device && !backend.shutdownReady && pendingPresent && waits == 1);
                assert(frees == 0 && driver.wsiSemaphoreFrees == 0 &&
                       driver.swapchainFrees == 0 && driver.deviceFrees == 0);
                presentWaitResult = VK_SUCCESS;
            }
        }
        if (mode == 2 || mode == 3) {
            assert(backend.nativePresentFences.empty() && frees == 2 && driver.swapchainFrees == 1);
            assert(waits == (mode == 2 ? 1u : 0u));
        }
        backend.shutdown();
        assert(!backend.device && backend.nativePresentFences.empty() && frees == 2 && !pendingPresent);
        assert(waits == (mode == 0 || mode == 1 ? 2u : mode == 2 ? 1u : 0u));
    }
    std::puts("PASS native optional present fences: pNext, independent retirement, timeout retry and errors");
#endif
}

void nativeSlangHistoryContracts() {
    // A submitted shader frame is tied to the correct fence. A raw slot's
    // completion must not advance the single temporal chain's ownership.
    {
        VulkanBackend backend;
        setup(backend);
        auto& spare = backend.spareFrameSlot;
        spare.fence = object<VkFence>(700);
        assert(backend.nativeSlangUse.begin(1) && backend.nativeSlangUse.markSubmitted(1));
        spare.inFlight = true;
        static VkFence expectedFence;
        expectedFence = spare.fence;
        backend.vk.waitForFences = [](VkDevice, uint32_t count, const VkFence* fence, VkBool32, uint64_t) {
            assert(count == 1 && *fence == expectedFence);
            ++driver.waitCalls;
            return VK_SUCCESS;
        };
        backend.vk.resetFences = [](VkDevice, uint32_t count, const VkFence* fence) {
            assert(count == 1 && *fence == expectedFence);
            ++driver.resets;
            return VK_SUCCESS;
        };
        assert(backend.waitForFrame() && !backend.nativeSlangUse.idle() && driver.waitCalls == 0);
        assert(backend.waitForNativeSlangFrame());
        assert(backend.nativeSlangUse.idle() && !spare.inFlight && driver.waitCalls == 1 && driver.resets == 1);
        assert(backend.waitForNativeSlangFrame() && driver.waitCalls == 1);
        // Mock ownership was attached only for this isolated wait test.
        spare.fence = VK_NULL_HANDLE;
    }
    // A partially recorded but unsubmitted shader cannot be mistaken for a
    // completed frame, even if another slot's fence has already retired.
    for (bool deviceLost : {false, true}) {
        VulkanBackend backend;
        setup(backend);
        assert(backend.nativeSlangUse.begin(0));
        assert(!backend.waitForNativeSlangFrame() && backend.hasFatalError());
        assert(!backend.canRetireFrameSlots() && driver.waitCalls == 0);
        driver.idles = {VK_ERROR_OUT_OF_HOST_MEMORY, deviceLost ? VK_ERROR_DEVICE_LOST : VK_SUCCESS};
        assert(!backend.waitForDeviceIdle() && !backend.nativeSlangUse.idle());
        assert(backend.waitForDeviceIdle() && backend.nativeSlangUse.idle());
        assert(backend.hasFatalError());
    }
    // Drive actual present/record/submit failure paths with a live mock chain.
    for (unsigned mode = 0; mode < 4; ++mode) {
        VulkanBackend backend;
        setup(backend);
        window(backend);
        backend.nativeSlang.setPresetPath("preset");
        backend.nativePresentation.setFullscreenActive(true);
        if (mode == 1) driver.end = VK_ERROR_OUT_OF_HOST_MEMORY;
        if (mode == 2) driver.submit = VK_ERROR_OUT_OF_HOST_MEMORY;
        if (mode == 3) driver.waits = {VK_ERROR_OUT_OF_HOST_MEMORY};
        assert(backend.presentFrame(256, 224, 4.0F / 3.0F, true) == (mode == 0));
        assert(backend.nativeSlangUse.idle() == (mode == 0));
        if (mode != 0) {
            assert(backend.nativeSlangUse.owner() == 0);
            assert(backend.nativeSlangUse.submitted() == (mode == 3));
            assert(backend.hasFatalError());
            assert(!backend.presentFrame(256, 224, 4.0F / 3.0F, true));
            driver.submit = VK_SUCCESS; // permit abandoned WSI acquire recovery
            driver.idles = {VK_ERROR_OUT_OF_HOST_MEMORY};
            backend.shutdown();
            assert(backend.device && !backend.nativeSlangUse.idle() && driver.slangReleases == 0);
        }
        backend.shutdown();
        assert(!backend.device && backend.nativeSlangUse.idle() && driver.slangReleases == 1);
    }
    std::puts("PASS Slang history owner fence, failed recording, idle proof and teardown");
}

void abandonedWsiAcquireContracts() {
    static VkSemaphore expected;
    static unsigned drains;
    static VkResult drainResult;
    for (unsigned mode = 0; mode < 8; ++mode) {
        VulkanBackend backend;
        setup(backend);
        window(backend);
        backend.nativePresentation.setFullscreenActive(true);
        assert(backend.ensureNativeSdrSwapchain());
        expected = backend.nativeSdrAcquireSlots.get(0);
        auto& state = backend.nativeAcquireState;
        drains = 0;
        drainResult = VK_SUCCESS;
        const auto oom = VK_ERROR_OUT_OF_HOST_MEMORY;
        if (mode == 0 || mode == 5 || mode == 6) driver.commandReset = oom;
        if (mode == 1) driver.begin = oom;
        if (mode == 2) driver.end = oom;
        if (mode == 3) driver.submit = oom;
        if (mode == 4) backend.vk.acquireNextImage = [](VkDevice, VkSwapchainKHR, uint64_t,
                VkSemaphore, VkFence, uint32_t* index) { *index = 999; return VK_SUBOPTIMAL_KHR; };
        if (mode == 7) driver.submit = VK_ERROR_UNKNOWN;
        assert(!backend.presentFrame(256, 224, 4.0F/3.0F, true));
        assert(backend.hasFatalError() && !state.ready(0) && !driver.presents);
        assert(state.acquired(0) == (mode != 7));
        // Idle before a wait is queued is not proof of WSI acquire completion.
        assert(backend.waitForDeviceIdle() && !state.ready(0));
        backend.vk.queueSubmit = [](VkQueue, uint32_t count, const VkSubmitInfo* info, VkFence fence) {
            assert(count == 1 && fence == VK_NULL_HANDLE && !driver.pending);
            assert(info && info->waitSemaphoreCount == 1 && *info->pWaitSemaphores == expected &&
                   *info->pWaitDstStageMask == VK_PIPELINE_STAGE_ALL_COMMANDS_BIT &&
                   info->commandBufferCount == 0 && info->signalSemaphoreCount == 0);
            ++drains;
            if (drainResult == VK_SUCCESS) driver.pending = true;
            return drainResult;
        };
        if (mode == 5) {
            // A failed wait-only submission must preserve the unconsumed signal.
            drainResult = oom;
            backend.shutdown();
            assert(drains == 1 && state.acquired(0) && backend.device && !backend.shutdownReady);
            assert(driver.wsiSemaphoreFrees == 0 && driver.deviceFrees == 0);
            drainResult = VK_SUCCESS;
        }
        if (mode == 6) {
            // A successfully queued wait must not be submitted twice if idle fails.
            driver.idles = {oom};
            backend.shutdown();
            assert(drains == 1 && !state.acquired(0) && !state.ready(0) && driver.pending);
            assert(backend.device && !backend.shutdownReady && driver.wsiSemaphoreFrees == 0);
        }
        if (mode == 7) {
            // Ambiguous submit result: never guess whether another wait is safe.
            backend.shutdown();
            assert(!drains && backend.device && !state.ready(0) && driver.wsiSemaphoreFrees == 0);
            driver.idles = {VK_ERROR_DEVICE_LOST};
        }
        backend.shutdown();
        assert(drains == (mode == 5 ? 2u : mode == 7 ? 0u : 1u));
        assert(state.allIdle() && !backend.device && !backend.hasFatalError());
        assert(driver.wsiSemaphoreFrees == 3 && driver.swapchainFrees == 1 &&
               driver.deviceFrees == 1);
    }
    // Successful frames reuse their acquire semaphore after the original
    // frame fence, without another queue submission or host wait.
    {
        VulkanBackend backend;
        setup(backend); window(backend);
        for (unsigned i = 0; i < 3; ++i) {
            assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
            assert(backend.nativeAcquireState.allIdle());
            assert(driver.submits == i + 1 && driver.waitCalls == i + 1);
        }
        backend.shutdown();
        assert(driver.submits == 3 && driver.wsiSemaphoreFrees == 3);
    }
    std::puts("PASS abandoned WSI acquire drain, retry, uncertain submit retention and normal reuse");
}

void wsiAcquireSlotContracts() {
    {
        VulkanBackend backend;
        setup(backend);
        window(backend);
        assert(backend.ensureNativeSdrSwapchain());
        auto& slots = backend.nativeSdrAcquireSlots;
        const auto primary = slots.get(0);
        const auto complete = backend.nativeSdrComplete;
        assert(primary && !slots.get(1) && complete.size() == 2 && driver.wsiSemaphoreCreates == 3);
        assert(!backend.ensureNativeAcquireSemaphore(2));
        const auto create = backend.vk.createSemaphore;
        backend.vk.createSemaphore = [](VkDevice, const VkSemaphoreCreateInfo*,
                const VkAllocationCallbacks*, VkSemaphore* out) {
            *out = object<VkSemaphore>(9999);
            return VK_ERROR_OUT_OF_HOST_MEMORY;
        };
        assert(!backend.ensureNativeAcquireSemaphore(1) && !slots.get(1));
        assert(!backend.hasFatalError() && slots.get(0) == primary && backend.nativeSdrComplete == complete);
        backend.vk.createSemaphore = create;
        assert(backend.ensureNativeAcquireSemaphore(1));
        const auto spare = slots.get(1);
        assert(spare && spare != primary && backend.ensureNativeAcquireSemaphore(1));
        assert(driver.wsiSemaphoreCreates == 4 && backend.nativeSdrComplete == complete);
        assert(backend.presentFrame(256, 224, 4.0F / 3.0F, true));
        assert(std::find(driver.submittedWaits.begin(), driver.submittedWaits.end(), primary) !=
               driver.submittedWaits.end());
        assert(std::find(driver.submittedWaits.begin(), driver.submittedWaits.end(), spare) ==
               driver.submittedWaits.end());
        const auto destroy = backend.vk.destroySemaphore;
        backend.vk.destroySemaphore = nullptr;
        backend.shutdown();
        assert(backend.device && !backend.shutdownReady && backend.nativeSdrSwapchain);
        assert(slots.get(0) == primary && slots.get(1) == spare && backend.nativeSdrComplete == complete);
        assert(driver.wsiSemaphoreFrees == 0 && driver.slangReleases == 0 &&
               driver.swapchainFrees == 0 && driver.deviceFrees == 0);
        backend.vk.destroySemaphore = destroy;
        backend.shutdown();
        assert(!backend.device && !slots.get(0) && !slots.get(1) && backend.nativeSdrComplete.empty());
        assert(driver.wsiSemaphoreFrees == 4 && driver.swapchainFrees == 1 && driver.deviceFrees == 1);
    }
    for (unsigned failure = 1; failure <= 3; ++failure) {
        VulkanBackend backend;
        setup(backend);
        window(backend);
        static unsigned failAt;
        failAt = failure;
        backend.vk.createSemaphore = [](VkDevice, const VkSemaphoreCreateInfo*,
                const VkAllocationCallbacks*, VkSemaphore* out) {
            const auto call = ++driver.wsiSemaphoreCreates;
            *out = object<VkSemaphore>(call == failAt ? 9999 : 1000 + call);
            return call == failAt ? VK_ERROR_OUT_OF_HOST_MEMORY : VK_SUCCESS;
        };
        backend.vk.destroySemaphore = [](VkDevice, VkSemaphore semaphore, const VkAllocationCallbacks*) {
            assert(!driver.pending && semaphore != object<VkSemaphore>(9999));
            ++driver.wsiSemaphoreFrees;
        };
        assert(!backend.ensureNativeSdrSwapchain() && !backend.hasFatalError());
        assert(!backend.nativeSdrSwapchain && !backend.nativeSdrAcquireSlots.get(0) &&
               !backend.nativeSdrAcquireSlots.get(1) && backend.nativeSdrComplete.empty());
        assert(driver.wsiSemaphoreCreates == failure && driver.wsiSemaphoreFrees == failure - 1 &&
               driver.swapchainFrees == 1);
    }
    std::puts("PASS slot-indexed WSI acquisition, image-indexed completion and transactional teardown");
}

void scrgbSurfaceContracts() {
    for (unsigned mode=0; mode<5; ++mode) {
        VulkanBackend b;
        setup(b); window(b);
        b.frameSlot.bridgeImage.fp16 = mode != 2;
        b.setNativeOutputTransfer(3);
        b.setNativeCoreSourceTransfer(mode == 1 ? 1u : 3u);
        driver.surfaceFormat = {mode == 3 ? VK_FORMAT_A2B10G10R10_UNORM_PACK32 :
            VK_FORMAT_R16G16B16A16_SFLOAT, mode == 4 ? VK_COLOR_SPACE_HDR10_ST2084_EXT :
            VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT};
        const bool accepted = b.ensureNativeSdrSwapchain();
        assert(accepted == (mode == 0));
        assert(driver.swapchainCreates == (mode == 0 ? 1u : 0u));
        if (accepted) assert(b.nativeSdrFormat == VK_FORMAT_R16G16B16A16_SFLOAT);
    }
    std::puts("PASS scRGB requires matching source, FP16 bridge and exact linear surface pair");
}

void nativeFrameTransferEvidenceContracts() {
    // The UI's asynchronous PQ declaration must not authorize the next SDR
    // picture after a core changes pixel format, even if packing is unchanged.
    for (unsigned transfer : {1u, 2u, 3u}) {
        VulkanBackend b;
        setup(b); window(b);
        b.frameSlot.bridgeImage.fp16 = true;
        b.setNativeOutputTransfer(transfer);
        b.setNativeCoreSourceTransfer(transfer);
        driver.surfaceFormat = transfer == 3u
            ? VkSurfaceFormatKHR{VK_FORMAT_R16G16B16A16_SFLOAT, VK_COLOR_SPACE_EXTENDED_SRGB_LINEAR_EXT}
            : VkSurfaceFormatKHR{VK_FORMAT_A2B10G10R10_UNORM_PACK32,
                transfer == 1u ? VK_COLOR_SPACE_HDR10_ST2084_EXT : VK_COLOR_SPACE_HDR10_HLG_EXT};
        assert(b.ensureNativeSdrSwapchain());
        const auto swapchain = b.nativeSdrSwapchain;
        b.setFrameTransferEvidence(transfer);
        assert(b.nativeCoreSourceTransfer == transfer && b.nativeSdrSwapchain == swapchain);
        b.setFrameTransferEvidence(0);
        assert(b.nativeCoreSourceTransfer == 0 && !b.nativeSdrSwapchain);
        assert(!b.ensureNativeSdrSwapchain() && driver.swapchainFrees == 1);
    }
    VulkanBackend b;
    setup(b);
    b.setFrameTransferEvidence(1);
    assert(b.nativeCoreSourceTransfer == 0); // PQ needs independent core provenance
    b.setFrameTransferEvidence(3);
    assert(b.nativeCoreSourceTransfer == 3); // explicit native scRGB negotiation
    b.setFrameTransferEvidence(1);
    assert(b.nativeCoreSourceTransfer == 0);
    std::puts("PASS current frame revokes stale HDR WSI evidence");
}

void filteredPresetSwitchRetainsSwapchain() {
    VulkanBackend backend;
    setup(backend); window(backend);
    backend.setNativeShaderPresetPath("shader-a");
    assert(backend.ensureNativeSdrSwapchain());
    assert(driver.swapchainCreates == 1 && driver.swapchainFrees == 0);
    backend.nativePresentation.setFullscreenActive(true);
    assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
    assert(driver.colorClears == 0 && driver.presents == 1);
    assert(backend.primaryDraw(false, true) ==
           libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
    const unsigned oldReleases = driver.slangReleases;
    backend.setNativeShaderPresetPath("shader-b");
    assert(driver.idleCalls >= 1 && driver.slangReleases > oldReleases);
    assert(driver.swapchainCreates == 1 && driver.swapchainFrees == 0);
    assert(backend.getNativeSdrStatus() == 3u);
    assert(backend.primaryDraw(false, true) !=
           libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
    assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
    assert(driver.colorClears == 0 && driver.presents == 2);
    backend.setNativeShaderPresetPath("");
    assert(driver.swapchainFrees == 1);
    assert(backend.ensureNativeSdrSwapchain());
    assert(driver.swapchainCreates == 2);
    assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
    assert(driver.colorClears == 0); // 4:3 image covers the 640x480 target
    assert(backend.presentFrame(256, 224, 1.0F, true));
    assert(driver.colorClears == 1); // only letterbox bars need clearing
    std::puts("PASS filtered preset switches retain WSI; raw clears only letterboxed output");
}

void nativeWsiMissRevokesPresentedStatus() {
    for (bool filtered : {false, true}) {
        VulkanBackend backend;
        setup(backend); window(backend);
        if (filtered) assert(backend.setNativeShaderPresetPath("shader-a"));
        backend.setNativeFullscreenActive(true);
        assert(backend.presentFrame(256,224,4.0F/3.0F,true));
        assert((backend.getNativeSdrStatus() & 4u) != 0);
        const auto presented = driver.presents;
        driver.acquires = {VK_NOT_READY, VK_TIMEOUT};
        for (unsigned attempt = 0; attempt < 2; ++attempt) {
            backend.beginNativeStep();
            assert(backend.presentFrame(256,224,4.0F/3.0F,true));
            assert(driver.presents == presented);
            assert((backend.getNativeSdrStatus() & (4u | 16u | 32u | 64u | 128u)) == 0);
            assert((backend.getNativeSdrStatus() & 1u) != 0);
            assert(!backend.nativePresentation.hasPresentedFrame());
            assert(!backend.nativePresentation.hasConfirmedGeneration());
            assert(backend.primaryDraw(false, true) !=
                libretrodroid::NativePresentationGate::PrimaryDraw::Skip);
        }
        backend.beginNativeStep();
        assert(backend.presentFrame(256,224,4.0F/3.0F,true));
        assert((backend.getNativeSdrStatus() & 4u) != 0);
        assert(backend.nativePresentation.hasConfirmedGeneration());

        // Rejected input is not a new presentation, even though no usable
        // GLES frame was submitted. Retain the old bridge without advertising
        // its WSI evidence as proof of the current frame.
        const auto image = backend.pendingImage.image;
        const auto queueFamily = backend.pendingImage.srcQueueFamily;
        for (bool missingImage : {true, false}) {
            const auto priorPresents = driver.presents;
            if (missingImage) backend.pendingImage.image = VK_NULL_HANDLE;
            else backend.pendingImage.srcQueueFamily = backend.queueFamily + 1;
            backend.beginNativeStep();
            assert(!backend.presentFrame(256,224,4.0F/3.0F,true));
            assert(!backend.hasFatalError() && driver.presents == priorPresents);
            assert((backend.getNativeSdrStatus() & (4u | 16u | 32u | 64u | 128u)) == 0);
            assert((backend.getNativeSdrStatus() & 1u) != 0);
            assert(!backend.nativePresentation.hasConfirmedGeneration());
            backend.pendingImage.image = image;
            backend.pendingImage.srcQueueFamily = queueFamily;
            if (!missingImage) {
                // A foreign image without an ownership wait takes the existing
                // fail-closed color/source path: WSI is disabled until an
                // explicit new surface attachment. A valid next frame must
                // still render to GLES, not silently re-enable native output.
                assert(backend.nativeSdrDisabled);
                assert((backend.getNativeSdrStatus() & 8u) != 0);
                backend.beginNativeStep();
                assert(backend.presentFrame(256,224,4.0F/3.0F,true));
                assert(driver.presents == priorPresents);
                assert((backend.getNativeSdrStatus() & 4u) == 0);
                assert(backend.setNativeSdrSurface(object<ANativeWindow*>(28)));
                assert(!backend.nativeSdrDisabled);
            } else {
                // Missing input only revokes the previous presentation proof.
                assert(!backend.nativeSdrDisabled);
            }
            backend.beginNativeStep();
            assert(backend.presentFrame(256,224,4.0F/3.0F,true));
            assert((backend.getNativeSdrStatus() & 4u) != 0);
            assert(backend.nativePresentation.hasConfirmedGeneration());
        }
        backend.shutdown();
    }
    std::puts("PASS missed acquire and rejected ingress revoke WSI proof; explicit reattach recovers disabled WSI");
}

void nativeWsiAcknowledgementContracts() {
    {
        // The optional software Vulkan device starts only on a real attach.
        // A null detach cannot require that device to have started already.
        VulkanBackend backend;
        assert(!backend.isStarted());
        assert(backend.setNativeSdrSurface(nullptr));
        assert(backend.getNativeSdrStatus() == 0u);
        // An inactive device does not prove retirement of an owned window.
        backend.nativeSdrWindow = object<ANativeWindow*>(18);
        const auto releases = driver.windowReleases;
        assert(!backend.setNativeSdrSurface(nullptr));
        assert(backend.nativeSdrWindow == object<ANativeWindow*>(18));
        assert(driver.windowReleases == releases);
        backend.nativeSdrWindow = nullptr;
        // A residual Vulkan handle is also an ownership barrier even
        // without the Android window pointer. Never touch those handles.
        backend.nativeSdrSurface = object<VkSurfaceKHR>(19);
        assert(!backend.setNativeSdrSurface(nullptr));
        assert(backend.nativeSdrSurface == object<VkSurfaceKHR>(19));
        backend.nativeSdrSurface = VK_NULL_HANDLE;
        backend.nativeSdrSwapchain = object<VkSwapchainKHR>(20);
        assert(!backend.setNativeSdrSurface(nullptr));
        assert(backend.nativeSdrSwapchain == object<VkSwapchainKHR>(20));
        backend.nativeSdrSwapchain = VK_NULL_HANDLE;
        assert(backend.setNativeSdrSurface(nullptr));
    }
    for (bool changePreset : {false, true})
        for (auto idle : {VK_SUCCESS, VK_ERROR_OUT_OF_HOST_MEMORY, VK_ERROR_DEVICE_LOST}) {
        const bool fail = idle != VK_SUCCESS;
        VulkanBackend backend;
        setup(backend);
        auto* oldWindow = object<ANativeWindow*>(18);
        auto* newWindow = object<ANativeWindow*>(28);
        assert(backend.setNativeSdrSurface(oldWindow));
        assert(backend.setNativeShaderPresetPath("shader-a"));
        assert(backend.presentFrame(256,224,4.0F/3.0F,true));
        assert((backend.getNativeSdrStatus() & 71u) == 71u);
        if (fail) driver.idles = {idle};
        const auto releases = driver.windowReleases;
        const bool accepted = changePreset ? backend.setNativeShaderPresetPath("shader-b")
                                           : backend.setNativeSdrSurface(newWindow);
        assert(accepted == !fail);
        assert(backend.nativeSlangPath == (changePreset && !fail ? "shader-b" : "shader-a"));
        assert(backend.nativeSdrWindow == (!changePreset && !fail ? newWindow : oldWindow));
        assert(driver.windowReleases == releases + (changePreset ? 0u : 1u));
        assert((backend.getNativeSdrStatus() & 4u) == 0);
        if (!fail) {
            assert(backend.presentFrame(256,224,4.0F/3.0F,true));
            assert((backend.getNativeSdrStatus() & 71u) == 71u);
        } else {
            assert(!backend.setNativeShaderPresetPath("shader-a"));
        }
        backend.shutdown();
    }
    std::puts("PASS native WSI acknowledgement, successful replacement and failed retirement");
}

void borrowedCoreSourceContracts() {
    VulkanBackend backend;
    setup(backend); window(backend);
    backend.setNativeShaderPresetPath("shader-a");
    backend.nativePresentation.setFullscreenActive(true);
    backend.pendingImage.view = object<VkImageView>(700);
    backend.pendingImage.range = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    backend.pendingImage.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    libretrodroid::AmbientVulkanFrameSource proof;
    proof.image = backend.pendingImage.image;
    proof.view = backend.pendingImage.view;
    proof.backingFormat = backend.pendingImage.format;
    proof.width = 256; proof.height = 224;
    proof.usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    proof.mipLevels = proof.arrayLayers = 1;
    auto exact = [&](const libretrodroid::AmbientVulkanFrameSource& p) {
        return p.exact(backend.pendingImage.image, backend.pendingImage.view,
            backend.pendingImage.format, backend.pendingImage.viewType,
            backend.pendingImage.components, backend.pendingImage.range, 256, 224);
    };
    assert(exact(proof));
    for (auto format : {VK_FORMAT_A2B10G10R10_UNORM_PACK32, VK_FORMAT_R16G16B16A16_SFLOAT}) {
        auto hdr = proof;
        hdr.backingFormat = format;
        assert(!hdr.exact(hdr.image, hdr.view, format, backend.pendingImage.viewType,
            backend.pendingImage.components, backend.pendingImage.range, 256, 224));
        assert(hdr.exact(hdr.image, hdr.view, format, backend.pendingImage.viewType,
            backend.pendingImage.components, backend.pendingImage.range, 256, 224, true));
    }
    auto invalid = proof;
    invalid.width = 257;
    assert(!exact(invalid));
    invalid = proof; invalid.backingFormat = VK_FORMAT_R8G8B8A8_SRGB;
    assert(!exact(invalid));
    invalid = proof; invalid.usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    assert(!exact(invalid));
    invalid = proof; invalid.mipLevels = 2;
    assert(!exact(invalid));
    invalid = proof; invalid.view = object<VkImageView>(701);
    assert(!exact(invalid));
    // Capability only: the mock recorder above observes the actual input.
    backend.nativeSlang.renderBorrowed = +[](libra_vk_filter_chain_t*, VkCommandBuffer,
        size_t, libra_image_vk_t, VkImageView, libra_image_vk_t,
        const libra_viewport_t*, const float*, const frame_vk_opt_t*) -> libra_error_t { return nullptr; };
    assert(!backend.describePendingCoreImage(proof)); // no fresh set_image
    backend.pendingImage.descriptionPending = true;
    invalid = proof;
    invalid.view = object<VkImageView>(701);
    assert(!backend.describePendingCoreImage(invalid));
    assert(!backend.describePendingCoreImage(proof)); // rejected first description consumed it
    backend.pendingImage.descriptionPending = true;
    assert(backend.describePendingCoreImage(proof));
    assert(!backend.describePendingCoreImage(proof)); // one attestation per set_image
    const auto coreReady = object<VkSemaphore>(702);
    backend.pendingImage.waitSemaphores = {coreReady};
    assert(backend.presentFrame(256,224,4.0F/3.0F,true));
    assert(driver.slangInput == proof.image && driver.slangBorrowed == proof.view);
    assert(driver.submittedWaits.size() == 2 && driver.submittedWaits[0] == coreReady);
    assert(driver.submittedStages == std::vector<VkPipelineStageFlags>(2, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT));
    // Proof is single-use even when set_image is not repeated.
    assert(backend.presentFrame(256,224,4.0F/3.0F,true));
    assert(driver.slangInput == backend.frameSlot.bridgeImage.image && !driver.slangBorrowed);
    // No original source on a contradictory geometry, missing runtime or
    // unproven foreign-queue ownership.
    backend.coreFrameSubmitted = false;
    assert(!backend.describePendingCoreImage(proof));
    backend.pendingImage.descriptionPending = true;
    assert(backend.describePendingCoreImage(proof));
    backend.nativeSlang.renderBorrowed = nullptr;
    assert(backend.presentFrame(256,224,4.0F/3.0F,true));
    assert(!driver.slangBorrowed);
    std::puts("PASS frame-scoped source proof and borrowed Slang fallback");
}

void retainedCoreLeaseContracts() {
    for (bool shader : {false, true}) for (bool dual : {false, true})
        for (bool retireBridges : {false, true}) {
        VulkanBackend backend;
        setup(backend); window(backend);
        if (shader) backend.setNativeShaderPresetPath("shader-a");
        assert(backend.coreSync.open(dual ? 2 : 1));
        if (dual) {
            auto& spare = backend.spareFrameSlot;
            spare.pool = object<VkCommandPool>(301);
            spare.command = object<VkCommandBuffer>(302);
            spare.fence = object<VkFence>(303);
            spare.bridgeImage.image = object<VkImage>(304);
            spare.bridgeImage.memory = object<VkDeviceMemory>(305);
            spare.bridgeImage.buffer = object<AHardwareBuffer*>(306);
            spare.bridgeImage.width = backend.frameSlot.bridgeImage.width;
            spare.bridgeImage.height = backend.frameSlot.bridgeImage.height;
            spare.bridgeImage.allocationBytes = backend.frameSlot.bridgeImage.allocationBytes;
            backend.spareFramePrepared = true;
            backend.setSpareFrameImported(true);
        }
        backend.nativePresentation.setFullscreenActive(true);
        backend.pendingImage.view = object<VkImageView>(700);
        backend.pendingImage.range = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        backend.pendingImage.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        libretrodroid::AmbientVulkanFrameSource proof;
        proof.image = backend.pendingImage.image;
        proof.view = backend.pendingImage.view;
        proof.backingFormat = backend.pendingImage.format;
        proof.width = 256; proof.height = 224;
        proof.usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        proof.mipLevels = proof.arrayLayers = 1;
        unsigned refs = 0;
        libretrodroid::AmbientVulkanFrameLease lease;
        lease.image = proof.image; lease.view = proof.view; lease.token = &refs;
        lease.retain = +[](void* p) { ++*static_cast<unsigned*>(p); };
        lease.release = +[](void* p) {
            assert(!driver.pending);
            auto& n = *static_cast<unsigned*>(p);
            assert(n); --n;
        };
        backend.nativeSlang.renderBorrowed = +[](libra_vk_filter_chain_t*, VkCommandBuffer,
            size_t, libra_image_vk_t, VkImageView, libra_image_vk_t,
            const libra_viewport_t*, const float*, const frame_vk_opt_t*) -> libra_error_t { return nullptr; };
        assert(backend.beginCoreFrame());
        assert(!backend.describePendingCoreLease(lease));
        assert(backend.presentFrame(256,224,4.0F/3.0F,true));
        backend.endCoreFrame();
        auto attest = [&] {
            assert(backend.beginCoreFrame());
            backend.pendingImageIndex = backend.coreSync.index();
            backend.pendingImage.descriptionPending = true;
            assert(backend.describePendingCoreImage(proof));
            assert(backend.describePendingCoreLease(lease));
            assert(!backend.describePendingCoreLease(lease));
        };
        const auto eagerCopies = driver.bridgeRecords;
        attest();
        assert(backend.presentFrame(256,224,4.0F/3.0F,true,nullptr,true));
        const auto retainedSlot = backend.submissionSlotIndex();
        backend.endCoreFrame();
        assert(refs == 1 && (backend.getFrameStatus() & 128u));
        assert(driver.bridgeRecords == eagerCopies);
        assert(backend.retainedBridge.slotIndex == retainedSlot);
        assert(retainedSlot == unsigned(dual));
        if (retireBridges) {
            // A retained slot may be slot 1; collapse only the frontend
            // bridge transport, never the core's negotiated sync-index mask.
            const auto mask = backend.coreSync.mask();
            const auto beforeFree = driver.bufferFrees;
            const auto allocations = driver.allocations;
            backend.spareFrameSlot.bridgeSync.readPending = true;
            assert(!backend.canReleasePrimaryBridge());
            backend.spareFrameSlot.bridgeSync.readPending = false;
            assert(backend.canReleasePrimaryBridge());
            assert(backend.releasePrimaryBridgeForNative());
            assert(backend.primaryBridgeDeferred() && !backend.getFrameBuffer());
            assert(!backend.getSpareFrameBuffer() && !backend.useSpareFrame());
            assert(driver.bufferFrees == beforeFree + (dual ? 2u : 1u));
            assert(backend.coreSync.mask() == mask);
            assert(backend.retainedBridge.slotIndex == 0 && refs == 1);
            // Transport precision survives retirement; a missing AHB must
            // not be mistaken for an RGBA8 allocation by scRGB WSI.
            assert(!backend.isFp16Frame());
            backend.retainedBridge.fp16 = true;
            assert(backend.isFp16Frame());
            backend.retainedBridge.fp16 = false;
            assert(!backend.isFp16Frame());
            for (unsigned n = 0; n < 6; ++n) {
                backend.beginNativeStep();
                attest();
                assert(backend.canPresentWithoutPrimary(256,224,true));
                assert(backend.presentFrame(256,224,4.0F/3.0F,true,nullptr,true));
                backend.endCoreFrame();
                assert(backend.coreSync.mask() == mask && refs == 1);
                assert(backend.primaryBridgeDeferred() && !backend.getFrameBuffer());
                assert(driver.allocations == allocations && driver.bridgeRecords == eagerCopies);
            }
        }
        backend.beginNativeStep();
        assert(backend.beginCoreFrame());
        assert(backend.completeDuplicateFrame());
        backend.endCoreFrame();
        assert(refs == 1 && backend.nativePresentation.hasPresentedFrame());
        assert(driver.bridgeRecords == eagerCopies);
        if (retireBridges) {
            // EGL generation replacement while paused must not destroy the
            // core image when no old EGL AHB exists. No extra copy until use.
            const auto allocations = driver.allocations;
            assert(backend.retireBridgeForContextReplacement());
            assert(!backend.nativePresentation.hasPresentedFrame());
            assert((backend.getNativeSdrStatus() & (4u | 16u | 32u | 64u | 128u)) == 0);
            assert(refs == 1 && backend.primaryBridgeDeferred() && !backend.getFrameBuffer());
            assert(driver.allocations == allocations && driver.bridgeRecords == eagerCopies);
        }
        const auto submits = driver.submits;
        assert(backend.waitForPublishedBridge());
        assert(refs == 0 && !(backend.getFrameStatus() & 128u) && driver.submits == submits + 1);
        assert(driver.submittedCommands.back() == (!retireBridges && retainedSlot ?
            backend.spareFrameSlot.command : backend.frameSlot.command));
        if (retireBridges) {
            assert(!backend.primaryBridgeDeferred() && backend.getFrameBuffer());
            assert(!backend.getSpareFrameBuffer());
            assert(!(backend.getFrameStatus() & 256u));
            assert(backend.coreSync.mask() == (dual ? 3u : 1u));
        }
        assert(driver.bridgeRecords == eagerCopies + 1);
        assert(backend.waitForPublishedBridge() && driver.submits == submits + 1);
        assert(driver.bridgeRecords == eagerCopies + 1);
        // A context replacement invalidates WSI proof. After materialization,
        // its first frame is eager; only a newly confirmed generation can pin
        // the next source. The untouched generation remains lazy throughout.
        const auto recoveryCopies = driver.bridgeRecords;
        attest();
        assert(backend.presentFrame(256,224,4.0F/3.0F,true,nullptr,true));
        backend.endCoreFrame();
        assert(backend.nativePresentation.hasConfirmedGeneration());
        assert(refs == (retireBridges ? 0u : 1u));
        assert(driver.bridgeRecords == recoveryCopies + (retireBridges ? 1u : 0u));
        attest();
        assert(backend.presentFrame(256,224,4.0F/3.0F,true,nullptr,true));
        backend.endCoreFrame();
        assert(refs == 1);
        // Replacing a retained lease must not grow the pin count.
        attest();
        assert(backend.presentFrame(256,224,4.0F/3.0F,true,nullptr,true));
        backend.endCoreFrame();
        assert(refs == 1);
        assert(backend.prepareCoreStateAccess(true));
        assert(refs == 0);
        backend.shutdown();
    }
    std::puts("PASS raw/Slang retained source, both slots, bridge retirement/reallocation, duplicate, replacement and state mutation");
}

void reusableSubmitStorage() {
    for (bool direct : {false, true}) {
        VulkanBackend backend;
        setup(backend);
        if (direct) {
            window(backend);
            backend.nativePresentation.setFullscreenActive(true);
            assert(backend.ensureNativeSdrSwapchain());
        }
        const auto commandA = object<VkCommandBuffer>(101);
        const auto commandB = object<VkCommandBuffer>(102);
        const auto waitA = object<VkSemaphore>(103);
        const auto waitB = object<VkSemaphore>(104);
        const auto signal = object<VkSemaphore>(105);
        const auto verify = [&](bool commands, bool waits, bool coreSignal) {
            backend.pendingCommandBuffers = commands ? std::vector<VkCommandBuffer>{commandA, commandB}
                                                     : std::vector<VkCommandBuffer>{};
            backend.pendingImage.waitSemaphores = waits ? std::vector<VkSemaphore>{waitA, waitB}
                                                        : std::vector<VkSemaphore>{};
            backend.pendingSignalSemaphore = coreSignal ? signal : VK_NULL_HANDLE;
            auto expectedCommands = backend.pendingCommandBuffers;
            expectedCommands.push_back(backend.frameSlot.command);
            std::vector<VkSemaphore> expectedWaits, expectedSignals;
            if (!commands && waits) expectedWaits = {waitA, waitB};
            if (direct) expectedWaits.push_back(backend.nativeSdrAcquireSlots.get(0));
            if (coreSignal) expectedSignals.push_back(signal);
            if (direct) expectedSignals.push_back(backend.nativeSdrComplete[0]);
            // Reused storage may contain the preceding frame's shader/foreign
            // or imported GLES wait stages at any index. Every role must be
            // reassigned, even if the new semaphore count is unchanged.
            backend.submitWaitStages.assign(expectedWaits.size(), VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
            assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
            assert(driver.submittedCommands == expectedCommands);
            assert(driver.submittedWaits == expectedWaits);
            assert(driver.submittedSignals == expectedSignals);
            assert(driver.submittedStages == std::vector<VkPipelineStageFlags>(
                expectedWaits.size(), VK_PIPELINE_STAGE_TRANSFER_BIT));
            assert(backend.pendingCommandBuffers.empty() && backend.pendingImage.waitSemaphores.empty());
            assert(backend.pendingSignalSemaphore == VK_NULL_HANDLE);
            assert(!driver.pending && !backend.frameSlot.inFlight);
        };
        verify(true, true, true);  // Core command buffers suppress core wait semaphores.
        verify(false, true, true); // Exercise all wait slots, including optional WSI acquire.
        const auto cmdCapacity = backend.submitCommands.capacity();
        const auto waitCapacity = backend.submitWaits.capacity();
        const auto stageCapacity = backend.submitWaitStages.capacity();
        for (int i = 0; i < 8; ++i) {
            verify(false, false, false);
            verify(true, true, true);
            verify(false, true, true);
            assert(backend.submitCommands.capacity() == cmdCapacity);
            assert(backend.submitWaits.capacity() == waitCapacity);
            assert(backend.submitWaitStages.capacity() == stageCapacity);
        }
        backend.shutdown();
        assert(backend.submitCommands.capacity() == 0 && backend.submitWaits.capacity() == 0 &&
               backend.submitWaitStages.capacity() == 0);
    }
    std::puts("PASS Vulkan submit storage reuse preserves command/wait/signal ordering and clears stale descriptors");
}

void readFenceQueueContracts() {
    constexpr uintptr_t readSemaphoreId = 801;
    const auto readSemaphore = object<VkSemaphore>(readSemaphoreId);
    const auto newFd = [] {
        int fds[2] {};
        assert(pipe(fds) == 0);
        assert(close(fds[1]) == 0);
        return fds[0];
    };
    const auto closed = [](int fd) {
        errno = 0;
        assert(fcntl(fd, F_GETFD) == -1 && errno == EBADF);
    };
    for (bool direct : {false, true}) {
        VulkanBackend backend;
        setup(backend);
        if (direct) {
            window(backend);
            backend.nativePresentation.setFullscreenActive(true);
            assert(backend.ensureNativeSdrSwapchain());
        }
        // Fake driver closes on successful import to model transferred ownership.
        unsigned creates = 0, destroys = 0;
        // Vulkan dispatch is a C function pointer, so use fixture-owned counters
        // rather than capturing these local variables.
        static unsigned* createCount;
        static unsigned* destroyCount;
        createCount = &creates;
        destroyCount = &destroys;
        static VkResult createResult = VK_SUCCESS, importResult = VK_SUCCESS;
        createResult = importResult = VK_SUCCESS;
        backend.vk.createSemaphore = [](VkDevice, const VkSemaphoreCreateInfo* info,
                                       const VkAllocationCallbacks*, VkSemaphore* semaphore) {
            assert(!driver.pending && info->sType == VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            ++*createCount;
            if (createResult == VK_SUCCESS) *semaphore = object<VkSemaphore>(801);
            return createResult;
        };
        backend.vk.destroySemaphore = [](VkDevice, VkSemaphore semaphore, const VkAllocationCallbacks*) {
            assert(!driver.pending);
            if (semaphore == object<VkSemaphore>(801)) ++*destroyCount;
        };
        backend.vk.importSemaphoreFd = [](VkDevice, const VkImportSemaphoreFdInfoKHR* info) {
            assert(!driver.pending && info->semaphore == object<VkSemaphore>(801));
            assert(info->sType == VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR);
            assert(info->flags == VK_SEMAPHORE_IMPORT_TEMPORARY_BIT);
            assert(info->handleType == VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT);
            assert(fcntl(info->fd, F_GETFD) >= 0);
            if (importResult == VK_SUCCESS) assert(close(info->fd) == 0);
            return importResult;
        };
        assert(!backend.canImportBridgeReadFence());
        int fd = newFd();
        assert(!backend.importBridgeReadFence(fd));
        closed(fd);
        backend.bridgeFenceEnabled = true;
        assert(backend.canImportBridgeReadFence());
        for (bool coreCommands : {false, true}) {
            const auto coreWait = object<VkSemaphore>(802);
            backend.pendingImage.waitSemaphores = {coreWait};
            if (coreCommands) backend.pendingCommandBuffers = {object<VkCommandBuffer>(803)};
            fd = newFd();
            assert(backend.importBridgeReadFence(fd));
            closed(fd);
            assert(backend.frameSlot.bridgeSync.readPending && creates == 1 && destroys == 0);
            assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
            assert(!backend.frameSlot.bridgeSync.readPending && !backend.frameSlot.inFlight && !driver.pending);
            std::vector<VkSemaphore> expected;
            if (!coreCommands) expected.push_back(coreWait);
            if (direct) expected.push_back(backend.nativeSdrAcquireSlots.get(0));
            expected.push_back(readSemaphore);
            assert(driver.submittedWaits == expected);
            assert(driver.submittedStages.size() == expected.size());
            assert(driver.submittedStages.back() == VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
            for (size_t i = 0; i + 1 < expected.size(); ++i)
                assert(driver.submittedStages[i] == VK_PIPELINE_STAGE_TRANSFER_BIT);
        }
        // A rejected frame has not consumed the temporary payload.
        fd = newFd();
        assert(backend.importBridgeReadFence(fd));
        closed(fd);
        const auto image = backend.pendingImage.image;
        backend.pendingImage.image = VK_NULL_HANDLE;
        assert(!backend.presentFrame(256, 224, 4.0F/3.0F, true));
        assert(backend.frameSlot.bridgeSync.readPending && destroys == 0);
        backend.pendingImage.image = image;
        fd = newFd();
        assert(backend.importBridgeReadFence(fd));
        closed(fd);
        assert(creates == 2 && destroys == 1);
        // Export failure discards the unsubmitted payload before CPU fallback.
        assert(!backend.importBridgeReadFence(-1));
        assert(!backend.frameSlot.bridgeSync.readPending && !backend.canImportBridgeReadFence() && destroys == 2);
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
        assert(std::find(driver.submittedWaits.begin(), driver.submittedWaits.end(), readSemaphore) ==
               driver.submittedWaits.end());
        backend.bridgeFenceEnabled = true;
        createResult = VK_ERROR_OUT_OF_HOST_MEMORY;
        fd = newFd();
        assert(!backend.importBridgeReadFence(fd));
        closed(fd);
        assert(!backend.hasFatalError() && !backend.canImportBridgeReadFence());
        assert(backend.frameSlot.bridgeSync.readSemaphore == VK_NULL_HANDLE && creates == 3);
        backend.bridgeFenceEnabled = true;
        createResult = VK_SUCCESS;
        importResult = VK_ERROR_INVALID_EXTERNAL_HANDLE;
        fd = newFd();
        assert(!backend.importBridgeReadFence(fd));
        closed(fd);
        assert(!backend.hasFatalError() && !backend.canImportBridgeReadFence() && !backend.frameSlot.bridgeSync.readPending);
        // An import failure retains the unused semaphore; a fatal import latches
        // the first error and does not permit another submit.
        backend.bridgeFenceEnabled = true;
        importResult = VK_ERROR_DEVICE_LOST;
        fd = newFd();
        assert(!backend.importBridgeReadFence(fd));
        closed(fd);
        assert(backend.hasFatalError() && backend.getFatalError() == VK_ERROR_DEVICE_LOST);
        const unsigned oldSubmits = driver.submits;
        assert(!backend.presentFrame(256, 224, 4.0F/3.0F, true));
        assert(driver.submits == oldSubmits && destroys == 2);
        driver.idles = {VK_ERROR_UNKNOWN};
        backend.shutdown();
        assert(destroys == 2 && backend.frameSlot.bridgeSync.readSemaphore == readSemaphore);
        driver.idles = {VK_SUCCESS};
        backend.shutdown();
        assert(destroys == 3 && backend.frameSlot.bridgeSync.readSemaphore == VK_NULL_HANDLE);
        assert(!backend.bridgeFenceEnabled && !backend.frameSlot.bridgeSync.readPending);
    }
    std::puts("PASS Vulkan SYNC_FD ownership, queue wait order, reuse, fallback and safe teardown");
}

void writeFenceQueueContracts() {
    const auto semaphore = object<VkSemaphore>(950);
    static unsigned creates, exports, destroys;
    static int lastFd;
    static VkResult createResult, exportResult;
    static bool alreadySignaled;
    for (bool direct : {false, true}) {
        VulkanBackend backend;
        setup(backend);
        if (direct) {
            window(backend);
            backend.nativePresentation.setFullscreenActive(true);
            assert(backend.ensureNativeSdrSwapchain());
        }
        creates = exports = destroys = 0;
        lastFd = -1;
        alreadySignaled = false;
        createResult = exportResult = VK_SUCCESS;
        backend.vk.createSemaphore = [](VkDevice, const VkSemaphoreCreateInfo* info,
                                       const VkAllocationCallbacks*, VkSemaphore* out) {
            assert(!driver.pending && info->sType == VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            const auto* external = static_cast<const VkExportSemaphoreCreateInfo*>(info->pNext);
            assert(external && external->sType == VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO &&
                   external->handleTypes == VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT);
            ++creates;
            if (createResult == VK_SUCCESS) *out = object<VkSemaphore>(950);
            return createResult;
        };
        backend.vk.destroySemaphore = [](VkDevice, VkSemaphore handle, const VkAllocationCallbacks*) {
            assert(!driver.pending);
            if (handle == object<VkSemaphore>(950)) ++destroys;
        };
        backend.vk.getSemaphoreFd = [](VkDevice, const VkSemaphoreGetFdInfoKHR* info, int* fd) {
            assert(driver.pending && info->sType == VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR &&
                   info->semaphore == object<VkSemaphore>(950) &&
                   info->handleType == VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT);
            assert(!driver.submittedSignals.empty() && driver.submittedSignals.back() == info->semaphore);
            ++exports;
            if (exportResult == VK_SUCCESS) {
                if (alreadySignaled) {
                    *fd = -1;
                } else {
                    int fds[2] {};
                    assert(pipe(fds) == 0 && close(fds[1]) == 0);
                    *fd = lastFd = fds[0];
                }
            }
            return exportResult;
        };
        int fd = 99;
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true, &fd) &&
               fd == VulkanBackend::NoBridgeWriteFence);
        assert(!creates && !exports);
        backend.bridgeWriteFenceEnabled = true;
        assert(backend.canExportBridgeWriteFence());
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
        assert(!creates && !exports);
        const auto signal = object<VkSemaphore>(951);
        for (unsigned i = 0; i < 3; ++i) {
            backend.pendingSignalSemaphore = signal;
            alreadySignaled = i == 1;
            assert(backend.presentFrame(256, 224, 4.0F/3.0F, true, &fd));
            assert(creates == 1 && exports == i + 1 && !driver.pending && !backend.frameSlot.inFlight);
            assert(driver.submittedSignals.front() == signal && driver.submittedSignals.back() == semaphore);
            assert(driver.submittedSignals.size() == (direct ? 3u : 2u));
            if (alreadySignaled) assert(fd == -1);
            else assert(fd == lastFd && fd >= 0 && close(fd) == 0);
        }
        // Failed export may leave a signalled binary semaphore. Do not signal it again.
        exportResult = VK_ERROR_OUT_OF_HOST_MEMORY;
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true, &fd) &&
               fd == VulkanBackend::NoBridgeWriteFence);
        assert(!backend.canExportBridgeWriteFence() && !backend.hasFatalError());
        fd = -1; // A previous proof must not leak into a subsequent frame.
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true, &fd) && exports == 4 &&
               fd == VulkanBackend::NoBridgeWriteFence);
        assert(std::find(driver.submittedSignals.begin(), driver.submittedSignals.end(), semaphore) ==
               driver.submittedSignals.end());
        backend.shutdown();
        assert(destroys == 1 && backend.frameSlot.bridgeSync.writeSemaphore == VK_NULL_HANDLE &&
               !backend.bridgeWriteFenceEnabled);

        VulkanBackend failed;
        setup(failed);
        creates = exports = destroys = 0;
        failed.bridgeWriteFenceEnabled = true;
        failed.vk.createSemaphore = [](VkDevice, const VkSemaphoreCreateInfo* info,
                                       const VkAllocationCallbacks*, VkSemaphore* out) {
            assert(info->pNext && !driver.pending);
            ++creates;
            *out = object<VkSemaphore>(950);
            return VK_SUCCESS;
        };
        failed.vk.destroySemaphore = [](VkDevice, VkSemaphore handle, const VkAllocationCallbacks*) {
            assert(!driver.pending);
            if (handle == object<VkSemaphore>(950)) ++destroys;
        };
        failed.vk.getSemaphoreFd = [](VkDevice, const VkSemaphoreGetFdInfoKHR*, int* out) {
            assert(driver.pending);
            int fds[2] {};
            assert(pipe(fds) == 0 && close(fds[1]) == 0);
            *out = lastFd = fds[0];
            ++exports;
            return VK_SUCCESS;
        };
        driver.waits = {VK_ERROR_OUT_OF_DEVICE_MEMORY};
        assert(!failed.presentFrame(256, 224, 4.0F/3.0F, true, &fd) &&
               fd == VulkanBackend::NoBridgeWriteFence);
        errno = 0;
        assert(lastFd >= 0 && fcntl(lastFd, F_GETFD) == -1 && errno == EBADF);
        assert(failed.hasFatalError() && failed.frameSlot.inFlight && destroys == 0);
        failed.shutdown();
        assert(destroys == 1);
    }
    std::puts("PASS reverse Vulkan SYNC_FD signal ordering, export, CPU fallback and error retirement");
}

void duplicateFrameContracts() {
    for (bool commands : {false, true}) {
        for (bool signal : {false, true}) {
            VulkanBackend backend;
            setup(backend);
            const auto originalImage = backend.pendingImage.image;
            backend.pendingImage.waitSemaphores = {object<VkSemaphore>(901)};
            if (commands) backend.pendingCommandBuffers = {object<VkCommandBuffer>(902), object<VkCommandBuffer>(903)};
            if (signal) backend.pendingSignalSemaphore = object<VkSemaphore>(904);
            const auto expected = backend.pendingCommandBuffers;
            const auto expectedSignal = backend.pendingSignalSemaphore;
            assert(backend.completeDuplicateFrame());
            assert(driver.submits == unsigned(commands || signal));
            assert(driver.submittedCommands == expected && driver.submittedWaits.empty());
            if (signal) assert(driver.submittedSignals == std::vector<VkSemaphore>{expectedSignal});
            else assert(driver.submittedSignals.empty());
            assert(backend.pendingCommandBuffers.empty() && backend.pendingImage.waitSemaphores.empty());
            assert(backend.pendingSignalSemaphore == VK_NULL_HANDLE);
            assert(backend.pendingImage.image == originalImage && !driver.pending && !backend.frameSlot.inFlight);
            assert(driver.waitCalls == driver.submits && driver.resets == driver.submits);
            assert(!driver.commandResets && !driver.begins && !driver.presents && !driver.cachePrepares);
            assert(backend.completeDuplicateFrame() && driver.submits == unsigned(commands || signal));
            backend.shutdown();
        }
    }
    {
        VulkanBackend backend;
        setup(backend);
        backend.pendingSignalSemaphore = object<VkSemaphore>(905);
        driver.submit = VK_ERROR_DEVICE_LOST;
        assert(!backend.completeDuplicateFrame() && backend.hasFatalError() && !backend.frameSlot.inFlight);
        assert(backend.pendingSignalSemaphore == VK_NULL_HANDLE && driver.submits == 1);
        assert(!backend.completeDuplicateFrame() && driver.submits == 1);
        backend.shutdown();
    }
    {
        VulkanBackend backend;
        setup(backend);
        backend.pendingSignalSemaphore = object<VkSemaphore>(906);
        driver.waits = {VK_TIMEOUT, VK_SUCCESS};
        assert(backend.completeDuplicateFrame() && driver.waitCalls == 2 && driver.resets == 1);
        assert(!driver.pending && !backend.frameSlot.inFlight);
        backend.shutdown();
    }
    {
        VulkanBackend backend;
        setup(backend);
        backend.pendingSignalSemaphore = object<VkSemaphore>(907);
        driver.waits = {VK_ERROR_OUT_OF_DEVICE_MEMORY};
        assert(!backend.completeDuplicateFrame() && backend.hasFatalError() && backend.frameSlot.inFlight);
        assert(!backend.completeDuplicateFrame() && driver.submits == 1);
        backend.shutdown();
    }
    std::puts("PASS duplicate frames consume command buffers and core signals once, without image or WSI work");
}

void coreSyncIndexContracts() {
    // Exercise the actual wrapper, including software cores and a failed
    // pre-run wait, with the same singleton used by the managed boundary.
    {
        auto& backend = VulkanBackend::getInstance();
        libretrodroid::Video video;
        libretrodroid::TestCore core;
        libretrodroid::LibretroDroid host {&video, &core};
        assert(!backend.isStarted());
        host.runCoreFrame();
        assert(core.calls == 1 && core.index == 0 && core.mask == 1);
        setup(backend);
        assert(backend.coreSync.open(1));
        pendingFrame(backend);
        host.runCoreFrame();
        assert(core.calls == 2 && core.index == 0 && core.mask == 1 && driver.waitCalls == 1);
        pendingFrame(backend);
        driver.waits = {VK_ERROR_OUT_OF_HOST_MEMORY};
        bool caught = false;
        try { host.runCoreFrame(); }
        catch (libretrodroid::LibretroDroidError&) { caught = true; }
        assert(caught && core.calls == 2 && video.mainBinds == 1 && backend.hasFatalError());
        backend.shutdown();
        assert(!backend.device && !backend.hasFatalError() && backend.coreSync.mask() == 1);
    }
    // The default remains one index. The opt-in session keeps a stable
    // mask through optional transport fallback and no-video runs.
    {
        VulkanBackend backend;
        setup(backend);
        assert(backend.coreSync.open(2));
        auto& spare = backend.spareFrameSlot;
        spare.fence = object<VkFence>(702);
        backend.spareFramePrepared = true;
        backend.setSpareFrameImported(true);
        assert(backend.beginCoreFrame() && VulkanBackend::callbackGetSyncIndex(&backend) == 0);
        backend.endCoreFrame(); // No video callback: the next run keeps its index.
        assert(backend.beginCoreFrame() && VulkanBackend::callbackGetSyncIndex(&backend) == 0);
        assert(backend.completeDuplicateFrame());
        backend.endCoreFrame();
        assert(VulkanBackend::callbackGetSyncIndex(&backend) == 0);
        assert(VulkanBackend::callbackGetSyncIndexMask(&backend) == 3);
        static VkFence expected;
        expected = spare.fence;
        backend.vk.waitForFences = [](VkDevice, uint32_t count, const VkFence* fence, VkBool32, uint64_t) {
            assert(count == 1 && *fence == expected);
            ++driver.waitCalls;
            driver.pending = false;
            return VK_SUCCESS;
        };
        backend.vk.resetFences = [](VkDevice, uint32_t count, const VkFence* fence) {
            assert(count == 1 && *fence == expected && !driver.pending);
            ++driver.resets;
            return VK_SUCCESS;
        };
        backend.frameSlot.inFlight = spare.inFlight = true;
        driver.pending = true;
        assert(backend.beginCoreFrame() && VulkanBackend::callbackGetSyncIndex(&backend) == 1);
        assert(!spare.inFlight && backend.frameSlot.inFlight && driver.waitCalls == 1);
        VulkanBackend::callbackWaitSyncIndex(&backend);
        assert(driver.waitCalls == 1 && backend.frameSlot.inFlight);
        backend.pendingCommandBuffers = {object<VkCommandBuffer>(703)};
        backend.pendingSignalSemaphore = object<VkSemaphore>(704);
        backend.pendingImage.waitSemaphores = {object<VkSemaphore>(705)};
        backend.vk.queueSubmit = [](VkQueue, uint32_t count, const VkSubmitInfo* info, VkFence fence) {
            assert(count == 1 && fence == expected && !driver.pending);
            assert(info->waitSemaphoreCount == 0 && info->commandBufferCount == 1 &&
                   *info->pCommandBuffers == object<VkCommandBuffer>(703));
            assert(info->signalSemaphoreCount == 1 && *info->pSignalSemaphores == object<VkSemaphore>(704));
            ++driver.submits;
            driver.pending = true;
            return VK_SUCCESS;
        };
        assert(backend.completeDuplicateFrame() && backend.completeDuplicateFrame());
        assert(driver.submits == 1 && driver.waitCalls == 2 && !spare.inFlight &&
               backend.frameSlot.inFlight && VulkanBackend::callbackGetSyncIndex(&backend) == 1);
        assert(backend.pendingImage.waitSemaphores.empty() && backend.pendingCommandBuffers.empty() &&
               !backend.pendingSignalSemaphore);
        backend.endCoreFrame();
        expected = backend.frameSlot.fence;
        assert(backend.beginCoreFrame() && VulkanBackend::callbackGetSyncIndex(&backend) == 0);
        assert(!backend.frameSlot.inFlight && driver.waitCalls == 3);
        backend.endCoreFrame();
        backend.shutdown();
        assert(!backend.device && VulkanBackend::callbackGetSyncIndexMask(&backend) == 1 &&
               VulkanBackend::callbackGetSyncIndex(&backend) == 0);
    }
    std::puts("PASS core run boundary, stable sync indices, selected fence and duplicate submission");
}

// Mock per-fence state instead of the single-slot driver's global pending
// flag; the actual production backend methods select and own every handle.
void dualNormalFrameContracts() {
    const auto prepareSpare = [](VulkanBackend& b) {
        auto& spare = b.spareFrameSlot;
        spare.pool = object<VkCommandPool>(210);
        spare.command = object<VkCommandBuffer>(211);
        spare.fence = object<VkFence>(212);
        spare.bridgeImage.image = object<VkImage>(213);
        spare.bridgeImage.memory = object<VkDeviceMemory>(214);
        spare.bridgeImage.buffer = object<AHardwareBuffer*>(215);
        spare.bridgeImage.width = b.frameSlot.bridgeImage.width;
        spare.bridgeImage.height = b.frameSlot.bridgeImage.height;
        spare.bridgeImage.allocationBytes = b.frameSlot.bridgeImage.allocationBytes;
        b.spareFramePrepared = true;
        b.setSpareFrameImported(true);
    };
    {
        VulkanBackend backend;
        setup(backend);
        assert(backend.coreSync.open(2));
        prepareSpare(backend);
        backend.bridgeWriteFenceEnabled = true;
        static VkFence fences[2];
        static VkCommandBuffer commands[2];
        static VkSemaphore writeSignals[2];
        static bool pending[2];
        static unsigned waited[2], submitted[2], lastSlot;
        static VkResult exportResult;
        fences[0] = backend.frameSlot.fence; fences[1] = backend.spareFrameSlot.fence;
        commands[0] = backend.frameSlot.command; commands[1] = backend.spareFrameSlot.command;
        pending[0] = pending[1] = false;
        waited[0] = waited[1] = submitted[0] = submitted[1] = 0;
        writeSignals[0] = writeSignals[1] = VK_NULL_HANDLE;
        exportResult = VK_SUCCESS;
        backend.vk.resetCommandBuffer = [](VkCommandBuffer cmd, VkCommandBufferResetFlags) {
            const unsigned i = cmd == commands[1] ? 1u : 0u;
            assert(cmd == commands[i] && !pending[i]);
            return VK_SUCCESS;
        };
        backend.vk.queueSubmit = [](VkQueue, uint32_t count, const VkSubmitInfo* info, VkFence fence) {
            const unsigned i = fence == fences[1] ? 1u : 0u;
            assert(count == 1 && fence == fences[i] && !pending[i] && info->commandBufferCount);
            assert(info->pCommandBuffers[info->commandBufferCount - 1] == commands[i]);
            if (info->signalSemaphoreCount)
                writeSignals[i] = info->pSignalSemaphores[info->signalSemaphoreCount - 1];
            ++submitted[i];
            lastSlot = i;
            pending[i] = true;
            return VK_SUCCESS;
        };
        backend.vk.getSemaphoreFd = [](VkDevice, const VkSemaphoreGetFdInfoKHR* info, int* fd) {
            assert(pending[lastSlot] && info->semaphore == writeSignals[lastSlot]);
            if (exportResult == VK_SUCCESS) *fd = -1;
            return exportResult;
        };
        backend.vk.waitForFences = [](VkDevice, uint32_t count, const VkFence* fence, VkBool32, uint64_t) {
            const unsigned i = *fence == fences[1] ? 1u : 0u;
            assert(count == 1 && *fence == fences[i] && pending[i]);
            ++waited[i];
            pending[i] = false;
            return VK_SUCCESS;
        };
        backend.vk.resetFences = [](VkDevice, uint32_t count, const VkFence* fence) {
            const unsigned i = *fence == fences[1] ? 1u : 0u;
            assert(count == 1 && *fence == fences[i] && !pending[i]);
            return VK_SUCCESS;
        };
        backend.vk.deviceWaitIdle = [](VkDevice) {
            pending[0] = pending[1] = false;
            return VK_SUCCESS;
        };
        int fd = 99;
        assert(backend.beginCoreFrame() && backend.submissionSlotIndex() == 0);
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true, &fd) && fd == -1);
        assert(backend.frameSlot.inFlight && pending[0] && !waited[0] && !waited[1]);
        backend.endCoreFrame();
        assert(backend.beginCoreFrame() && backend.submissionSlotIndex() == 1);
        backend.pendingImageIndex = 1;
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true, &fd) && fd == -1);
        assert(backend.frameSlot.inFlight && backend.spareFrameSlot.inFlight && pending[0] && pending[1]);
        assert(submitted[0] == 1 && submitted[1] == 1 && !waited[0] && !waited[1]);
        assert(writeSignals[0] && writeSignals[1] && writeSignals[0] != writeSignals[1]);
        backend.endCoreFrame();
        assert(backend.beginCoreFrame() && backend.submissionSlotIndex() == 0);
        assert(!pending[0] && pending[1] && waited[0] == 1 && !waited[1]);
        backend.endCoreFrame(); // no video, no rotation
        assert(backend.beginCoreFrame() && backend.submissionSlotIndex() == 0);
        assert(backend.completeDuplicateFrame());
        backend.endCoreFrame();
        assert(backend.beginCoreFrame() && backend.submissionSlotIndex() == 1);
        assert(!pending[1] && waited[1] == 1);
        // Export failure must wait this slot synchronously, never expose an
        // absent write proof, and disable subsequent export attempts.
        exportResult = VK_ERROR_OUT_OF_HOST_MEMORY;
        backend.pendingImageIndex = 1;
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true, &fd) &&
               fd == VulkanBackend::NoBridgeWriteFence);
        assert(!pending[1] && waited[1] == 2 && !backend.bridgeWriteFenceEnabled);
        backend.endCoreFrame();
        // A run that submits work but stages a later callback must preserve
        // that work's owning index instead of rotating.
        assert(backend.beginCoreFrame() && backend.submissionSlotIndex() == 0);
        assert(backend.completeDuplicateFrame());
        backend.pendingImage.waitSemaphores = {object<VkSemaphore>(216)};
        backend.endCoreFrame();
        assert(backend.beginCoreFrame() && backend.submissionSlotIndex() == 0);
        backend.pendingImage.waitSemaphores.clear();
        backend.endCoreFrame();
        backend.shutdown();
        assert(!backend.device && backend.coreSync.mask() == 1);
    }
    for (bool imported : {false, true}) {
        VulkanBackend backend;
        setup(backend);
        assert(backend.coreSync.open(2));
        if (imported) prepareSpare(backend);
        assert(backend.beginCoreFrame() && backend.completeDuplicateFrame());
        backend.endCoreFrame();
        assert(backend.beginCoreFrame() && backend.coreSync.index() == 1);
        backend.pendingImageIndex = 1;
        window(backend);
        backend.nativePresentation.setFullscreenActive(true);
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
        assert(driver.submittedCommands.back() == (imported ? backend.spareFrameSlot.command : backend.frameSlot.command));
        assert(backend.nativeSdrAcquireSlots.get(imported ? 1 : 0));
        assert(std::find(driver.submittedWaits.begin(), driver.submittedWaits.end(),
            backend.nativeSdrAcquireSlots.get(imported ? 1 : 0)) != driver.submittedWaits.end());
        assert(!backend.frameSlot.inFlight && !backend.spareFrameSlot.inFlight &&
               backend.nativeAcquireState.allIdle());
        backend.endCoreFrame();
        assert(backend.coreSync.mask() == 3);
        backend.shutdown();
    }
    {
        VulkanBackend backend;
        setup(backend);
        assert(backend.coreSync.open(2));
        assert(backend.beginCoreFrame() && backend.completeDuplicateFrame());
        backend.endCoreFrame();
        assert(backend.beginCoreFrame() && backend.coreSync.index() == 1);
        // Old image belonging to index zero cannot cross the sync boundary.
        assert(!backend.presentFrame(256, 224, 4.0F/3.0F, true));
        assert(backend.hasFatalError() && driver.submits == 0);
        backend.endCoreFrame();
        backend.shutdown();
    }
    {
        VulkanBackend backend;
        setup(backend);
        backend.pendingImage.srcQueueFamily = backend.queueFamily + 1;
        assert(!backend.presentFrame(256, 224, 4.0F/3.0F, true) && !backend.hasFatalError());
        assert(driver.submits == 1 && !driver.cachePrepares);
        backend.pendingImage.waitSemaphores = {object<VkSemaphore>(217)};
        assert(backend.presentFrame(256, 224, 4.0F/3.0F, true));
        assert(driver.cachePrepares == 1 && backend.pendingImage.waitSemaphores.empty());
        assert(!backend.presentFrame(256, 224, 4.0F/3.0F, true));
        assert(driver.cachePrepares == 1 && driver.submits == 3);
        backend.shutdown();
    }
    std::puts("PASS bounded dual-slot normal submission, selected retirement, fallback, WSI and source ownership");
}

void dualNativePresentOverlapContracts() {
#if defined(VK_EXT_swapchain_maintenance1)
    static bool pendingPresent[2];
    static unsigned presentFencesCreated, presentFencesWaited;
    for (unsigned mode = 0; mode < 8; ++mode) {
        VulkanBackend b;
        setup(b);
        assert(b.coreSync.open(2));
        auto& spare = b.spareFrameSlot;
        spare.pool = object<VkCommandPool>(210);
        spare.command = object<VkCommandBuffer>(211);
        spare.fence = object<VkFence>(212);
        spare.bridgeImage.image = object<VkImage>(213);
        spare.bridgeImage.memory = object<VkDeviceMemory>(214);
        spare.bridgeImage.buffer = object<AHardwareBuffer*>(215);
        spare.bridgeImage.width = b.frameSlot.bridgeImage.width;
        spare.bridgeImage.height = b.frameSlot.bridgeImage.height;
        spare.bridgeImage.allocationBytes = b.frameSlot.bridgeImage.allocationBytes;
        b.spareFramePrepared = true;
        b.setSpareFrameImported(true);
        b.bridgeWriteFenceEnabled = true;
        const bool temporal = mode & 1;
        const bool presentProof = (mode & 2) == 0;
        const bool invalidated = (mode & 4) != 0;
        b.nativePresentFencesEnabled = presentProof;
        if (temporal) b.nativeSlang.setPresetPath("temporal");
        window(b);
        b.nativePresentation.setFullscreenActive(true);
        pendingPresent[0] = pendingPresent[1] = false;
        presentFencesCreated = presentFencesWaited = 0;
        b.vk.createFence = [](VkDevice, const VkFenceCreateInfo*, const VkAllocationCallbacks*, VkFence* out) {
            *out = object<VkFence>(601 + presentFencesCreated++);
            return VK_SUCCESS;
        };
        b.vk.acquireNextImage = [](VkDevice, VkSwapchainKHR, uint64_t, VkSemaphore, VkFence, uint32_t* image) {
            *image = driver.presents % 2;
            return VK_SUCCESS;
        };
        b.vk.queuePresent = [](VkQueue, const VkPresentInfoKHR* p) {
            assert(driver.pending && p->pImageIndices && *p->pImageIndices < 2);
            const unsigned i = *p->pImageIndices;
            if (p->pNext) {
                const auto* info = static_cast<const VkSwapchainPresentFenceInfoEXT*>(p->pNext);
                assert(!pendingPresent[i] && *info->pFences == object<VkFence>(601 + i));
                pendingPresent[i] = true;
            }
            ++driver.presents;
            return driver.present;
        };
        b.vk.waitForFences = [](VkDevice, uint32_t n, const VkFence* f, VkBool32, uint64_t) {
            assert(n == 1);
            if (*f == object<VkFence>(6) || *f == object<VkFence>(212)) {
                assert(driver.pending);
                ++driver.waitCalls;
                driver.pending = false;
            } else {
                const unsigned i = *f == object<VkFence>(602) ? 1u : 0u;
                assert(*f == object<VkFence>(601 + i) && pendingPresent[i]);
                pendingPresent[i] = false;
                ++presentFencesWaited;
            }
            return VK_SUCCESS;
        };
        b.vk.getSemaphoreFd = [](VkDevice, const VkSemaphoreGetFdInfoKHR* info, int* fd) {
            assert(driver.pending && driver.submittedSignals.back() == info->semaphore);
            *fd = -1;
            return VK_SUCCESS;
        };
        int fd = 99;
        assert(b.beginCoreFrame() && b.submissionSlotIndex() == 0);
        assert(b.presentFrame(256, 224, 4.0F/3.0F, true, &fd) && fd == -1);
        assert(driver.waitCalls == 1 && !b.frameSlot.inFlight && b.nativeSlangUse.idle());
        assert(b.nativePresentation.hasPresentedFrame());
        b.endCoreFrame();
        if (invalidated) b.nativePresentation.invalidateFrame();
        b.beginNativeStep(); // the real step()/stepForNetplay() boundary
        assert(!b.nativePresentation.hasPresentedFrame() &&
               b.nativePresentation.hasConfirmedGeneration() == !invalidated);
        assert(b.beginCoreFrame() && b.submissionSlotIndex() == 1);
        b.pendingImageIndex = 1;
        assert(b.presentFrame(256, 224, 4.0F/3.0F, true, &fd) && fd == -1);
        const bool overlap = presentProof && !invalidated;
        assert(b.spareFrameSlot.inFlight == overlap && driver.pending == overlap);
        assert(driver.waitCalls == (overlap ? 1u : 2u));
        assert(b.nativeSlangUse.submitted() == (overlap && temporal));
        assert(b.nativePresentation.hasPresentedFrame());
        // The next shader recording must wait its owning render fence, not
        // the other slot's fence or a present-completion fence.
        if (overlap && temporal) assert(b.waitForNativeSlangFrame());
        else if (overlap) assert(b.waitForSubmissionFrame());
        assert(!b.spareFrameSlot.inFlight && !driver.pending && b.nativeSlangUse.idle());
        assert(driver.waitCalls == 2 && presentFencesWaited == 0);
        b.endCoreFrame();
        b.shutdown();
        assert(!b.device && !pendingPresent[0] && !pendingPresent[1]);
        assert(presentFencesWaited == (presentProof ? 2u : 0u));
    }
    std::puts("PASS dual native/Slang overlap requires previous confirmation and explicit present completion");
#endif
}

void coreStateAccessContracts() {
    VulkanBackend notStarted;
    assert(notStarted.prepareCoreStateAccess(false) && notStarted.prepareCoreStateAccess(true));
    for (bool changing : {false, true}) {
        VulkanBackend b;
        setup(b);
        assert(b.coreSync.open(2));
        b.spareFrameSlot.fence = object<VkFence>(712);
        b.frameSlot.inFlight = b.spareFrameSlot.inFlight = true;
        driver.pending = true;
        b.nativePresentation.didPresentFrame();
        const auto previous = b.pendingImage.image;
        b.coreSourceFormat.store(static_cast<uint32_t>(VK_FORMAT_R8G8B8A8_UNORM));
        static unsigned slotWaits;
        slotWaits = 0;
        b.vk.waitForFences = [](VkDevice, uint32_t n, const VkFence* f, VkBool32, uint64_t) {
            assert(n == 1);
            assert(*f == object<VkFence>(slotWaits == 0 ? 6 : 712));
            ++slotWaits;
            driver.pending = false;
            return VK_SUCCESS;
        };
        assert(b.prepareCoreStateAccess(changing));
        assert(slotWaits == 2 && driver.resets == 2 && b.coreSync.mask() == 3);
        assert(!b.frameSlot.inFlight && !b.spareFrameSlot.inFlight);
        assert(b.pendingImage.image == (changing ? VK_NULL_HANDLE : previous));
        assert(b.nativePresentation.hasConfirmedGeneration() != changing);
        assert(b.coreSourceFormat.load() == (changing ? 0u : uint32_t(VK_FORMAT_R8G8B8A8_UNORM)));
        // No unsubmitted command/semaphore may be consumed or invalidated by
        // an out-of-run state change.
        b.pendingCommandBuffers = {object<VkCommandBuffer>(713)};
        b.pendingSignalSemaphore = object<VkSemaphore>(714);
        b.pendingImage.waitSemaphores = {object<VkSemaphore>(715)};
        assert(!b.prepareCoreStateAccess(true));
        assert(b.pendingCommandBuffers.size() == 1 && b.pendingSignalSemaphore &&
               b.pendingImage.waitSemaphores.size() == 1);
        assert(b.prepareCoreStateAccess(false) && !driver.submits && slotWaits == 2);
        b.pendingCommandBuffers.clear();
        b.pendingSignalSemaphore = VK_NULL_HANDLE;
        b.pendingImage.waitSemaphores.clear();
        b.spareFrameSlot.fence = VK_NULL_HANDLE;
        b.shutdown();
    }
    for (bool spare : {false, true}) {
        VulkanBackend b;
        setup(b);
        b.spareFrameSlot.fence = object<VkFence>(712);
        auto& slot = spare ? b.spareFrameSlot : b.frameSlot;
        slot.inFlight = true;
        driver.pending = true;
        driver.waits = {VK_ERROR_OUT_OF_HOST_MEMORY};
        const auto source = b.pendingImage.image;
        assert(!b.prepareCoreStateAccess(true));
        assert(slot.inFlight && b.pendingImage.image == source &&
               b.hasFatalError() && !driver.resets && !driver.imageFrees);
        b.shutdown();
    }
    std::puts("PASS out-of-run state access drains both slots; staged and failed work retained");
}

void coreShutdownBoundary() {
    auto& backend = VulkanBackend::getInstance();
    auto& environment = libretrodroid::Environment::getInstance();
    libretrodroid::Video video;
    libretrodroid::TestCore core;
    libretrodroid::LibretroDroid host {&video, &core};
    for (bool vulkan : {false, true}) {
        if (vulkan) {
            setup(backend);
            assert(backend.coreSync.open(1));
        }
        const unsigned startingCalls = core.calls;
        core.quitDuringRun = true;
        bool caught = false;
        try { host.runCoreFrame(); }
        catch (libretrodroid::LibretroDroidError& error) {
            caught = true;
            assert(error.getErrorCode() == libretrodroid::ERROR_CORE_SHUTDOWN);
        }
        assert(caught && core.calls == startingCalls + 1 && environment.shutdownRequested);
        // A second frame must be rejected before calling the core or reserving work.
        caught = false;
        try { host.runCoreFrame(); }
        catch (libretrodroid::LibretroDroidError& error) {
            caught = true;
            assert(error.getErrorCode() == libretrodroid::ERROR_CORE_SHUTDOWN);
        }
        assert(caught && core.calls == startingCalls + 1 && !backend.hasFatalError());
        // Emulate the environment reset on the next game: a normal frame works.
        environment.shutdownRequested = false;
        core.quitDuringRun = false;
        host.runCoreFrame();
        assert(core.calls == startingCalls + 2);
        if (vulkan) backend.shutdown();
    }
    assert(video.mainBinds == 4);
    std::puts("PASS core shutdown reaches the managed boundary and blocks further core runs");
}

void managedBoundary() {
    auto& backend = VulkanBackend::getInstance();
    libretrodroid::Video video;
    libretrodroid::LibretroDroid host {&video};
    host.checkVulkanFrameError();
    backend.fatalFrameError = VK_ERROR_DEVICE_LOST;
    bool caught = false;
    try { host.checkVulkanFrameError(); }
    catch (libretrodroid::LibretroDroidError& error) {
        caught = true;
        assert(error.getErrorCode() == libretrodroid::ERROR_GENERIC);
    }
    assert(caught && video.mainBinds == 1 && backend.hasFatalError());
    backend.fatalFrameError = VK_SUCCESS;
    std::puts("PASS production frontend boundary raises typed managed error after returning from core");
}

namespace {
struct FakeGameTraceBackend {
    static inline bool active = false;
    static inline unsigned begins = 0, ends = 0, depth = 0;
    static bool enabled() noexcept { return active; }
    static void begin(const char*) noexcept { ++begins; ++depth; }
    static void end() noexcept { assert(depth > 0); ++ends; --depth; }
};

void softwareCanonicalHistoryContracts() {
    using Canonical = libretrodroid::SoftwareVulkanCanonicalImage;
    static_assert(!std::is_copy_constructible_v<Canonical>);
    static unsigned creates, destroys, allocates, frees, failure;
    static VkDeviceSize allocationSize;
    static VkFormat expected;
    static VkFormatFeatureFlags features;
    static uint32_t memoryBits;
    Canonical::Dispatch d{};
    d.create = [](VkDevice, const VkImageCreateInfo* info, const VkAllocationCallbacks*, VkImage* image) {
        assert(info->format == expected && info->extent.depth == 1 && info->mipLevels == 1);
        assert(info->usage == (VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT |
            VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT));
        if (failure == 1 || failure == 4) {
            *image = object<VkImage>(799); // failure output is not owned
            return failure == 4 ? VK_ERROR_DEVICE_LOST : VK_ERROR_OUT_OF_DEVICE_MEMORY;
        }
        *image = object<VkImage>(701); ++creates; return VK_SUCCESS;
    };
    d.destroy = [](VkDevice, VkImage image, const VkAllocationCallbacks*) {
        assert(image == object<VkImage>(701)); ++destroys;
    };
    d.requirements = [](VkDevice, VkImage, VkMemoryRequirements* req) {
        req->size = allocationSize; req->memoryTypeBits = memoryBits; req->alignment = 256;
    };
    d.memoryProperties = [](VkPhysicalDevice, VkPhysicalDeviceMemoryProperties* props) {
        props->memoryTypeCount = 3;
        props->memoryTypes[0].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT;
        props->memoryTypes[1].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
        props->memoryTypes[2].propertyFlags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
    };
    d.formatProperties = [](VkPhysicalDevice, VkFormat f, VkFormatProperties* p) {
        assert(f == expected); p->optimalTilingFeatures = features;
    };
    d.allocate = [](VkDevice, const VkMemoryAllocateInfo* alloc, const VkAllocationCallbacks*, VkDeviceMemory* memory) {
        assert(alloc->allocationSize == allocationSize && alloc->memoryTypeIndex == 1);
        if (failure == 2 || failure == 5) {
            *memory = object<VkDeviceMemory>(799); // failure output is not owned
            return failure == 5 ? VK_ERROR_DEVICE_LOST : VK_ERROR_OUT_OF_DEVICE_MEMORY;
        }
        *memory = object<VkDeviceMemory>(702); ++allocates; return VK_SUCCESS;
    };
    d.free = [](VkDevice, VkDeviceMemory memory, const VkAllocationCallbacks*) {
        assert(memory == object<VkDeviceMemory>(702) && destroys == creates); ++frees;
    };
    d.bind = [](VkDevice, VkImage image, VkDeviceMemory memory, VkDeviceSize offset) {
        assert(image == object<VkImage>(701) && memory == object<VkDeviceMemory>(702) && !offset);
        return failure == 3 ? VK_ERROR_DEVICE_LOST : VK_SUCCESS;
    };
    auto reset = [&](VkFormat format) {
        creates = destroys = allocates = frees = failure = 0;
        allocationSize = 1024*1024; expected = format; memoryBits = 7;
        features = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT |
            VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT | VK_FORMAT_FEATURE_TRANSFER_SRC_BIT | VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
    };
    auto physical = object<VkPhysicalDevice>(703);
    auto device = object<VkDevice>(704);
    for (const auto format : {VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_A2B10G10R10_UNORM_PACK32,
            VK_FORMAT_R16G16B16A16_SFLOAT}) {
        reset(format);
        Canonical image;
        assert(!image.ensure(physical,device,d,256,384,format,Canonical::maxBytes,false));
        assert(image.ensure(physical,device,d,256,384,format,Canonical::maxBytes,true));
        assert(image.image() && image.bytes()==allocationSize && image.format()==format);
        assert(image.lastResult() == VK_SUCCESS);
        assert(image.ensure(physical,device,d,256,384,format,Canonical::maxBytes,true) && creates==1);
        assert(!image.ensure(physical,device,d,128,192,format,Canonical::maxBytes,false));
        assert(!image.close(false) && destroys==0 && frees==0);
        assert(image.ensure(physical,device,d,128,192,format,Canonical::maxBytes,true));
        assert(creates==2 && destroys==1 && allocates==2 && frees==1);
        assert(image.close(true) && image.close(true));
        assert(creates==destroys && allocates==frees && !image.image());
    }
    for (unsigned fail=1;fail<=5;++fail) {
        reset(VK_FORMAT_R8G8B8A8_UNORM); failure=fail;
        Canonical image;
        assert(!image.ensure(physical,device,d,256,384,expected,Canonical::maxBytes,true));
        assert(image.lastResult() == (fail >= 3 ? VK_ERROR_DEVICE_LOST : VK_ERROR_OUT_OF_DEVICE_MEMORY));
        assert(!image.image() && creates==destroys && allocates==frees);
        failure = 0;
        assert(image.ensure(physical,device,d,256,384,expected,Canonical::maxBytes,true));
        assert(image.lastResult() == VK_SUCCESS);
        assert(image.close(true) && creates==destroys && allocates==frees);
    }
    for (unsigned reject=0;reject<4;++reject) {
        reset(VK_FORMAT_R8G8B8A8_UNORM);
        if (reject==0) features &= ~VK_FORMAT_FEATURE_TRANSFER_SRC_BIT;
        if (reject==1) memoryBits=1;
        if (reject==2) allocationSize=Canonical::maxBytes+1;
        Canonical image;
        assert(!image.ensure(physical,device,d,256,384,expected,
            reject==3 ? 100u : Canonical::maxBytes,true));
        assert(!image.image() && creates==destroys && allocates==frees);
    }
    std::puts("PASS canonical history image usage, format, actual allocation budget and retired resizing");
}

void nativePresentDeviceLossBeforeFenceWait() {
    for (bool presentFences : {false, true}) {
        for (bool previousError : {false, true}) {
            VulkanBackend backend;
            setup(backend);
            backend.nativePresentFencesEnabled = presentFences;
            assert(backend.nativeAcquireState.markAcquired(0));
            backend.nativeAcquireState.markSubmitted(0);
            backend.frameSlot.inFlight = true;
            if (previousError)
                backend.fatalFrameError = VK_ERROR_OUT_OF_HOST_MEMORY;
            backend.recordNativePresentResult(0, VK_ERROR_DEVICE_LOST);
            assert(backend.hasFatalError());
            assert(backend.getFatalError() == (previousError ?
                VK_ERROR_OUT_OF_HOST_MEMORY : VK_ERROR_DEVICE_LOST));
            assert(backend.nativeAcquireState.allIdle());
            assert(!backend.waitForSlotFrame(backend.frameSlot));
            assert(driver.waitCalls == 0 && backend.frameSlot.inFlight);
        }
    }
    std::puts("PASS present device loss is latched before render fence wait regardless of present-fence support");
}

void softwareMappedConsumerAdmission() {
    // All admission inputs are independent: a Vulkan device created by
    // probing must not turn a normal GLES producer fence into a CPU wait.
    for (unsigned bits = 0; bits < 128; ++bits) {
        VulkanBackend backend;
        setup(backend);
        backend.softwarePresentation = (bits & 1u) != 0;
        if (bits & 2u) window(backend);
        if (bits & 4u) backend.nativeSlang.setPresetPath("preset");
        backend.nativeSdrDisabled = (bits & 8u) != 0;
        backend.shutdownReady = (bits & 16u) != 0;
        backend.fatalFrameError = (bits & 32u) ? VK_ERROR_DEVICE_LOST : VK_SUCCESS;
        const bool compatible = (bits & 64u) != 0;
        const bool expected = (bits & 7u) == 7u && !(bits & 56u) && compatible;
        assert(backend.softwareMappedConsumerActive(true, compatible) == expected);
        assert(!backend.softwareMappedConsumerActive(false, compatible));
    }
    std::puts("PASS software mapped consumer only waits for actual compatible WSI output");
}

void softwareVulkanTransferContracts() {
    using C = libretrodroid::SoftwareVulkanTransferContract;
    constexpr int packed = RETRO_PIXEL_FORMAT_HDR10_2101010;
    constexpr int hlg = RETRO_PIXEL_FORMAT_HLG_2101010;
    constexpr int fp16 = RETRO_PIXEL_FORMAT_SCRGB_RGBA16F;
    constexpr int rgba8 = RETRO_PIXEL_FORMAT_XRGB8888;
    constexpr int rgb565 = RETRO_PIXEL_FORMAT_RGB565;
    for (unsigned bits = 0; bits < 64; ++bits) {
        const unsigned accepted = bits & 42u;
        assert(C::verify(1,packed,packed,bits,false) ==
            (accepted == 2u && (bits & 1u) ? 1u : C::invalid));
        assert(C::verify(2,packed,hlg,bits,false) ==
            (accepted == 32u && (bits & 16u) ? 2u : C::invalid));
        assert(C::verify(3,fp16,fp16,bits,false) ==
            (accepted == 8u && (bits & 4u) ? 3u : C::invalid));
        assert(C::verify(0,rgba8,rgba8,bits,false) == (!accepted ? 0u : C::invalid));
        assert(C::verify(0,rgb565,RETRO_PIXEL_FORMAT_0RGB1555,bits,false) ==
            (!accepted ? 0u : C::invalid));
        assert(C::verify(0,-100,rgba8,bits,true) == (!accepted ? 0u : C::invalid));
        assert(C::verify(1,packed,hlg,bits,false) == C::invalid);
        assert(C::verify(2,packed,packed,bits,false) == C::invalid);
        assert(C::verify(3,rgba8,fp16,bits,false) == C::invalid);
        assert(C::verify(0,rgba8,rgb565,bits,false) == C::invalid);
        assert(C::verify(1,packed,packed,bits,true) == C::invalid);
    }
    std::puts("PASS software Vulkan transfer ABI and exclusive current HDR acceptance");
}

void softwareImportMemoryTypeContracts() {
    using Import = libretrodroid::SoftwareVulkanImportedImage;
    const VkMemoryPropertyFlags flags[] = {
        0, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT,
        VK_MEMORY_PROPERTY_PROTECTED_BIT, VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT,
        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_PROTECTED_BIT,
        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT,
        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
    };
    for (auto a : flags) for (auto b : flags) for (auto c : flags) {
        VkPhysicalDeviceMemoryProperties properties{};
        properties.memoryTypeCount = 3;
        properties.memoryTypes[0].propertyFlags = a;
        properties.memoryTypes[1].propertyFlags = b;
        properties.memoryTypes[2].propertyFlags = c;
        for (uint32_t bits = 0; bits < 8; ++bits) {
            uint32_t expected = VK_MAX_MEMORY_TYPES;
            int bestRank = 0;
            for (uint32_t i = 0; i < 3; ++i) {
                const auto f = properties.memoryTypes[i].propertyFlags;
                const int rank = !(bits & (1u << i)) ||
                    (f & (VK_MEMORY_PROPERTY_PROTECTED_BIT | VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT))
                    ? 0 : (f & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) ? 2 : 1;
                if (rank > bestRank) { bestRank = rank; expected = i; }
            }
            assert(Import::selectMemoryType(properties,bits) == expected);
        }
    }
    VkPhysicalDeviceMemoryProperties properties{};
    properties.memoryTypeCount = VK_MAX_MEMORY_TYPES + 1;
    properties.memoryTypes[31].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    assert(Import::selectMemoryType(properties,1u << 31) == 31u);
    properties.memoryTypeCount = 0;
    assert(Import::selectMemoryType(properties,~0u) == VK_MAX_MEMORY_TYPES);
    std::puts("PASS software AHB memory type rejects protected/lazy allocations");
}

void softwareVulkanImportContracts() {
    using namespace libretrodroid;
    static_assert(!std::is_copy_constructible_v<SoftwareVulkanImportedImage>);
    const auto rgb = SoftwareVulkanSourceFormat::forPixelFormat(RETRO_PIXEL_FORMAT_RGB565);
    const auto xrgb = SoftwareVulkanSourceFormat::forPixelFormat(RETRO_PIXEL_FORMAT_XRGB8888);
    const auto fp16 = SoftwareVulkanSourceFormat::forPixelFormat(RETRO_PIXEL_FORMAT_SCRGB_RGBA16F);
    assert(rgb.vk == VK_FORMAT_R5G6B5_UNORM_PACK16 && rgb.bytes == 2);
    assert(xrgb.vk == VK_FORMAT_R8G8B8A8_UNORM && xrgb.bytes == 4);
    assert(xrgb.components.r == VK_COMPONENT_SWIZZLE_B && xrgb.components.g == VK_COMPONENT_SWIZZLE_G &&
           xrgb.components.b == VK_COMPONENT_SWIZZLE_R && xrgb.components.a == VK_COMPONENT_SWIZZLE_ONE);
    assert(fp16.vk == VK_FORMAT_R16G16B16A16_SFLOAT && fp16.bytes == 8);
    const auto pq = SoftwareVulkanSourceFormat::forPixelFormat(RETRO_PIXEL_FORMAT_HDR10_2101010);
    assert(pq.ahb == AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM &&
           pq.vk == VK_FORMAT_A2B10G10R10_UNORM_PACK32 && pq.bytes == 4);
    assert(pq.components.r == VK_COMPONENT_SWIZZLE_B && pq.components.g == VK_COMPONENT_SWIZZLE_G &&
           pq.components.b == VK_COMPONENT_SWIZZLE_R && pq.components.a == VK_COMPONENT_SWIZZLE_ONE);
    assert(!SoftwareVulkanSourceFormat::forPixelFormat(RETRO_PIXEL_FORMAT_XRGB2101010).bytes);
    const auto gles = SoftwareVulkanSourceFormat::forPixelFormat(SoftwareVulkanSourceFormat::GlesRgba8);
    assert(gles.ahb == AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM &&
           gles.vk == VK_FORMAT_R8G8B8A8_UNORM && gles.bytes == 4);
    assert(gles.components.r == VK_COMPONENT_SWIZZLE_R && gles.components.g == VK_COMPONENT_SWIZZLE_G &&
           gles.components.b == VK_COMPONENT_SWIZZLE_B && gles.components.a == VK_COMPONENT_SWIZZLE_ONE);

    static unsigned failure, creates, allocs, binds, views, destroyedImages, freedMemory, destroyedViews;
    static VkFormat expectedFormat;
    static VkComponentMapping expectedComponents;
    static VkDeviceSize allocationSize;
    static uint32_t memoryBits;
    static bool importable, sampled, linear, importedSampled, importedLinear;
    const auto physical = object<VkPhysicalDevice>(510);
    const auto device = object<VkDevice>(511);
    const auto buffer = object<AHardwareBuffer*>(512);
    SoftwareVulkanImportDispatch d{};
    d.properties = [](VkDevice, const AHardwareBuffer*, VkAndroidHardwareBufferPropertiesANDROID* props) {
        auto* format = static_cast<VkAndroidHardwareBufferFormatPropertiesANDROID*>(props->pNext);
        assert(format && format->sType == VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID);
        format->format = expectedFormat;
        format->formatFeatures = (importedSampled ? VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT : 0u) |
            (importedLinear ? VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT : 0u);
        props->allocationSize = allocationSize;
        props->memoryTypeBits = memoryBits;
        return failure == 1 ? VK_ERROR_DEVICE_LOST : VK_SUCCESS;
    };
    d.formatProperties = [](VkPhysicalDevice, VkFormat format, VkFormatProperties* p) {
        assert(format == expectedFormat);
        p->optimalTilingFeatures = (sampled ? VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT : 0u) |
            (linear ? VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT : 0u);
    };
    d.imageProperties = [](VkPhysicalDevice, const VkPhysicalDeviceImageFormatInfo2* q, VkImageFormatProperties2* p) {
        assert(q->format == expectedFormat && q->usage == VK_IMAGE_USAGE_SAMPLED_BIT);
        const auto* ext = static_cast<const VkPhysicalDeviceExternalImageFormatInfo*>(q->pNext);
        assert(ext->handleType == VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID);
        auto* result = static_cast<VkExternalImageFormatProperties*>(p->pNext);
        result->externalMemoryProperties.externalMemoryFeatures =
            importable ? VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT : 0;
        result->externalMemoryProperties.compatibleHandleTypes = ext->handleType;
        p->imageFormatProperties.maxExtent = {4096,4096,1};
        p->imageFormatProperties.maxMipLevels = p->imageFormatProperties.maxArrayLayers = 1;
        p->imageFormatProperties.sampleCounts = VK_SAMPLE_COUNT_1_BIT;
        return VK_SUCCESS;
    };
    d.memoryProperties = [](VkPhysicalDevice, VkPhysicalDeviceMemoryProperties* p) {
        p->memoryTypeCount = 2;
        p->memoryTypes[1].propertyFlags = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    };
    d.createImage = [](VkDevice, const VkImageCreateInfo* info, const VkAllocationCallbacks*, VkImage* image) {
        assert(info->format == expectedFormat && info->usage == VK_IMAGE_USAGE_SAMPLED_BIT);
        assert(info->extent.width == 256 && info->extent.height == 384 && info->initialLayout == VK_IMAGE_LAYOUT_UNDEFINED);
        if (failure == 2 || failure == 6) {
            *image = object<VkImage>(599);
            return failure == 6 ? VK_ERROR_DEVICE_LOST : VK_ERROR_OUT_OF_DEVICE_MEMORY;
        }
        if (failure == 9) { *image = VK_NULL_HANDLE; return VK_SUCCESS; }
        ++creates; *image = object<VkImage>(513); return VK_SUCCESS;
    };
    d.allocateMemory = [](VkDevice, const VkMemoryAllocateInfo* info, const VkAllocationCallbacks*, VkDeviceMemory* memory) {
        assert(info->allocationSize == allocationSize && info->memoryTypeIndex == 1);
        const auto* dedicated = static_cast<const VkMemoryDedicatedAllocateInfo*>(info->pNext);
        assert(dedicated->image == object<VkImage>(513));
        const auto* imported = static_cast<const VkImportAndroidHardwareBufferInfoANDROID*>(dedicated->pNext);
        assert(imported->buffer == object<AHardwareBuffer*>(512));
        if (failure == 3 || failure == 7) {
            *memory = object<VkDeviceMemory>(599);
            return failure == 7 ? VK_ERROR_DEVICE_LOST : VK_ERROR_OUT_OF_DEVICE_MEMORY;
        }
        if (failure == 10) { *memory = VK_NULL_HANDLE; return VK_SUCCESS; }
        ++allocs; *memory = object<VkDeviceMemory>(514); return VK_SUCCESS;
    };
    d.bindMemory = [](VkDevice, VkImage image, VkDeviceMemory memory, VkDeviceSize offset) {
        assert(image == object<VkImage>(513) && memory == object<VkDeviceMemory>(514) && !offset);
        ++binds;
        return failure == 4 ? VK_ERROR_DEVICE_LOST : VK_SUCCESS;
    };
    d.createView = [](VkDevice, const VkImageViewCreateInfo* info, const VkAllocationCallbacks*, VkImageView* view) {
        assert(info->format == expectedFormat && info->image == object<VkImage>(513));
        assert(info->components.r == expectedComponents.r && info->components.g == expectedComponents.g &&
               info->components.b == expectedComponents.b && info->components.a == expectedComponents.a);
        if (failure == 5 || failure == 8) {
            *view = object<VkImageView>(599);
            return failure == 8 ? VK_ERROR_DEVICE_LOST : VK_ERROR_OUT_OF_DEVICE_MEMORY;
        }
        if (failure == 11) { *view = VK_NULL_HANDLE; return VK_SUCCESS; }
        ++views; *view = object<VkImageView>(515); return VK_SUCCESS;
    };
    d.destroyView = [](VkDevice, VkImageView view, const VkAllocationCallbacks*) {
        assert(view == object<VkImageView>(515)); ++destroyedViews;
    };
    d.destroyImage = [](VkDevice, VkImage image, const VkAllocationCallbacks*) {
        assert(image == object<VkImage>(513) && destroyedViews == views); ++destroyedImages;
    };
    d.freeMemory = [](VkDevice, VkDeviceMemory memory, const VkAllocationCallbacks*) {
        assert(memory == object<VkDeviceMemory>(514) && destroyedImages == creates); ++freedMemory;
    };
    auto reset = [&](SoftwareVulkanSourceFormat f) {
        failure = creates = allocs = binds = views = destroyedImages = freedMemory = destroyedViews = 0;
        driver = {}; sourceAcquires = 0;
        expectedFormat = f.vk; expectedComponents = f.components;
        sourceDesc = {256,384,1,f.ahb,AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE,272};
        allocationSize = VkDeviceSize(272) * 384 * f.bytes + 4096;
        memoryBits = 3; importable = sampled = linear = importedSampled = importedLinear = true;
    };
    for (const int pixel : {RETRO_PIXEL_FORMAT_RGB565, RETRO_PIXEL_FORMAT_XRGB8888,
            RETRO_PIXEL_FORMAT_HDR10_2101010, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F}) {
        const auto format = SoftwareVulkanSourceFormat::forPixelFormat(pixel);
        reset(format);
        SoftwareVulkanImportedImage image;
        assert(image.open(physical, device, d, buffer, pixel,256,384,272*format.bytes,allocationSize) == VK_SUCCESS);
        assert(image.image() && image.view() && image.format() == format.vk && image.allocationBytes() == allocationSize);
        const size_t pitch = 272 * format.bytes;
        assert(image.matches(buffer,pixel,256,384,pitch));
        assert(!image.matches(nullptr,pixel,256,384,pitch));
        assert(!image.matches(buffer,pixel == RETRO_PIXEL_FORMAT_RGB565 ?
            RETRO_PIXEL_FORMAT_XRGB8888 : RETRO_PIXEL_FORMAT_RGB565,256,384,pitch));
        assert(!image.matches(buffer,pixel,255,384,pitch));
        assert(!image.matches(buffer,pixel,256,383,pitch));
        assert(!image.matches(buffer,pixel,256,384,pitch+format.bytes));
        VkImageMemoryBarrier acquire{}, release{};
        assert(!image.beginRead(2,false,acquire));
        assert(!image.beginRead(VK_QUEUE_FAMILY_IGNORED,true,acquire));
        assert(image.beginRead(2,true,acquire));
        assert(acquire.srcQueueFamilyIndex == VK_QUEUE_FAMILY_FOREIGN_EXT && acquire.dstQueueFamilyIndex == 2);
        assert(acquire.oldLayout == VK_IMAGE_LAYOUT_GENERAL && acquire.newLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        assert(!image.close() && !image.retireRead(true));
        assert(image.endRead(release));
        assert(release.srcQueueFamilyIndex == 2 && release.dstQueueFamilyIndex == VK_QUEUE_FAMILY_FOREIGN_EXT);
        assert(release.newLayout == VK_IMAGE_LAYOUT_GENERAL);
        assert(!image.close() && !image.retireRead(false) && !image.beginRead(2,true,acquire));
        assert(image.retireRead(true));
        assert(image.beginRead(2,true,acquire));
        assert(image.retireRead(false,true)); // discarded recording
        assert(image.close() && image.close() && !image.image());
        assert(!image.matches(buffer,pixel,256,384,pitch));
        assert(sourceAcquires == 1 && driver.bufferFrees == 1 && destroyedViews == 1 && destroyedImages == 1 && freedMemory == 1);
    }
    // Shutdown can destroy after proven idle/loss, even when shader
    // recording never reached the foreign release barrier. It must not
    // authorize normal producer reuse on the same incomplete ledger.
    for (bool recordedRelease : {false, true}) {
        reset(xrgb);
        SoftwareVulkanImportedImage image;
        assert(image.closeAfterDeviceRetired(false));
        assert(image.open(physical,device,d,buffer,RETRO_PIXEL_FORMAT_XRGB8888,
                          256,384,1088,allocationSize) == VK_SUCCESS);
        VkImageMemoryBarrier acquire{}, release{};
        assert(image.beginRead(2,true,acquire));
        if (recordedRelease) assert(image.endRead(release));
        assert(!image.close() && !image.closeAfterDeviceRetired(false));
        if (!recordedRelease) assert(!image.retireRead(true));
        assert(!destroyedImages && !freedMemory && !destroyedViews && !driver.bufferFrees);
        assert(image.closeAfterDeviceRetired(true));
        assert(!image.image() && !image.view() && !image.buffer());
        assert(sourceAcquires == 1 && driver.bufferFrees == 1 &&
               destroyedImages == 1 && freedMemory == 1 && destroyedViews == 1);
        assert(image.closeAfterDeviceRetired(false) && image.close());
        assert(!image.beginRead(2,true,acquire));
    }
    // GPU-only inputs do not promise a linear CPU pitch, and must have
    // been allocated as color-output + sampled images. Keep RGBA order.
    for (unsigned bad=0;bad<4;++bad) {
        reset(gles);
        sourceDesc.stride=0;
        sourceDesc.usage |= AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT;
        size_t pitch=0;
        if (bad==1) sourceDesc.usage &= ~AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT;
        if (bad==2) pitch=1024;
        if (bad==3) sourceDesc.usage |= AHARDWAREBUFFER_USAGE_PROTECTED_CONTENT;
        SoftwareVulkanImportedImage image;
        const auto result = image.open(physical,device,d,buffer,SoftwareVulkanSourceFormat::GlesRgba8,
            256,384,pitch,allocationSize);
        if (!bad) {
            assert(result==VK_SUCCESS);
            assert(image.matches(buffer,SoftwareVulkanSourceFormat::GlesRgba8,256,384,0));
            assert(!image.matches(buffer,RETRO_PIXEL_FORMAT_XRGB8888,256,384,0));
            assert(!image.matches(buffer,SoftwareVulkanSourceFormat::GlesRgba8,256,384,1024));
            VkImageMemoryBarrier acquire{},release{};
            assert(!image.beginRead(2,false,acquire));
            assert(image.beginRead(2,true,acquire) && image.endRead(release));
            assert(!image.close() && image.retireRead(true) && image.close());
        } else {
            assert(result!=VK_SUCCESS && !sourceAcquires && !creates);
        }
    }
    for (unsigned fail=1; fail<=11; ++fail) {
        reset(xrgb); failure=fail;
        SoftwareVulkanImportedImage image;
        const auto result = image.open(physical,device,d,buffer,RETRO_PIXEL_FORMAT_XRGB8888,256,384,1088,allocationSize);
        assert(result == (fail == 1 || fail == 4 || (fail >= 6 && fail <= 8) ?
            VK_ERROR_DEVICE_LOST : fail >= 9 ? VK_ERROR_INITIALIZATION_FAILED : VK_ERROR_OUT_OF_DEVICE_MEMORY));
        assert(!image.image() && !image.view() && !image.allocationBytes());
        assert(sourceAcquires == driver.bufferFrees && destroyedImages == creates &&
               freedMemory == allocs && destroyedViews == views);
        failure = 0;
        assert(image.open(physical,device,d,buffer,RETRO_PIXEL_FORMAT_XRGB8888,256,384,1088,allocationSize) == VK_SUCCESS);
        assert(image.close() && sourceAcquires == driver.bufferFrees &&
               destroyedImages == creates && freedMemory == allocs && destroyedViews == views);
    }
    // Budget-only rejection is distinguishable from unsupported import
    // formats and does not acquire an AHB or create a Vulkan handle.
    for (unsigned mode=0;mode<4;++mode) {
        reset(xrgb);
        if (mode==1) importable=false;
        if (mode==2) failure=1;
        if (mode==3) allocationSize=0;
        SoftwareVulkanImportedImage image;
        VkDeviceSize required=999;
        const auto result=image.open(physical,device,d,buffer,RETRO_PIXEL_FORMAT_XRGB8888,
            256,384,1088,1,&required);
        assert(result!=VK_SUCCESS && !sourceAcquires && !creates);
        assert(required==(mode==0 ? allocationSize : 0));
        if (mode==0) {
            assert(image.open(physical,device,d,buffer,RETRO_PIXEL_FORMAT_XRGB8888,
                256,384,1088,required)==VK_SUCCESS);
            assert(image.close() && sourceAcquires==driver.bufferFrees);
        }
    }
    for (unsigned bad=0;bad<9;++bad) {
        reset(xrgb);
        if (bad==0) sourceDesc.stride=255;
        if (bad==1) sourceDesc.usage |= AHARDWAREBUFFER_USAGE_PROTECTED_CONTENT;
        if (bad==2) importable=false;
        if (bad==3) sampled=false;
        if (bad==4) memoryBits=4;
        if (bad==5) allocationSize=0;
        if (bad==6) linear=false;
        if (bad==7) importedSampled=false;
        if (bad==8) importedLinear=false;
        SoftwareVulkanImportedImage image;
        assert(image.open(physical,device,d,buffer,RETRO_PIXEL_FORMAT_XRGB8888,256,384,1088,allocationSize) != VK_SUCCESS);
        assert(!sourceAcquires && !creates);
    }
    std::puts("PASS software Vulkan AHB format, import admission, foreign ownership and partial-failure retirement");
}

void traceScopeContracts() {
    using Scope = libretrodroid::BasicGameTraceScope<FakeGameTraceBackend>;
    { Scope disabled("disabled"); }
    assert(FakeGameTraceBackend::begins == 0 && FakeGameTraceBackend::ends == 0);
    FakeGameTraceBackend::active = true;
    {
        Scope outer("outer");
        try {
            Scope inner("inner");
            throw std::runtime_error("test unwind");
        } catch (const std::runtime_error&) {
            assert(FakeGameTraceBackend::depth == 1);
        }
        FakeGameTraceBackend::active = false;
    }
    assert(FakeGameTraceBackend::begins == 2 && FakeGameTraceBackend::ends == 2);
    assert(FakeGameTraceBackend::depth == 0);
    assert(libretrodroid::traceGameCall("host return", [] { return 42; }) == 42);
    std::puts("PASS opt-in native trace scopes balance on exception and tracing toggle");
}
}

int main() {
    traceScopeContracts();
    nativePresentDeviceLossBeforeFenceWait();
    softwareMappedConsumerAdmission();
    softwareVulkanTransferContracts();
    softwareImportMemoryTypeContracts();
    softwareVulkanImportContracts();
    softwareCanonicalHistoryContracts();
    frameSlotAllocationContracts();
    bridgeBudgetAdmissionContracts();
    slotFenceAndClearContracts();
    dualSlotRetirementContracts();
    lazySpareAllocationContracts();
    slotRetirementPreflightContracts();
    timeoutsPreserveWork();
    errorsStopWorkAndResize();
    bridgeContextReplacementRetires();
    bridgeImportFailureLatches();
    resetAndSubmitFailures();
    safeCallbackAndTeardown();
    nativeSurfacePolicyAndSuccess();
    adaptiveWsiDepthContracts();
    earlyNativePresentContracts();
    wsiAcquireSlotContracts();
    abandonedWsiAcquireContracts();
    nativePresentFenceContracts();
    nativeSlangHistoryContracts();
    filteredPresetSwitchRetainsSwapchain();
    nativeWsiAcknowledgementContracts();
    nativeWsiMissRevokesPresentedStatus();
    scrgbSurfaceContracts();
    nativeFrameTransferEvidenceContracts();
    borrowedCoreSourceContracts();
    retainedCoreLeaseContracts();
    reusableSubmitStorage();
    readFenceQueueContracts();
    writeFenceQueueContracts();
    duplicateFrameContracts();
    coreSyncIndexContracts();
    dualNormalFrameContracts();
    dualNativePresentOverlapContracts();
    coreStateAccessContracts();
    managedBoundary();
    coreShutdownBoundary();
    std::puts("PASS production Vulkan synchronization and presentation fault regression");
}
