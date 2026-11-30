// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "vulkanslanggeometry.h"
#include <algorithm>
#include <array>
#include <fstream>
#include <string>
#include <string_view>
#include <cmath>
#include <cstdint>
#include <limits>
#include <map>
#include <set>
#include <vector>
#include <utility>
#include <initializer_list>

namespace libretrodroid {

// Parse only the app-generated canonical descriptor once per selection. Never
// let an unbudgeted external graph reach librashader or allocate textures.
class SlangGraphBudget {
    struct Axis {
        enum class Type { Missing, Source, Viewport, Absolute };
        Type type = Type::Missing;
        double scale = 0;
        bool scaleSeen = false;
    };
    struct Pass {
        Axis x, y;
        // Conservative fallback if the shader has no recognized canonical source.
        unsigned texelBytes = 16;
        bool sourceSeen = false, floatTarget = false, srgbTarget = false;
        bool floatSeen = false, srgbSeen = false;
    };
    std::array<Pass, 16> passes {};
    unsigned count = 0;
    bool valid = false;
    bool external = false;

    // Mirrors the pinned librashader format table and PassMeta override rules.
    // Unknown formats never get a lower estimate than RGBA32F.
    static unsigned formatBytes(std::string_view format) {
        if (format == "R8_UNORM" || format == "R8_UINT") return 1;
        if (format == "R8G8_UNORM" || format == "R8G8_UINT" ||
            format == "R16_UINT" || format == "R16_SFLOAT") return 2;
        if (format == "R8G8B8A8_UNORM" || format == "R8G8B8A8_SRGB" ||
            format == "R8G8B8A8_UINT" || format == "R16G16_UINT" ||
            format == "R16G16_SFLOAT" || format == "R32_SFLOAT" ||
            format == "R32_UINT" || format == "A2B10G10R10_UNORM_PACK32" ||
            format == "A2R10G10B10_UNORM_PACK32") return 4;
        if (format == "R16G16B16A16_SFLOAT" || format == "R16G16B16A16_UINT" ||
            format == "R32G32_SFLOAT" || format == "R32G32_UINT") return 8;
        return 16;
    }
    // The signed archive caps the combined pass/LUT payload at 2 MiB,
    // independently of the descriptor's own 16 KiB limit.
    static bool admitResourceSize(std::streamoff size, size_t minimum, size_t& total) noexcept {
        constexpr size_t maxResource=512u*1024u, maxGraph=2u*1024u*1024u;
        if (size<0 || static_cast<uint64_t>(size)<minimum ||
            static_cast<uint64_t>(size)>maxResource || total>maxGraph ||
            static_cast<uint64_t>(size)>maxGraph-total) return false;
        total+=static_cast<size_t>(size);
        return true;
    }
    // Zero denotes an unavailable or oversized source, not a format estimate.
    static unsigned shaderBytes(const std::string& path, size_t& resourceBytes) {
        std::ifstream in(path, std::ios::binary | std::ios::ate);
        if (!in) return 0;
        const auto end = in.tellg();
        if (!admitResourceSize(end,1,resourceBytes)) return 0;
        const auto size = static_cast<size_t>(end);
        std::string source(size, '\0');
        in.seekg(0);
        if (!in.read(source.data(), static_cast<std::streamsize>(size))) return 0;
        // librashader uses RGBA8 when no format pragma is present.
        // Match whitespace variants accepted by the signed-source policy,
        // including "# pragma" and tabs. A second directive is ambiguous
        // even if the first one was canonical. Comments can only increase
        // this estimate; they must never hide a larger format.
        unsigned result = 4;
        size_t pos = 0;
        bool found = false;
        constexpr std::string_view whitespace = " \t\r\n\v\f";
        while ((pos = source.find("pragma", pos)) != std::string::npos) {
            auto tail = std::string_view(source).substr(pos + 6);
            pos += 6;
            if (tail.empty() || whitespace.find(tail.front()) == std::string_view::npos) continue;
            const auto first = tail.find_first_not_of(whitespace);
            if (first == std::string_view::npos) continue;
            tail.remove_prefix(first);
            if (tail.substr(0, 6) != "format") continue;
            tail.remove_prefix(6);
            if (found || tail.empty() || whitespace.find(tail.front()) == std::string_view::npos)
                return 16;
            const auto start = tail.find_first_not_of(whitespace);
            if (start == std::string_view::npos) return 16;
            tail.remove_prefix(start);
            result = std::max(result, formatBytes(tail.substr(0, tail.find_first_of(whitespace))));
            found = true;
        }
        return result;
    }

