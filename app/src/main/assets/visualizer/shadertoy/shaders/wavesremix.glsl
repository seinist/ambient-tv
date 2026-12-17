// Taken from https://www.shadertoy.com/view/4ljGD1

float squared(float value) { return value * value; }

float getAmp(float frequency) { return texture(iChannel0, vec2(frequency / 512.0, 0)).x; }

float getWeight(float f) {
    return (+ getAmp(f-2.0) + getAmp(f-1.0) + getAmp(f+2.0) + getAmp(f+1.0) + getAmp(f)) / 5.0; }

// Ambient TV: audio parameters are identical across the full-screen triangle.
// Keep the fragment path for older hosts and drivers that cannot link the fast path.

#ifdef AMBIENT_VERTEX
flat out mat2x4 weights;
void ambientPrepare() { weights = mat2x4(vec4(getWeight(0.), getWeight(20.), getWeight(80.), getWeight(180.)), vec4(getWeight(320.))); }
#else
#ifdef AMBIENT_PREPARED
flat in mat2x4 weights;
#endif
void mainImage( out vec4 fragColor, in vec2 fragCoord )
{
#ifndef AMBIENT_PREPARED
    mat2x4 weights = mat2x4(vec4(getWeight(0.), getWeight(20.), getWeight(80.), getWeight(180.)), vec4(getWeight(320.)));
#endif
    vec2 uvTrue = fragCoord.xy / iResolution.xy;
    vec2 uv = -1.0 + 2.0 * uvTrue;

    float wave = texture(iChannel0, vec2(uvTrue.x, 1)).x - 0.5;
    float lineIntensity;
    float glowWidth;
    vec3 color = vec3(0.0);

    for(int k = 0; k < 5; k++) {
        float i = float(k);

	uv.y += (0.2 * sin(uv.x + i/7.0 - iTime * 0.6));
        float Y = uv.y + (k == 4 ? weights[1].x : weights[0][k]) * wave;
        lineIntensity = 0.4 + squared(1.6 * abs(mod(uvTrue.x + i / 1.3 + iTime,2.0) - 1.0));
	glowWidth = abs(lineIntensity / (150.0 * Y));
	color += vec3(glowWidth * (2.0 + sin(iTime * 0.13)),
                      glowWidth * (2.0 - sin(iTime * 0.23)),
                      glowWidth * (2.0 - cos(iTime * 0.19)));
    }

    fragColor = vec4(color, 1.0);
}

#endif
