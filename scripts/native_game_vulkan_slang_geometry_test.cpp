// SPDX-License-Identifier: GPL-3.0-or-later
#include "vulkanslanggeometry.h"
#include "vulkanslanggraphbudget.h"
#include <filesystem>
#include <fstream>
#include <cassert>
#include <array>
#include <cstdio>
#include <limits>

using libretrodroid::SlangFrameGeometry;
using Policy = libretrodroid::SlangGeometryPolicy;
using Budget = Policy::Budget;

int main() {
    // Mirror the pinned runtime's positive f32 multiply/round/minimum-one
    // contract independently. Verify both safety and reduced overestimation.
    {
        const auto runtimeExtent = [](uint64_t base, double factor) {
            return std::max<uint64_t>(1, static_cast<uint64_t>(
                std::round(static_cast<float>(base) * static_cast<float>(factor))));
        };
        const auto upperExtent = libretrodroid::SlangGraphBudget::relativeExtentUpper;
        uint64_t checks = 0, reductions = 0;
        for (uint64_t base=1;base<=8192;++base) {
            for (double factor : {0.125,0.2,0.25,0.3,0.3333333333333333,0.49,0.5,0.51,
                    0.6,0.6666666666666666,0.75,0.9,1.,1.1,1.25,1.3333333333333333,
                    1.5,1.75,2.,2.5,3.,4.}) {
                for (double scale : {factor,std::nextafter(factor,0.),std::nextafter(factor,5.)}) {
                    const auto actual = runtimeExtent(base,scale);
                    const auto upper = upperExtent(base,scale);
                    const auto old = static_cast<uint64_t>(std::ceil(base*scale));
                    assert(actual <= upper && upper <= old);
                    reductions += upper < old;
                    ++checks;
                }
            }
            for (uint64_t n : {base/2,base,base*2,base*3}) {
                const double factor = (n+0.5)/base;
                if (factor > 4 || factor < 0.125) continue;
                for (double scale : {factor,std::nextafter(factor,0.),std::nextafter(factor,5.)}) {
                    assert(runtimeExtent(base,scale) <= upperExtent(base,scale));
                    assert(upperExtent(base,scale) <= static_cast<uint64_t>(std::ceil(base*scale)));
                    ++checks;
                }
            }
        }
        for (uint64_t start=1;start<=8192;++start) {
            for (double factor : {0.125,0.3333333333333333,0.6,0.9,1.,1.1,1.5,2.,4.}) {
                uint64_t actual=start,upper=start,old=start;
                for (unsigned pass=0;pass<16;++pass) {
                    if (old>8192) break;
                    actual=runtimeExtent(actual,factor);
                    upper=upperExtent(upper,factor);
                    old=static_cast<uint64_t>(std::ceil(old*factor));
                    assert(actual<=upper && upper<=old);
                    ++checks;
                }
            }
        }
        assert(reductions > 0);
        std::printf("PASS %llu extent comparisons, %llu single-pass reductions\n",
            static_cast<unsigned long long>(checks),static_cast<unsigned long long>(reductions));
    }
    {
        libretrodroid::SlangFrameAdmissionCache actual, probe;
        const SlangFrameGeometry full {320,240,16,16,0,2,16,12};
        const SlangFrameGeometry minimum {320,240,16,16,0,0,1,1};
        unsigned actualChecks = 0, probeChecks = 0;
        for (unsigned frame = 0; frame < 10000; ++frame) {
            assert(!actual.allows(full,8192,0,0,[&] { ++actualChecks; return false; }));
            assert(probe.allows(minimum,8192,0,0,[&] { ++probeChecks; return true; }));
        }
        assert(actualChecks == 1 && probeChecks == 1);
        assert(!probe.allows(minimum,8192,1,0,[&] { ++probeChecks; return false; }));
        assert(probeChecks == 2 && actualChecks == 1);
        actual.reset(); probe.reset();
        assert(actual.allows(full,8192,0,0,[&] { ++actualChecks; return true; }));
        assert(!probe.allows(minimum,8192,0,0,[&] { ++probeChecks; return false; }));
        assert(actualChecks == 2 && probeChecks == 3);
    }
    {
        using Key = std::array<unsigned,4>;
        for (unsigned field = 0; field < 4; ++field) {
            libretrodroid::SlangDeviceLimitCache<Key> cache;
            const Key first {1,2,3,4};
            auto second = first;
            ++second[field];
            unsigned calls = 0;
            auto query = [&](uint32_t value) { ++calls; return value; };
            for (unsigned i = 0; i < 120; ++i)
                assert(cache.get(first,[&] { return query(8192); }) == 8192);
            assert(calls == 1);
            assert(cache.get(second,[&] { return query(0); }) == 0);
            assert(calls == 2);
            assert(cache.get(second,[&] { return query(4096); }) == 4096);
            for (unsigned i = 0; i < 120; ++i)
                assert(cache.get(second,[&] { return query(8192); }) == 4096);
            assert(calls == 3);
            // Preserve a live device during a chain-only budget rejection.
            auto saved = cache;
            cache.reset();
            cache = saved;
            assert(cache.get(second,[&] { return query(0); }) == 4096);
            assert(calls == 3);
            // Explicit retirement invalidates even recycled numeric handles.
            cache.reset();
            assert(cache.get(second,[&] { return query(2048); }) == 2048);
            assert(calls == 4);
            assert(cache.get(first,[&] { return query(8192); }) == 8192);
            assert(calls == 5);
        }
    }
    // A lower-bound viewport may reject only if every valid tiny-probe
    // viewport rejects. Cover scale-dependent and ordinary geometry policies.
    for (auto budget : {Policy::Budget::Ordinary, Policy::Budget::Scale2, Policy::Budget::Scale3,
                       Policy::Budget::Source1, Policy::Budget::Source2}) {
        for (uint32_t w : {1u,320u,1024u,2048u,4096u,8192u,8193u}) {
            for (uint32_t h : {1u,240u,1024u,2048u,4096u,8192u,8193u}) {
                const SlangFrameGeometry minimum {w,h,16,16,0,0,1,1};
                const bool admitted = Policy::allows(budget,minimum,8192);
                for (uint32_t vw=1;vw<=16;++vw) for (uint32_t vh=1;vh<=16;++vh) {
                    const SlangFrameGeometry actual {w,h,16,16,0,0,vw,vh};
                    assert(admitted || !Policy::allows(budget,actual,8192));
                }
            }
        }
    }
    {
        const SlangFrameGeometry small {320,240,1920,1080,240,0,1440,1080};
        const SlangFrameGeometry large {2048,2048,1920,1080,240,0,1440,1080};
        const libretrodroid::SlangGraphBudget graph;
        for (uint32_t history = 0; history <= 2; ++history) {
            for (uint32_t feedback = 0; feedback < 4; ++feedback) {
                libretrodroid::SlangRejectedReflection rejected {history, feedback};
                unsigned checks = 0;
                auto check = [&](const SlangFrameGeometry& g, uint32_t h, uint32_t f) {
                    ++checks;
                    return graph.allows(g,8192,h,f);
                };
                for (unsigned frame = 0; frame < 120; ++frame) {
                    assert(rejected.allows(&small, check) == (feedback == 0));
                    assert(rejected.allows(&large, check) == (history == 0 && feedback == 0));
                    assert(rejected.allows(nullptr, check) == (history == 0 && feedback == 0));
                }
                assert(checks == 240);
                rejected.reset();
                assert(rejected.allows(nullptr, check));
                assert(rejected.allows(&small, check));
                assert(rejected.allows(&large, check));
                assert(checks == 242);
            }
        }
    }
    {
        libretrodroid::SlangFrameAdmissionCache cache;
        const SlangFrameGeometry base {320,240,1920,1080,240,0,1440,1080};
        unsigned evaluations = 0;
        auto verify = [&](const SlangFrameGeometry& g, uint32_t limit, uint32_t history,
                          uint32_t feedback, bool accept, unsigned expectedEvaluations) {
            for (unsigned frame = 0; frame < 120; ++frame) {
                assert(cache.allows(g, limit, history, feedback, [&] {
                    ++evaluations;
                    return accept;
                }) == accept);
            }
            assert(evaluations == expectedEvaluations);
        };
        verify(base,8192,0,0,true,1);
        verify(base,8192,0,0,true,1);
        auto g = base;
        ++g.sourceWidth; verify(g,8192,0,0,false,2);
        ++g.sourceHeight; verify(g,8192,0,0,true,3);
        ++g.targetWidth; verify(g,8192,0,0,false,4);
        ++g.targetHeight; verify(g,8192,0,0,true,5);
        ++g.viewportX; verify(g,8192,0,0,false,6);
        ++g.viewportY; verify(g,8192,0,0,true,7);
        ++g.viewportWidth; verify(g,8192,0,0,false,8);
        ++g.viewportHeight; verify(g,8192,0,0,true,9);
        verify(g,4096,0,0,false,10);
        verify(g,4096,1,0,true,11);
        verify(g,4096,1,1,false,12);
        cache.reset(); verify(g,4096,1,1,true,13);
        g.viewportX = std::numeric_limits<float>::quiet_NaN();
        verify(g,4096,1,1,false,133);
        g = base; verify(g,8192,0,0,true,134);
    }
    for (const std::string stem : {"external-graph", "sharp-bilinear", "color-boost", "crt-light", "crt-geometry", "crt-aperture", "crt-glow", "ntsc", "sabr", "xbr-lv2", "xbrz-freescale", "super-eagle", "xsal-2x", "super-2xsai", "scalehq-2x", "scalefx", "gb-dmg", "gbc-grid"}) {
        const char* suffixes[] = {".slangp", "-pq.slangp", "-hlg.slangp", "-scrgb.slangp"};
        for (uint32_t t = 0; t < 4; ++t) {
            const auto file = stem + suffixes[t];
            for (const std::string prefix : {"/", "/nested/", "relative/"}) {
                assert(Policy::presetTransfer(prefix + file) == t);
                assert(Policy::presetTransfer(prefix + "unknown-" + file) == 0);
                assert(Policy::presetTransfer(prefix + file + ".backup") == 0);
                assert(Policy::presetTransfer(prefix + file + "/child") == 0);
            }
            assert(Policy::presetTransfer(file) == 0);
        }
    }
    for (const std::string path : {"", "/", "/unknown-pq.slangp", "/sabr-PQ.slangp",
            "/sabr-pq.slangp/", "/sabr-pq.slangp\n"}) {
        assert(Policy::presetTransfer(path) == 0);
    }
    assert(Policy::classify("/packs/scalefx/scalefx.slangp") == Budget::Scale3);
    assert(Policy::classify("/packs/xsal/2xsal.slangp") == Budget::Scale2);
    assert(Policy::classify("/packs/eagle/super-2xsai.slangp") == Budget::Scale2);
    assert(Policy::classify("/packs/scalehq/2xScaleHQ.slangp") == Budget::Scale2);
    assert(Policy::classify("/packs/scalefx/scalefx.slangp.backup") == Budget::Ordinary);
    assert(Policy::classify("") == Budget::Ordinary);
    assert(Policy::classify("/assets/frontend-cut2.slangp") == Budget::Source1);
    assert(Policy::classify("/assets/frontend-smooth.slangp") == Budget::Source2);
    const SlangFrameGeometry cut {2048,2048,1920,1080,0,0,1920,1080};
    assert(Policy::allows(Budget::Source1, cut,8192));
    assert(!Policy::allows(Budget::Source2, cut,8192));
    for (unsigned i = 0; i < 10000; ++i) {
        const SlangFrameGeometry base {320, 240, 1920, 1080, 240, 0, 1440, 1080};
        for (auto budget : {Budget::Ordinary, Budget::Scale2, Budget::Scale3, Budget::Source1, Budget::Source2}) {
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
        // Header-only fixtures exercise the budget parser, not PNG decode.
        const auto writeLut = [&](unsigned i, uint32_t w, uint32_t h,
                                  unsigned depth=8, unsigned color=6, size_t size=33) {
            std::array<unsigned char,33> png {137,80,78,71,13,10,26,10,
                0,0,0,13,73,72,68,82};
            const auto put32 = [&](size_t at,uint32_t v) {
                for (unsigned j=0;j<4;++j) png[at+j]=static_cast<unsigned char>(v>>(24-8*j));
            };
            put32(16,w); put32(20,h); png[24]=depth; png[25]=color;
            std::ofstream out(dir/("lut"+std::to_string(i)+".png"),std::ios::binary);
            out.write(reinterpret_cast<const char*>(png.data()),std::min(size,png.size()));
            if (size>png.size()) { out.seekp(size-1); out.put(0); }
        };
        for (unsigned i=0;i<4;++i) writeLut(i,1,1);
        { std::ofstream out(dir / "pass0.slang"); out << "#version 450\n#pragma format R32G32B32A32_SFLOAT\n"; }
        { std::ofstream out(dir / "pass1.slang"); out << "#version 450\n"; }
        { std::ofstream out(file); out << "shaders = 2\nshader0 = pass0.slang\nshader1 = pass1.slang\n"
            "scale_type_x0 = source\nscale_type_y0 = source\nscale_x0 = 2.0\nscale_y0 = 2.0\n"
            "scale_type_x1 = viewport\nscale_type_y1 = viewport\nscale_x1 = 1.0\nscale_y1 = 1.0\n"; }
        libretrodroid::SlangGraphBudget graph;
        graph.parse(file.string());
        SlangFrameGeometry g {320, 240, 1920, 1080, 240, 0, 1440, 1080};
        assert(graph.requested() && graph.allows(g, 8192));
        assert(graph.allows(g, 8192, 1) && graph.allows(g, 8192, 2));
        assert(!graph.allows(g, 8192, 3));
        assert(graph.allows(g,8192,0,1u));
        assert(graph.allows(g,8192,2,1u));
        assert(graph.allows(g,8192,0,2u)); // bounded final-pass feedback
        assert(graph.allows(g,8192,0,3u)); // both retained outputs
        assert(!graph.allows(g,8192,0,4u)); // nonexistent pass
        assert(libretrodroid::SlangGraphBudget::historyBytes(g, 0) == 0);
        const auto bytes = libretrodroid::SlangGraphBudget::historyBytes(g, 2);
        assert(bytes == 5ull * ((uint64_t(320)*8*240 + 65535)/65536)*65536);
        auto historyHeavy = g;
        historyHeavy.sourceWidth = historyHeavy.sourceHeight = 2048;
        assert(!graph.allows(historyHeavy,8192,2));
        libretrodroid::SlangGraphBudget bundled;
        assert(bundled.allows(g,8192,2) && !bundled.allows(historyHeavy,8192,2));
        g.sourceWidth = g.sourceHeight = 2048;
        assert(!graph.allows(g, 8192));
        // Full target dimensions, not the letterboxed viewport, determine
        // actual pool allocation. A 4K FP16 intermediate exceeds this budget.
        { std::ofstream out(file); out << "shaders = 2\nshader0 = pass0.slang\nshader1 = pass1.slang\n"
            "scale_type_x0 = viewport\nscale_type_y0 = viewport\nscale_x0 = 1.0\nscale_y0 = 1.0\n"
            "scale_type_x1 = viewport\nscale_type_y1 = viewport\nscale_x1 = 1.0\nscale_y1 = 1.0\n"; }
        g = {320,240,3840,2160,480,0,2880,2160};
        graph.parse(file.string());
        assert(!graph.allows(g,8192));
        { std::ofstream out(dir / "pass0.slang"); out << "#version 450\n#pragma format R16G16B16A16_SFLOAT\n"; }
        graph.parse(file.string());
        assert(!graph.allows(g,8192));
        g = {320,240,1920,1080,240,0,1440,1080};
        assert(graph.allows(g,8192));
        assert(graph.allows(g,8192,0,2u));
        g = {320,240,3840,2160,480,0,2880,2160};
        assert(!graph.allows(g,8192,0,1u)); // full-target FP16 feedback exceeds budget
        // Match the actual temporal GPU tests and prove that the initial
        // unreflected graph fits before reflection rejects retained textures.
        { std::ofstream out(dir / "pass0.slang"); out << "#version 450\n"; }
        { std::ofstream out(dir / "pass1.slang"); out << "#version 450\n"; }
        const SlangFrameGeometry smallTemporal {16,12,16,12,0,0,16,12};
        for (const bool finalFeedback : {false,true}) {
            { std::ofstream out(file);
              out << (finalFeedback ? "shaders = 1\n" : "shaders = 2\n");
              out << "shader0 = pass0.slang\n";
              if (finalFeedback) {
                  out << "scale_type_x0 = viewport\nscale_type_y0 = viewport\nscale_x0 = 1.0\nscale_y0 = 1.0\n";
              } else {
                  out << "shader1 = pass1.slang\nscale_type_x0 = source\nscale_type_y0 = source\nscale_x0 = 1.0\nscale_y0 = 1.0\n"
                         "scale_type_x1 = viewport\nscale_type_y1 = viewport\nscale_x1 = 1.0\nscale_y1 = 1.0\n";
              }
            }
            graph.parse(file.string());
            const SlangFrameGeometry overBudget = finalFeedback
                ? SlangFrameGeometry{16,12,3840,2160,0,0,3840,2160}
                : SlangFrameGeometry{3072,2048,2560,1440,0,0,2560,1440};
            assert(graph.allows(overBudget,8192));
            assert(!graph.allows(overBudget,8192,0,1));
            libretrodroid::SlangRejectedReflection rejected {0,1};
            libretrodroid::SlangFrameAdmissionCache cache;
            unsigned evaluations = 0;
            auto check = [&](const SlangFrameGeometry& geometry, uint32_t history, uint32_t feedback) {
                return cache.allows(geometry,8192,history,feedback,[&] {
                    ++evaluations;
                    return graph.allows(geometry,8192,history,feedback);
                });
            };
            for (unsigned frame = 0; frame < 120; ++frame)
                assert(!rejected.allows(&overBudget,check));
            assert(evaluations == 1);
            assert(rejected.allows(&smallTemporal,check));
            assert(evaluations == 2);
            rejected.reset();
            assert(rejected.allows(&overBudget,check));
            assert(evaluations == 3);
        }
        // The temporal metadata contract cannot be repaired by resizing.
        libretrodroid::SlangGraphBudget builtIn;
        for (unsigned h=0;h<4;++h) for (unsigned mask=0;mask<256;++mask)
            assert(builtIn.acceptsReflection(h,mask) == (h<=2 && mask==0));
        { std::ofstream out(file); out << "shaders = 3\n";
          for (unsigned i=0;i<3;++i) {
              out << "shader" << i << " = pass" << i << ".slang\n";
              out << "scale_type_x" << i << " = viewport\nscale_type_y" << i << " = viewport\n";
              out << "scale_x" << i << " = 1.0\nscale_y" << i << " = 1.0\n";
          }
        }
        { std::ofstream out(dir / "pass2.slang"); out << "#version 450\n"; }
        graph.parse(file.string());
        assert(graph.validForAdmission());
        for (unsigned h=0;h<4;++h) for (unsigned mask=0;mask<256;++mask)
            assert(graph.acceptsReflection(h,mask) == (h<=2 && mask<7));
        { std::ofstream out(file); out << "shaders = 1\nshader0 = pass0.slang\n"
            "scale_type_x0 = source\nscale_type_y0 = viewport\nscale_x0 = 1.0\nscale_y0 = 1.0\n"; }
        graph.parse(file.string());
        assert(graph.requested() && !graph.validForAdmission() && !graph.acceptsReflection(0,0));
        // Reject noncanonical numeric aliases and duplicate format overrides.
        const std::string canonical = "shaders = 1\nshader0 = pass0.slang\n"
            "scale_type_x0 = viewport\nscale_type_y0 = viewport\nscale_x0 = 1.0\nscale_y0 = 1.0\n";
        // Missing/empty/oversized source files must fail admission rather
        // than reaching the runtime as an apparently valid 16-byte format.
        { std::ofstream out(file); out << canonical; }
        std::filesystem::remove(dir/"pass0.slang");
        graph.parse(file.string());
        assert(!graph.validForAdmission() && !graph.allows(g,8192));
        for (size_t size : {0u,1u,512u*1024u,512u*1024u+1u}) {
            { std::ofstream out(dir/"pass0.slang",std::ios::binary);
              if(size){out.seekp(size-1);out.put(' ');} }
            graph.parse(file.string());
            assert(graph.validForAdmission() == (size>=1 && size<=512u*1024u));
        }
        { std::ofstream out(dir/"pass0.slang"); out << "#version 450\n"; }
        for (const std::string suffix : {"", "0", "00", "0.0", "0.", ".0", "+0", "-0", " 0", "0 ",
                "1", "16", "4294967296", "9999999999999999999999"}) {
            for (const std::string prefix : {"shader", "scale_type_x", "scale_type_y", "scale_x", "scale_y"}) {
                std::string malformed = canonical;
                const std::string key = prefix + "0 = ";
                const auto pos = malformed.find(key);
                assert(pos != std::string::npos);
                malformed.replace(pos, key.size(), prefix + suffix + " = ");
                { std::ofstream out(file); out << malformed; }
                graph.parse(file.string());
                assert(graph.validForAdmission() == (suffix == "0"));
            }
            for (const std::string prefix : {"float_framebuffer", "srgb_framebuffer"}) {
                { std::ofstream out(file); out << canonical << prefix << suffix << " = false\n"; }
                graph.parse(file.string());
                assert(graph.validForAdmission() == (suffix == "0"));
            }
        }
        // A zero first scale is still a present key; duplicates must never
        // change the budget parser's interpretation of the runtime preset.
        for (const std::string axis : {"scale_x0", "scale_y0"}) {
            const auto key = axis + " = ";
            for (const std::string first : {"0", "0.0", "1.0", "2.0"}) {
                for (const std::string second : {"0", "0.0", "1.0", "2.0"}) {
                    auto duplicate = canonical;
                    const auto pos = duplicate.find(key);
                    assert(pos != std::string::npos);
                    duplicate.replace(pos + key.size(), 3, first);
                    { std::ofstream out(file); out << duplicate << key << second << "\n"; }
                    graph.parse(file.string());
                    assert(!graph.validForAdmission() && !graph.allows(g,8192));
                }
            }
        }
        for (const std::string key : {"float_framebuffer0", "srgb_framebuffer0"}) {
            for (const std::string first : {"true", "false"}) {
                for (const std::string second : {"true", "false"}) {
                    { std::ofstream out(file); out << canonical << key << " = " << first << "\n"; }
                    graph.parse(file.string());
                    assert(graph.validForAdmission());
                    { std::ofstream out(file); out << canonical << key << " = " << first << "\n"
                        << key << " = " << second << "\n"; }
                    graph.parse(file.string());
                    assert(!graph.validForAdmission() && !graph.allows(g,8192));
                }
            }
        }
        for (const std::string value : {"0", "01", "1.0", "1.", "+1", "-1", " 1", "1 ",
                "17", "4294967296", "9999999999999999999999"}) {
            std::string malformed = canonical;
            malformed.replace(10,1,value);
            { std::ofstream out(file); out << malformed; }
            graph.parse(file.string());
            assert(!graph.validForAdmission());
        }
        // Ordinary symbols with a reserved *prefix* are legal in typed
        // manifests, provided the suffix is not a pass index.
        for (const std::string prefix : {"shader", "scale_type_x", "scale_type_y", "scale_x",
                "scale_y", "float_framebuffer", "srgb_framebuffer"}) {
            for (const std::string suffix : {"", "Strength", "_gain", "2Gain", "0_LUT"}) {
                const auto symbol = prefix + suffix;
                { std::ofstream out(file); out << canonical << "parameters = " << symbol << "\n"
                    << symbol << " = 0.5\n"; }
                graph.parse(file.string());
                assert(graph.validForAdmission());
                { std::ofstream out(file); out << canonical << "textures = " << symbol << "\n"
                    << symbol << " = lut0.png\n" << symbol << "_linear = false\n"
                    << symbol << "_wrap_mode = clamp_to_edge\n" << symbol << "_mipmap = false\n"; }
                graph.parse(file.string());
                assert(graph.validForAdmission());
            }
        }
        // Upstream gives combined scale directives precedence and trims
        // whitespace before parsing keys. The typed snapshot never emits them.
        for (const std::string prefix : {"scale", "scale_type", "mipmap",
                "mipmap_input", "repeat_mode", "texture_wrap_mode"}) {
            for (const std::string suffix : {"0","00","1","15","999999999999999999999"}) {
                { std::ofstream out(file); out << canonical << prefix << suffix << " = 4\n"; }
                graph.parse(file.string());
                assert(!graph.validForAdmission());
            }
        }
        for (const std::string line : {" scale_x0 = 4", "\tscale_type0 = source",
                "scale_x0  = 4", "float_framebuffer0 = true # comment",
                "#reference = other.slangp", "/* = x", "X = \"foo\"", "X = a/b",
                "X = a//b", "X = ", "X = a b", "X = a\r"}) {
            { std::ofstream out(file); out << canonical << line << "\n"; }
            graph.parse(file.string());
            assert(!graph.validForAdmission());
        }
        { std::ofstream out(file); out << canonical << "filter_linear0 = true\nwrap_mode0 = clamp_to_edge\n"
            "parameters = Strength;scale\nStrength = -1.2E-4\nscale = 0.5\n"
            "textures = LUT\nLUT = lut0.png\nLUT_linear = false\nLUT_wrap_mode = repeat\nLUT_mipmap = false\n"; }
        graph.parse(file.string());
        assert(graph.validForAdmission());
        // Named parameters can otherwise shadow scale/type directives in
        // upstream, and unknown path-valued keys become undeclared LUTs.
        for (const std::string name : {"shaders", "scale_x0", "scale_type_x0",
                "float_framebuffer0", "mipmap0", "feedback_pass", "shader0"}) {
            { std::ofstream out(file); out << canonical << "parameters = " << name << "\n"; }
            graph.parse(file.string());
            assert(!graph.validForAdmission());
            { std::ofstream out(file); out << canonical << "textures = " << name << "\n"; }
            graph.parse(file.string());
            assert(!graph.validForAdmission());
        }
        for (const std::string extra : {"rogue = lut0.png\n", "parameters = X\nX = lut0.png\n",
                "parameters = X;X\nX = 0.5\n", "parameters = X;x\nX = 0.5\nx = 0.5\n",
                "parameters = X\n", "parameters = X\nX = 1.0\nX = 2.0\n",
                "parameters = X\nX = 1e\n", "textures = A;B;C;D;E\n",
                "textures = LUT\nLUT = lut0.png\nLUT_linear = false\nLUT_wrap_mode = repeat\nLUT_mipmap = true\n",
                "textures = LUT\nLUT = lut1.png\nLUT_linear = false\nLUT_wrap_mode = repeat\nLUT_mipmap = false\n",
                "textures = LUT\nLUT = lut0.png\nLUT_linear = false\nLUT_wrap_mode = repeat\n",
                "filter_linear0 = true\nfilter_linear0 = false\n",
                "wrap_mode1 = repeat\n", "alias0 = scale_x0\n"}) {
            { std::ofstream out(file); out << canonical << extra; }
            graph.parse(file.string());
            assert(!graph.validForAdmission());
        }
        for (unsigned lutCount=1;lutCount<=4;++lutCount) {
            std::string extra = "textures = LUT0";
            for (unsigned i=1;i<lutCount;++i) extra += ";LUT"+std::to_string(i);
            extra += "\n";
            for (unsigned i=0;i<lutCount;++i) {
                const auto n=std::to_string(i);
                extra += "LUT"+n+" = lut"+n+".png\nLUT"+n+"_linear = true\nLUT"+n+
                    "_wrap_mode = clamp_to_edge\nLUT"+n+"_mipmap = false\n";
            }
            { std::ofstream out(file); out << canonical << extra; }
            graph.parse(file.string());
            assert(graph.validForAdmission());
        }
        const std::string lutDescriptor = canonical + "textures = LUT\nLUT = lut0.png\n"
            "LUT_linear = false\nLUT_wrap_mode = repeat\nLUT_mipmap = false\n";
        { std::ofstream out(file); out << lutDescriptor; }
        for (uint32_t w : {0u,1u,1024u,1025u,0xffffffffu})
            for (uint32_t h : {0u,1u,1024u,1025u,0xffffffffu})
                for (unsigned depth : {1u,8u,16u,32u})
                    for (unsigned color : {0u,2u,3u,4u,6u}) {
                        writeLut(0,w,h,depth,color);
                        graph.parse(file.string());
                        assert(graph.validForAdmission() ==
                            (w>=1 && w<=1024 && h>=1 && h<=1024 &&
                             (depth==8 || depth==16) && color!=3));
                    }
        for (size_t size : {0u,8u,32u,33u,512u*1024u,512u*1024u+1u}) {
            writeLut(0,1,1,8,6,size);
            graph.parse(file.string());
            assert(graph.validForAdmission() == (size>=33 && size<=512u*1024u));
        }
        std::filesystem::remove(dir/"lut0.png");
        graph.parse(file.string());
        assert(!graph.validForAdmission());
        writeLut(0,1,1);
        for (unsigned n : {1u,32u,33u}) {
            std::string list = "parameters = P0", values = "P0 = 0.0\n";
            for (unsigned i=1;i<n;++i) {
                list += ";P"+std::to_string(i);
                values += "P"+std::to_string(i)+" = -1.2E-4\n";
            }
            { std::ofstream out(file); out << canonical << list << "\n" << values; }
            graph.parse(file.string());
            assert(graph.validForAdmission() == (n<=32));
        }
        // Mirror the signed manifest's parameter range without relying
        // on locale or allowing a huge exponent to overflow the parser.
        for (const std::string value : {"10000.0","-10000","1e4",".1e5","000010000.0000",
                "0","-0.0","4.9E-324","1.0E-100","+1.5","1.",".5"}) {
            { std::ofstream out(file); out << canonical << "parameters = P0\nP0 = " << value << "\n"; }
            graph.parse(file.string());
            assert(graph.validForAdmission());
        }
        for (const std::string value : {"10000.00000000000001","-10001","1.00001e4",
                "1e999999999999999999","0e325","1e-325","1e","1e+",".","+","nan","Inf",
                "1,2","0x10","1 2","1.2.3","1e1e2"}) {
            { std::ofstream out(file); out << canonical << "parameters = P0\nP0 = " << value << "\n"; }
            graph.parse(file.string());
            assert(!graph.validForAdmission());
        }
        // Generated reflection and LUT option names must not shadow a
        // pass alias, parameter or texture name (including case variants).
        for (const std::string name : {"LUTSize","lut_LINEAR","lut_wrap_mode","lut_mipmap",
                "PassSize","passFeedback","PASSFeedbackSize","Pass_custom","LUT_custom","Strength"}) {
            const std::string descriptor = canonical + "alias0 = Pass\ntextures = LUT\n"
                "LUT = lut0.png\nLUT_linear = false\nLUT_wrap_mode = repeat\nLUT_mipmap = false\n"
                "parameters = " + name + "\n" + name + " = 1.0\n";
            { std::ofstream out(file); out << descriptor; }
            graph.parse(file.string());
            assert(graph.validForAdmission() == (name=="Strength"));
        }
        // Real source format reads and relative extent admission at a
        // device-limit boundary (the old repeated ceiling rejected this).
        {
            const SlangFrameGeometry largeSource {4096,2048,16,16,0,0,16,16};
            const std::string twoPass = "shaders = 2\nshader0 = pass0.slang\nshader1 = pass1.slang\n"
                "scale_type_x0 = source\nscale_type_y0 = source\nscale_x0 = 1.0\nscale_y0 = 1.0\n"
                "scale_type_x1 = viewport\nscale_type_y1 = viewport\nscale_x1 = 1.0\nscale_y1 = 1.0\n";
            for (const std::string format : {"R8_UNORM","R8G8B8A8_UNORM",
                    "R16G16B16A16_SFLOAT","R32G32B32A32_SFLOAT","UNKNOWN"}) {
                { std::ofstream out(dir/"pass0.slang"); out << "#version 450\n#pragma format " << format << "\n"; }
                for (const std::string override : {"","float_framebuffer0 = true\n","srgb_framebuffer0 = true\n"}) {
                    { std::ofstream out(file); out << twoPass << override; }
                    graph.parse(file.string());
                    assert(graph.validForAdmission());
                    const bool small = format=="R8_UNORM" || format=="R8G8B8A8_UNORM";
                    assert(graph.allows(largeSource,8192) ==
                        (override=="srgb_framebuffer0 = true\n" || (override.empty() && small)));
                }
            }
            // The Kotlin signed-source validator accepts whitespace around
            // pragma tokens. A second noncanonical format must not be hidden
            // behind a first, cheaper canonical directive.
            for (const std::string prefix : {"# pragma\tformat ", "#\tpragma  format ",
                    "#pragma\tformat\t", "#pragma\nformat\t"}) {
                for (const std::string prior : {"", "#pragma format R8_UNORM\n"}) {
                    for (const std::string format : {"R8_UNORM", "R32G32B32A32_SFLOAT"}) {
                        { std::ofstream out(dir/"pass0.slang"); out << "#version 450\n"
                            << prior << prefix << format << "\n"; }
                        { std::ofstream out(file); out << twoPass; }
                        graph.parse(file.string());
                        assert(graph.validForAdmission());
                        assert(graph.allows(largeSource,8192) ==
                            (prior.empty() && format=="R8_UNORM"));
                    }
                }
            }
            { std::ofstream out(dir/"pass0.slang"); out << "#version 450\n"; }
            { std::ofstream out(dir/"pass1.slang"); out << "#version 450\n"; }
            { std::ofstream out(dir/"pass2.slang"); out << "#version 450\n"; }
            { std::ofstream out(file); out << "shaders = 3\nshader0 = pass0.slang\nshader1 = pass1.slang\nshader2 = pass2.slang\n";
              for (unsigned i=0;i<2;++i)
                  out << "scale_type_x" << i << " = source\nscale_type_y" << i << " = source\n"
                      << "scale_x" << i << " = 1.00001\nscale_y" << i << " = 1.0\n";
              out << "scale_type_x2 = viewport\nscale_type_y2 = viewport\nscale_x2 = 1.0\nscale_y2 = 1.0\n"; }
            graph.parse(file.string());
            assert(graph.validForAdmission());
            assert(graph.allows({8191,1,16,16,0,0,16,16},8192));
        }
        // Both pass sources and LUTs count against the signed graph's
        // aggregate payload limit; the descriptor has its own bound.
        for (unsigned n : {3u,4u,5u}) {
            std::string descriptor = "shaders = "+std::to_string(n)+"\n";
            for(unsigned i=0;i<n;++i) {
                const auto k=std::to_string(i);
                descriptor += "shader"+k+" = pass"+k+".slang\nscale_type_x"+k+" = viewport\n"
                    "scale_type_y"+k+" = viewport\nscale_x"+k+" = 1.0\nscale_y"+k+" = 1.0\n";
                std::ofstream out(dir/("pass"+k+".slang"),std::ios::binary);
                out.seekp(512u*1024u-1);out.put(' ');
            }
            for(bool lut : {false,true}) {
                { std::ofstream out(file); out << descriptor;
                  if(lut) out << "textures = LUT\nLUT = lut0.png\nLUT_linear = false\n"
                      "LUT_wrap_mode = repeat\nLUT_mipmap = false\n"; }
                writeLut(0,1,1,8,6,512u*1024u);
                graph.parse(file.string());
                assert(graph.validForAdmission() == (n+unsigned(lut)<=4));
            }
        }
        writeLut(0,1,1);
        for (unsigned count=1;count<=16;++count) {
            std::string descriptor = "shaders = " + std::to_string(count) + "\n";
            for (unsigned i=0;i<count;++i) {
                const auto n = std::to_string(i);
                descriptor += "shader"+n+" = pass"+n+".slang\nscale_type_x"+n+" = viewport\nscale_type_y"+n+
                    " = viewport\nscale_x"+n+" = 1.0\nscale_y"+n+" = 1.0\n";
                { std::ofstream out(dir / ("pass"+n+".slang")); out << "#version 450\n"; }
            }
            { std::ofstream out(file); out << descriptor; }
            graph.parse(file.string());
            assert(graph.validForAdmission());
            for (unsigned i=0;i<count;++i) {
                const auto n = std::to_string(i);
                { std::ofstream out(file); out << descriptor << "float_framebuffer0" << n << " = false\n"; }
                graph.parse(file.string());
                assert(!graph.validForAdmission());
                { std::ofstream out(file); out << descriptor << "srgb_framebuffer" << n << ".0 = true\n"; }
                graph.parse(file.string());
                assert(!graph.validForAdmission());
            }
        }
        { std::ofstream out(file); out << "shaders = 17\n"; }
        graph.parse(file.string());
        assert(!graph.allows(g, 8192));
        std::filesystem::remove_all(dir);
    }
    std::puts("PASS: 10000 Slang geometry/budget cycles and preset classification");
}
