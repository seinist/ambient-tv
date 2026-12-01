// SPDX-License-Identifier: GPL-3.0-or-later
// Execute the unmodified production attachVulkanFrame and handleVideoRefresh
// bodies against controlled bridge allocation/import and source metadata.
// GPU rendering is tested separately on EGL.
#include "ambientgametrace.h"
using libretrodroid::traceGameCall;
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <fcntl.h>
#include <unistd.h>
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <initializer_list>
#include "libretro/libretro-common/include/libretro.h"

// Vulkan's stable VkFormat numeric ABI; no Vulkan device is used in this API test.
constexpr uint32_t VK_FORMAT_A2R10G10B10_UNORM_PACK32 = 58;
constexpr uint32_t VK_FORMAT_A2B10G10R10_UNORM_PACK32 = 64;
constexpr uint32_t VK_FORMAT_R16G16B16A16_SFLOAT = 97;
static unsigned glFinishes = 0;
void glFinish() { ++glFinishes; }
#define LOGW(...) ((void)0)

struct Environment {
    unsigned handshake = 0;
    int pixelFormat = RETRO_PIXEL_FORMAT_XRGB8888;
    static Environment& getInstance() { static Environment value; return value; }
    unsigned getHdrSourceStatus() const { return handshake; }
    int getDeclaredPixelFormat() const { return pixelFormat; }
    int getPixelFormat() const {
        return pixelFormat == RETRO_PIXEL_FORMAT_HLG_2101010 ? RETRO_PIXEL_FORMAT_HDR10_2101010 : pixelFormat;
    }
};

struct VulkanBackend {
    static constexpr int NoBridgeWriteFence = -2;
    unsigned format = 0, width = 256, height = 240, submissions = 0;
    bool bridgeAccepted = true, frameConfirmed = false, fatal = false;
    bool fp16 = false, allocationAccepted = true, fallbackAllocationAccepted = true;
    bool disableFails = false;
    bool readFenceSupported = false, readFenceAccepted = false, readFenceFatal = false;
    bool writeFenceSupported = false;
    int writeFenceResult = 43;
    unsigned writeExports = 0;
    unsigned drains = 0, allocations = 0, disables = 0, rejections = 0, fenceImports = 0, duplicates = 0;
    static VulkanBackend& getInstance() { static VulkanBackend value; return value; }
    unsigned getCoreSourceFormat() const { return format; }
    unsigned getFrameBufferWidth() const { return width; }
    unsigned getFrameBufferHeight() const { return height; }
    bool hasFatalError() const { return fatal; }
    bool canImportBridgeReadFence() const { return readFenceSupported; }
    bool importBridgeReadFence(int fd) {
        ++fenceImports;
        assert(fd == -1 || fd == 42);
        if (readFenceFatal) fatal = true;
        return fd >= 0 && readFenceAccepted && !fatal;
    }
    bool primaryDeferred = false, primaryReleaseEligible = false, directWithoutBridge = false;
    unsigned primaryDrops = 0, materializations = 0;
    unsigned retainedWidth = 0, retainedHeight = 0;
    bool primaryBridgeDeferred() const { return primaryDeferred; }
    bool canReleasePrimaryBridge() const { return primaryReleaseEligible && !primaryDeferred && !fatal; }
    bool releasePrimaryBridgeForNative() {
        assert(canReleasePrimaryBridge());
        primaryDeferred = true;
        spareImported = sparePrepared = false;
        sparePreparationDeferred = dual;
        ++primaryDrops;
        return true;
    }
    bool canPresentWithoutPrimary(unsigned, unsigned, bool compatible) {
        return primaryDeferred && compatible && directWithoutBridge && !fatal;
    }
    bool waitForPublishedBridge() {
        if (fatal) return false;
        if (primaryDeferred) {
            primaryDeferred = false;
            width = retainedWidth; height = retainedHeight;
            ++materializations;
            ++allocations;
        }
        return true;
    }
    void* getFrameBuffer() { return primaryDeferred ? nullptr : this; }
    uint64_t getFrameBufferAllocationBytes() const { return fp16 ? 8192 : 4096; }
    unsigned spareIdentity = 0, spareEnsures = 0, spareReleases = 0;
    bool dual = false, spareImported = false, writeWaitAccepted = true;
    unsigned coreIndex = 0, cpuWriteWaits = 0;
    bool writePending = false, eglWaitQueued = false;
    bool hiddenBridgeAllowed = false, deferredWrite = false;
    unsigned deferredWrites = 0;
    bool deferHiddenBridgeRead(bool pictureCompatible) {
        if (!hiddenBridgeAllowed || !pictureCompatible || fatal) return false;
        deferredWrite = true;
        ++deferredWrites;
        return true;
    }
    bool nativeAllocationEligible = false, sparePreparationDeferred = false;
    bool deferSparePreparation(bool compatible) const { return compatible && nativeAllocationEligible && !fatal; }
    void setSparePreparationDeferred(bool deferred) { sparePreparationDeferred = deferred; }
    bool takeDeferredSparePreparation(bool compatible) {
        if (!sparePreparationDeferred || deferSparePreparation(compatible)) return false;
        sparePreparationDeferred = false;
        return dual && !spareImported && !fatal;
    }
    bool wantsSpareFrame() const { return dual; }
    void setSpareFrameImported(bool imported) { spareImported = imported && sparePrepared; }
    unsigned submissionSlotIndex() const { return dual && spareImported ? coreIndex : 0; }
    void* getSubmissionFrameBuffer() { return submissionSlotIndex() ? getSpareFrameBuffer() : getFrameBuffer(); }
    uint64_t getSubmissionAllocationBytes() const {
        return submissionSlotIndex() ? getSpareFrameBufferAllocationBytes() : getFrameBufferAllocationBytes();
    }
    bool waitForSubmissionFrame() {
        ++cpuWriteWaits;
        if (!writeWaitAccepted) { fatal = true; return false; }
        writePending = false;
        return true;
    }
    bool sparePrepared = false, spareAdmitted = true, spareRetireAccepted = true;
    uint64_t spareBudgetSeen = 0;
    void* getSpareFrameBuffer() { return sparePrepared ? &spareIdentity : nullptr; }
    uint64_t getSpareFrameBufferAllocationBytes() const { return 16384; }
    bool ensureSpareFrameBuffer(uint64_t retained) {
        ++spareEnsures;
        spareBudgetSeen = retained;
        if (!spareAdmitted) return false;
        sparePrepared = true;
        return true;
    }
    bool releaseSpareFrameBuffer() {
        ++spareReleases;
        if (!spareRetireAccepted) return false;
        sparePrepared = false;
        return true;
    }
    bool isFp16Frame() const { return fp16; }
    bool verifiedScRgb = false;
    unsigned verifiedTransfer = 0;
    void setFrameTransferEvidence(unsigned verified) {
        verifiedTransfer = verified;
        verifiedScRgb = verified == 3u;
    }
    bool ensureFrameBuffer(unsigned w, unsigned h) {
        assert(drains > 0 && !fatal);
        ++allocations;
        if (!(allocations == 1 ? allocationAccepted : fallbackAllocationAccepted)) return false;
        width = w;
        height = h;
        return true;
    }
    void disableFp16Frame() {
        assert(fp16 && !fatal);
        ++disables;
        if (disableFails) fatal = true;
        else fp16 = false;
    }
    void rejectBridgeImport() { ++rejections; fatal = true; frameConfirmed = false; }
    bool completeDuplicateFrame() {
        ++duplicates;
        return !fatal;
    }
    bool canExportBridgeWriteFence() const { return writeFenceSupported; }
    bool presentFrame(unsigned frameWidth, unsigned frameHeight, float aspect, bool compatible, int* writeFd = nullptr, bool = false) {
        assert(!fatal && aspect == 4.0F / 3.0F && compatible);
        ++submissions;
        if (bridgeAccepted) { retainedWidth = frameWidth; retainedHeight = frameHeight; }
        frameConfirmed = false;
        eglWaitQueued = false;
        deferredWrite = false;
        if (writeFd) {
            assert(writeFenceSupported);
            *writeFd = bridgeAccepted ? writeFenceResult : NoBridgeWriteFence;
            if (bridgeAccepted && writeFenceResult >= -1) {
                ++writeExports;
                writePending = dual && spareImported && writeFenceResult >= 0;
            }
        }
        return bridgeAccepted;
    }
};

