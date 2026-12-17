//Taken from https://www.shadertoy.com/view/4slGz4

// Created by inigo quilez - iq/2013
// License Creative Commons Attribution-NonCommercial-ShareAlike 3.0 Unported License.


vec3 hash3( float n )
{
    return fract(sin(vec3(n,n+1.0,n+2.0))*vec3(43758.5453123,22578.1459123,19642.3490423));
}

vec3 snoise3( in float x )
{
    float p = floor(x);
    float f = fract(x);

    f = f*f*(3.0-2.0*f);

    return -1.0 + 2.0*mix( hash3(p+0.0), hash3(p+1.0), f );
}

float freqs[16];

vec3 distanceRaySegment( in vec3 ro, in vec3 rd, vec3 pa, vec3 pb )
{
    vec3 ba = pb - pa;
    vec3 oa = ro - pa;

    float oad  = dot( oa, rd );
    float dba  = dot( rd, ba );
    float baba = dot( ba, ba );
    float oaba = dot( oa, ba );

    vec2 th = vec2( -oad*baba + dba*oaba, oaba - oad*dba ) / (baba - dba*dba);

    th.x = max(   th.x, 0.0 );
    th.y = clamp( th.y, 0.0, 1.0 );

    vec3 p = pa + ba*th.y;
    vec3 q = ro + rd*th.x;

    return vec3( dot(p-q, p-q), th );
}


// Ambient TV (ARM): everything that depends only on the segment index (its end points, colour
// and audio level) is the same for every pixel; it is computed incrementally here (one new
// hash per noise cell instead of two per segment, colour by rotation). Same picture.
vec3 castRay( vec3 ro, vec3 rd, float linesSpeed )
{
    vec3 col = vec3(0.0);

    vec3 p = vec3(0.2);
    float h = 0.0;
    float drift = linesSpeed*0.015*iTime;
    float cell = -1.0e9;
    vec3 n0 = vec3(0.0), n1 = vec3(0.0);
    // lcol = 0.6 + 0.4*sin(a + phase), a advancing by 10*6.2831/128 per segment.
    const float da = 10.0*6.2831/128.0;
    vec3 s = sin( vec3(0.0,0.6,0.9) ), c = cos( vec3(0.0,0.6,0.9) );
    float cd = cos(da), sd = sin(da);
    for( int i=0; i<128; i++ )
    {
        vec3 op = p;
        float x = 64.0*h + drift;
        float fl = floor(x);
        if( fl != cell )
        {
            n0 = (fl == cell + 1.0) ? n1 : hash3(fl);
            n1 = hash3(fl + 1.0);
            cell = fl;
        }
        float f = x - fl;
        f = f*f*(3.0-2.0*f);
        p = 1.25*normalize( -1.0 + 2.0*mix( n0, n1, f ) );

        vec3 lcol = 0.6 + 0.4*s;
        vec3 ns = s*cd + c*sd;
        c = c*cd - s*sd;
        s = ns;


        vec3 dis = distanceRaySegment( ro, rd, op, p );
        float fw = 1.0 - 4.0*dis.z*(1.0-dis.z);
        float width = 0.25*(1240.0 - 1000.0*fw);
        // Ambient TV: squared distance avoids a square root. Beyond this cutoff the
        // broadest Gaussian is below exp(-24), even before attenuation.
        float d2 = width*dis.x;
        float band = h;
        h += 1.0/128.0;
        if (d2 > 80.0) continue;
        float a = textureLod(iChannel0, vec2(band*0.5,0.25), 0.0).x;
        float m = a*a*(1.0+2.0*band);
        float ff = exp(-0.06*dis.y*dis.y*dis.y)*m;
        col += lcol*ff*(0.3*exp( -0.3*d2 ) + 0.5*exp( -8.0*d2 ));
    }

    return col;
}



void mainImage( out vec4 fragColor, in vec2 fragCoord )
{
    vec2 q = fragCoord.xy/iResolution.xy;
    vec2 p = -1.0+2.0*q;
    p.x *= iResolution.x/iResolution.y;
    vec2 mo = iMouse.xy/iResolution.xy;

    float time = iTime;
    // Ambient TV: the choreography follows iq's original song and fades to black at its end
    // (228 s). With any other music it loops, so a locked preset never stays black.
    float songTime = mod( iChannelTime[0], 228.0 );


    // Only freqs[1] is used: one audio fetch instead of sixteen.
    freqs[1] = clamp( 1.9*pow( texture( iChannel0, vec2( 0.05 + 0.5*1.0/16.0, 0.25 ) ).x, 3.0 ), 0.0, 1.0 );

    // camera
    vec3 ta = vec3( 0.0, 0.0, 0.0 );

float isFast = smoothstep( 35.8, 35.81, songTime );
    isFast  -= smoothstep( 61.8, 61.81, songTime );
    isFast  += smoothstep( 78.0, 78.01, songTime );
    isFast  -= smoothstep(103.0,103.01, songTime );
    isFast  += smoothstep(140.0,140.01, songTime );
    isFast  -= smoothstep(204.0,204.01, songTime );

    float camSpeed = 1.0 + 40.0*isFast;


    float beat = floor( max((songTime-35.7+0.4)/0.81,0.0) );
    time += beat*10.0*isFast;
    camSpeed *= mix( 1.0, sign(sin( beat*1.0 )), isFast );


float linesSpeed =  smoothstep( 22.7, 22.71, songTime );
      linesSpeed -= smoothstep( 61.8, 61.81, songTime );
      linesSpeed += smoothstep( 78.0, 78.01, songTime );
      linesSpeed -= smoothstep(140.0,140.01, songTime );


    ta  = 0.2*vec3( cos(0.1*time), 0.0*sin(0.1*time), sin(0.07*time) );

    vec3 ro = vec3( 1.0*cos(camSpeed*0.05*time+6.28*mo.x), 0.0, 1.0*sin(camSpeed*0.05*time+6.2831*mo.x) );
    float roll = 0.25*sin(camSpeed*0.01*time);

    // camera tx
    vec3 cw = normalize( ta-ro );
    vec3 cp = vec3( sin(roll), cos(roll),0.0 );
    vec3 cu = normalize( cross(cw,cp) );
    vec3 cv = normalize( cross(cu,cw) );
    vec3 rd = normalize( p.x*cu + p.y*cv + 1.2*cw );

    float curve  = smoothstep( 61.8, 71.0, songTime );
          curve -= smoothstep(103.0,113.0, songTime );
    rd.xy += curve*0.025*vec2( sin(34.0*q.y), cos(34.0*q.x) );
    rd = normalize(rd);


    ro *= 1.0 - linesSpeed*0.5*freqs[1];
    vec3 col = castRay( ro, rd, 1.0 + 20.0*linesSpeed );
    col = col*col*2.4;



    // fade to black
    col *= 1.0 - smoothstep(218.0,228.00, songTime );
    col *=       smoothstep(  0.0,  4.00, songTime );
    if( songTime>61.8 && songTime<65.0 )
    col *= vec3(1.0)*clamp( (songTime-61.8)/(65.0-61.8), 0.0, 1.0 );


    col *= 0.15+0.85*pow( 16.0*q.x*q.y*(1.0-q.x)*(1.0-q.y), 0.15 );

    fragColor=vec4( col, 1.0 );
}
