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
const float a=0.17883277,b=0.28466892,c=0.55991073;
vec3 decode(vec3 e){e=clamp(e,0.0,1.0);return mix(e*e/3.0,(exp((e-c)/a)+b)/12.0,greaterThan(e,vec3(0.5)));}
vec3 encode(vec3 l){l=clamp(l,0.0,1.0);return mix(sqrt(3.0*l),a*log(max(12.0*l-b,1e-8))+c,greaterThan(l,vec3(1.0/12.0)));}

// Bilinear interpolation of decoded samples. Hardware linear filtering of
// the encoded PQ/HLG values would incorrectly interpolate the transfer.
vec3 at(ivec2 p,ivec2 n){return decode(texelFetch(Source,clamp(p,ivec2(0),n-1),0).rgb);}
vec3 sampleLight(vec2 uv){ivec2 n=max(textureSize(Source,0),ivec2(1));vec2 p=uv*vec2(n)-0.5;ivec2 i=ivec2(floor(p));vec2 f=fract(p);return mix(mix(at(i,n),at(i+ivec2(1,0),n),f.x),mix(at(i+ivec2(0,1),n),at(i+ivec2(1,1),n),f.x),f.y);}

void main(){
vec2 p=vTexCoord*2.0-1.0;vec2 uv=p*(1.0+0.09*dot(p,p))*0.5+0.5;
if(any(lessThan(uv,vec2(0.0)))||any(greaterThan(uv,vec2(1.0)))){FragColor=vec4(0.0,0.0,0.0,1.0);return;}
float scan=0.83+0.17*cos(uv.y*max(global.SourceSize.y,1.0)*6.2831853);
FragColor=vec4(encode(sampleLight(uv)*scan*max(0.0,1.0-0.15*dot(p,p))),1.0);
}
