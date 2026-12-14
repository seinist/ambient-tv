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
// the WBuffer define inserted dynamically after the version line. Make only
// reviewed implicit desktop numeric conversions explicit; retain DS integer arithmetic.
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
    // ESSL does not implement desktop GLSL implicit int-to-float promotions.
    // These are exact expressions from the current engine and wrapper, not
    // a generic numeric rewrite (which could alter bitfields or blend math).
    constexpr std::string_view conversions[][2] = {
        {"(vPosition * 2) - 1", "(vPosition * 2.0) - 1.0"},
        {"(vtxpos * 2) / fbsize) - 1", "(vtxpos * 2.0) / fbsize) - 1.0"},
        {"(vec2(vPosition) * 2) / fbsize) - 1", "(vec2(vPosition) * 2.0) / fbsize) - 1.0"},
        {"(pos * 2) - 1", "(pos * 2.0) - 1.0"},
        {"(vPosition.xyy + 1)", "(vPosition.xyy + 1.0)"},
        {"vPosition * vec2(sprsize)", "vec2(vPosition) * vec2(sprsize)"},
        {"fPosition = vPosition;", "fPosition = vec2(vPosition);"},
        {"sprsize / 2)", "sprsize / 2.0)"},
        {"ret.a = ((col & 0xF) == 0) ? 0 : 1;", "ret.a = ((col & 0xF) == 0) ? 0.0 : 1.0;"},
        {"ret.a = (col == 0) ? 0 : 1;", "ret.a = (col == 0) ? 0.0 : 1.0;"},
        {"float((col << 1) & 0x3E) / 63;", "float((col << 1) & 0x3E) / 63.0;"},
        {"float((col >> 4) & 0x3E) / 63;", "float((col >> 4) & 0x3E) / 63.0;"},
        {"float((col >> 9) & 0x3E) / 63;", "float((col >> 9) & 0x3E) / 63.0;"},
        {"float ymin = 0;", "float ymin = 0.0;"},
        {"coord.y - (line - mosline)", "coord.y - float(line - mosline)"},
        {"vec4(uRotscale[uOAM[fSpriteIndex].Rotscale]) / 256;", "vec4(uRotscale[uOAM[fSpriteIndex].Rotscale]) / 256.0;"},
        {"flags.g = 1;", "flags.g = 1.0;"},
        {"flags.b = 1;", "flags.b = 1.0;"},
        {"float(uOAM[fSpriteIndex].BGPrio) / 255;", "float(uOAM[fSpriteIndex].BGPrio) / 255.0;"},
        {"coord += (ivec2(uOAM[fSpriteIndex].TileOffset) >> ivec2(1, 8));", "coord += vec2(ivec2(uOAM[fSpriteIndex].TileOffset) >> ivec2(1, 8));"},
        {"coord += (ivec2(uOAM[fSpriteIndex].TileOffset) >> ivec2(1, 9));", "coord += vec2(ivec2(uOAM[fSpriteIndex].TileOffset) >> ivec2(1, 9));"},
        {"if (col.a == 0)", "if (col.a == 0.0)"},
        {"flags.r = 1.0 / 255;", "flags.r = 1.0 / 255.0;"},
        {"flags.r = 2.0 / 255;", "flags.r = 2.0 / 255.0;"},
        {"float(uOAM[fSpriteIndex].PalOffset) / 31;", "float(uOAM[fSpriteIndex].PalOffset) / 31.0;"},
        {"fTexcoord.xy * uScaleFactor;", "fTexcoord.xy * float(uScaleFactor);"},
        {"vec2(bgoffset.xy) / 256;", "vec2(bgoffset.xy) / 256.0;"},
        {"vec4(uScanline[line].BGRotscale[0]) / 256;", "vec4(uScanline[line].BGRotscale[0]) / 256.0;"},
        {"vec4(uScanline[line].BGRotscale[1]) / 256;", "vec4(uScanline[line].BGRotscale[1]) / 256.0;"},
        {"bgpos.y += uBGConfig[2].MapOffset;", "bgpos.y += float(uBGConfig[2].MapOffset);"},
        {"bgpos.y += uBGConfig[3].MapOffset;", "bgpos.y += float(uBGConfig[3].MapOffset);"},
        {"layercol[bg].a > 0)", "layercol[bg].a > 0.0)"},
        {"layercol[4].a > 0)", "layercol[4].a > 0.0)"},
        {"fTexcoord.z = vTexcoord.y;", "fTexcoord.z = float(vTexcoord.y);"},
        {"oColor.a = (col.a>0) ? 1 : 0;", "oColor.a = (col.a>0) ? 1.0 : 0.0;"},
        {"texture(MainInputTexA, fTexcoord.xy, 0)", "texture(MainInputTexA, fTexcoord.xy, 0.0)"},
        {"texture(MainInputTexB, fTexcoord.xy, 0)", "texture(MainInputTexB, fTexcoord.xy, 0.0)"},
        {"int(fTexcoord.y * 192)", "int(fTexcoord.y * 192.0)"},
        {"oAttr.g = 0;", "oAttr.g = 0.0;"},
        {"oAttr.a = 1;", "oAttr.a = 1.0;"},
        {"oAttr.b = 0;", "oAttr.b = 0.0;"},
        {"fpos.z = 0;", "fpos.z = 0.0;"},
        {"16 * vec2(texwidth, texheight)", "16.0 * vec2(texwidth, texheight)"},
        {"texcoord.y += capyoffset;", "texcoord.y += float(capyoffset);"},
        {"vcol.r * 31)", "vcol.r * 31.0)"},
        {"30.5/31)", "30.5/31.0)"},
        {"0.5/31)", "0.5/31.0)"},
        {"if (attr.g != 0)", "if (attr.g != 0.0)"},
        {"if (attr.b != 0)", "if (attr.b != 0.0)"},
        {"ret.a = 1;", "ret.a = 1.0;"},
        {"fpos.y *= -1;", "fpos.y *= -1.0;"},
    };
    for (const auto& pair : conversions) {
        size_t pos = 0;
        while ((pos = result.find(pair[0], pos)) != std::string::npos) {
            result.replace(pos, pair[0].size(), pair[1]);
            pos += pair[1].size();
        }
    }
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
