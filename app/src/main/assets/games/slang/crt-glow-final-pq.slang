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
const float m1=2610.0/16384.0,m2=2523.0/32.0,c1=3424.0/4096.0,c2=2413.0/128.0,c3=2392.0/128.0;
vec3 decode(vec3 v){return v;}
vec3 encode(vec3 l){vec3 n=pow(clamp(l,0.0,1.0),vec3(m1));return pow((c1+c2*n)/(1.0+c3*n),vec3(m2));}

// Bilinear interpolation of decoded samples. Hardware linear filtering of
// the encoded PQ/HLG values would incorrectly interpolate the transfer.
vec3 at(ivec2 p,ivec2 n){return decode(texelFetch(Source,clamp(p,ivec2(0),n-1),0).rgb);}
vec3 sampleLight(vec2 uv){ivec2 n=max(textureSize(Source,0),ivec2(1));vec2 p=uv*vec2(n)-0.5;ivec2 i=ivec2(floor(p));vec2 f=fract(p);return mix(mix(at(i,n),at(i+ivec2(1,0),n),f.x),mix(at(i+ivec2(0,1),n),at(i+ivec2(1,1),n),f.x),f.y);}

void main(){
vec2 d=vec2(0.0,1.0/max(global.SourceSize.y,1.0));
vec3 center=sampleLight(vTexCoord);vec3 bloom=(sampleLight(vTexCoord-d)+sampleLight(vTexCoord+d))*0.5;
float scan=0.84+0.16*cos(vTexCoord.y*max(global.SourceSize.y,1.0)*6.2831853);
vec3 glow=max(bloom-vec3(0.02),vec3(0.0))*0.30;
FragColor=vec4(encode(center*scan+glow),1.0);
}
