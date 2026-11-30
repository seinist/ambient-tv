#version 450
#pragma format A2B10G10R10_UNORM_PACK32
// Modified by Ambient TV: HDR transfer-aware derivative of the pinned
// libretro/slang-shaders source. Original copyright and license retained.
// Edge decisions use a perceptual metric; reconstruction uses linear light.
const float am1=2610.0/16384.0,am2=2523.0/32.0,ac1=3424.0/4096.0,ac2=2413.0/128.0,ac3=2392.0/128.0;
vec3 ambientDecode(vec3 e){vec3 n=pow(clamp(e,0.0,1.0),vec3(1.0/am2));return pow(max(n-ac1,0.0)/max(ac2-ac3*n,1e-6),vec3(1.0/am1));}
vec3 ambientEncode(vec3 l){vec3 n=pow(clamp(l,0.0,1.0),vec3(am1));return pow((ac1+ac2*n)/(1.0+ac3*n),vec3(am2));}
vec3 ambientMetric(vec3 l){return ambientEncode(l);}

layout(std140, set = 0, binding = 0) uniform UBO
{
   mat4 MVP;
   vec4 OutputSize;
   vec4 OriginalSize;
   vec4 SourceSize;
} global;

vec3 dtt = vec3(65536.0,255.0,1.0);

float reduce(vec3 color)
{
	return dot(color, dtt);
}

#pragma stage vertex
layout(location = 0) in vec4 Position;
layout(location = 1) in vec2 TexCoord;
layout(location = 0) out vec2 vTexCoord;
layout(location = 1) out vec4 t1;
layout(location = 2) out vec4 t2;
layout(location = 3) out vec4 t3;
layout(location = 4) out vec4 t4;
layout(location = 5) out vec4 t5;
layout(location = 6) out vec4 t6;
layout(location = 7) out vec4 t7;
layout(location = 8) out vec4 t8;

void main()
{
   gl_Position = global.MVP * Position;
   vTexCoord = TexCoord;
   
   float dx = global.SourceSize.z;
   float dy = global.SourceSize.w;
   t1.xy = vTexCoord + vec2(-dx,-dy);
   t1.zw = vTexCoord + vec2(-dx,  0);
   t2.xy = vTexCoord + vec2(+dx,-dy);
   t2.zw = vTexCoord + vec2(+dx+dx,-dy);
   t3.xy = vTexCoord + vec2(-dx,  0);
   t3.zw = vTexCoord + vec2(+dx,  0);
   t4.xy = vTexCoord + vec2(+dx+dx,  0);
   t4.zw = vTexCoord + vec2(-dx,+dy);
   t5.xy = vTexCoord + vec2(  0,+dy);
   t5.zw = vTexCoord + vec2(+dx,+dy);
   t6.xy = vTexCoord + vec2(+dx+dx,+dy);
   t6.zw = vTexCoord + vec2(-dx,+dy+dy);
   t7.xy = vTexCoord + vec2(  0,+dy+dy);
   t7.zw = vTexCoord + vec2(+dx,+dy+dy);
   t8.xy = vTexCoord + vec2(+dx+dx,+dy+dy);
}

#pragma stage fragment
layout(location = 0) in vec2 vTexCoord;
layout(location = 1) in vec4 t1;
layout(location = 2) in vec4 t2;
layout(location = 3) in vec4 t3;
layout(location = 4) in vec4 t4;
layout(location = 5) in vec4 t5;
layout(location = 6) in vec4 t6;
layout(location = 7) in vec4 t7;
layout(location = 8) in vec4 t8;
layout(location = 0) out vec4 FragColor;
layout(set = 0, binding = 2) uniform sampler2D Source;

/*  GET_RESULT function                            */
/*  Copyright (c) 1999-2001 by Derek Liauw Kie Fa  */
/*  License: GNU-GPL                               */

int GET_RESULT(vec3 A, vec3 B, vec3 C, vec3 D)
{
   int x = 0; int y = 0; int r = 0;
   if (A == C) x+=1; else if (B == C) y+=1;
   if (A == D) x+=1; else if (B == D) y+=1;
   if (x <= 1) r+=1; 
   if (y <= 1) r-=1;
   return r;
} 

