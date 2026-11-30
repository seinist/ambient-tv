// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>
#include <string>
#include <string_view>
#include <initializer_list>
#include <cctype>

namespace ambient::melonds {

struct OutputLocation {
    const char* name;
    unsigned location;
};

inline bool identifier(char c) {
    return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
           (c >= '0' && c <= '9') || c == '_';
}

// Translate the pinned desktop shaders at the compilation boundary, including
// the WBuffer define inserted dynamically after the version line. Do not
// substitute shader expressions or change the DS integer arithmetic.
inline bool glesShader(std::string_view input, bool fragment,
                       std::initializer_list<OutputLocation> outputs,
                       std::string& result) {
    result.clear();
    auto end = input.find('\n');
    if (end == std::string_view::npos) return false;
    auto version = input.substr(0,end);
    if (version != "#version 140" && version != "#version 150" &&
        version != "#version 150 core" && version != "#version 330 core" &&
        version != "#version 330") return false;
    result = "#version 320 es\n";
    // Default highp is required for emulated 24-bit depth, 16-bit VRAM
    // addresses, bitfields, integer texture data and signed interpolation.
    result += "precision highp float;\nprecision highp int;\n"
              "precision highp sampler2D;\nprecision highp sampler2DArray;\n"
              "precision highp usampler2D;\nprecision highp usampler2DArray;\n"
              "precision highp isampler2D;\nprecision highp isampler2DArray;\n";
    result.append(input.substr(end+1));
    if (!fragment) return outputs.size()==0;
    unsigned used = 0;
    for (const auto& target : outputs) {
        if (!target.name || !*target.name || target.location >= 8 ||
            (used & (1u<<target.location))) { result.clear(); return false; }
        used |= 1u<<target.location;
        const std::string_view name(target.name);
        size_t found = std::string::npos;
        // Match only the simple pinned global output declaration (not uses
        // inside shader code or function out parameters). Fail closed on drift.
        size_t line = 0;
        while (line < result.size()) {
            const size_t next = result.find('\n',line);
            const size_t stop = next == std::string::npos ? result.size() : next;
            std::string_view declaration(result.data()+line,stop-line);
            auto first = declaration.find_first_not_of(" \t");
            if (first != std::string_view::npos) {
                declaration.remove_prefix(first);
                if (declaration.substr(0,4) == "out ") {
                    auto semicolon = declaration.find(';');
                    auto pos = declaration.find(name,4);
                    if (semicolon != std::string_view::npos && pos != std::string_view::npos &&
                        pos > 0 && !identifier(declaration[pos-1]) &&
                        pos+name.size()==semicolon) {
                        if (found != std::string::npos) { result.clear(); return false; }
                        found=line+first;
                    }
                }
            }
            if (next == std::string::npos) break;
            line=next+1;
        }
        if (found == std::string::npos) { result.clear(); return false; }
        result.insert(found,"layout(location = "+std::to_string(target.location)+") ");
    }
    return true;
}

// DS capture/VRAM words use low bits for R and bit 15 for alpha, whereas
// GLES GL_UNSIGNED_SHORT_5_5_5_1 puts R in bits 15..11 and alpha in bit 0.
// Exact reversible conversion, not a byte swap or an approximate expansion.
constexpr uint16_t dsToGles5551(uint16_t x) noexcept {
    return uint16_t(((x & 0x001fu)<<11) | ((x & 0x03e0u)<<1) |
        ((x & 0x7c00u)>>9) | ((x & 0x8000u)>>15));
}
constexpr uint16_t glesToDs5551(uint16_t x) noexcept {
    return uint16_t(((x & 0xf800u)>>11) | ((x & 0x07c0u)>>1) |
        ((x & 0x003eu)<<9) | ((x & 1u)<<15));
}
constexpr uint16_t rgba8ToDs5551(uint8_t r,uint8_t g,uint8_t b,uint8_t a) noexcept {
    // Normalize back to the original 5-bit UNORM quantization points.
    return uint16_t((unsigned(r)*31u+127u)/255u |
        (((unsigned(g)*31u+127u)/255u)<<5) |
        (((unsigned(b)*31u+127u)/255u)<<10) | ((a>=128u)?0x8000u:0u));
}

} // namespace ambient::melonds
