#version 450
// SPDX-License-Identifier: GPL-3.0-or-later
// Ambient TV compact GLES filter port, unit intensity.
layout(std140,set=0,binding=0) uniform UBO {
    mat4 MVP;
    vec4 SourceSize;
} global;
#pragma stage vertex
layout(location=0) in vec4 Position;
layout(location=1) in vec2 TexCoord;
layout(location=0) out vec2 coords;
void main() { gl_Position=global.MVP*Position; coords=TexCoord; }
#pragma stage fragment
layout(location=0) in vec2 coords;
layout(location=0) out vec4 FragColor;
layout(set=0,binding=2) uniform sampler2D Source;
#define AMBIENT_INTENSITY 1.0
        
        float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
        float noise(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
void main() {
            vec4 c = texture(Source,coords);
            vec2 p = fract(coords*max(global.SourceSize.xy,vec2(1.0)));
            float grid = (0.93+0.07*cos(p.x*6.2831853))*(0.93+0.07*cos(p.y*6.2831853));
            FragColor = vec4(c.rgb*mix(1.0,grid,AMBIENT_INTENSITY),c.a);
        }
