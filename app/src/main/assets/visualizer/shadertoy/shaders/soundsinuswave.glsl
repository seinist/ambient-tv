// Taken from https://www.shadertoy.com/view/XsX3zS

#define WAVES 8.0

// Ambient TV: audio parameters are identical across the full-screen triangle.
// Keep the fragment path for older hosts and drivers that cannot link the fast path.
mat3 waveLevels() {
    mat3 values;
    for (int k = 0; k < 9; k++)
        values[k / 3][k % 3] = texture(iChannel0, vec2(float(k) / WAVES, 0.0)).x * 7.0;
    return values;
}

#ifdef AMBIENT_VERTEX
flat out mat3 levels;
void ambientPrepare() { levels = waveLevels(); }
#else
#ifdef AMBIENT_PREPARED
flat in mat3 levels;
#endif
void mainImage( out vec4 fragColor, in vec2 fragCoord ) {
#ifndef AMBIENT_PREPARED
    mat3 levels = waveLevels();
#endif
    vec2 uv = -1.0 + 2.0 * fragCoord.xy / iResolution.xy;

    float time = iTime * 1.0;

    vec3 color = vec3(0.0);

    for (int k=0; k<9; k++) {
        float i = float(k);
	float freq = levels[k / 3][k % 3];

	vec2 p = vec2(uv);

	p.x += i * 0.04 + freq * 0.03;
	p.y += sin(p.x * 10.0 + time) * cos(p.x * 2.0) * freq * 0.2 * ((i + 1.0) / WAVES);
	float intensity = abs(0.01 / p.y) * clamp(freq, 0.35, 2.0);
	color += vec3(1.0 * intensity * (i / 5.0), 0.5 * intensity, 1.75 * intensity) * (3.0 / WAVES);
    }

    fragColor = vec4(color, 1.0);
}

#endif
