// Taken from https://www.shadertoy.com/view/Xsf3WB

const float tau = 6.28318530717958647692;

// Ambient TV: audio parameters are identical across the full-screen triangle.
// Keep the fragment path for older hosts and drivers that cannot link the fast path.
vec3 spectrumColor() {
    vec3 col = vec3(0);
    col.z  += texture( iChannel0, vec2(.000,.25) ).x;
    col.zy += texture( iChannel0, vec2(.125,.25) ).xx*vec2(1.5,.5);
    col.zy += texture( iChannel0, vec2(.250,.25) ).xx;
    col.zy += texture( iChannel0, vec2(.375,.25) ).xx*vec2(.5,1.5);
    col.y  += texture( iChannel0, vec2(.500,.25) ).x;
    col.yx += texture( iChannel0, vec2(.625,.25) ).xx*vec2(1.5,.5);
    col.yx += texture( iChannel0, vec2(.750,.25) ).xx;
    col.yx += texture( iChannel0, vec2(.875,.25) ).xx*vec2(.5,1.5);
    col.x  += texture( iChannel0, vec2(1.00,.25) ).x;
    col /= vec3(4.0,7.0,4.0);

    return col;
}

#ifdef AMBIENT_VERTEX
flat out vec3 spectrum;
void ambientPrepare() { spectrum = spectrumColor(); }
#else
#ifdef AMBIENT_PREPARED
flat in vec3 spectrum;
#endif
void mainImage( out vec4 fragColor, in vec2 fragCoord )
{
#ifndef AMBIENT_PREPARED
    vec3 spectrum = spectrumColor();
#endif
    vec2 uv = (fragCoord.xy - iResolution.xy*.5)/iResolution.x;

    uv = vec2(abs(atan(uv.x,uv.y)/(.5*tau)),length(uv));

    // adjust frequency to look pretty
    uv.x *= 1.0/2.0;

    float seperation = 0.06*(1.0-iMouse.x/iResolution.x);

    vec3 wave = vec3(0.0);
    const int n = 60;
    // Ambient TV: rotate the three phase components instead of evaluating 180 cosines.
    vec3 angles = vec3(-.6) - vec3(0., tau/3., tau*2./3.);
    vec3 phaseCos = cos(angles), phaseSin = sin(angles);
    const float stepAngle = .9*tau/float(n);
    // Ambient TV (ARM): the waves reach at most 0.3 + 4/640 from the centre (sound <= 1);
    // pixels beyond skip the 60 samples. Same picture.
    if ( uv.y < 0.3 + 4.0/640.0 )
    for ( int i=0; i < n; i++ )
    {
	float sound = texture( iChannel0, vec2(uv.x,.75) ).x;

	// choose colour from spectrum
        vec3 phase = smoothstep(-1.0, .5, phaseCos);
        vec3 nextCos = phaseCos*cos(stepAngle) - phaseSin*sin(stepAngle);
        phaseSin = phaseSin*cos(stepAngle) + phaseCos*sin(stepAngle);
        phaseCos = nextCos;
	wave += phase*smoothstep(4.0/640.0, 0.0, abs(uv.y - sound*.3));
	uv.x += seperation/float(n);
    }
    wave *= 3.0/float(n);

    vec3 col = spectrum;
    // vignetting
    col *= smoothstep( 1.2, 0.0, uv.y );

    fragColor = vec4(wave+col,1);
}

#endif
