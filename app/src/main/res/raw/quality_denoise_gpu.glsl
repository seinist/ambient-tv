// Ambient TV original GPU denoise, CC0 1.0.
// Spatial alternative to temporal HQDN3D, not an identical algorithm.
// Source-size SDR RGB only; preserves strong edges and alpha.
//!HOOK MAIN
//!BIND HOOKED
//!DESC Ambient TV GPU spatial denoise
#define DENOISE_STRENGTH 0.50
void accumulate(vec2 offset, vec3 center, inout vec3 sum, inout float weight) {
    vec2 p = clamp(HOOKED_pos + offset * HOOKED_pt, 0.5 * HOOKED_pt, vec2(1.0) - 0.5 * HOOKED_pt);
    vec3 sampleRgb = HOOKED_tex(p).rgb;
    vec3 delta = abs(sampleRgb - center);
    float distance = max(max(delta.r, delta.g), delta.b);
    float w = (1.0 - smoothstep(0.012, 0.045 + 0.065 * DENOISE_STRENGTH, distance))
              / (1.0 + dot(offset, offset));
    sum += w * sampleRgb;
    weight += w;
}
vec4 hook() {
    vec4 c = HOOKED_tex(HOOKED_pos);
    vec3 sum = c.rgb;
    float weight = 1.0;
    for (int y = -1; y <= 1; ++y)
        for (int x = -1; x <= 1; ++x)
            if (x != 0 || y != 0) accumulate(vec2(float(x), float(y)), c.rgb, sum, weight);
    return vec4(mix(c.rgb, sum / weight, DENOISE_STRENGTH), c.a);
}
