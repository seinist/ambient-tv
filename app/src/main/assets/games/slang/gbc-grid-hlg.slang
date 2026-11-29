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
void main() {
    vec3 rgb=ambientDecode(texture(Source,vTexCoord).rgb);
    vec2 p=fract(vTexCoord*max(global.SourceSize.xy,vec2(1.0)));
    float edge=smoothstep(0.0,0.15,p.x)*(1.0-smoothstep(0.85,1.0,p.x))*
               smoothstep(0.0,0.15,p.y)*(1.0-smoothstep(0.85,1.0,p.y));
    // Quantize relative to reference white, not to the storage range.
    // Extended highlights and signed scRGB channels remain representable.
    vec3 q=floor(rgb*(31.0/refWhite)+0.5)*(refWhite/31.0);
    FragColor=vec4(ambientEncode(q*mix(0.7,1.0,edge)),1.0);
}
