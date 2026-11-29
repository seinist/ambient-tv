#!/usr/bin/env python3
"""Transfer-specific Vulkan shader derivatives.

Direct interpolation operates in linear light. Pixel-selection algorithms keep
the exact source colors and use perceptual comparison only for edge decisions.
Complex SDR-trained graphs use an explicitly experimental HDR-guided residual:
the original, unclipped HDR reference remains a separate input, not a feature
texture. Never apply color transforms to metric, graph, LUT or neural tensors.
"""
import copy
import hashlib
import re

FORMATS = {"pq": "A2B10G10R10_UNORM_PACK32", "hlg": "A2B10G10R10_UNORM_PACK32",
           "scrgb": "R16G16B16A16_SFLOAT"}
TRANSFERS = tuple(FORMATS)

PQ = """
const float am1=2610.0/16384.0,am2=2523.0/32.0,ac1=3424.0/4096.0,ac2=2413.0/128.0,ac3=2392.0/128.0;
vec3 ambientPQDecode(vec3 e){vec3 n=pow(clamp(e,0.0,1.0),vec3(1.0/am2));return pow(max(n-ac1,0.0)/max(ac2-ac3*n,1e-6),vec3(1.0/am1));}
vec3 ambientPQEncode(vec3 l){vec3 n=pow(clamp(l,0.0,1.0),vec3(am1));return pow((ac1+ac2*n)/(1.0+ac3*n),vec3(am2));}
"""
HLG = """
const float aa=0.17883277,ab=0.28466892,ac=0.55991073;
vec3 ambientDecode(vec3 e){e=clamp(e,0.0,1.0);return mix(e*e/3.0,(exp((e-ac)/aa)+ab)/12.0,greaterThan(e,vec3(0.5)));}
vec3 ambientEncode(vec3 l){l=clamp(l,0.0,1.0);return mix(sqrt(3.0*l),aa*log(max(12.0*l-ab,1e-8))+ac,greaterThan(l,vec3(1.0/12.0)));}
vec3 ambientMetric(vec3 l){return ambientEncode(l);}
"""
def functions(transfer):
    if transfer == "pq":
        return PQ + """
vec3 ambientDecode(vec3 c){return ambientPQDecode(c);}
vec3 ambientEncode(vec3 l){return ambientPQEncode(l);}
vec3 ambientMetric(vec3 l){return ambientEncode(l);}
"""
    if transfer == "hlg":
        return HLG
    if transfer == "scrgb":
        return PQ + """
vec3 ambientDecode(vec3 c){return c;}
vec3 ambientEncode(vec3 l){return l;}
vec3 ambientMetric(vec3 l){return sign(l)*log2(1.0+abs(l))/log2(126.0);}
"""
    raise ValueError(transfer)

def with_format(source, fmt):
    source, count = re.subn(r"(?m)^\s*#pragma format \S+[^\n]*\n", "", source)
    if count > 1 or not source.startswith("#version 450"):
        raise ValueError("Unexpected source format")
    return source.replace("#version 450", "#version 450\n#pragma format " + fmt, 1)

def replace(source, old, new):
    if old not in source:
        raise ValueError("Missing audited HDR source anchor: " + old)
    return source.replace(old, new)

def insert_common(source, code):
    # Common helper definitions must precede all original helper call sites.
    return re.sub(r"(?m)^(#pragma format [^\n]+)\n", lambda m: m[0] + code + "\n", source, count=1)

