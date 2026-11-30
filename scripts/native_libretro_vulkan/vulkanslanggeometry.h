// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <string_view>

namespace libretrodroid {

struct SlangFrameGeometry {
    uint32_t sourceWidth, sourceHeight, targetWidth, targetHeight;
    float viewportX, viewportY;
    uint32_t viewportWidth, viewportHeight;
};

// Classify only on preset selection. Keep the existing built-in intermediate
// estimates; this is not a general memory estimator for arbitrary shader packs.
class SlangGeometryPolicy {
public:
    enum class Budget { Ordinary, Scale3, Scale2, Source1, Source2 };
    static constexpr uint32_t maxDimension = 8192;
    static constexpr uint64_t maxRenderPixels = 4096ull * 2160ull;
    static constexpr uint64_t maxIntermediateBytes = 128ull * 1024ull * 1024ull;

    // Classify the exact allowlisted HDR variant only when the preset changes.
    // Unknown names retain the SDR contract; the runtime still checks color space.
    static uint32_t presetTransfer(std::string_view path) noexcept {
        const auto slash = path.find_last_of('/');
        if (slash == std::string_view::npos) return 0;
        auto name = path.substr(slash + 1);
        const auto strip = [&](std::string_view suffix) {
            if (name.size() < suffix.size() || name.substr(name.size() - suffix.size()) != suffix) return false;
            name.remove_suffix(suffix.size());
            return true;
        };
        const uint32_t transfer = strip("-pq.slangp") ? 1 : strip("-hlg.slangp") ? 2 :
            strip("-scrgb.slangp") ? 3 : 0;
        if (!transfer) return 0;
        for (const std::string_view stem : {"external-graph", "sharp-bilinear", "color-boost", "crt-light",
                "crt-geometry", "crt-aperture", "crt-glow", "ntsc", "sabr", "xbr-lv2", "xbrz-freescale",
                "super-eagle", "xsal-2x", "super-2xsai", "scalehq-2x", "scalefx", "gb-dmg", "gbc-grid"}) {
            if (name == stem) return transfer;
        }
        return 0;
    }

    static Budget classify(std::string_view path) noexcept {
        const auto endsWith = [path](std::string_view suffix) {
            return path.size() >= suffix.size() &&
                path.substr(path.size() - suffix.size()) == suffix;
        };
        if (endsWith("/frontend-cut2.slangp")) return Budget::Source1;
        if (endsWith("/frontend-smooth.slangp")) return Budget::Source2;
        if (endsWith("/external-scale3.slangp") || endsWith("/scalefx/scalefx.slangp") || endsWith("/scalefx-pq.slangp") ||
            endsWith("/scalefx-hlg.slangp") || endsWith("/scalefx-scrgb.slangp")) return Budget::Scale3;
        if (endsWith("/external-scale2.slangp") || endsWith("/xsal/2xsal.slangp") || endsWith("/eagle/super-2xsai.slangp") ||
            endsWith("/scalehq/2xScaleHQ.slangp") ||
            endsWith("/xsal-2x-pq.slangp") ||
            endsWith("/super-2xsai-pq.slangp") ||
            endsWith("/scalehq-2x-pq.slangp") ||
            endsWith("/xsal-2x-hlg.slangp") ||
            endsWith("/super-2xsai-hlg.slangp") ||
            endsWith("/scalehq-2x-hlg.slangp") ||
            endsWith("/xsal-2x-scrgb.slangp") ||
            endsWith("/super-2xsai-scrgb.slangp") ||
            endsWith("/scalehq-2x-scrgb.slangp")) return Budget::Scale2;
        return Budget::Ordinary;
    }

