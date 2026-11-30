#version 450
// SPDX-License-Identifier: GPL-3.0-or-later
// Derived from LibretroDroid, Copyright (C) 2019 Filippo Scognamiglio.
// Source: https://github.com/rommapp/argosy-launcher/tree/00f2ef3bd2195bbc65175e2da9c76389db16d3d7/libretrodroid
// Ported by Ambient TV to Vulkan Slang; use actual native viewport density.
layout(std140,set=0,binding=0) uniform UBO {
    mat4 MVP;
    vec4 SourceSize;
    vec4 OutputSize;
} global;
#pragma stage vertex
layout(location=0) in vec4 Position;
layout(location=1) in vec2 TexCoord;




layout(location=0) out float screenMaskStrength;
layout(location=1) out vec2 coords;
layout(location=2) out vec2 screenCoords;
void main() {
  coords = TexCoord;
  screenCoords = coords * global.SourceSize.xy;
  screenMaskStrength = smoothstep(2.0, 6.0, max(0.0001,min(global.OutputSize.x/max(global.SourceSize.x,1.0),global.OutputSize.y/max(global.SourceSize.y,1.0))));
  gl_Position=global.MVP*Position;
}
#pragma stage fragment
layout(location=0) out vec4 FragColor;
layout(set=0,binding=2) uniform sampler2D Source;
layout(location=1) in vec2 coords;
layout(location=2) in vec2 screenCoords;
layout(location=0) in float screenMaskStrength;

#define INTENSITY 0.25
#define BRIGHTBOOST 0.25

void main() {
  vec2 sc = screenCoords + vec2(0.0001);
  vec2 floorPart = floor(sc + 0.5) - 0.5;
  vec2 fractPart = screenCoords - floorPart;
  fractPart = clamp(fractPart, 0.0001, 0.9999);

  vec2 threshold = vec2(1.0 / max(0.0001,min(global.OutputSize.x/max(global.SourceSize.x,1.0),global.OutputSize.y/max(global.SourceSize.y,1.0))));
  vec2 x = fractPart;
  x = 0.5 * (smoothstep(vec2(0.0), threshold, x) + smoothstep(vec2(1.0) - threshold, vec2(1.0), x));
  vec2 sharpCoords = (floorPart + x) / global.SourceSize.xy;

  vec3 texel = texture(Source, sharpCoords).rgb;
  vec3 pixelHigh = ((1.0 + BRIGHTBOOST) - (0.2 * texel)) * texel;
  vec3 pixelLow  = ((1.0 - INTENSITY) + (0.1 * texel)) * texel;

  vec2 gridCoords = fractPart * 2.0 - vec2(1.0);
  gridCoords = gridCoords * gridCoords;

  float mask = 1.0 - gridCoords.x - gridCoords.y;

  FragColor = vec4(mix(texel, mix(pixelLow, pixelHigh, mask), screenMaskStrength), 1.0);
}
