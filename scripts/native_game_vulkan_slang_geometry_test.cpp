// SPDX-License-Identifier: GPL-3.0-or-later
#include "vulkanslanggeometry.h"
#include "vulkanslanggraphbudget.h"
#include <filesystem>
#include <fstream>
#include <cassert>
#include <cstdio>
#include <limits>

using libretrodroid::SlangFrameGeometry;
using Policy = libretrodroid::SlangGeometryPolicy;
using Budget = Policy::Budget;

int main() {
    assert(Policy::classify("/packs/scalefx/scalefx.slangp") == Budget::Scale3);
    assert(Policy::classify("/packs/xsal/2xsal.slangp") == Budget::Scale2);
    assert(Policy::classify("/packs/eagle/super-2xsai.slangp") == Budget::Scale2);
    assert(Policy::classify("/packs/scalehq/2xScaleHQ.slangp") == Budget::Scale2);
    assert(Policy::classify("/packs/scalefx/scalefx.slangp.backup") == Budget::Ordinary);
    assert(Policy::classify("") == Budget::Ordinary);
    for (unsigned i = 0; i < 10000; ++i) {
        const SlangFrameGeometry base {320, 240, 1920, 1080, 240, 0, 1440, 1080};
        for (auto budget : {Budget::Ordinary, Budget::Scale2, Budget::Scale3}) {
            assert(Policy::allows(budget, base, 8192));
            assert(!Policy::allows(budget, base, 1024));
            auto g = base;
            g.viewportX = -1;
            assert(!Policy::allows(budget, g, 8192));
            g = base; g.viewportY = 1;
            assert(!Policy::allows(budget, g, 8192));
            g = base; g.viewportX = std::numeric_limits<float>::quiet_NaN();
            assert(!Policy::allows(budget, g, 8192));
            g = base; g.viewportY = std::numeric_limits<float>::infinity();
            assert(!Policy::allows(budget, g, 8192));
            g = base; g.targetWidth = std::numeric_limits<uint32_t>::max();
            assert(!Policy::allows(budget, g, 8192));
            g = base; g.sourceWidth = 0;
            assert(!Policy::allows(budget, g, 8192));
            g = base; g.viewportWidth = 0;
            assert(!Policy::allows(budget, g, 8192));
            g = base; g.targetWidth = 4096; g.targetHeight = 2161;
            assert(!Policy::allows(budget, g, 8192));
        }
        SlangFrameGeometry large {1024, 1024, 1920, 1080, 0, 0, 1080, 1080};
        assert(Policy::allows(Budget::Ordinary, large, 8192));
        assert(Policy::allows(Budget::Scale2, large, 8192));
        assert(!Policy::allows(Budget::Scale3, large, 8192));
        large.sourceWidth = large.sourceHeight = 2048;
        assert(!Policy::allows(Budget::Scale2, large, 8192));
        const SlangFrameGeometry smallDevice {700, 100, 1024, 768, 0, 0, 1024, 768};
        assert(Policy::allows(Budget::Ordinary, smallDevice, 1024));
        assert(!Policy::allows(Budget::Scale2, smallDevice, 1024));
        assert(!Policy::allows(Budget::Scale3, smallDevice, 1024));
    }
    {
        const auto dir = std::filesystem::temp_directory_path() / "ambient-slang-graph-budget";
        std::filesystem::create_directories(dir);
        const auto file = dir / "external-graph-sdr.slangp";
        { std::ofstream out(dir / "pass0.slang"); out << "#version 450\n#pragma format R32G32B32A32_SFLOAT\n"; }
        { std::ofstream out(dir / "pass1.slang"); out << "#version 450\n"; }
        { std::ofstream out(file); out << "shaders = 2\nshader0 = pass0.slang\nshader1 = pass1.slang\n"
            "scale_type_x0 = source\nscale_type_y0 = source\nscale_x0 = 2.0\nscale_y0 = 2.0\n"
            "scale_type_x1 = viewport\nscale_type_y1 = viewport\nscale_x1 = 1.0\nscale_y1 = 1.0\n"; }
        libretrodroid::SlangGraphBudget graph;
        graph.parse(file.string());
        SlangFrameGeometry g {320, 240, 1920, 1080, 240, 0, 1440, 1080};
        assert(graph.requested() && graph.allows(g, 8192));
        g.sourceWidth = g.sourceHeight = 2048;
        assert(!graph.allows(g, 8192));
        // A viewport-sized FP16 pass (FSR EASU) fits at 1080p and 4K.
        // A pair of RGBA32F viewport buffers does not fit the same limit.
        { std::ofstream out(file); out << "shaders = 2\nshader0 = pass0.slang\nshader1 = pass1.slang\n"
            "scale_type_x0 = viewport\nscale_type_y0 = viewport\nscale_x0 = 1.0\nscale_y0 = 1.0\n"
            "scale_type_x1 = viewport\nscale_type_y1 = viewport\nscale_x1 = 1.0\nscale_y1 = 1.0\n"; }
        g = {320,240,3840,2160,480,0,2880,2160};
        graph.parse(file.string());
        assert(!graph.allows(g,8192));
        { std::ofstream out(dir / "pass0.slang"); out << "#version 450\n#pragma format R16G16B16A16_SFLOAT\n"; }
        graph.parse(file.string());
        assert(graph.allows(g,8192));
        { std::ofstream out(file); out << "shaders = 17\n"; }
        graph.parse(file.string());
        assert(!graph.allows(g, 8192));
        // Preserve the exact double ceiling and wide byte accounting across the
        // bounded extent conversion. Exercise mixed axis sources, fractional
        // scales, the device limit and the 112 MiB intermediate budget.
        struct Scale { const char* text; double value; };
        const Scale scales[] = {{"0.125", 0.125}, {"0.25", 0.25}, {"0.5", 0.5},
            {"1.0", 1.0}, {"1.25", 1.25}, {"2.0", 2.0}, {"4.0", 4.0}};
        for (const auto& scale : scales) for (bool absolute : {false, true}) {
            { std::ofstream out(file); out << "shaders = 2\nshader0 = pass0.slang\nshader1 = pass1.slang\n"
                "scale_type_x0 = source\nscale_type_y0 = " << (absolute ? "absolute" : "viewport")
                << "\nscale_x0 = " << scale.text << "\nscale_y0 = " << (absolute ? "2048" : scale.text)
                << "\nscale_type_x1 = viewport\nscale_type_y1 = viewport\nscale_x1 = 1.0\nscale_y1 = 1.0\n"; }
            graph.parse(file.string());
            for (uint32_t limit : {1024u, 2048u, 4096u, 8192u, UINT32_MAX})
                for (uint32_t width : {1u, 127u, 255u, 511u, 1023u, 1024u, 2047u, 2048u, 4095u, 4096u, 8191u, 8192u})
                    for (uint32_t height : {1u, 127u, 255u, 511u, 1023u, 1080u, 2047u, 2048u}) {
                        const SlangFrameGeometry geometry {width, 1, 640, height, 0, 0, 640, height};
                        const uint64_t maxExtent = std::min(limit, Policy::maxDimension);
                        const uint64_t w = uint64_t(std::ceil(double(width) * scale.value));
                        const uint64_t h = absolute ? 2048 : uint64_t(std::ceil(double(height) * scale.value));
                        const uint64_t row = ((w * 8 + 255) / 256) * 256;
                        const uint64_t bytes = ((row * h + 65535) / 65536) * 65536 * 2;
                        constexpr uint64_t budget = Policy::maxIntermediateBytes - 16ull * 1024 * 1024;
                        const bool expected = Policy::allows(Budget::Ordinary, geometry, limit) &&
                            w && h && w <= maxExtent && h <= maxExtent && bytes <= budget;
                        assert(graph.allows(geometry, limit) == expected);
                    }
        }
        std::filesystem::remove_all(dir);
    }
    std::puts("PASS: 10000 Slang geometry/budget cycles and preset classification");
}