struct Video {
    unsigned transfer = 2, transferUpdates = 0, frameCalls = 0, width = 32, height = 24;
    bool external = true;
    bool fp16ImportAccepted = true, rgbaImportAccepted = true;
    unsigned imports = 0, fenceExports = 0;
    int fenceFd = 42;
    bool writeFenceSupported = false, writeFenceAccepted = true;
    unsigned writeImports = 0;
    bool canImportExternalWriteFence() const { return writeFenceSupported; }
    bool importExternalWriteFence(int fd) {
        assert(fd == 43 && VulkanBackend::getInstance().writeExports > writeImports);
        ++writeImports;
        VulkanBackend::getInstance().eglWaitQueued = writeFenceAccepted;
        return writeFenceAccepted;
    }
    bool drainAccepted = true, pendingUse = true, sparePendingUse = true;
    bool externalPublished = true;
    bool hasPublishedExternalFrame() const { return externalPublished; }
    void bindMainContext() {}
    bool dropPrimaryExternalFrame() {
        externalPublished = false;
        spareImported = false;
        selected = 0;
        return true;
    }
    bool hardware = true, softwareFormatAccepted = true;
    int mappedClassification = 0;
    int stagedFormat = -1;
    unsigned stagedTransfer = 0;
    bool nativeCopyAllowed = false;
    bool queueSoftwareSourceFrame(const void*, unsigned, unsigned, size_t, int format, unsigned transfer, bool allowNativeCopy) {
        nativeCopyAllowed = allowNativeCopy;
        stagedFormat = mappedClassification == 1 ? format : -1;
        stagedTransfer = mappedClassification == 1 ? transfer : 0;
        return mappedClassification != 0;
    }
    bool isHWAccelerated() const { return hardware; }
    bool prepareSoftwareSourceFormat(int format, unsigned w, unsigned h, size_t pitch) {
        return softwareFormatAccepted && (format != RETRO_PIXEL_FORMAT_SCRGB_RGBA16F ||
            (w && h && pitch >= size_t(w) * 8));
    }
    bool presentsExternalFrames() const { return external; }
    int exportExternalReadFence() { ++fenceExports; return fenceFd; }
    bool finishExternalFrameUse(bool allowEmpty = false) {
        if (allowEmpty) {
            ++VulkanBackend::getInstance().drains;
            return drainAccepted;
        }
        if (!drainAccepted) return false;
        if (pendingUse) glFinish();
        pendingUse = false;
        return true;
    }
    unsigned selected = 0, publications = 0, slotDrains = 0;
    bool publishAccepted = true, spareMatches = true;
    bool prepareExternalFrameResize() {
        if (!finishExternalFrameUse(true)) return false;
        selected = 0;
        return releaseSpareExternalFrame();
    }
    bool finishExternalFrameSlotUse(unsigned index) {
        assert(index == VulkanBackend::getInstance().submissionSlotIndex());
        ++slotDrains;
        if (!index) return finishExternalFrameUse();
        if (!drainAccepted) return false;
        if (sparePendingUse) glFinish();
        sparePendingUse = false;
        return true;
    }
    bool externalFrameSlotNeedsReadWait(unsigned index) const {
        return index ? sparePendingUse : pendingUse;
    }
    void externalFrameSlotReadWaitSubmitted(unsigned index) {
        if (index) sparePendingUse = false;
        else pendingUse = false;
    }
    bool matchesExternalFrameSlot(unsigned index, void* buffer, unsigned w, unsigned h, uint64_t bytes) {
        auto& backend = VulkanBackend::getInstance();
        assert(index == backend.submissionSlotIndex());
        if (!index) return matchesPrimaryExternalFrame(buffer, w, h, bytes);
        assert(buffer == backend.getSpareFrameBuffer() && w == backend.width && h == backend.height &&
               bytes == backend.getSpareFrameBufferAllocationBytes());
        return external && spareImported && spareMatches;
    }
    bool publishExternalFrame(unsigned index, void* buffer, unsigned w, unsigned h, uint64_t bytes) {
        auto& backend = VulkanBackend::getInstance();
        assert(index == backend.submissionSlotIndex() && buffer == backend.getSubmissionFrameBuffer() &&
               bytes == backend.getSubmissionAllocationBytes() && w == backend.width && h == backend.height);
        assert(!backend.writePending || backend.eglWaitQueued || backend.deferredWrite);
        if (!publishAccepted) return false;
        ++publications;
        selected = index;
        return true;
    }
    bool attachExternalFrame(void* buffer, unsigned w, unsigned h, uint64_t allocationBytes) {
        auto& backend = VulkanBackend::getInstance();
        assert(buffer == backend.getFrameBuffer() && !backend.fatal);
        assert(w == backend.width && h == backend.height && backend.allocations > imports);
        assert(allocationBytes == backend.getFrameBufferAllocationBytes());
        ++imports;
        externalPublished = true;
        selected = 0;
        pendingUse = true;
        return backend.fp16 ? fp16ImportAccepted : rgbaImportAccepted;
    }
    bool primaryMatches = true, spareImportAccepted = true, spareReleaseAccepted = true;
    bool spareImported = false;
    unsigned spareQueries = 0, spareImports = 0, spareDrops = 0;
    uint64_t retainedBytes = 1234;
    bool matchesPrimaryExternalFrame(void* buffer, unsigned w, unsigned h, uint64_t bytes) const {
        auto& backend = VulkanBackend::getInstance();
        assert(buffer == backend.getFrameBuffer() && w == backend.width && h == backend.height &&
               bytes == backend.getFrameBufferAllocationBytes());
        return external && primaryMatches;
    }
    uint64_t retainedExternalFrameBytesExcept(void* primary, void* spare) {
        auto& backend = VulkanBackend::getInstance();
        assert(primary == backend.getFrameBuffer() && spare == backend.getSpareFrameBuffer());
        ++spareQueries;
        return retainedBytes;
    }
    bool prepareSpareExternalFrame(void* buffer, unsigned w, unsigned h, uint64_t bytes) {
        auto& backend = VulkanBackend::getInstance();
        assert(backend.sparePrepared && buffer == backend.getSpareFrameBuffer() &&
               w == backend.width && h == backend.height &&
               bytes == backend.getSpareFrameBufferAllocationBytes());
        ++spareImports;
        if (spareImportAccepted) spareImported = true;
        return spareImportAccepted;
    }
    bool releaseSpareExternalFrame() {
        ++spareDrops;
        if (!spareReleaseAccepted) return false;
        spareImported = false;
        return true;
    }
    void setSourceTransfer(unsigned value) { transfer = value; ++transferUpdates; }
    void onNewFrame(const void* data, unsigned newWidth, unsigned newHeight, size_t) {
        ++frameCalls;
        if (data) { width = newWidth; height = newHeight; }
    }
    bool rendersInVideoCallback() const { return false; }
};

