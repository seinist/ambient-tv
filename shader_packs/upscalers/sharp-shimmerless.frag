// sharp-shimmerless, zadpos, public domain; Slang optimization Hyllian (2025).
// Interface-only GLES 100 port. SourceSize equals OriginalSize after normalization.
// Upstream: https://github.com/libretro/slang-shaders/blob/02bf134555c4595bd6b69be89feaff923da83754/pixel-art-scaling/shaders/sharp-shimmerless.slang
#define FIX(c) max(abs(c), 1e-5)
#if defined(VERTEX)
attribute vec4 VertexCoord;
attribute vec4 TexCoord;
uniform mat4 MVPMatrix;
uniform highp vec2 OutputSize;
uniform highp vec2 TextureSize;
varying highp vec2 pixel;
varying highp vec2 scale;
varying highp vec2 invscale;
void main() {
    gl_Position = MVPMatrix * VertexCoord;
    pixel = TexCoord.xy * OutputSize;
    scale = OutputSize / TextureSize;
    invscale = 1.0 / scale;
}
#elif defined(FRAGMENT)
precision highp float;
uniform highp sampler2D Texture;
uniform highp vec2 TextureSize;
varying highp vec2 pixel;
varying highp vec2 scale;
varying highp vec2 invscale;
void main() {
    vec4 pixel_borders = vec4(floor(pixel), ceil(pixel));
    vec4 texel_borders = floor(invscale.xyxy * pixel_borders);
    vec2 same_texel = step(FIX(0.0), abs(texel_borders.xy - texel_borders.zw));
    vec2 mod_texel = texel_borders.zw + vec2(0.5) -
        (scale * texel_borders.zw - pixel_borders.xy) * same_texel;
    gl_FragColor = vec4(texture2D(Texture, mod_texel / TextureSize).rgb, 1.0);
}
#endif