    static bool allows(Budget budget, const SlangFrameGeometry& g, uint32_t deviceLimit) noexcept {
        const uint32_t limit = std::min(maxDimension, deviceLimit);
        const auto extent = [limit](uint32_t w, uint32_t h) {
            return w && h && w <= limit && h <= limit;
        };
        if (!extent(g.sourceWidth, g.sourceHeight) || !extent(g.targetWidth, g.targetHeight) ||
            !extent(g.viewportWidth, g.viewportHeight) ||
            uint64_t(g.targetWidth) * g.targetHeight > maxRenderPixels ||
            uint64_t(g.viewportWidth) * g.viewportHeight > maxRenderPixels ||
            !std::isfinite(g.viewportX) || !std::isfinite(g.viewportY) ||
            g.viewportX < 0 || g.viewportY < 0 ||
            double(g.viewportX) + g.viewportWidth > g.targetWidth ||
            double(g.viewportY) + g.viewportHeight > g.targetHeight) return false;

        const uint64_t pixels = uint64_t(g.sourceWidth) * g.sourceHeight;
        if (budget == Budget::Source1 || budget == Budget::Source2) {
            // Reserve pessimistic 8-byte storage, two images and resize
            // overlap per source-sized intermediate; include row alignment.
            const uint64_t row = ((uint64_t(g.sourceWidth)*8 + 255)/256)*256;
            const uint64_t allocation = ((row*g.sourceHeight+65535)/65536)*65536;
            return allocation * (budget == Budget::Source2 ? 8u : 4u) <= maxIntermediateBytes;
        }
        if (budget == Budget::Scale3) {
            return uint64_t(g.sourceWidth) * 3 <= limit && uint64_t(g.sourceHeight) * 3 <= limit &&
                pixels * 160 <= maxIntermediateBytes;
        }
        if (budget == Budget::Scale2) {
            return uint64_t(g.sourceWidth) * 2 <= limit && uint64_t(g.sourceHeight) * 2 <= limit &&
                pixels * 32 + uint64_t(g.sourceWidth) * g.viewportHeight * 16 <= maxIntermediateBytes;
        }
        return true;
    }
};

// Immutable physical-device limits, scoped to the current native device and
// dispatch identity. A failed query never becomes cached evidence.
template<typename Key>
class SlangDeviceLimitCache {
    Key previous {};
    uint32_t limit = 0;
public:
    void reset() noexcept { limit = 0; previous = {}; }
    bool matches(const Key& key) const noexcept { return limit && previous == key; }
    template<typename Query>
    uint32_t get(const Key& key, Query query) {
        if (matches(key)) return limit;
        reset();
        const uint32_t value = query();
        if (value) {
            previous = key;
            limit = value;
        }
        return value;
    }
};

// One-entry memoization of pure geometry/graph admission. All reflected
// allocation limits are part of the key; preset changes explicitly reset it.
class SlangFrameAdmissionCache {
    SlangFrameGeometry previous {};
    uint32_t limit = 0, history = 0, feedback = 0;
    bool known = false, admitted = false;
public:
    void reset() noexcept { known = false; }
    template<typename Check>
    bool allows(const SlangFrameGeometry& g, uint32_t deviceLimit,
                uint32_t historyCount, uint32_t feedbackMask, Check check) {
        if (known && limit == deviceLimit && history == historyCount && feedback == feedbackMask &&
            previous.sourceWidth == g.sourceWidth && previous.sourceHeight == g.sourceHeight &&
            previous.targetWidth == g.targetWidth && previous.targetHeight == g.targetHeight &&
            previous.viewportX == g.viewportX && previous.viewportY == g.viewportY &&
            previous.viewportWidth == g.viewportWidth && previous.viewportHeight == g.viewportHeight)
            return admitted;
        const bool result = check();
        previous = g;
        limit = deviceLimit;
        history = historyCount;
        feedback = feedbackMask;
        admitted = result;
        known = true;
        return result;
    }
};

// Keep reflected allocation requirements after a budget-only rejection.
// This is not a live-chain capability: every newly created chain is queried
// again, and a real release/preset change clears the remembered requirements.
struct SlangRejectedReflection {
    uint32_t history = 0, feedback = 0;

    void reset() noexcept { history = feedback = 0; }

    template<typename Check>
    bool allows(const SlangFrameGeometry* geometry, Check check) const {
        if (!geometry) return history == 0 && feedback == 0;
        return check(*geometry, history, feedback);
    }
};

} // namespace libretrodroid