struct LibretroDroid {
    Video* video;
    struct SecondaryOutput {
        bool enabled = false;
        bool hasWindow() const { return enabled; }
    } secondaryOutput {};
    std::atomic<bool> rewinding {false};
    float getAspectRatio() const { return 4.0F / 3.0F; }
    bool pictureCompatible = true;
    bool nativePictureCompatible() const { return pictureCompatible; }
    void attachVulkanFrame(unsigned width, unsigned height);
    bool prepareSpareVulkanFrame();
    bool ensurePublishedVulkanBridge();
    void renderPrimaryFrame() {}
    void handleVideoRefresh(const void*, unsigned, unsigned, size_t);
};

// Written by the runner from the prepared production source, including the
// original function signatures and full bodies. No rewritten implementation here.
#include "game_video_refresh_under_test.h"

void demandPrimaryBridgeContracts() {
    Environment::getInstance() = {0, RETRO_PIXEL_FORMAT_XRGB8888};
    auto& backend = VulkanBackend::getInstance();
    backend = {};
    backend.primaryReleaseEligible = backend.directWithoutBridge = true;
    Video video;
    LibretroDroid host {&video};
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
    assert(backend.primaryDeferred && backend.primaryDrops == 1 && !video.externalPublished);
    for (unsigned i = 0; i < 10; ++i)
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
    assert(backend.submissions == 11 && backend.allocations == 0 && backend.materializations == 0);
    // Change the core geometry without a bridge, then request the last
    // picture without another core callback (paused capture/GLES fallback).
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 128, 112, 512);
    assert(backend.primaryDeferred && !video.externalPublished);
    backend.primaryReleaseEligible = false;
    const auto beforeRestore = video.frameCalls;
    assert(host.ensurePublishedVulkanBridge());
    assert(!backend.primaryDeferred && video.externalPublished);
    assert(backend.materializations == 1 && backend.allocations == 1 && video.imports == 1);
    assert(video.frameCalls == beforeRestore + 1 && video.width == 128 && video.height == 112);
    host.secondaryOutput.enabled = true;
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 128, 112, 512);
    assert(backend.materializations == 1 && backend.allocations == 1 && video.imports == 1);
    const auto afterRestore = video.frameCalls;
    assert(host.ensurePublishedVulkanBridge());
    assert(video.frameCalls == afterRestore); // an existing import is not republished

    // prepareCoreStateAccess(true) can materialize the retained source before
    // the first GLES consumer; it does not attach an EGL image itself.
    backend = {};
    video = {};
    backend.primaryReleaseEligible = backend.directWithoutBridge = true;
    host.secondaryOutput.enabled = false;
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 160, 120, 640);
    assert(backend.primaryDeferred && !video.externalPublished);
    assert(backend.waitForPublishedBridge()); // model the backend-only copy
    assert(!backend.primaryDeferred && !video.externalPublished);
    const auto beforeLateImport = video.frameCalls;
    assert(host.ensurePublishedVulkanBridge());
    assert(video.frameCalls == beforeLateImport + 1);
    assert(video.width == 160 && video.height == 120);
    assert(video.imports == 1 && backend.materializations == 1);
    std::puts("PASS primary bridge retired, absent through native frames, materialized for GLES (including early backend materialization)");
}

