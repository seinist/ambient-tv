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