def add_direct(source, transfer, ident):
    """Audited source anchors; no catch-all color transformation of tensors."""
    fmt = FORMATS[transfer]
    source = with_format(source, fmt)
    common = functions(transfer)
    if ident == "mmpx":
        # Exact source colors are preserved. Only its luma ordering is perceptual.
        old = "return dot(col, vec3(0.2126, 0.7152, 0.0722));"
        weights = "0.2126, 0.7152, 0.0722" if transfer == "scrgb" else "0.2627, 0.6780, 0.0593"
        metric = "ambientMetric(col)" if transfer == "scrgb" else "col"
        source = replace(source, old, f"return dot({metric}, vec3({weights}));")
    elif ident == "sharp-shimmerless":
        # Its area/footprint coordinates are unchanged. Four explicit nearest
        # taps reproduce the original bilinear footprint in linear light.
        common += """
vec3 ambientBilinear(sampler2D image, vec2 uv) {
    ivec2 size=textureSize(image,0);
    vec2 p=uv*vec2(size)-0.5;
    ivec2 b=ivec2(floor(p));
    vec2 f=fract(p);
    ivec2 hi=size-1;
    vec3 a=ambientDecode(texelFetch(image,clamp(b,ivec2(0),hi),0).rgb);
    vec3 c=ambientDecode(texelFetch(image,clamp(b+ivec2(1,0),ivec2(0),hi),0).rgb);
    vec3 d=ambientDecode(texelFetch(image,clamp(b+ivec2(0,1),ivec2(0),hi),0).rgb);
    vec3 e=ambientDecode(texelFetch(image,clamp(b+ivec2(1,1),ivec2(0),hi),0).rgb);
    return mix(mix(a,c,f.x),mix(d,e,f.x),f.y);
}
"""
        source = replace(source, "texture(Source, mod_texel * params.SourceSize.zw).rgb",
                         "ambientEncode(ambientBilinear(Source, mod_texel * params.SourceSize.zw))")
    elif ident == "cleanedge":
        # CleanEdge selects exact input texels; its -1 sentinel must use alpha,
        # since negative red is valid scRGB. Distances are in code/metric space.
        if transfer == "scrgb":
            source = replace(source, "distance(col1, col2)", "distance(vec4(ambientMetric(col1.rgb),col1.a),vec4(ambientMetric(col2.rgb),col2.a))")
            source = replace(source, "distance(col1.rgba, col2.rgba)", "distance(vec4(ambientMetric(col1.rgb),col1.a),vec4(ambientMetric(col2.rgb),col2.a))")
            source = replace(source, "distance(thisCol.rgb, highestColor) < distance(otherCol.rgb, highestColor)",
                             "distance(ambientMetric(thisCol.rgb), highestColor) < distance(ambientMetric(otherCol.rgb), highestColor)")
        for name in ("c_col", "b_col", "u_col"):
            source = replace(source, name+".r >= 0.0", name+".a >= 0.0")
    elif ident in ("scale2x", "scale3x", "stock"):
        # Exact source colors/equality are preserved, including signed scRGB.
        pass
    elif ident == "bicubic":
        source = replace(source, "return texture(tex, vec2(xpos, ypos)).rgb;",
                         "return ambientDecode(texture(tex, vec2(xpos, ypos)).rgb);")
        source = replace(source, "FragColor = final;", "FragColor = vec4(ambientEncode(final.rgb),1.0);")
    elif ident == "linearize":
        source = with_format(source, "R16G16B16A16_SFLOAT")
        source = replace(source, "gamma(texture(Source, vTexCoord).rgb)", "ambientDecode(texture(Source, vTexCoord).rgb)")
    elif ident == "bandlimit-pixel":
        # Input is already linear FP16, and hardware bilinear filtering is in light.
        source = source.replace("mediump", "highp")
        source = replace(source, "sqrt(clamp(result, 0.0, 1.0))", "ambientEncode(result)")
    elif ident == "ddt":
        source, count = re.subn(r"tex2D\(decal,([^\n;]+)\)\.xyz",r"ambientDecode(tex2D(decal,\1).rgb)",source)
        if count != 4:
            raise ValueError("DDT sample anchors changed")
        source = replace(source, "return dot(color, Y);", "return dot(ambientMetric(color), Y);")
        if transfer != "scrgb":
            source = replace(source, "float3(.2126, .7152, .0722)", "float3(.2627, .6780, .0593)")
        source = replace(source, "FragColor = vec4(color, 1.0);", "FragColor = vec4(ambientEncode(color), 1.0);")
    elif ident == "vector-cell-graph":
        # Pixel coordinates are identifiers, not quantized RGB. Retrieve the
        # exact FP32 colors from ResolvedGraph only for the relevant comparisons.
        source=with_format(source,"R32G32B32A32_SFLOAT")
        source, count=re.subn(r"uint px_color\(int px, int py\) \{.*?\n\}", """uint px_color(int px, int py) {
    px=clamp(px,0,IMG_W()-1);
    py=clamp(py,0,IMG_H()-1);
    return uint(py)*uint(IMG_W())+uint(px);
}
vec3 exactColor(uint id) {
    int x=int(id%uint(IMG_W())),y=int(id/uint(IMG_W()));
    return texelFetch(Source,ivec2(2*x+1,2*y+1),0).rgb;
}
bool exactEqual(uint a,uint b) { return all(equal(exactColor(a),exactColor(b))); }""",source,flags=re.S)
        if count!=1:
            raise ValueError("VectorScale color index anchor changed")
        metric = "ambientMetric(c)" if transfer=="scrgb" else "c"
        weights = "0.2126,0.7152,0.0722" if transfer=="scrgb" else "0.2627,0.6780,0.0593"
        source,count=re.subn(r"bool is_shading_edge\(uint ca, uint cb\) \{.*?\n\}", """vec3 graphMetric(vec3 c){return """+metric+""";}
bool is_shading_edge(uint ca,uint cb) {
    if(exactEqual(ca,cb)) return true;
    vec3 d=graphMetric(exactColor(ca))-graphMetric(exactColor(cb));
    float dy=dot(d,vec3("""+weights+"""));
    float du=0.493*(d.b-dy),dv=0.877*(d.r-dy);
    float threshold=100.0/255.0;
    return dy*dy+du*du+dv*dv<=threshold*threshold;
}""",source,flags=re.S)
        if count!=1:
            raise ValueError("VectorScale shading edge anchor changed")
        source=replace(source,"n_col == cand","exactEqual(n_col,cand)")
        source=replace(source,"n_col != e_col || n_col != s_col || n_col != w_col",
                       "!exactEqual(n_col,e_col) || !exactEqual(n_col,s_col) || !exactEqual(n_col,w_col)")
    elif ident == "vector-cell-mask":
        # RGB stores exact source colors, A stores the 8-bit topology mask.
        # FP16 preserves the mask rounding and signed/extended scRGB.
        source=with_format(source,"R16G16B16A16_SFLOAT")
    elif ident in ("vector-single-aa","vector-single-final","vector-multi-aa"):
        source=replace(source,"vec3 srgb_to_linear(vec3 c) { return pow(c, vec3(2.2)); }",
                       "vec3 srgb_to_linear(vec3 c) { return ambientDecode(c); }")
        source=replace(source,"vec3 linear_to_srgb(vec3 c) { return pow(c, vec3(1.0 / 2.2)); }",
                       "vec3 linear_to_srgb(vec3 c) { return ambientEncode(c); }")
        if ident=="vector-single-aa":
            # Sentinel alpha remains available to the following rasterizer.
            source=with_format(source,"R16G16B16A16_SFLOAT")
        elif ident=="vector-single-final":
            source=replace(source,"FragColor = vec4(center_color, sentinel);",
                           "FragColor = vec4(center_color, 1.0);")
        else:
            # Remove the lossy 8-bit RGBA packing from all wedge colors.
            # Keep full precision across both geometry and AA calculations.
            source,count=re.subn(r"uint (\w+)\s*=\s*packUnorm4x8\(vec4\(([^,\n]+), 0.0\)\);",
                                r"vec3 \1 = \2;",source)
            if count!=7:
                raise ValueError(f"VectorScale wedge color anchors changed: {count}")
            source=replace(source,"uint pos0_p = fb_p, neg0_p = fb_p;","vec3 pos0_p = fb_p, neg0_p = fb_p;")
            source=replace(source,"uint pos1_p = fb_p, neg1_p = fb_p;","vec3 pos1_p = fb_p, neg1_p = fb_p;")
            source,count=re.subn(r"unpackUnorm4x8\((\w+)\)\.rgb",r"\1",source)
            if count!=4:
                raise ValueError("VectorScale wedge reconstruction anchors changed")
    elif ident == "fsr-easu":
        # EASU derives direction in perceptual space but filters absolute
        # linear RGB. Explicit clamping is necessary for texelFetch at edges.
        common += """
vec3 ambientFsrTap(sampler2D image, ivec2 p) {
    return ambientDecode(texelFetch(image,clamp(p,ivec2(0),textureSize(image,0)-1),0).rgb);
}
"""
        source, count = re.subn(r"texelFetch\(Source, (sp \+ ivec2\([^\n]+?\)), 0\)\.rgb",
                                r"ambientFsrTap(Source, \1)",source)
        if count != 12:
            raise ValueError("EASU tap count changed")
        weights = "0.2126,0.7152,0.0722" if transfer == "scrgb" else "0.2627,0.6780,0.0593"
        source, count = re.subn(r"AF1 ([a-z])L = [^\n;]+;",
                                lambda m: f"AF1 {m[1]}L = 2.0*dot(ambientMetric({m[1]}),vec3({weights}));",source)
        if count != 12:
            raise ValueError("EASU luma anchors changed")
        source = replace(source, "FragColor = vec4(pix, 1.0);",
                         "FragColor = vec4(ambientEncode(pix), 1.0);")
    elif ident == "fsr-rcas":
        # RCAS keeps the upstream perceptual contrast/noise limiter, but its
        # final five-tap reconstruction uses original decoded linear colors.
        # The metric alone is bounded; negative scRGB and highlights survive.
        metric = "ambientPQEncode(max(c,vec3(0.0))/125.0)" if transfer == "scrgb" else "ambientMetric(c)"
        common += """
vec3 ambientRcasMetric(vec3 c) { return """ + metric + """; }
void ambientHdrGrain(inout vec3 c, vec3 noise, float amount) {
    // Relative modulation avoids the SDR LFGA square root on signed RGB.
    c += noise * abs(c) * clamp(amount,0.0,2.0) * 0.025;
}
"""
        source = replace(source, "AF4 FsrRcasLoadF(ASU2 p) { return AF4(texelFetch(Source, p, 0)); }",
                         "AF4 FsrRcasLoadF(ASU2 p) { vec4 c=texelFetch(Source,clamp(p,ivec2(0),textureSize(Source,0)-1),0); return vec4(ambientDecode(c.rgb),c.a); }")
        source = replace(source, "void FsrRcasInputF(inout AF1 r, inout AF1 g, inout AF1 b) {}",
                         "void FsrRcasInputF(inout AF1 r, inout AF1 g, inout AF1 b) { vec3 m=ambientRcasMetric(vec3(r,g,b)); r=m.r;g=m.g;b=m.b; }")
        # Prevent 0/0 on uniform black/white at the contrast endpoints.
        for channel in "RGB":
            source = replace(source, f"ARcpF1(AF1_(4.0)*mx4{channel})",
                             f"ARcpF1(max(AF1_(4.0)*mx4{channel},AF1_(1e-6)))")
            source = replace(source, f"ARcpF1(AF1_(4.0)*mn4{channel}+peakC.y)",
                             f"ARcpF1(min(AF1_(4.0)*mn4{channel}+peakC.y,AF1_(-1e-6)))")
        source = replace(source, "AF1 rcpL=APrxMedRcpF1(AF1_(4.0)*lobe+AF1_(1.0));",
                         "if(isnan(lobe)||isinf(lobe)) lobe=0.0; AF1 rcpL=1.0/(4.0*lobe+1.0);")
        for channel, component in zip("RGB","rgb"):
            source = replace(source, f"pix{channel}=(lobe*b{channel}+lobe*d{channel}+lobe*h{channel}+lobe*f{channel}+e{channel})*rcpL;",
                             f"pix{channel}=(lobe*(b.{component}+d.{component}+h.{component}+f.{component})+e.{component})*rcpL;")
        source = replace(source, "FsrLfgaF(Gamma2Color,", "ambientHdrGrain(Gamma2Color,")
        source = replace(source, "FragColor = vec4(Gamma2Color, 1.0);",
                         "FragColor = vec4(ambientEncode(Gamma2Color), 1.0);")
    elif ident == "nis-coef":
        # The signed coefficient texture is not a color image.
        raise ValueError("NIS coefficient texture must be copied unchanged")
    elif ident in ("nis-luma","nis-scaler"):
        # NVIDIA Image Scaling SDK HDR modes, pinned reference:
        # https://github.com/NVIDIAGameWorks/NVIDIAImageScaling/blob/35e13ba316c98eeecf16f37eae70ce88019911f6/NIS/NIS_Config.h
        # and NIS_Scaler.h. PQ uses the SDK code-domain path; scRGB uses
        # the SDK's compressed linear luma and luminance-ratio reconstruction.
        # HLG is an explicit scene-linear extension, normalized to 12.5
        # scRGB-like units at nominal peak, not an NVIDIA-specified HLG mode.
        weights = "0.2126,0.7152,0.0722" if transfer=="scrgb" else "0.2627,0.6780,0.0593"
        linear = transfer != "pq"
        decode = "ambientDecode(c)*12.5" if transfer=="hlg" else "c"
        common += """
vec3 ambientNisInput(vec3 c){return """ + decode + """;}
float ambientNisLinearY(vec3 c){return dot(c,vec3(""" + weights + """));}
float ambientNisY(vec3 c){return """ + ("sqrt(max(ambientNisLinearY(c),0.0))*0.282842712" if linear else "ambientNisLinearY(c)") + """;}
"""
        if ident=="nis-luma":
            source=with_format(source,"R16_SFLOAT")
            source=replace(source,"0.2126 * c.r + 0.7152 * c.g + 0.0722 * c.b","ambientNisY(ambientNisInput(c))")
        else:
            for a,b in (
                ("NISConfigSDR","NISConfigHDR"),
                ("64.0 / 1024.0","32.0 / 1024.0"),
                ("kMinContrastRatio = 2.0","kMinContrastRatio = 1.5"),
                ("kMaxContrastRatio = 10.0","kMaxContrastRatio = 5.0"),
                ("kSharpStartY = 0.45","kSharpStartY = "+("0.3" if linear else "0.35")),
                ("kSharpEndY = 0.9","kSharpEndY = "+("0.5" if linear else "0.55")),
                ("slider * MinScale * 1.2","slider * MinScale * 1.1"),
                ("1.6 + slider * MaxScale","2.2 + slider * MaxScale"),
                ("max(0.1, 0.14 + slider * LimitScale * 0.32)","max(0.06, 0.10 + slider * LimitScale * 0.28)"),
                ("0.5 + slider * LimitScale * 0.6","0.6 + slider * LimitScale * 0.6"),
                ("return 0.2126 * rgb.r + 0.7152 * rgb.g + 0.0722 * rgb.b;","return ambientNisY(rgb);"),
            ):
                source=replace(source,a,b)
            if linear:
                common += """
vec3 ambientNisBilinear(sampler2D image,vec2 uv) {
    ivec2 size=textureSize(image,0),hi=size-1;
    vec2 p=uv*vec2(size)-0.5,f=fract(p);
    ivec2 b=ivec2(floor(p));
    vec3 a=ambientNisInput(texelFetch(image,clamp(b,ivec2(0),hi),0).rgb);
    vec3 c=ambientNisInput(texelFetch(image,clamp(b+ivec2(1,0),ivec2(0),hi),0).rgb);
    vec3 d=ambientNisInput(texelFetch(image,clamp(b+ivec2(0,1),ivec2(0),hi),0).rgb);
    vec3 e=ambientNisInput(texelFetch(image,clamp(b+ivec2(1,1),ivec2(0),hi),0).rgb);
    return mix(mix(a,c,f.x),mix(d,e,f.x),f.y);
}
"""
                source=replace(source,"textureLod(Original, coord, 0.0).rgb","ambientNisBilinear(Original,coord)")
                source=replace(source,"float corr = opY - y;\n    op += vec3(corr);",
                               "float linY=ambientNisLinearY(op); float target=max(opY,0.0)/0.282842712;\n"
                               "    float corr=linY>0.0 ? clamp((target*target+1e-4)/(linY+1e-4),0.0,4.0) : 1.0;\n    op *= corr;")
                source=replace(source,"clamp(op, 0.0, 1.0)","ambientEncode(op/12.5)" if transfer=="hlg" else "op")
    elif ident == "jinc2":
        # All 16 taps are decoded before reconstruction and anti-ringing.
        source, count = re.subn(r"texture\(Source, ([^\n;]+)\)\.xyz", r"ambientDecode(texture(Source, \1).rgb)", source)
        if count != 16:
            raise ValueError("Jinc2 tap count changed")
        source = replace(source, "FragColor = vec4(color, 1.0);", "FragColor = vec4(ambientEncode(color), 1.0);")
    elif ident == "omniscale-legacy":
        # Keep edge distances perceptual and perform interpolation in light.
        common += """
vec4 ambientColorSample(sampler2D image,vec2 uv) {
    vec4 c=texture(image,uv);
    return vec4(ambientDecode(c.rgb),c.a);
}
"""
        source, count = re.subn(r"\btexture\(image,", "ambientColorSample(image,", source)
        if count != 5:
            raise ValueError("OmniScale sample anchors changed")
        source = replace(source, "return abs(a.x - b.x) + abs(a.y - b.y) + abs(a.z - b.z);",
                         "vec3 d=abs(ambientMetric(a.rgb)-ambientMetric(b.rgb)); return d.r+d.g+d.b;")
        source = replace(source, "FragColor = vec4(scale(Source, vTexCoord).rgb, 1.0);",
                         "FragColor = vec4(ambientEncode(scale(Source, vTexCoord).rgb), 1.0);")
    else:
        raise ValueError("Unsupported direct algorithm")
    return insert_common(source, "// Ambient TV: native transfer-specific color path.\n" + common)