void bridgeImportContracts() {
    struct Case {
        const char* name;
        bool fp16, allocate, fpImport, rgbaImport, fallbackAllocate, disableFails;
        bool accepted;
        unsigned allocations, imports, disables;
    };
    const Case cases[] = {
        {"RGBA8 import", false, true, true, true, true, false, true, 1, 1, 0},
        {"FP16 import", true, true, true, true, true, false, true, 1, 1, 0},
        {"allocation failed", false, false, true, true, true, false, false, 1, 0, 0},
        {"RGBA8 import failed", false, true, true, false, true, false, false, 1, 1, 0},
        {"FP16 fallback succeeds", true, true, false, true, true, false, true, 2, 2, 1},
        {"fallback allocation failed", true, true, false, true, false, false, false, 2, 1, 1},
        {"both imports failed", true, true, false, false, true, false, false, 2, 2, 1},
        {"FP16 retirement failed", true, true, false, true, true, true, false, 1, 1, 1},
    };
    for (bool initial : {false, true}) {
        for (const auto& test : cases) {
            Environment::getInstance() = {3, RETRO_PIXEL_FORMAT_XRGB8888};
            auto& backend = VulkanBackend::getInstance();
            backend = {};
            backend.format = 64;
            backend.fp16 = test.fp16;
            backend.allocationAccepted = test.allocate;
            backend.fallbackAllocationAccepted = test.fallbackAllocate;
            backend.disableFails = test.disableFails;
            backend.frameConfirmed = true;
            Video video;
            video.fp16ImportAccepted = test.fpImport;
            video.rgbaImportAccepted = test.rgbaImport;
            LibretroDroid host {&video};
            const unsigned before = glFinishes;
            if (initial) host.attachVulkanFrame(512, 480);
            host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 512, 480, 2048);
            assert(backend.drains == 1 && backend.allocations == test.allocations);
            assert(video.imports == test.imports && backend.disables == test.disables);
            assert(backend.fatal == !test.accepted && backend.rejections == (test.accepted ? 0u : 1u));
            assert(backend.submissions == (test.accepted ? 1u : 0u));
            assert(glFinishes - before == (test.accepted ? 1u : 0u));
            assert(video.transfer == (test.accepted ? 1u : 2u));
            assert(video.frameCalls == (test.accepted ? 1u : 0u));
            assert(video.transferUpdates == video.frameCalls);
            assert(video.width == (test.accepted ? 512u : 32u));
            assert(video.height == (test.accepted ? 480u : 24u));
            if (!test.accepted) {
                assert(!backend.frameConfirmed);
                // Surface recreation may call attach directly after a fatal import.
                // It must not touch the old EGL lease, allocate or try another import.
                host.attachVulkanFrame(512, 480);
                host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 512, 480, 2048);
                assert(backend.submissions == 0 && video.frameCalls == 0 && backend.drains == 1);
                assert(backend.allocations == test.allocations && video.imports == test.imports);
                assert(backend.disables == test.disables && backend.rejections == 1);
            }
            std::printf("PASS %s bridge: %s\n", initial ? "initial" : "resize", test.name);
        }
    }
}

