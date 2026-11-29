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
        source=add_direct(source,transfer,algorithm)
        data=source.encode("utf-8")
        compile_shader(source,f"{ident}-{transfer}-{i}",work)
        result["passes"][i]["sha256"]=hashlib.sha256(data).hexdigest()
        result["passes"][i]["floatFramebuffer"]=False
        result["passes"][i]["srgbFramebuffer"]=False
        if algorithm=="sharp-shimmerless":
            result["passes"][i]["linear"]=False
        entries[f"graph/{ident}-{transfer}-{i}.slang"]=data
    result["method"]="direct"
    return result