VERTEX = """
layout(std140,set=0,binding=0) uniform UBO {mat4 MVP;} global;
#pragma stage vertex
layout(location=0) in vec4 Position;
layout(location=1) in vec2 TexCoord;
layout(location=0) out vec2 uv;
void main(){gl_Position=global.MVP*Position;uv=TexCoord;}
#pragma stage fragment
layout(location=0) in vec2 uv;
layout(location=0) out vec4 FragColor;
layout(set=0,binding=2) uniform sampler2D Source;
"""

def guide_source(transfer):
    # For scRGB, map the positive 0..10000 nit domain to a bounded perceptual
    # PQ guide; the signed, extended reference itself is NOT modified.
    code = "ambientPQEncode(max(c,vec3(0.0))/125.0)" if transfer == "scrgb" else "c"
    return "#version 450\n#pragma format R16G16B16A16_SFLOAT\n" + functions(transfer) + VERTEX + f"""
void main() {{
    vec3 c=texture(Source,uv).rgb;
    FragColor=vec4({code},1.0);
}}
"""

def reconstruct_source(transfer):
    guide_decode = "ambientPQDecode(clamp(c,0.0,1.0))*125.0" if transfer == "scrgb" else "ambientDecode(c)"
    return "#version 450\n#pragma format " + FORMATS[transfer] + "\n" + functions(transfer) + VERTEX + """
layout(set=0,binding=3) uniform sampler2D Original;
layout(set=0,binding=4) uniform sampler2D AmbientHdrGuide;
vec3 guideLight(vec3 c) { return """ + guide_decode + """; }
void main() {
    // Match the exact bilinear footprint of the guide and the original.
    // The correction operates in light; the original negative scRGB and
    // values beyond the guide range remain in the independent HDR reference.
    ivec2 size=textureSize(Original,0);
    vec2 p=uv*vec2(size)-0.5;
    ivec2 b=ivec2(floor(p)),hi=size-1;
    vec2 f=fract(p);
    ivec2 a=clamp(b,ivec2(0),hi),c=clamp(b+ivec2(1,0),ivec2(0),hi);
    ivec2 d=clamp(b+ivec2(0,1),ivec2(0),hi),e=clamp(b+ivec2(1,1),ivec2(0),hi);
    vec3 ra=ambientDecode(texelFetch(Original,a,0).rgb);
    vec3 rc=ambientDecode(texelFetch(Original,c,0).rgb);
    vec3 rd=ambientDecode(texelFetch(Original,d,0).rgb);
    vec3 re=ambientDecode(texelFetch(Original,e,0).rgb);
    vec3 ref=mix(mix(ra,rc,f.x),mix(rd,re,f.x),f.y);
    vec3 ga=guideLight(texelFetch(AmbientHdrGuide,a,0).rgb);
    vec3 gc=guideLight(texelFetch(AmbientHdrGuide,c,0).rgb);
    vec3 gd=guideLight(texelFetch(AmbientHdrGuide,d,0).rgb);
    vec3 ge=guideLight(texelFetch(AmbientHdrGuide,e,0).rgb);
    vec3 base=mix(mix(ga,gc,f.x),mix(gd,ge,f.x),f.y);
    vec3 predicted=guideLight(texture(Source,uv).rgb);
    vec3 correction=predicted-base;
    // Do not let an SDR model invent extreme HDR highlights or dark noise.
    // Bound the residual by the local HDR signal envelope plus one percent
    // of reference white; this is intentionally a conservative HDR adaptation.
    vec3 lo=min(min(ga,gc),min(gd,ge));
    vec3 high=max(max(ga,gc),max(gd,ge));
    vec3 limit=max(high-lo, max(abs(base)*0.25, vec3(0.0001)));
    vec3 result=ref+clamp(correction,-limit,limit);
    FragColor=vec4(ambientEncode(result),1.0);
}
"""