void readFenceHandoffContracts() {
    // Actual production callback: no GLES finish only after accepted fence
    // import, and no submission or metadata publication after a fatal import.
    struct Case { bool supported; int fd; bool imported, fatal; };
    const Case cases[] = {
        {false, 42, false, false},
        {true, -1, false, false},
        {true, 42, false, false},
        {true, 42, true, false},
        {true, 42, false, true},
    };
    for (const auto& test : cases) {
        Environment::getInstance() = {3, RETRO_PIXEL_FORMAT_XRGB8888};
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.format = 64;
        backend.readFenceSupported = test.supported;
        backend.readFenceAccepted = test.imported;
        backend.readFenceFatal = test.fatal;
        Video video;
        video.fenceFd = test.fd;
        LibretroDroid host {&video};
        const unsigned before = glFinishes;
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
        assert(video.fenceExports == (test.supported ? 1u : 0u));
        assert(backend.fenceImports == video.fenceExports);
        assert(glFinishes - before == (!test.imported && !test.fatal ? 1u : 0u));
        assert(backend.submissions == (test.fatal ? 0u : 1u));
        assert(video.frameCalls == backend.submissions && video.transferUpdates == backend.submissions);
        assert(video.transfer == (test.fatal ? 2u : 1u));
    }
    for (bool accepted : {false, true}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.readFenceSupported = backend.readFenceAccepted = true;
        backend.bridgeAccepted = accepted;
        Video video;
        LibretroDroid host {&video};
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
        assert(video.fenceExports == 1 && video.pendingUse != accepted);
        backend.bridgeAccepted = true;
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
        assert(video.fenceExports == (accepted ? 1u : 2u) && !video.pendingUse);
        video.pendingUse = true; // a new primary/secondary/capture read
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
        assert(video.fenceExports == (accepted ? 2u : 3u) && !video.pendingUse);
    }
    std::puts("PASS production GLES read fence handoff, CPU fallback, and consumed slot proof");
}

void bridgeIdentityContracts() {
    for (bool fenceSupported : {false, true}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.frameConfirmed = true;
        backend.readFenceSupported = fenceSupported;
        backend.readFenceAccepted = true;
        Video video;
        video.primaryMatches = false;
        LibretroDroid host {&video};
        const unsigned before = glFinishes;
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
        assert(backend.fatal && backend.rejections == 1 && !backend.frameConfirmed);
        assert(!video.fenceExports && !backend.fenceImports && !backend.submissions);
        assert(!video.frameCalls && !video.transferUpdates && glFinishes == before);
    }
    std::puts("PASS bridge identity preflight precedes fence export and CPU fallback");
}

void bridgeAccessContracts() {
    for (bool resize : {false, true}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.frameConfirmed = true;
        Video video;
        video.drainAccepted = false;
        LibretroDroid host {&video};
        const unsigned before = glFinishes;
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, resize ? 512 : 256, 224, 1024);
        assert(backend.fatal && !backend.frameConfirmed && backend.rejections == 1);
        assert(!backend.allocations && !backend.submissions && !video.imports &&
               !video.frameCalls && !video.transferUpdates && glFinishes == before);
        assert(backend.drains == (resize ? 1u : 0u));
    }
    auto& backend = VulkanBackend::getInstance();
    backend = {};
    Video video;
    LibretroDroid host {&video};
    const unsigned before = glFinishes;
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
    assert(glFinishes == before + 1 && backend.submissions == 2);
    video.pendingUse = true; // forced, secondary or capture read
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
    assert(glFinishes == before + 2 && backend.submissions == 3 && video.frameCalls == 3);
    std::puts("PASS bridge access: wrong context, native-only, and resumed GLES reads (3 cases)");
}

void writeFenceHandoffContracts() {
    for (bool exportSupported : {false, true}) {
        for (bool importSupported : {false, true}) {
            for (bool bridgeAccepted : {false, true}) {
                for (bool importAccepted : {false, true}) {
                    auto& backend = VulkanBackend::getInstance();
                    backend = {};
                    backend.writeFenceSupported = exportSupported;
                    backend.bridgeAccepted = bridgeAccepted;
                    Video video;
                    video.writeFenceSupported = importSupported;
                    video.writeFenceAccepted = importAccepted;
                    LibretroDroid host {&video};
                    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
                    assert(backend.submissions == 1);
                    const unsigned expected = exportSupported && importSupported && bridgeAccepted ? 1u : 0u;
                    assert(backend.writeExports == expected && video.writeImports == expected);
                    assert(video.frameCalls == (bridgeAccepted ? 1u : 0u));
                    assert(!backend.fatal);
                }
            }
        }
    }
    for (int result : {VulkanBackend::NoBridgeWriteFence, -1}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.writeFenceSupported = true;
        backend.writeFenceResult = result;
        Video video;
        video.writeFenceSupported = true;
        LibretroDroid host {&video};
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
        assert(backend.submissions == 1 && video.frameCalls == 1 && !backend.fatal);
        assert(backend.writeExports == (result == -1 ? 1u : 0u) && !video.writeImports);
    }
    std::puts("PASS reverse fence ingress: both capability gates, rejected bridge and CPU fallback");
}