    // The pinned preset parser looks up exact decimal pass-key suffixes.
    // Do not admit aliases such as shader00 or scale_x0.0 into our budget
    // model, where they would refer to a different key than the runtime.
    static bool canonicalIndex(std::string_view s, unsigned limit, unsigned& out) noexcept {
        if (s.empty() || (s.size() > 1 && s.front() == '0')) return false;
        unsigned n = 0;
        for (char c : s) {
            if (c < '0' || c > '9') return false;
            const unsigned digit = unsigned(c - '0');
            if (digit > limit || n > (limit - digit) / 10u) return false;
            n = n * 10u + digit;
        }
        out = n;
        return true;
    }
    // Only the typed writer's ASCII assignment grammar is admitted.
    // librashader also accepts whitespace, references, comments and quoted
    // values; those must not hide a second meaning from the budget parser.
    static bool canonicalAssignment(std::string_view key, std::string_view value) noexcept {
        const auto letter = [](char c) {
            return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_';
        };
        const auto digit = [](char c) { return c >= '0' && c <= '9'; };
        if (key.empty() || !letter(key.front()) || value.empty()) return false;
        for (char c : key) if (!letter(c) && !digit(c)) return false;
        for (char c : value)
            if (!letter(c) && !digit(c) && c != '.' && c != ';' && c != '+' && c != '-') return false;
        return true;
    }
    static bool indexedAlias(std::string_view key, std::string_view prefix) noexcept {
        if (key.size() <= prefix.size() || key.substr(0,prefix.size()) != prefix) return false;
        const auto suffix = key.substr(prefix.size());
        for (char c : suffix) if (c < '0' || c > '9') return false;
        return true;
    }
    using Bindings = std::map<std::string,std::string>;
    static bool safeSymbol(std::string_view name) {
        if (name.size() > 80 || !canonicalAssignment(name,"x")) return false;
        std::string lower(name);
        for (char& c : lower) if (c >= 'A' && c <= 'Z') c += 'a'-'A';
        if (lower == "shaders" || lower == "textures" || lower == "parameters" ||
                lower == "feedback_pass") return false;
        for (const std::string_view prefix : {"shader","scale","scale_type","scale_x","scale_y",
                "scale_type_x","scale_type_y","alias","filter_linear","wrap_mode",
                "float_framebuffer","srgb_framebuffer","mipmap","mipmap_input",
                "repeat_mode","texture_wrap_mode","frame_count_mod"})
            if (indexedAlias(lower,prefix)) return false;
        return true;
    }
    static bool parameterNumber(std::string_view value) noexcept {
        if (value.empty() || value.size() > 32) return false;
        size_t i = 0;
        if (value[i]=='+' || value[i]=='-') ++i;
        // Compare decimal magnitude without locale-sensitive conversion or
        // integer overflow. Mirror the signed manifest's abs(value)<=10000.
        int integerDigits = 0, digitCount = 0, firstNonzero = -1;
        char leading = '0';
        bool nonzeroTail = false;
        const auto digits = [&](bool integer) {
            const size_t start = i;
            while (i < value.size() && value[i]>='0' && value[i]<='9') {
                const char c = value[i++];
                if (integer) ++integerDigits;
                if (c!='0') {
                    if (firstNonzero<0) { firstNonzero=digitCount; leading=c; }
                    else nonzeroTail=true;
                }
                ++digitCount;
            }
            return i != start;
        };
        bool found = digits(true);
        if (i < value.size() && value[i]=='.') { ++i; found = digits(false) || found; }
        if (!found) return false;
        int exponent = 0;
        if (i < value.size() && (value[i]=='e' || value[i]=='E')) {
            ++i;
            bool negative = false;
            if (i < value.size() && (value[i]=='+' || value[i]=='-')) negative=value[i++]=='-';
            const size_t start = i;
            while (i < value.size() && value[i]>='0' && value[i]<='9') {
                exponent=exponent*10+(value[i++]-'0');
                // Double.toString() never emits an exponent outside this range.
                if (exponent>324) return false;
            }
            if (i==start) return false;
            if (negative) exponent=-exponent;
        }
        if (i!=value.size()) return false;
        if (firstNonzero<0) return true;
        const int magnitude=integerDigits-firstNonzero-1+exponent;
        return magnitude<4 || (magnitude==4 && leading=='1' && !nonzeroTail);
    }
    // Mirror the signed pack's PNG header/size bounds. Vulkan uploads
    // LUTs as BGRA8 without mipmaps; at most four 1024x1024 images fit the
    // reserved 16 MiB nominal texel budget. Full PNG decoding stays in
    // librashader; the Android installer also checks the signed hash.
    static bool validLutHeader(const std::string& path, size_t& resourceBytes) {
        std::ifstream in(path,std::ios::binary | std::ios::ate);
        if (!in || !admitResourceSize(in.tellg(),33,resourceBytes)) return false;
        std::array<unsigned char,33> bytes {};
        in.seekg(0);
        if (!in.read(reinterpret_cast<char*>(bytes.data()),bytes.size())) return false;
        constexpr std::array<unsigned char,8> signature {137,80,78,71,13,10,26,10};
        if (!std::equal(signature.begin(),signature.end(),bytes.begin())) return false;
        const auto be32 = [&](size_t i) {
            return (uint32_t(bytes[i])<<24) | (uint32_t(bytes[i+1])<<16) |
                (uint32_t(bytes[i+2])<<8) | uint32_t(bytes[i+3]);
        };
        if (be32(8)!=13 || be32(12)!=0x49484452u) return false;
        const uint32_t w=be32(16), h=be32(20);
        return w>=1 && w<=1024 && h>=1 && h<=1024 &&
            (bytes[24]==8 || bytes[24]==16) &&
            (bytes[25]==0 || bytes[25]==2 || bytes[25]==4 || bytes[25]==6);
    }
    // The pinned parser resolves named parameters/textures before many pass
    // directives, and interprets otherwise unknown file values as implicit
    // LUTs. Admit only the typed writer's bounded declared bindings.
    static bool distinctBindings(const std::vector<std::string>& aliases,
                                 const std::vector<std::string>& textures,
                                 const std::vector<std::string>& parameters,
                                 const std::set<std::string>& names) {
        const auto lower = [](std::string value) {
            for (char& c : value) if (c>='A' && c<='Z') c += 'a'-'A';
            return value;
        };
        std::set<std::string> derived;
        std::vector<std::string> prefixes;
        const auto reserve = [&](const std::string& alias, auto suffixes) {
            const auto base = lower(alias);
            prefixes.push_back(base+"_");
            for (const auto suffix : suffixes) {
                const auto key = base+suffix;
                if (names.count(key) || !derived.insert(key).second) return false;
            }
            return true;
        };
        for (const auto& alias : aliases)
            if (!reserve(alias,std::initializer_list<const char*>{"size","feedback","feedbacksize"})) return false;
        for (const auto& texture : textures)
            if (!reserve(texture,std::initializer_list<const char*>{"size","_linear","_wrap_mode","_mipmap"})) return false;
        for (const auto& parameter : parameters) {
            const auto key=lower(parameter);
            for (const auto& prefix : prefixes)
                if (key.compare(0,prefix.size(),prefix)==0) return false;
        }
        return true;
    }
    static bool validateBindings(Bindings& bindings, unsigned count, const std::string& directory,
                                 size_t& resourceBytes) {
        const auto take = [&](const std::string& key, std::string& value) {
            const auto it = bindings.find(key);
            if (it == bindings.end()) return false;
            value = std::move(it->second);
            bindings.erase(it);
            return true;
        };
        const auto boolean = [](std::string_view v) { return v=="true" || v=="false"; };
        const auto wrap = [](std::string_view v) {
            return v=="clamp_to_edge" || v=="clamp_to_border" || v=="repeat" || v=="mirrored_repeat";
        };
        std::string value;
        std::set<std::string> names;
        std::vector<std::string> aliases;
        const auto claim = [&](std::string_view symbol) {
            if (!safeSymbol(symbol)) return false;
            std::string lower(symbol);
            for (char& c : lower) if (c>='A' && c<='Z') c += 'a'-'A';
            return names.insert(std::move(lower)).second;
        };
        for (unsigned i=0;i<count;++i) {
            const auto n = std::to_string(i);
            if (take("filter_linear"+n,value) && !boolean(value)) return false;
            if (take("wrap_mode"+n,value) && !wrap(value)) return false;
            if (take("alias"+n,value)) {
                if (!claim(value)) return false;
                aliases.push_back(value);
            }
        }
        const auto list = [&](const char* key, size_t limit, std::vector<std::string>& out) {
            std::string raw;
            if (!take(key,raw)) return true;
            size_t start=0;
            for (;;) {
                const auto end = raw.find(';',start);
                const auto item = std::string_view(raw).substr(start,end==std::string::npos ? end : end-start);
                if (out.size()>=limit || !claim(item)) return false;
                out.emplace_back(item);
                if (end==std::string::npos) return true;
                start=end+1;
            }
        };
        std::vector<std::string> parameters, textures;
        if (!list("parameters",32,parameters) || !list("textures",4,textures) ||
            !distinctBindings(aliases,textures,parameters,names)) return false;
        for (const auto& name : parameters)
            if (!take(name,value) || !parameterNumber(value)) return false;
        for (size_t i=0;i<textures.size();++i) {
            const auto& name = textures[i];
            if (!take(name,value) || value!="lut"+std::to_string(i)+".png" ||
                !validLutHeader(directory+value,resourceBytes) || !take(name+"_linear",value) || !boolean(value) ||
                !take(name+"_wrap_mode",value) || !wrap(value) ||
                !take(name+"_mipmap",value) || value!="false") return false;
        }
        return bindings.empty();
    }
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
        if (a.type == Axis::Type::Absolute) return static_cast<uint64_t>(a.scale);
        const uint64_t base = a.type == Axis::Type::Source ? previous : viewport;
        return relativeExtentUpper(base,a.scale);
    }
public:
    // The pinned runtime multiplies in f32, rounds to the nearest pixel,
    // then clamps to at least one pixel. Use a one-ULP upper bound on the
    // parsed float factor to cover decimal conversion differences. Inputs
    // are already bounded positive sizes (<=8192) and scales (0.125..4).
    // Monotonicity preserves the upper bound through successive passes.
    static uint64_t relativeExtentUpper(uint64_t base, double factor) noexcept {
        const float upper = std::nextafter(static_cast<float>(factor), std::numeric_limits<float>::infinity());
        const float pixels = static_cast<float>(base) * upper;
        return std::max<uint64_t>(1, static_cast<uint64_t>(std::round(pixels)));
    }
    bool requested() const { return external; }
    bool validForAdmission() const noexcept { return !external || valid; }
    void parse(const std::string& path) {
        *this = SlangGraphBudget{};
        const auto slash = path.find_last_of('/');
        const auto name = path.substr(slash == std::string::npos ? 0 : slash + 1);
        external = name.rfind("external-graph-", 0) == 0;
        if (!external) return;
        std::ifstream in(path, std::ios::binary | std::ios::ate);
        if (!in || in.tellg() <= 0 || in.tellg() > 16 * 1024) return;
        in.seekg(0);
        const auto directory = slash == std::string::npos ? std::string() : path.substr(0, slash+1);
        std::string line;
        Bindings bindings;
        size_t bytes = 0, resourceBytes = 0;
        while (std::getline(in, line)) {
            bytes += line.size() + 1;
            if (bytes > 16 * 1024 || line.size() > 4096) return;
            const auto eq = line.find(" = ");
            if (eq == std::string::npos) return;
            const std::string_view key(line.data(), eq);
            const std::string_view value(line.data() + eq + 3, line.size() - eq - 3);
            if (!canonicalAssignment(key,value)) return;
            // Upstream gives combined scale/type priority over both axes.
            // Legacy mipmap and wrap aliases are not emitted by our writer.
            for (const std::string_view alias : {"scale", "scale_type", "mipmap",
                    "mipmap_input", "repeat_mode", "texture_wrap_mode"})
                if (indexedAlias(key,alias)) return;
            if (key == "shaders") {
                unsigned n = 0;
                if (count || !canonicalIndex(value, unsigned(passes.size()), n) || !n) return;
                count = n;
                continue;
            }
            const auto passIndex = [&](std::string_view prefix, unsigned& index) -> int {
                // The runtime requires a complete numeric suffix, not a
                // prefix match. Ordinary parameters and LUT aliases may
                // legitimately start with shader, scale_x, etc.
                if (!indexedAlias(key,prefix)) return 0;
                if (!count || !canonicalIndex(key.substr(prefix.size()), count-1, index)) return -1;
                return 1;
            };
            unsigned index = 0;
            const auto shader = passIndex("shader", index);
            if (shader < 0) return;
            if (shader > 0) {
                auto& pass = passes[index];
                const auto expected = "pass" + std::to_string(index) + ".slang";
                if (pass.sourceSeen || value != expected) return;
                pass.texelBytes = shaderBytes(directory + expected,resourceBytes);
                if (!pass.texelBytes) return;
                pass.sourceSeen = true;
                continue;
            }
            const auto floating = passIndex("float_framebuffer", index);
            if (floating < 0) return;
            if (floating > 0) {
                auto& pass = passes[index];
                if (pass.floatSeen || (value != "true" && value != "false")) return;
                pass.floatSeen = true;
                pass.floatTarget = value == "true";
                continue;
            }
            const auto srgb = passIndex("srgb_framebuffer", index);
            if (srgb < 0) return;
            if (srgb > 0) {
                auto& pass = passes[index];
                if (pass.srgbSeen || (value != "true" && value != "false")) return;
                pass.srgbSeen = true;
                pass.srgbTarget = value == "true";
                continue;
            }
            const auto assign = [&](std::string_view prefix, bool x, bool type) -> int {
                unsigned n = 0;
                const int match = passIndex(prefix,n);
                if (match <= 0) return match;
                auto& a = x ? passes[n].x : passes[n].y;
                if (type) return setType(a, value) ? 1 : -1;
                if (a.scaleSeen || !number(value, a.scale)) return -1;
                a.scaleSeen = true;
                return 1;
            };
            bool assigned = false;
            for (const int result : {assign("scale_type_x", true, true), assign("scale_type_y", false, true),
                                     assign("scale_x", true, false), assign("scale_y", false, false)}) {
                if (result < 0) return;
                assigned |= result > 0;
            }
            if (!assigned && !bindings.emplace(std::string(key),std::string(value)).second) return;
        }
        if (!count || in.bad() || !validateBindings(bindings,count,directory,resourceBytes)) return;
        for (unsigned i = 0; i < count; ++i) {
            if (!axisValid(passes[i].x) || !axisValid(passes[i].y) ||
                !passes[i].sourceSeen || (passes[i].floatTarget && passes[i].srgbTarget)) return;
        }
        const auto& final = passes[count-1];
        if (final.x.type != Axis::Type::Viewport || final.y.type != Axis::Type::Viewport ||
                final.x.scale != 1.0 || final.y.scale != 1.0) return;
        valid = true;
    }
    // Reflection contracts independent of the frame geometry. Resizing can
    // never make an out-of-range pass or excessive temporal graph valid.
    bool acceptsReflection(uint32_t historyCount, uint32_t feedbackMask) const noexcept {
        if (historyCount > 2) return false;
        if (!external) return feedbackMask == 0;
        if (!valid) return false;
        const uint32_t passMask = (1u << count) - 1u;
        if (feedbackMask & ~passMask) return false;
        unsigned feedbackCount = 0;
        for (auto mask = feedbackMask; mask; mask &= mask-1) ++feedbackCount;
        return feedbackCount <= 2;
    }
    // Account for actual reflected original history, independently of source
    // spelling. Count old and new allocations across resize, plus one
    // canonical normalization image (software ingress). Use worst-case FP16.
    static uint64_t historyBytes(const SlangFrameGeometry& g, uint32_t count) noexcept {
        if (count == 0) return 0;
        if (count > 2 || !g.sourceWidth || !g.sourceHeight ||
            g.sourceWidth > SlangGeometryPolicy::maxDimension ||
            g.sourceHeight > SlangGeometryPolicy::maxDimension)
            return UINT64_MAX;
        const uint64_t row = ((uint64_t(g.sourceWidth) * 8 + 255) / 256) * 256;
        const uint64_t allocation = ((row * g.sourceHeight + 65535) / 65536) * 65536;
        return allocation * (2 * count + 1);
    }
    bool allows(const SlangFrameGeometry& g, uint32_t deviceLimit, uint32_t historyCount = 0,
                uint32_t feedbackMask = 0) const {
        if (!acceptsReflection(historyCount, feedbackMask)) return false;
        const uint64_t history = historyBytes(g, historyCount);
        if (history > 32ull * 1024 * 1024) return false;
        if (!external) return true;
        if (!SlangGeometryPolicy::allows(SlangGeometryPolicy::Budget::Ordinary, g, deviceLimit)) return false;
        const uint64_t limit = std::min(deviceLimit, SlangGeometryPolicy::maxDimension);
        uint64_t w = g.sourceWidth, h = g.sourceHeight, total = history;
        // LUTs are capped at four 1024x1024 textures; reserve 16 MiB even if absent.
        constexpr uint64_t budget = SlangGeometryPolicy::maxIntermediateBytes - 16ull * 1024 * 1024;
        for (unsigned i = 0; i < count; ++i) {
            // The pinned runtime sizes every output/feedback framebuffer
            // against viewport.output.size (the entire target, not its
            // letterboxed content rectangle). Budget even the last pass's
            // allocated pool slot, plus its retained copy when reflected.
            const auto& pass = passes[i];
            w = extent(pass.x, w, g.targetWidth);
            h = extent(pass.y, h, g.targetHeight);
            if (!w || !h || w > limit || h > limit) return false;
            const uint64_t texel = pass.srgbTarget ? 4 : pass.floatTarget ? 8 : pass.texelBytes;
            const uint64_t row = ((w * texel + 255) / 256) * 256;
            const uint64_t allocation = ((row * h + 65535) / 65536) * 65536;
            // Each output/retained image can have old/new allocations
            // during resize. No credit for runtime pooling or aliasing.
            const uint64_t bytes = allocation * ((feedbackMask & (1u << i)) ? 4u : 2u);
            if (bytes > budget - total) return false;
            total += bytes;
        }
        return true;
    }
};
}
