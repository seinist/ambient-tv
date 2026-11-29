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
const float aa=0.17883277,ab=0.28466892,ac=0.55991073;
vec3 ambientDecode(vec3 e){e=clamp(e,0.0,1.0);return mix(e*e/3.0,(exp((e-ac)/aa)+ab)/12.0,greaterThan(e,vec3(0.5)));}
vec3 ambientEncode(vec3 l){l=clamp(l,0.0,1.0);return mix(sqrt(3.0*l),aa*log(max(12.0*l-ab,1e-8))+ac,greaterThan(l,vec3(1.0/12.0)));}
const float refWhite=0.265; // nominal HLG 75% signal reference white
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