void dualSlotIngressContracts() {
    for (unsigned bits = 0; bits < 32; ++bits) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.dual = true;
        backend.coreIndex = 1;
        backend.writeFenceSupported = true;
        backend.writeWaitAccepted = bits & 1;
        backend.readFenceSupported = bits & 2;
        backend.readFenceAccepted = true;
        Video video;
        video.spareImportAccepted = bits & 4;
        video.writeFenceSupported = true;
        video.writeFenceAccepted = bits & 8;
        video.spareMatches = bits & 16;
        LibretroDroid host {&video};
        host.attachVulkanFrame(256, 240);
        assert(backend.spareImported == video.spareImportAccepted && !backend.fatal);
        assert(video.selected == 0 && !video.publications);
        const bool match = !backend.spareImported || video.spareMatches;
        const bool waitFails = match && !video.writeFenceAccepted && !backend.writeWaitAccepted;
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
        assert(backend.submissions == unsigned(match));
        assert(video.publications == unsigned(match && !waitFails));
        assert(video.frameCalls == video.publications && video.transferUpdates == video.publications);
        assert(backend.cpuWriteWaits == unsigned(match && !video.writeFenceAccepted));
        assert(backend.fatal == (!match || waitFails));
        if (match && !waitFails) {
            assert(video.selected == unsigned(backend.spareImported));
            const auto oldSelected = video.selected;
            host.handleVideoRefresh(nullptr, 256, 224, 1024);
            assert(video.selected == oldSelected && video.publications == 1 && backend.duplicates == 1);
        }
    }
    // Refusal to publish a completed frame must not update source metadata.
    auto& backend = VulkanBackend::getInstance();
    backend = {};
    Video video;
    video.publishAccepted = false;
    LibretroDroid host {&video};
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
    assert(backend.fatal && backend.submissions == 1 && !video.frameCalls && !video.transferUpdates);
    std::puts("PASS dual-slot ingress, optional fallback, write proof before publication and duplicate selection");
}

void hiddenBridgeIngressContracts() {
    for (unsigned bits = 0; bits < 8; ++bits) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.dual = true;
        backend.coreIndex = 1;
        backend.writeFenceSupported = true;
        backend.hiddenBridgeAllowed = (bits & 1u) != 0;
        Video video;
        video.writeFenceSupported = true;
        LibretroDroid host {&video};
        host.secondaryOutput.enabled = (bits & 2u) != 0;
        host.rewinding.store((bits & 4u) != 0);
        const bool defer = bits == 1;
        int pipeFds[2] = {-1, -1};
        if (defer) {
            assert(pipe(pipeFds) == 0);
            backend.writeFenceResult = pipeFds[0];
        }
        host.attachVulkanFrame(256, 240);
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
        assert(video.publications == 1 && video.frameCalls == 1);
        assert(backend.deferredWrites == unsigned(defer));
        assert(video.writeImports == unsigned(!defer));
        assert(!backend.cpuWriteWaits && !backend.fatal);
        if (defer) {
            errno = 0;
            assert(fcntl(pipeFds[0], F_GETFD) == -1 && errno == EBADF);
            close(pipeFds[1]);
        }
    }
    std::puts("PASS hidden native bridge wait deferral, secondary/rewind gates and fd ownership");
}

void deferredSpareAllocationContracts() {
    auto& backend = VulkanBackend::getInstance();
    backend = {};
    backend.dual = true;
    backend.nativeAllocationEligible = true;
    backend.coreIndex = 1;
    Video video;
    LibretroDroid host {&video};
    host.attachVulkanFrame(256, 240);
    assert(backend.sparePreparationDeferred && backend.spareEnsures == 0 && !backend.spareImported);
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
    assert(backend.spareEnsures == 0 && video.selected == 0);
    backend.nativeAllocationEligible = false;
    host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
    assert(backend.spareEnsures == 1 && backend.spareImported && video.selected == 1);
    assert(!backend.sparePreparationDeferred && !backend.fatal);
    std::puts("PASS optional spare allocation deferred until GLES transport demand");
}

void optionalSpareImportContracts() {
    for (unsigned bits = 0; bits < 256; ++bits) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        Video video;
        video.primaryMatches = bits & 1;
        backend.fatal = bits & 2;
        backend.spareAdmitted = bits & 4;
        video.spareImportAccepted = bits & 8;
        video.spareReleaseAccepted = bits & 16;
        backend.spareRetireAccepted = bits & 32;
        backend.sparePrepared = bits & 64;
        video.external = bits & 128;
        LibretroDroid host {&video};
        const bool valid = video.external && video.primaryMatches && !backend.fatal;
        const bool allocated = valid && backend.spareAdmitted;
        const bool success = allocated && video.spareImportAccepted;
        const bool drop = allocated && !video.spareImportAccepted;
        assert(host.prepareSpareVulkanFrame() == success);
        assert(video.spareQueries == unsigned(valid) && backend.spareEnsures == unsigned(valid));
        assert(video.spareImports == unsigned(allocated) && video.spareDrops == unsigned(drop));
        assert(backend.spareReleases == unsigned(drop && video.spareReleaseAccepted));
        if (valid) assert(backend.spareBudgetSeen == video.retainedBytes);
        if (success) assert(video.spareImported && backend.sparePrepared);
        if (drop && video.spareReleaseAccepted && backend.spareRetireAccepted)
            assert(!backend.sparePrepared);
        assert(backend.fatal == bool(bits & 2) && !backend.rejections && !backend.submissions);
        assert(video.transfer == 2 && !video.frameCalls && video.width == 32 && video.height == 24);
    }
    assert(!LibretroDroid{nullptr}.prepareSpareVulkanFrame());
    for (bool releaseAccepted : {false, true}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        Video video;
        video.spareImported = true;
        video.spareReleaseAccepted = releaseAccepted;
        LibretroDroid host {&video};
        host.attachVulkanFrame(512, 480);
        assert(video.spareDrops == 1 && backend.drains == 1);
        assert(backend.allocations == unsigned(releaseAccepted));
        assert(video.spareImported != releaseAccepted && backend.fatal != releaseAccepted);
    }
    std::puts("PASS optional EGL spare coordination, retained budget and resize retirement");
}

