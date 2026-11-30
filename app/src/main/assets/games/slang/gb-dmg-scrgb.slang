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
vec3 ambientDecode(vec3 e){return e;}
vec3 ambientEncode(vec3 l){return l;}
const float refWhite=203.0/80.0;
vec3 paletteLinear(vec3 e) {
    return mix(e/12.92,pow((e+0.055)/1.055,vec3(2.4)),greaterThan(e,vec3(0.04045)));
}
void main() {
    vec3 rgb=ambientDecode(texture(Source,vTexCoord).rgb);
    float y=max(dot(rgb,vec3(0.2126,0.7152,0.0722)),0.0);
    float q=floor(clamp(y/refWhite,0.0,1.0)*3.0+0.5);
    vec3 p=q<0.5?vec3(0.06,0.18,0.08):(q<1.5?vec3(0.22,0.37,0.13):
        (q<2.5?vec3(0.53,0.68,0.25):vec3(0.75,0.83,0.49)));
    // Palette chromaticities are intentionally imposed. Preserve headroom
    // above reference white rather than collapsing all highlights to one green.
    vec3 lin=paletteLinear(p);
    
    float gain=max(y/refWhite,1.0);
    FragColor=vec4(ambientEncode(lin*refWhite*gain),1.0);
}