def pass_meta(data, kind="viewport", alias="", linear=False):
    return dict(sha256=hashlib.sha256(data).hexdigest(),typeX=kind,typeY=kind,
                scaleX=1.0,scaleY=1.0,linear=linear,wrap="clamp_to_edge",
                alias=alias,floatFramebuffer=False,srgbFramebuffer=False)

def guided_graph(ident, sdr, transfer, entries, compile_shader, work):
    """Experimental HDR-guided graph; model weights and feature stages untouched."""
    if len(sdr["passes"]) + 2 > 16:
        raise ValueError("HDR graph exceeds pass limit: " + ident)
    result = copy.deepcopy(sdr)
    passes = []
    def add(source, metadata):
        data = source.encode("utf-8")
        i = len(passes)
        compile_shader(source, f"{ident}-{transfer}-{i}", work)
        metadata["sha256"] = hashlib.sha256(data).hexdigest()
        entries[f"graph/{ident}-{transfer}-{i}.slang"] = data
        passes.append(metadata)
    guide = guide_source(transfer)
    add(guide, pass_meta(guide.encode(),"source","AmbientHdrGuide"))
    for i, original in enumerate(sdr["passes"]):
        source=entries[f"graph/{ident}-sdr-{i}.slang"].decode("utf-8")
        # Original references must point to the guide, not the untouched HDR
        # source. Preserve existing alias references and shift numbered outputs.
        source=re.sub(r"\bOriginal(Size)?\b",lambda m:"AmbientHdrGuide"+(m[1] or ""),source)
        source=re.sub(r"\bPassOutput(Size)?([0-9]+)\b",
                      lambda m:"PassOutput"+(m[1] or "")+str(int(m[2])+1),source)
        p=copy.deepcopy(original)
        if i+1==len(sdr["passes"]):
            source=with_format(source,"R16G16B16A16_SFLOAT")
            p["floatFramebuffer"]=False
            p["srgbFramebuffer"]=False
        add(source,p)
    final=reconstruct_source(transfer)
    add(final,pass_meta(final.encode()))
    result["passes"]=passes
    result["method"]="hdr-guided"
    for i, texture in enumerate(sdr["textures"]):
        entries[f"graph/{ident}-{transfer}-lut{i}.png"]=entries[f"graph/{ident}-sdr-lut{i}.png"]
    return result


