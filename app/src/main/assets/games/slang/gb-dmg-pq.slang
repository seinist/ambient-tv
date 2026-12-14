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
const float am1=2610.0/16384.0,am2=2523.0/32.0,ac1=3424.0/4096.0,ac2=2413.0/128.0,ac3=2392.0/128.0;
vec3 ambientDecode(vec3 e){vec3 n=pow(clamp(e,0.0,1.0),vec3(1.0/am2));return pow(max(n-ac1,0.0)/max(ac2-ac3*n,1e-6),vec3(1.0/am1));}
vec3 ambientEncode(vec3 l){vec3 n=pow(clamp(l,0.0,1.0),vec3(am1));return pow((ac1+ac2*n)/(1.0+ac3*n),vec3(am2));}
const float refWhite=0.0203;
vec3 paletteLinear(vec3 e) {
    return mix(e/12.92,pow((e+0.055)/1.055,vec3(2.4)),greaterThan(e,vec3(0.04045)));
}
void main() {
    vec3 rgb=ambientDecode(texture(Source,vTexCoord).rgb);
    float y=max(dot(rgb,vec3(0.2627,0.6780,0.0593)),0.0);
    float q=floor(clamp(y/refWhite,0.0,1.0)*3.0+0.5);
    vec3 p=q<0.5?vec3(0.06,0.18,0.08):(q<1.5?vec3(0.22,0.37,0.13):
        (q<2.5?vec3(0.53,0.68,0.25):vec3(0.75,0.83,0.49)));
    // Palette chromaticities are intentionally imposed. Preserve headroom
    // above reference white rather than collapsing all highlights to one green.
    vec3 lin=paletteLinear(p);
    lin=mat3(0.6274,0.0691,0.0164,0.3293,0.9195,0.0880,0.0433,0.0114,0.8956)*lin;
    float gain=max(y/refWhite,1.0);
    FragColor=vec4(ambientEncode(lin*refWhite*gain),1.0);
}
