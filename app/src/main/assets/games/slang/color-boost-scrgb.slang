#version 450
#pragma format R16G16B16A16_SFLOAT
layout(std140, set = 0, binding = 0) uniform UBO {
    mat4 MVP;
    vec4 OutputSize;
    vec4 OriginalSize;
    vec4 SourceSize;
} global;
#pragma stage vertex
layout(location=0) in vec4 Position;
layout(location=1) in vec2 TexCoord;
layout(location=0) out vec2 vTexCoord;
void main() {
    gl_Position=global.MVP*Position;
    vTexCoord=TexCoord;
}
#pragma stage fragment
layout(location=0) in vec2 vTexCoord;
layout(location=0) out vec4 FragColor;
layout(set=0,binding=2) uniform sampler2D Source;
// Extended linear BT.709/scRGB: 1.0 = 80 nits. Preserve signed values
// and highlights above 1.0 in FP16. No gamma, PQ or clamping.
vec3 linearLight(vec3 code) { return code; }
vec3 scRgbCode(vec3 light) { return light; }
vec3 fetchLight(ivec2 p, ivec2 size) {
    return linearLight(texelFetch(Source, clamp(p, ivec2(0), size-1), 0).rgb);
}
void main() {
    ivec2 size=max(textureSize(Source,0),ivec2(1));
    vec3 rgb=fetchLight(ivec2(floor(vTexCoord*vec2(size))),size);
    float y=dot(rgb,vec3(0.2126,0.7152,0.0722));
    vec3 delta=(rgb-vec3(y))*1.16;
    // Extended scRGB deliberately permits signed and super-white values.
    vec3 result=vec3(y)+delta;
    FragColor=vec4(scRgbCode(result),1.0);
}