int main() {
    optionalSpareImportContracts();
    deferredSpareAllocationContracts();
    hiddenBridgeIngressContracts();
    dualSlotIngressContracts();
    writeFenceHandoffContracts();
    demandPrimaryBridgeContracts();
    bridgeImportContracts();
    readFenceHandoffContracts();
    bridgeIdentityContracts();
    bridgeAccessContracts();
    // An accepted scRGB declaration must not publish a clamped, non-FP16
    // or software frame. The old picture and its transfer survive rejection.
    for (unsigned mode : {0u, 1u, 2u, 3u}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.format = mode == 1 ? 64 : 97;
        backend.fp16 = mode != 2;
        Environment::getInstance() = {12, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F};
        Video video;
        LibretroDroid host {&video};
        const uint64_t pixel = 0;
        host.handleVideoRefresh(mode == 3 ? static_cast<const void*>(&pixel) : RETRO_HW_FRAME_BUFFER_VALID,
            256,224,2048);
        assert(video.transfer == (mode == 0 ? 3u : 2u));
        assert(video.frameCalls == unsigned(mode == 0));
        assert(backend.submissions == unsigned(mode == 0));
        assert(backend.fatal == (mode != 0));
        assert(backend.verifiedScRgb == (mode == 0));
    }
    // The bridge-free route must enforce the same precision gate as the
    // normal transport, before publishing evidence or submitting the frame.
    for (bool fp16 : {false, true}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.fp16 = fp16;
        backend.primaryReleaseEligible = backend.directWithoutBridge = true;
        Environment::getInstance() = {0, RETRO_PIXEL_FORMAT_XRGB8888};
        Video video;
        LibretroDroid host {&video};
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 1024);
        assert(backend.primaryDeferred && !video.externalPublished);
        assert(video.transfer == 0u && backend.submissions == 1);
        const auto calls = video.frameCalls;
        const auto updates = video.transferUpdates;
        backend.format = 97;
        Environment::getInstance() = {12, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F};
        host.handleVideoRefresh(RETRO_HW_FRAME_BUFFER_VALID, 256, 224, 2048);
        assert(backend.submissions == (fp16 ? 2u : 1u));
        assert(backend.fatal == !fp16 && backend.verifiedScRgb == fp16);
        assert(video.transfer == (fp16 ? 3u : 0u));
        assert(video.frameCalls == calls + unsigned(fp16));
        assert(video.transferUpdates == updates + unsigned(fp16));
        assert(backend.allocations == 0 && backend.materializations == 0);
    }
    // Software RGBA16F is distinct from a Vulkan image or an SDR frame.
    for (bool valid : {false, true}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        Environment::getInstance() = {12, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F};
        Video video;
        video.hardware = video.external = false;
        LibretroDroid host {&video};
        const uint16_t rgba16f[4] = {0xbc00, 0x4000, 0x3800, 0x3c00};
        host.handleVideoRefresh(rgba16f, 1, 1, valid ? 8 : 7);
        assert(video.frameCalls == unsigned(valid));
        assert(video.transfer == (valid ? 3u : 2u));
        assert(backend.submissions == 0 && !backend.fatal);
        host.handleVideoRefresh(nullptr, 1, 1, 8);
        assert(video.transfer == (valid ? 3u : 2u));
    }
    // A mapped callback must not publish metadata before the producer
    // unlocks. Malformed or abandoned mappings leave the last frame alone.
    for (int classification : {-1, 1}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        Environment::getInstance() = {12, RETRO_PIXEL_FORMAT_SCRGB_RGBA16F};
        Video video;
        video.hardware = video.external = false;
        video.mappedClassification = classification;
        LibretroDroid host {&video};
        const uint16_t rgba16f[4] = {0xbc00, 0x4000, 0x3800, 0x3c00};
        host.handleVideoRefresh(rgba16f, 1, 1, 8);
        assert(video.frameCalls == 0 && video.transferUpdates == 0 && video.transfer == 2u);
        assert(video.stagedFormat == (classification == 1 ? RETRO_PIXEL_FORMAT_SCRGB_RGBA16F : -1));
        assert(video.stagedTransfer == (classification == 1 ? 3u : 0u));
    }
    // Ordinary software frames bypass native staging when the picture or
    // output is incompatible, but an existing core-owned lease is still valid.
    for (unsigned bits = 0; bits < 8; ++bits) {
        for (int classification : {0, 1}) {
            VulkanBackend::getInstance() = {};
            Environment::getInstance() = {0, RETRO_PIXEL_FORMAT_XRGB8888};
            Video video;
            video.hardware = video.external = false;
            video.mappedClassification = classification;
            LibretroDroid host {&video};
            host.pictureCompatible = (bits & 1u) != 0;
            host.secondaryOutput.enabled = (bits & 2u) != 0;
            host.rewinding.store((bits & 4u) != 0);
            const uint32_t pixel = 0;
            host.handleVideoRefresh(&pixel, 1, 1, 4);
            assert(video.nativeCopyAllowed == (bits == 1u));
            assert(video.frameCalls == unsigned(classification == 0));
            assert(video.stagedFormat == (classification == 1 ? RETRO_PIXEL_FORMAT_XRGB8888 : -1));
        }
    }
    // HLG and PQ have the same packed storage but distinct source ABI.
    for (unsigned handshake : {0u, 3u, 16u, 48u}) {
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        Environment::getInstance() = {handshake, RETRO_PIXEL_FORMAT_HLG_2101010};
        Video video;
        video.hardware = video.external = false;
        LibretroDroid host {&video};
        const uint32_t packed = 0x3ff;
        host.handleVideoRefresh(&packed, 1, 1, 4);
        const bool accepted = handshake == 48u;
        assert(video.frameCalls == unsigned(accepted));
        assert(video.transferUpdates == unsigned(accepted) && video.transfer == 2u);
        if (accepted) {
            video.mappedClassification = 1;
            host.handleVideoRefresh(&packed, 1, 1, 4);
            assert(video.stagedFormat == RETRO_PIXEL_FORMAT_HDR10_2101010);
            assert(video.stagedTransfer == 2u && video.frameCalls == 1);
        }
    }
    Environment::getInstance() = {};
    enum class Input { Vulkan, Software, Duplicate, GlesHardware };
    struct Case {
        const char* name;
        Input input;
        unsigned handshake, vkFormat;
        int pixelFormat;
        bool bridgeAccepted;
        unsigned expectedTransfer, expectedUpdates, expectedFrames;
        bool fatal = false;
    };
    const Case cases[] {
        {"PQ Vulkan A2B10", Input::Vulkan, 3, 64, RETRO_PIXEL_FORMAT_XRGB8888, true, 1, 1, 1},
        {"PQ Vulkan A2R10", Input::Vulkan, 3, 58, RETRO_PIXEL_FORMAT_XRGB8888, true, 1, 1, 1},
        {"negotiated PQ Vulkan FP16 scanout", Input::Vulkan, 3, 97, RETRO_PIXEL_FORMAT_HDR10_2101010, true, 1, 1, 1},
        {"unconfirmed FP16 is not PQ", Input::Vulkan, 1, 97, RETRO_PIXEL_FORMAT_XRGB8888, true, 0, 1, 1},
        {"unnegotiated FP16 is not PQ", Input::Vulkan, 0, 97, RETRO_PIXEL_FORMAT_XRGB8888, true, 0, 1, 1},
        {"rejected FP16 PQ retains prior transfer", Input::Vulkan, 3, 97, RETRO_PIXEL_FORMAT_HDR10_2101010, false, 2, 0, 0},
        {"unconfirmed 10bit", Input::Vulkan, 1, 64, RETRO_PIXEL_FORMAT_XRGB8888, true, 0, 1, 1},
        {"ordinary Vulkan RGBA8", Input::Vulkan, 3, 37, RETRO_PIXEL_FORMAT_XRGB8888, true, 0, 1, 1},
        {"rejected bridge preserves previous frame", Input::Vulkan, 3, 64,
            RETRO_PIXEL_FORMAT_XRGB8888, false, 2, 0, 0},
        {"accepted packed software HDR", Input::Software, 3, 37,
            RETRO_PIXEL_FORMAT_HDR10_2101010, true, 1, 1, 1},
        {"software SDR ignores stale Vulkan format", Input::Software, 3, 64,
            RETRO_PIXEL_FORMAT_XRGB8888, true, 0, 1, 1},
        {"duplicate preserves transfer", Input::Duplicate, 0, 37,
            RETRO_PIXEL_FORMAT_XRGB8888, true, 2, 0, 1},
        {"fatal duplicate preserves previous frame", Input::Duplicate, 0, 37,
            RETRO_PIXEL_FORMAT_XRGB8888, true, 2, 0, 0, true},
        {"GLES hardware is not proven PQ", Input::GlesHardware, 3, 64,
            RETRO_PIXEL_FORMAT_HDR10_2101010, true, 0, 1, 1},
        {"fatal GPU state preserves previous frame", Input::Vulkan, 3, 64,
            RETRO_PIXEL_FORMAT_XRGB8888, true, 2, 0, 0, true},
    };
    unsigned count = 0;
    const uint32_t softwarePixel = 0;
    for (const auto& test : cases) {
        auto& environment = Environment::getInstance();
        environment = {test.handshake, test.pixelFormat};
        auto& backend = VulkanBackend::getInstance();
        backend = {};
        backend.format = test.vkFormat;
        backend.bridgeAccepted = test.bridgeAccepted;
        backend.fatal = test.fatal;
        backend.frameConfirmed = true; // failed ingress must invalidate an old success
        Video video;
        video.external = test.input != Input::GlesHardware;
        LibretroDroid host {&video};
        const void* data = test.input == Input::Software ? &softwarePixel :
            test.input == Input::Duplicate ? nullptr : RETRO_HW_FRAME_BUFFER_VALID;
        const unsigned previousFinishes = glFinishes;
        host.handleVideoRefresh(data, 256, 224, 1024);
        assert(video.transfer == test.expectedTransfer);
        if (test.input == Input::Vulkan && !test.fatal && test.bridgeAccepted)
            assert(backend.verifiedTransfer == test.expectedTransfer);
        assert(video.transferUpdates == test.expectedUpdates);
        assert(video.frameCalls == test.expectedFrames);
        const bool vulkan = test.input == Input::Vulkan && !test.fatal;
        assert(backend.submissions == (vulkan ? 1u : 0u));
        assert(backend.duplicates == (test.input == Input::Duplicate && !test.fatal ? 1u : 0u));
        if (test.input == Input::Duplicate) {
            assert(!backend.drains && !backend.allocations && !backend.fenceImports);
            assert(video.width == 32 && video.height == 24);
        }
        assert(glFinishes - previousFinishes == (vulkan ? 1u : 0u));
        if (!test.bridgeAccepted) {
            assert(!backend.frameConfirmed);
            assert(video.width == 32 && video.height == 24);
        }
        std::printf("PASS source ingress: %s\n", test.name);
        ++count;
    }
    std::printf("Production bridge and ingress acceptance: %u cases passed\n", count + 28);
}