def direct_graph(ident, sdr, transfer, algorithms, entries, compile_shader, work):
    result=copy.deepcopy(sdr)
    if len(algorithms)!=len(sdr["passes"]):
        raise ValueError("Unexpected audited direct graph shape: "+ident)
    for i, algorithm in enumerate(algorithms):
        source=entries[f"graph/{ident}-sdr-{i}.slang"].decode("utf-8")
        if algorithm not in ("nis-coef","vector-geometry"):
            source=add_direct(source,transfer,algorithm)
        if algorithm == "fsr-easu" and i+1 < len(algorithms):
            # Preserve encoded HDR in FP16 between EASU and RCAS.
            source=with_format(source,"R16G16B16A16_SFLOAT")
        data=source.encode("utf-8")
        compile_shader(source,f"{ident}-{transfer}-{i}",work)
        result["passes"][i]["sha256"]=hashlib.sha256(data).hexdigest()
        if algorithm not in ("nis-coef","vector-geometry"):
            result["passes"][i]["floatFramebuffer"]=False
            result["passes"][i]["srgbFramebuffer"]=False
        if algorithm in ("sharp-shimmerless","fsr-easu","fsr-rcas") or (algorithm=="nis-scaler" and transfer!="pq"):
            result["passes"][i]["linear"]=False
        entries[f"graph/{ident}-{transfer}-{i}.slang"]=data
    result["method"]="direct"
    if ident=="fsr1":
        # Grain is optional; do not inherit SDR grain strength in HDR.
        result["parameters"]["FSR_FILMGRAIN"]=0.0
    return result
