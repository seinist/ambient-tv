#!/usr/bin/env python3
"""Build a signed V4 graph archive from one pinned upstream checkout + vetted local assets.

Run after building the V3 pack. Original upstream sources are fetched at build time,
not on Android. Includes are expanded inside the verified checkout; Android receives
only the exact signed closures. No arbitrary preset syntax is forwarded to the app.
"""
import argparse
import hashlib
import json
import re
import subprocess
import tempfile
import zipfile
from pathlib import Path
from import_game_upscalers import adapted_sources, presets as legacy_gles_presets
from game_shader_hdr_graphs import TRANSFERS, direct_graph, guided_graph

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets/games/slang"
CATALOG = ROOT / "shader_packs/advanced-catalog.json"
MAX_GRAPH = 2 * 1024 * 1024
MAX_RESOURCE = 512 * 1024
MAX_ARCHIVE = 8 * 1024 * 1024
MAX_EXPANDED = 16 * 1024 * 1024
MAX_MANIFEST = 256 * 1024
FALLBACK = b"precision highp float;\nuniform sampler2D texture;\nvarying highp vec2 coords;\nvoid main() { gl_FragColor = vec4(texture2D(texture, coords).rgb, 1.0); }\n"
ID = re.compile(r"[a-z0-9][a-z0-9_-]{0,39}")
SYMBOL = re.compile(r"[A-Za-z_][A-Za-z0-9_]{0,79}")
INCLUDE = re.compile(r'(?m)^\s*#\s*include\s+"([^"\n]+)"\s*(?://[^\n]*)?$')

def sha(data):
    return hashlib.sha256(data).hexdigest()

def inside(root, path):
    path = path.resolve(strict=True)
    if not path.is_relative_to(root.resolve()) or not path.is_file():
        raise ValueError(f"Dependency outside pinned tree: {path}")
    return path

def expand(root, path, stack=()):
    path = inside(root, path)
    if path in stack or len(stack) >= 16:
        raise ValueError(f"Cyclic/deep shader include: {path}")
    source = path.read_text("utf-8")
    if len(source.encode()) > MAX_RESOURCE:
        raise ValueError(f"Source exceeds limit: {path}")
    source = INCLUDE.sub(lambda m: "\n" + expand(root, path.parent / m[1], (*stack, path)) + "\n", source)
    if re.search(r"(?m)^\s*#\s*(include|reference)\b", source):
        raise ValueError(f"Unsupported include/reference: {path}")
    if len(source.encode()) > MAX_RESOURCE:
        raise ValueError(f"Expanded source exceeds limit: {path}")
    return source

