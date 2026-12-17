// see: https://www.shadertoy.com/view/MdsXWM

const float dots = 40.; //number of lights
const float radius = .25; //radius of light ring
const float brightness = 0.02;

//convert HSV to RGB
vec3 hsv2rgb(vec3 c){
    vec4 K = vec4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
    vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
    return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
}

void mainImage( out vec4 fragColor, in vec2 fragCoord ) {

    vec2 p=(fragCoord.xy-.5*iResolution.xy)/min(iResolution.x,iResolution.y);
    // Ambient TV: the inner disc is completely opaque and hides all 40 lights.
    if (dot(p,p) <= 0.26*0.26) { fragColor = vec4(0.,0.,0.,1.); return; }
    vec3 c=vec3(0,0,0.1); //background color

    // Ambient TV (ARM): the dot positions follow by rotation instead of a sine and cosine per
    // dot and pixel, and 1/length is one inverse square root. Same picture.
    const float step = 2.*3.14/dots;
    vec2 o = vec2(radius, 0.0);
    vec2 r = vec2(cos(step), sin(step));
    for(float i=0.;i<dots; i++){

	//read frequency for this dot from audio input channel
	//based on its index in the circle
	float vol =  texture(iChannel0, vec2(i/dots, 0.0)).x;
	float b = vol * brightness;

	//get color of dot based on its index in the
	//circle + time to rotate colors
	vec3 dotCol = hsv2rgb(vec3((i + iTime*10.)/dots,1.,1.0));

        //get brightness of this pixel based on distance to dot
	vec2 d = p-o;
	c += b*inversesqrt(dot(d,d))*dotCol;
	o = vec2(o.x*r.x - o.y*r.y, o.x*r.y + o.y*r.x);
    }

    //black circle overlay
    float dist = distance(p , vec2(0));
    c = c * smoothstep(0.26, 0.28, dist);

    fragColor = vec4(c,1);
}