void main()
{
   vec2 fp = fract(vTexCoord * global.SourceSize.xy);

   // Reading the texels

   vec3 C0 = ambientDecode(texture(Source, t1.xy).rgb); 
   vec3 C1 = ambientDecode(texture(Source, t1.zw).rgb);
   vec3 C2 = ambientDecode(texture(Source, t2.xy).rgb);
   vec3 D3 = ambientDecode(texture(Source, t2.zw).rgb);
   vec3 C3 = ambientDecode(texture(Source, t3.xy).rgb);
   vec3 C4 = ambientDecode(texture(Source, vTexCoord).rgb);
   vec3 C5 = ambientDecode(texture(Source, t3.zw).rgb);
   vec3 D4 = ambientDecode(texture(Source, t4.xy).rgb);
   vec3 C6 = ambientDecode(texture(Source, t4.zw).rgb);
   vec3 C7 = ambientDecode(texture(Source, t5.xy).rgb);
   vec3 C8 = ambientDecode(texture(Source, t5.zw).rgb);
   vec3 D5 = ambientDecode(texture(Source, t6.xy).rgb);
   vec3 D0 = ambientDecode(texture(Source, t6.zw).rgb);
   vec3 D1 = ambientDecode(texture(Source, t7.xy).rgb);
   vec3 D2 = ambientDecode(texture(Source, t7.zw).rgb);
   vec3 D6 = ambientDecode(texture(Source, t8.xy).rgb);

   vec3 p00,p10,p01,p11;

   // reducing vec3 to float	
   vec3 c0 = C0;vec3 c1 = C1;
   vec3 c2 = C2;vec3 c3 = C3;
   vec3 c4 = C4;vec3 c5 = C5;
   vec3 c6 = C6;vec3 c7 = C7;
   vec3 c8 = C8;vec3 d0 = D0;
   vec3 d1 = D1;vec3 d2 = D2;
   vec3 d3 = D3;vec3 d4 = D4;
   vec3 d5 = D5;vec3 d6 = D6;
   
/*              SuperEagle code               */
/*  Copied from the Dosbox source code        */
/*  Copyright (C) 2002-2007  The DOSBox Team  */
/*  License: GNU-GPL                          */
/*  Adapted by guest(r) on 16.4.2007          */

   if (c4 != c8) {
      if (c7 == c5) {
         p01 = p10 = C7;
         if ((c6 == c7) || (c5 == c2)) {
            p00 = 0.25*(3.0*C7+C4);
         } else {
            p00 = 0.5*(C4+C5);
         }

         if ((c5 == d4) || (c7 == d1)) {
            p11 = 0.25*(3.0*C7+C8);
         } else {
            p11 = 0.5*(C7+C8);
         }
      } else {
         p11 = 0.125*(6.0*C8+C7+C5);
         p00 = 0.125*(6.0*C4+C7+C5);

         p10 = 0.125*(6.0*C7+C4+C8);
         p01 = 0.125*(6.0*C5+C4+C8);
      }
   } else {
      if (c7 != c5) {
         p11 = p00 = C4;

         if ((c1 == c4) || (c8 == d5)) {
            p01 = 0.25*(3.0*C4+C5);
         } else {
            p01 = 0.5*(C4+C5);
         }

         if ((c8 == d2) || (c3 == c4)) {
            p10 = 0.25*(3.0*C4+C7);
         } else {
            p10 = 0.5*(C7+C8);
         }
      } else {
         int r = 0;
         r += GET_RESULT(c5,c4,c6,d1);
         r += GET_RESULT(c5,c4,c3,c1);
         r += GET_RESULT(c5,c4,d2,d5);
         r += GET_RESULT(c5,c4,c2,d4);

         if (r > 0) {
            p01 = p10 = C7;
            p00 = p11 = 0.5*(C4+C5);
         } else if (r < 0) {
            p11 = p00 = C4;
            p01 = p10 = 0.5*(C4+C5);
         } else {
            p11 = p00 = C4;
            p01 = p10 = C7;
         }
      }
   }
   
// Distributing the four products
   p10 = (fp.x < 0.50) ? (fp.y < 0.50 ? p00 : p10) : (fp.y < 0.50 ? p01: p11);
  
   FragColor = vec4(ambientEncode(p10), 1.0);
}