def preset_values(path):
    values = {}
    for line in path.read_text("utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        if line.startswith("#"):
            if line.startswith("#reference"):
                raise ValueError(f"Preset reference not supported: {path}")
            continue
        key, sep, value = line.partition("=")
        key = key.strip()
        if not sep or key in values:
            raise ValueError(f"Invalid/duplicate preset entry: {line}")
        values[key] = value.strip().strip('"')
    return values

def boolean(value):
    if value not in ("true", "false"):
        raise ValueError(f"Invalid boolean {value}")
    return value == "true"

def compile_shader(source, label, work):
    if source.count("#pragma stage vertex") != 1 or source.count("#pragma stage fragment") != 1:
        raise ValueError(f"Invalid shader stage layout: {label}")
    # V4 graphs may reference two prior originals and numeric intermediate
    # pass feedback. Vulkan reflection enforces the actual pass count/budget.
    temporal = re.findall(r"\b(?:(?:OriginalHistory|PassFeedback)[A-Za-z0-9_]*|[A-Za-z_][A-Za-z0-9_]*Feedback(?:Size)?)\b", source)
    if any(not re.fullmatch(r"(?:OriginalHistory(?:Size)?[012]|PassFeedback(?:Size)?(?:[0-9]|1[0-4]))", name) for name in temporal):
        raise ValueError(f"Unbudgeted shader history: {label}")
    header, rest = source.split("#pragma stage vertex")
    vertex, fragment = rest.split("#pragma stage fragment")
    for suffix, code in (("vert", vertex), ("frag", fragment)):
        file = work / (label + "." + suffix)
        file.write_text(header + code, encoding="utf-8")
        subprocess.run(["glslangValidator", "-V", "--target-env", "vulkan1.0", "-S", suffix,
                        "-o", str(file) + ".spv", str(file)], check=True,
                       stdout=subprocess.DEVNULL)

def nearest_resolve(transfer):
    fmt = {"sdr": "", "pq": "#pragma format A2B10G10R10_UNORM_PACK32\n",
           "hlg": "#pragma format A2B10G10R10_UNORM_PACK32\n",
           "scrgb": "#pragma format R16G16B16A16_SFLOAT\n"}[transfer]
    return "#version 450\n" + fmt + """
layout(std140, set=0, binding=0) uniform UBO { mat4 MVP; } global;
#pragma stage vertex
layout(location=0) in vec4 Position;
layout(location=1) in vec2 TexCoord;
layout(location=0) out vec2 uv;
void main() { gl_Position=global.MVP*Position; uv=TexCoord; }
#pragma stage fragment
layout(location=0) in vec2 uv;
layout(location=0) out vec4 FragColor;
layout(set=0,binding=2) uniform sampler2D Source;
void main() { FragColor=vec4(texture(Source,uv).rgb,1.0); }
"""

def optimize_scale3x(source):
    """Select only the two diagonal samples needed by the original edge rule.

    This is the exact pinned nearest, non-mipmapped Scale3x first pass. The
    five axial taps, varying coordinates, RGB equality, and output rules
    remain unchanged. No filter or color arithmetic is substituted.
    """
    if hashlib.sha256(source.encode("utf-8")).hexdigest() != (
            "d639b06161d9a1129f1e9d9578fde36c9ce60b52f20ea04ebea93e05d066ea5c"):
        raise ValueError("Scale3x source differs from the audited pin")
    head, sep, body = source.partition("#pragma stage fragment")
    for name, coord in (("A", "t1.xw"), ("C", "t1.zw"), ("G", "t3.xw"), ("I", "t3.zw")):
        body = body.replace(f"\tfloat3 {name} = tex2D(decal, {coord}).xyz;\n", "")
    body = body.replace("\t// equality checks\n", """\t// Only the edge-centre subpixels use diagonals. Select their original
\t// coordinates without arithmetic or conditional texture sampling.
\tvec2 diag0 = fp.y == 0.0 ? t1.xw : fp.y == 1.0 ? (fp.x == 0.0 ? t1.xw : t1.zw) : t3.xw;
\tvec2 diag1 = fp.y == 0.0 ? t1.zw : fp.y == 1.0 ? (fp.x == 0.0 ? t3.xw : t3.zw) : t3.zw;
\tbool neqE0 = neq(E,tex2D(decal,diag0).xyz), neqE1 = neq(E,tex2D(decal,diag1).xyz);
\t// equality checks
""")
    body = body.replace(", neqEA = neq(E,A), neqEC = neq(E,C), neqEG = neq(E,G), neqEI = neq(E,I)", "")
    for old, new in (
        ("eqBD && neqEC || eqBF && neqEA", "eqBD && neqE1 || eqBF && neqE0"),
        ("eqBD && neqEG || eqHD && neqEA", "eqBD && neqE1 || eqHD && neqE0"),
        ("eqBF && neqEI || eqHF && neqEC", "eqBF && neqE1 || eqHF && neqE0"),
        ("eqHD && neqEI || eqHF && neqEG", "eqHD && neqE1 || eqHF && neqE0"),
    ):
        body = body.replace(old, new)
    if body.count("tex2D(decal,") != 7:
        raise ValueError("Unexpected optimized Scale3x tap count")
    return head + sep + body


def optimize_jinc2(source):
    """Use vector weights without changing the pinned Jinc2 reconstruction."""
    if hashlib.sha256(source.encode("utf-8")).hexdigest() != (
            "67208feaad75026c2229e6be7c804282a2921d97dd7b676043b4f526d51a1a5c"):
        raise ValueError("Jinc2 source differs from the audited pin")
    # GLSL componentwise arithmetic retains all four original weights. Guard
    # zero lanes before division; the analytic zero-distance limit is wa*wb.
    source, count = re.subn(r"vec4 resampler\(vec4 x\)\n\{[^}]*\n\}", """vec4 resampler(vec4 x) {
 bvec4 zero=equal(x,vec4(0.0));
 vec4 denom=mix(x*x,vec4(1.0),zero);
 return mix(sin(x*wa)*sin(x*wb)/denom,vec4(wa*wb),zero);
}""", source)
    if count != 1:
        raise ValueError("Unexpected Jinc2 resampler source")
    return source


def graph(root, preset, ident, transfer, entries, work, notices=()):
    preset = inside(root, preset)
    v = preset_values(preset)
    n = int(v.pop("shaders"))
    if not 1 <= n <= 16:
        raise ValueError(f"Pass budget: {preset}")
    passes, textures = [], []
    total = 0
    for i in range(n):
        def take(key, default=None):
            return v.pop(key + str(i), default)
        rel = take("shader")
        if not rel:
            raise ValueError(f"Missing pass {i}: {preset}")
        path = inside(root, preset.parent / rel)
        source = expand(root, path)
        if ident == "scale3x" and i == 0:
            if transfer != "sdr" or path != root.resolve() / "edge-smoothing/scalenx/shaders/scale3x.slang":
                raise ValueError("Unexpected Scale3x source route")
            source = optimize_scale3x(source)
        if ident == "jinc2" and i == 0:
            if transfer != "sdr" or path != root.resolve() / "interpolation/shaders/jinc2.slang":
                raise ValueError("Unexpected Jinc2 source route")
            source = optimize_jinc2(source)
        if i == 0:
            source += "\n" + "\n".join("// " + line for notice in notices for line in notice.splitlines()) + "\n"
        data = source.encode("utf-8")
        if not 0 < len(data) <= MAX_RESOURCE:
            raise ValueError(f"Shader bytes: {path}")
        common = take("scale_type", "source" if i + 1 < n else "viewport")
        scale = take("scale", "1.0")
        p = dict(sha256=sha(data), typeX=take("scale_type_x", common),
                 typeY=take("scale_type_y", common), scaleX=float(take("scale_x", scale)),
                 scaleY=float(take("scale_y", scale)), linear=boolean(take("filter_linear", "false")),
                 wrap=take("wrap_mode", "clamp_to_edge"), alias=take("alias", ""),
                 floatFramebuffer=boolean(take("float_framebuffer", "false")),
                 srgbFramebuffer=boolean(take("srgb_framebuffer", "false")))
        if take("mipmap_input", "false") != "false":
            raise ValueError("Mipmaps require a separate memory budget")
        if ident == "scale3x" and i == 0:
            if (n != 2 or p["linear"] or p["wrap"] != "clamp_to_edge" or
                    (p["typeX"], p["typeY"], p["scaleX"], p["scaleY"]) != ("source", "source", 3, 3)):
                raise ValueError("Unexpected Scale3x sampling or pass geometry")
        if ident == "jinc2" and i == 0:
            if (n != 1 or p["linear"] or p["wrap"] != "clamp_to_edge" or
                    (p["typeX"], p["typeY"], p["scaleX"], p["scaleY"]) != ("viewport", "viewport", 1, 1)):
                raise ValueError("Unexpected Jinc2 sampling or pass geometry")
        for axis in ("X", "Y"):
            t, s = p["type"+axis], p["scale"+axis]
            if not ((t in ("source", "viewport") and 0.125 <= s <= 4.0) or
                    (t == "absolute" and 1 <= s <= 2048 and s.is_integer())):
                raise ValueError(f"Unsupported axis {p}")
        if p["alias"] and not SYMBOL.fullmatch(p["alias"]):
            raise ValueError("Invalid pass alias")
        # A final source-relative 1x pass after viewport (FSR RCAS) is exactly viewport sized.
        # Canonicalize it rather than letting an ambiguous final extent reach native code.
        if i + 1 == n:
            if p["typeX"] == p["typeY"] == "source" and p["scaleX"] == p["scaleY"] == 1 and passes:
                last = passes[-1]
                if last["typeX"] == last["typeY"] == "viewport" and last["scaleX"] == last["scaleY"] == 1:
                    p["typeX"] = p["typeY"] = "viewport"
            # A fixed-resolution final algorithm (e.g. ScaleFX 3x) needs a
            # distinct nearest viewport resolve; never change its algorithm extent.
        compile_shader(source, f"{ident}-{transfer}-{i}", work)
        entries[f"graph/{ident}-{transfer}-{i}.slang"] = data
        passes.append(p)
        total += len(data)
    last = passes[-1]
    if (last["typeX"], last["typeY"], last["scaleX"], last["scaleY"]) != ("viewport", "viewport", 1, 1):
        if len(passes) == 16:
            raise ValueError(f"Fixed-size final pass exceeds pass budget: {preset}")
        source = nearest_resolve(transfer)
        data = source.encode("utf-8")
        i = len(passes)
        compile_shader(source, f"{ident}-{transfer}-{i}", work)
        entries[f"graph/{ident}-{transfer}-{i}.slang"] = data
        passes.append(dict(sha256=sha(data), typeX="viewport", typeY="viewport",
                           scaleX=1.0, scaleY=1.0, linear=False, wrap="clamp_to_edge",
                           alias="", floatFramebuffer=False, srgbFramebuffer=False))
        total += len(data)
    for i, alias in enumerate(filter(None, v.pop("textures", "").split(";"))):
        if i >= 4 or not SYMBOL.fullmatch(alias):
            raise ValueError("Invalid LUT count or alias")
        path = inside(root, preset.parent / v.pop(alias))
        data = path.read_bytes()
        if path.suffix.lower() != ".png" or not data.startswith(b"\x89PNG\r\n\x1a\n") or not 33 <= len(data) <= MAX_RESOURCE:
            raise ValueError(f"Invalid LUT {path}")
        w, h = int.from_bytes(data[16:20], "big"), int.from_bytes(data[20:24], "big")
        if not (1 <= w <= 1024 and 1 <= h <= 1024):
            raise ValueError("LUT dimensions out of budget")
        if v.pop(alias+"_mipmap", "false") != "false":
            raise ValueError("LUT mipmaps not supported")
        textures.append(dict(alias=alias, sha256=sha(data),
                             linear=boolean(v.pop(alias+"_linear", "false")),
                             wrap=v.pop(alias+"_wrap_mode", "clamp_to_edge")))
        entries[f"graph/{ident}-{transfer}-lut{i}.png"] = data
        total += len(data)
    params = {}
    for name in filter(None, v.pop("parameters", "").split(";")):
        if not SYMBOL.fullmatch(name):
            raise ValueError(f"Invalid parameter {name}")
        params[name] = float(v.pop(name))
        if not -10000 <= params[name] <= 10000:
            raise ValueError(f"Parameter outside budget {name}")
    if v:
        raise ValueError(f"Unsupported preset keys: {preset}: {v}")
    if total > MAX_GRAPH:
        raise ValueError(f"Graph exceeds resource budget: {preset}")
    return dict(passes=passes, parameters=params, textures=textures)

def v3_native_graph(preset, entries, work):
    """Reuse the exact native V3 sources; do not silently change its SDR algorithm."""
    ident = preset["id"]
    passes = []
    for i, stage in enumerate(preset["nativePasses"]):
        data = entries[f"slang/{ident}-{i}.slang"]
        scale = stage["scale"]
        passes.append(dict(sha256=sha(data), typeX="source" if scale > 1 else "viewport",
                           typeY="source" if scale > 1 else "viewport", scaleX=float(scale),
                           scaleY=float(scale), linear=stage["linear"], wrap="clamp_to_edge",
                           alias="", floatFramebuffer=False, srgbFramebuffer=False))
        entries[f"graph/{ident}-sdr-{i}.slang"] = data
    return dict(passes=passes, parameters={}, textures=[])

def add_hdr_graphs(ident, sdr, entries, work, algorithms=None):
    graphs={"sdr":sdr}
    for transfer in TRANSFERS:
        graphs[transfer] = (direct_graph(ident,sdr,transfer,algorithms,entries,compile_shader,work)
                            if algorithms else guided_graph(ident,sdr,transfer,entries,compile_shader,work))
    for transfer, closure in graphs.items():
        names = [f"graph/{ident}-{transfer}-{i}.slang" for i in range(len(closure["passes"]))]
        names += [f"graph/{ident}-{transfer}-lut{i}.png" for i in range(len(closure["textures"]))]
        assert all(0 < len(entries[name]) <= MAX_RESOURCE for name in names)
        if sum(len(entries[name]) for name in names)>MAX_GRAPH:
            raise ValueError(f"HDR graph exceeds resource budget: {ident}/{transfer}")
    return graphs

def build(v3, upstream, output, key):
    catalog = json.loads(CATALOG.read_text("utf-8"))
    revision = subprocess.check_output(["git", "-C", str(upstream), "rev-parse", "HEAD"], text=True).strip()
    if revision != catalog["upstream"]:
        raise ValueError("Upstream shader checkout is not the pinned revision")
    if subprocess.check_output(["git", "-C", str(upstream), "status", "--porcelain"], text=True).strip():
        raise ValueError("Upstream shader checkout is not clean")
    with zipfile.ZipFile(v3) as z:
        manifest = json.loads(z.read("manifest.json"))
        if manifest["version"] != 3:
            raise ValueError("Expected V3 source pack")
        entries = {name: z.read(name) for name in z.namelist() if name not in ("manifest.json", "manifest.sig")}
    manifest["version"] = 4
    ids = {p["id"] for p in manifest["presets"]}
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        vector_common=["vector-geometry","vector-geometry","vector-cell-graph"]+["vector-geometry"]*8+["vector-cell-mask"]
        direct = {"vectorscale":vector_common+["vector-single-aa","vector-multi-aa"],
                  "vectorscale-single-aa":vector_common+["vector-single-final"],
                  "scale2x":["scale2x","bicubic"],"scale3x":["scale3x","bicubic"],
                  "bandlimit-pixel":["linearize","bandlimit-pixel"],
                  "fsr1":["fsr-easu","fsr-rcas"],"nis":["nis-luma","nis-coef","nis-scaler"]}
        # All seven V2 extras have native graph variants. DDT uses the pinned
        # Slang revision (its current algorithm is not identical to old GLES).
        for preset in manifest["presets"]:
            ident=preset["id"]
            if preset.get("nativePasses"):
                sdr=v3_native_graph(preset,entries,work)
                algorithms={"mmpx":["mmpx","stock"],"sharp-shimmerless":["sharp-shimmerless"],
                            "cleanedge":["cleanedge"],"omniscale-legacy":["omniscale-legacy"]}[ident]
            elif ident in ("ddt","jinc2","fsr-easu"):
                path={"ddt":"edge-smoothing/ddt/ddt.slangp","jinc2":"interpolation/jinc2.slangp",
                      "fsr-easu":"edge-smoothing/fsr/fsr-easu.slangp"}[ident]
                sdr=graph(upstream,upstream/path,ident,"sdr",entries,work)
                algorithms=[ident]
            else:
                continue
            preset["nativeGraphs"]=add_hdr_graphs(ident,sdr,entries,work,algorithms)
        for item in catalog["presets"]:
            ident = item["id"]
            assert ID.fullmatch(ident) and ident not in ids
            notices = []
            if item.get("licenseFile"):
                notices.append(inside(upstream, upstream / item["licenseFile"]).read_text("utf-8"))
            if item.get("additionalLicense"):
                notices.append((ASSETS / "upstream" / item["additionalLicense"]).read_text("utf-8"))
            sdr = graph(upstream, upstream / item["preset"], ident, "sdr", entries, work, notices)
            graphs = add_hdr_graphs(ident, sdr, entries, work, direct.get(ident))
            # Native-only filters have a deliberately explicit, inexpensive GLES fallback.
            # The UI must label these as Vulkan-only and report when the fallback is in use.
            entries[f"shaders/{ident}.frag"] = FALLBACK
            manifest["presets"].append(dict(id=ident, title=item["title"], category="scaling",
                sha256=sha(FALLBACK), license=item["license"], sourceUrl=
                f"https://github.com/libretro/slang-shaders/blob/{revision}/{item['preset']}",
                nativeOnly=True, nativeGraphs=graphs))
            ids.add(ident)
        # Reuse the exact #568 vetted SDR/PQ/HLG/scRGB native sources. Do not copy
        # modified HDR algorithms from another checkout or reinterpret SDR as HDR.
        legacy = legacy_gles_presets()
        gles_sources = adapted_sources()
        gles_keys = {
            "scalefx": "SCALEFX", "sabr": "SABR", "xbr-lv2": "XBR_LV2",
            "xbrz-freescale": "XBRZ_FREESCALE", "xsal-2x": "XSAL_2X",
            "super-2xsai": "SUPER_2XSAI", "super-eagle": "SUPER_EAGLE", "scalehq-2x": "SCALEHQ2X",
        }
        for item in catalog["bundledNative"]:
            ident = "native-" + item["id"]
            assert ID.fullmatch(ident) and ident not in ids
            notices = [(ASSETS / "upstream" / name).read_text("utf-8")
                       for name in ("NOTICE.txt", "GPL-2.0.txt", "GPL-3.0.txt")]
            graphs = {"sdr": graph(ASSETS, ASSETS / (item["sdr"]+".slangp"), ident, "sdr", entries, work, notices)}
            for transfer in ("pq", "hlg", "scrgb"):
                graphs[transfer] = graph(ASSETS, ASSETS / (item["hdr"]+"-"+transfer+".slangp"),
                                         ident, transfer, entries, work, notices)
            gles_passes = []
            for i, (name, scale, linear, floating) in enumerate(legacy[gles_keys[item["id"]]]):
                source = gles_sources[name]
                data = source.encode("utf-8")
                assert 0 < len(data) <= 16 * 1024
                vert, frag = work / f"{ident}-{i}.vert", work / f"{ident}-{i}.frag"
                vert.write_text("#version 100\n#define VERTEX\n" + source, encoding="utf-8")
                frag.write_text("#version 100\n#define FRAGMENT\n" + source, encoding="utf-8")
                subprocess.run(["glslangValidator", "-l", str(vert), str(frag)], check=True)
                entries[f"gles/{ident}-{i}.glsl"] = data
                gles_passes.append(dict(sha256=sha(data), scale=int(scale), linear=linear, floatFramebuffer=floating))
            entries[f"shaders/{ident}.frag"] = FALLBACK
            manifest["presets"].append(dict(id=ident, title=item["title"], category="scaling",
                sha256=sha(FALLBACK), license=item["license"],
                sourceUrl="https://github.com/seinist/ambient-tv/tree/main/app/src/main/assets/games/slang",
                nativeOnly=False, nativeGraphs=graphs, glesPasses=gles_passes))
            ids.add(ident)
    raw = json.dumps(manifest, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    assert len(manifest["presets"]) <= 64 and len(entries) + 2 <= 1024
    assert len(raw) <= MAX_MANIFEST and sum(map(len, entries.values())) + len(raw) + 512 <= MAX_EXPANDED
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        (folder / "manifest.json").write_bytes(raw)
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(key),
                        "-out", str(folder / "manifest.sig"), str(folder / "manifest.json")], check=True)
        signature = (folder / "manifest.sig").read_bytes()
    assert len(signature) <= 512
    output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for name, data in [("manifest.json", raw), ("manifest.sig", signature)] + sorted(entries.items()):
            info = zipfile.ZipInfo(name, date_time=(2020,1,1,0,0,0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            z.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    assert output.stat().st_size <= MAX_ARCHIVE
    print(f"V4: {len(manifest['presets'])} presets, {len(entries)} authenticated resources, {output.stat().st_size} bytes")

if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--v3", required=True, type=Path)
    ap.add_argument("--upstream", required=True, type=Path)
    ap.add_argument("--output", required=True, type=Path)
    ap.add_argument("--key", required=True, type=Path)
    a = ap.parse_args()
    build(a.v3, a.upstream, a.output, a.key)
