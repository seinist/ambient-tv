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
// ST2084, normalized to 10000 nits. Input and output use BT.2020;
// perform interpolation in light, not in the nonlinear PQ signal.
const float m1 = 2610.0/16384.0;
const float m2 = 2523.0/32.0;
const float c1 = 3424.0/4096.0;
const float c2 = 2413.0/128.0;
const float c3 = 2392.0/128.0;
vec3 linearLight(vec3 code) {
    vec3 n = pow(clamp(code, 0.0, 1.0), vec3(1.0/m2));
    return pow(max(n-c1, 0.0)/max(c2-c3*n, 1e-6), vec3(1.0/m1));
}
vec3 pqCode(vec3 light) {
    vec3 n = pow(clamp(light, 0.0, 1.0), vec3(m1));
    return pow((c1+c2*n)/(1.0+c3*n), vec3(m2));
}
vec3 fetchLight(ivec2 p, ivec2 size) {
    return linearLight(texelFetch(Source, clamp(p, ivec2(0), size-1), 0).rgb);
}
void main() {
    ivec2 size = max(textureSize(Source, 0), ivec2(1));
    vec2 p = vTexCoord * vec2(size) - 0.5;
    ivec2 base = ivec2(floor(p));
    vec2 ratio = max(global.OutputSize.xy / vec2(size), vec2(1.0));
    vec2 f = clamp((fract(p)-0.5)*ratio+0.5, 0.0, 1.0);
    vec3 a = mix(fetchLight(base,size), fetchLight(base+ivec2(1,0),size), f.x);
    vec3 b = mix(fetchLight(base+ivec2(0,1),size), fetchLight(base+ivec2(1,1),size), f.x);
    FragColor = vec4(pqCode(mix(a,b,f.y)), 1.0);
}
