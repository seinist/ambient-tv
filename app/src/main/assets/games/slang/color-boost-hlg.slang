#version 450
#pragma format A2B10G10R10_UNORM_PACK32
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
// BT.2100 HLG, scene-linear relative light. The display applies its OOTF.
// Preserve the HLG signal; do not apply PQ or a second display OOTF.
const float a=0.17883277;
const float b=0.28466892;
const float c=0.55991073;
vec3 linearLight(vec3 code) {
    vec3 e=clamp(code,0.0,1.0);
    return mix(e*e/3.0,(exp((e-c)/a)+b)/12.0,greaterThan(e,vec3(0.5)));
}
vec3 hlgCode(vec3 light) {
    vec3 e=clamp(light,0.0,1.0);
    return mix(sqrt(3.0*e),a*log(max(12.0*e-b,1e-8))+c,greaterThan(e,vec3(1.0/12.0)));
}
vec3 fetchLight(ivec2 p, ivec2 size) {
    return linearLight(texelFetch(Source, clamp(p, ivec2(0), size-1), 0).rgb);
}
void main() {
    ivec2 size=max(textureSize(Source,0),ivec2(1));
    vec3 rgb=fetchLight(ivec2(floor(vTexCoord*vec2(size))),size);
    float y=dot(rgb,vec3(0.2627,0.6780,0.0593));
    vec3 delta=(rgb-vec3(y))*1.16;
    // Keep luminance and avoid hard per-channel clipping at the encoded gamut boundary.
    float k=1.0;
    for(int i=0;i<3;i++) {
        if(delta[i]>0.0) k=min(k,max(1.0-y,0.0)/delta[i]);
        else if(delta[i]<0.0) k=min(k,max(y,0.0)/-delta[i]);
    }
    vec3 result=vec3(y)+delta*k;
    FragColor=vec4(hlgCode(result),1.0);
}
