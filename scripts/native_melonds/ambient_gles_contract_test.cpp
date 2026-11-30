// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_gles_contract.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;

int main() {
    // All 65536 possible DS RGB555+A1 words must survive both the packed
    // conversion and normalized RGBA8 framebuffer readback.
    for (unsigned i=0;i<65536;++i) {
        const auto ds=uint16_t(i);
        const auto packed=dsToGles5551(ds);
        assert(glesToDs5551(packed)==ds);
        const auto byte=[](unsigned x) { return uint8_t((x*255u+15u)/31u); };
        assert(rgba8ToDs5551(byte(ds&31),byte((ds>>5)&31),byte((ds>>10)&31),
            (ds&0x8000)?255:0)==ds);
    }
    assert(dsToGles5551(0x001f)==0xf800);
    assert(dsToGles5551(0x03e0)==0x07c0);
    assert(dsToGles5551(0x7c00)==0x003e);
    assert(dsToGles5551(0x8000)==1);
    std::string result;
    assert(glesShader("#version 140\n#define WBuffer\nin uvec4 vPosition;\nvoid main() {}\n",
        false,{},result));
    assert(result.rfind("#version 320 es\n",0)==0);
    assert(result.find("precision highp usampler2DArray;")!=std::string::npos);
    assert(result.find("#define WBuffer\nin uvec4 vPosition;")!=std::string::npos);
    const auto fs="#version 140\nout vec4 oColor;\nout vec4 oAttr;\n"
                  "void main() { oColor=vec4(0); oAttr=vec4(1); }\n";
    assert(glesShader(fs,true,{{"oColor",0},{"oAttr",1}},result));
    assert(result.find("layout(location = 0) out vec4 oColor;")!=std::string::npos);
    assert(result.find("layout(location = 1) out vec4 oAttr;")!=std::string::npos);
    assert(result.find("void main() { oColor=vec4(0); oAttr=vec4(1); }")!=std::string::npos);
    const auto promotions = "#version 140\nin vec2 vPosition;\nvoid main() { gl_Position = vec4((vPosition * 2) - 1, 0, 1); int mask = (31 << 2) - 1; }\n";
    assert(glesShader(promotions,false,{},result));
    assert(result.find("(vPosition * 2.0) - 1.0")!=std::string::npos);
    assert(result.find("int mask = (31 << 2) - 1;")!=std::string::npos);
    assert(!glesShader(fs,true,{{"oColor",0},{"oAttr",0}},result));
    assert(!glesShader(fs,true,{{"oColor",0},{"missing",1}},result));
    assert(!glesShader("#version 430 core\n",false,{},result));
    assert(!glesShader("#version 140\nout vec4 colorSuffix;\n",true,{{"color",0}},result));
    assert(!glesShader("#version 140\nout vec4 color;\nout vec4 color;\n",true,{{"color",0}},result));
    std::puts("PASS melonDS exact 16-bit pixel conversion (65536 words), shader precision and MRT locations");
}
