#version 450
#pragma format R16G16B16A16_SFLOAT
// Modified by Ambient TV: HDR transfer-aware derivative of the pinned
// libretro/slang-shaders source. Original copyright and license retained.
// First pass decodes input; both intermediate targets remain linear FP16.
// Final bicubic pass alone encodes the requested display transfer.
const float am1=2610.0/16384.0,am2=2523.0/32.0,ac1=3424.0/4096.0,ac2=2413.0/128.0,ac3=2392.0/128.0;
vec3 ambientDecode(vec3 e){vec3 n=pow(clamp(e,0.0,1.0),vec3(1.0/am2));return pow(max(n-ac1,0.0)/max(ac2-ac3*n,1e-6),vec3(1.0/am1));}
vec3 ambientEncode(vec3 l){return l;}
vec3 ambientMetric(vec3 l){vec3 n=pow(clamp(l,0.0,1.0),vec3(am1));return pow((ac1+ac2*n)/(1.0+ac3*n),vec3(am2));}

/*
    Copyright (C) 2007 guest(r) - guest.r@gmail.com

    This program is free software; you can redistribute it and/or
    modify it under the terms of the GNU General Public License
    as published by the Free Software Foundation; either version 2
    of the License, or (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program; if not, write to the Free Software
    Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
*/

layout(push_constant) uniform Push
{
    vec4 OutputSize;
    vec4 OriginalSize;
    vec4 SourceSize;
} params;

layout(std140, set = 0, binding = 0) uniform UBO
{
    mat4 MVP;
} global;

#pragma stage vertex
layout(location = 0) in  vec4 Position;
layout(location = 1) in  vec2 TexCoord;
layout(location = 0) out vec2 vTexCoord;

/* Default Vertex shader */
void main()
{
    gl_Position = global.MVP * Position;
    vTexCoord   = TexCoord;
}

#pragma stage fragment
layout(location = 0) in  vec2 vTexCoord;
layout(location = 1) in  vec2 FragCoord;
layout(location = 0) out vec4 FragColor;
layout(set = 0, binding = 2) uniform sampler2D Source;

struct deltas
{
   vec2 UL, UR, DL, DR;
};

void main()
{
    vec2 texsize = params.SourceSize.xy;
    float dx     = pow(texsize.x, -1.0) * 0.25;
    float dy     = pow(texsize.y, -1.0) * 0.25;
    vec3  dt     = vec3(1.0, 1.0, 1.0);

    deltas VAR = { 
        vTexCoord + vec2(-dx, -dy),
        vTexCoord + vec2( dx, -dy),
        vTexCoord + vec2(-dx,  dy),
        vTexCoord + vec2( dx,  dy)
    };

    vec3 c00 = ambientDecode(texture(Source, VAR.UL).rgb);
    vec3 c20 = ambientDecode(texture(Source, VAR.UR).rgb);
    vec3 c02 = ambientDecode(texture(Source, VAR.DL).rgb);
    vec3 c22 = ambientDecode(texture(Source, VAR.DR).rgb);

    float m1 = dot(abs(ambientMetric(c00) - ambientMetric(c22)), dt) + 0.001;
    float m2 = dot(abs(ambientMetric(c02) - ambientMetric(c20)), dt) + 0.001;

    FragColor = vec4((m1*(c02 + c20) + m2*(c22 + c00))/(2.0*(m1 + m2)), 1.0);
}
