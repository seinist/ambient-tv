// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "vulkanslanggeometry.h"
#include <array>
#include <fstream>
#include <string>
#include <string_view>
#include <cmath>
#include <cstdint>

namespace libretrodroid {

// Parse only the app-generated canonical descriptor once per selection. Never
// let an unbudgeted external graph reach librashader or allocate textures.
class SlangGraphBudget {
    struct Axis {
        enum class Type { Missing, Source, Viewport, Absolute };
        Type type = Type::Missing;
        double scale = 0;
    };
    struct Pass { Axis x, y; };
    std::array<Pass, 16> passes {};
    unsigned count = 0;
    bool valid = false;
    bool external = false;

    static bool number(std::string_view s, double& out) {
        if (s.empty() || s.size() > 20) return false;
        // Decimal only. Reject exponent, NaN and locale-dependent input.
        double n = 0, fraction = 1;
        bool dot = false, digit = false;
        for (char c : s) {
            if (c == '.' && !dot) { dot = true; continue; }
            if (c < '0' || c > '9') return false;
            digit = true;
            if (dot) { fraction *= 0.1; n += (c - '0') * fraction; }
            else n = n * 10 + c - '0';
        }
        out = n;
        return digit && std::isfinite(out);
    }
    static bool setType(Axis& a, std::string_view type) {
        if (a.type != Axis::Type::Missing) return false;
        if (type == "source") a.type = Axis::Type::Source;
        else if (type == "viewport") a.type = Axis::Type::Viewport;
        else if (type == "absolute") a.type = Axis::Type::Absolute;
        else return false;
        return true;
    }
    static bool axisValid(const Axis& a) {
        if (a.type == Axis::Type::Absolute)
            return a.scale >= 1 && a.scale <= 2048 && std::floor(a.scale) == a.scale;
        return a.type != Axis::Type::Missing && a.scale >= 0.125 && a.scale <= 4;
    }
    static uint64_t extent(const Axis& a, uint64_t previous, uint64_t viewport) {
        const double base = a.type == Axis::Type::Source ? previous :
            a.type == Axis::Type::Viewport ? viewport : 1;
        // Conservative ceiling, including floating point rounding.
        return uint64_t(std::ceil(base * a.scale));
    }
public:
    bool requested() const { return external; }
    void parse(const std::string& path) {
        *this = SlangGraphBudget{};
        const auto slash = path.find_last_of('/');
        const auto name = path.substr(slash == std::string::npos ? 0 : slash + 1);
        external = name.rfind("external-graph-", 0) == 0;
        if (!external) return;
        std::ifstream in(path, std::ios::binary);
        if (!in) return;
        std::string line;
        size_t bytes = 0;
        while (std::getline(in, line)) {
            bytes += line.size() + 1;
            if (bytes > 16 * 1024 || line.size() > 4096) return;
            const auto eq = line.find(" = ");
            if (eq == std::string::npos) return;
            const std::string_view key(line.data(), eq);
            const std::string_view value(line.data() + eq + 3, line.size() - eq - 3);
            if (key == "shaders") {
                double n = 0;
                if (count || !number(value, n) || n < 1 || n > passes.size() || std::floor(n) != n) return;
                count = unsigned(n);
                continue;
            }
            const auto assign = [&](std::string_view prefix, bool x, bool type) -> int {
                if (key.substr(0, prefix.size()) != prefix) return 0;
                double n = 0;
                if (!number(key.substr(prefix.size()), n) || n >= count || std::floor(n) != n) return -1;
                auto& a = x ? passes[unsigned(n)].x : passes[unsigned(n)].y;
                if (type) return setType(a, value) ? 1 : -1;
                if (a.scale != 0 || !number(value, a.scale)) return -1;
                return 1;
            };
            for (const int result : {assign("scale_type_x", true, true), assign("scale_type_y", false, true),
                                     assign("scale_x", true, false), assign("scale_y", false, false)}) {
                if (result < 0) return;
            }
        }
        if (!count) return;
        for (unsigned i = 0; i < count; ++i) {
            if (!axisValid(passes[i].x) || !axisValid(passes[i].y)) return;
        }
        valid = true;
    }
    bool allows(const SlangFrameGeometry& g, uint32_t deviceLimit) const {
        if (!external) return true;
        if (!valid || !SlangGeometryPolicy::allows(SlangGeometryPolicy::Budget::Ordinary, g, deviceLimit)) return false;
        const uint64_t limit = std::min(deviceLimit, SlangGeometryPolicy::maxDimension);
        uint64_t w = g.sourceWidth, h = g.sourceHeight, total = 0;
        // LUTs are capped at four 1024x1024 textures; reserve 16 MiB even if absent.
        constexpr uint64_t budget = SlangGeometryPolicy::maxIntermediateBytes - 16ull * 1024 * 1024;
        for (unsigned i = 0; i < count; ++i) {
            w = extent(passes[i].x, w, g.viewportWidth);
            h = extent(passes[i].y, h, g.viewportHeight);
            if (!w || !h || w > limit || h > limit) return false;
            if (i + 1 == count) {
                // The last pass is drawn into the existing output target.
                if (w != g.viewportWidth || h != g.viewportHeight) return false;
            } else {
                // Worst-case RGBA32F plus a second allocation during resize.
                const uint64_t bytes = w * h * 32;
                if (bytes > budget - total) return false;
                total += bytes;
            }
        }
        return true;
    }
};
}
