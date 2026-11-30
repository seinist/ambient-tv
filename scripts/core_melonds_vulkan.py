#!/usr/bin/env python3
"""Catalog-driven native Vulkan raster shader candidate for melonDS.

Uses the same upstream DS renderer shader sources as GLES, preserving emulated
integer/color/depth expressions. This is the shader stage of the Vulkan port,
not a complete renderer: no hardware context is advertised by the core yet.
"""
from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import tempfile

from core_melonds_gles import catalog_entry, verify_checkout

# Stable location, descriptor and push-constant ABI for native pipeline creation.
# Positive-height Vulkan viewport: DS y=0 maps to image row zero, as do the
# original GL texture's integer texel coordinates. Do not flip the source
# or apply an OpenGL [-1,1] depth range to the resulting Vulkan clip space.
PROGRAMS = (
    ("clear", "3DClearVS", "3DClearFS", False),
    ("clear-bitmap", "3DClearBitmapVS", "3DClearBitmapFS", False),
    ("zbuffer", "3DRenderVS", "3DRenderFS", False),
    ("wbuffer", "3DRenderVS", "3DRenderFS", True),
    ("edge", "3DFinalPassVS", "3DFinalPassEdgeFS", False),
    ("fog", "3DFinalPassVS", "3DFinalPassFogFS", False),
)
VERTICES = {"vPosition": 0, "vColor": 1, "vTexcoord": 2, "vPolygonAttr": 3}
VARYINGS = {"fColor": 0, "fTexcoord": 1, "fPolygonAttr": 2, "fZ": 3}
OUTPUTS = {"oColor": 0, "oAttr": 1}
SAMPLERS = {
    "CurTexture": (1, "usampler2DArray"),
    "Capture128Texture": (2, "sampler2DArray"),
    "Capture256Texture": (3, "sampler2DArray"),
    "ClearBitmapColor": (1, "usampler2D"),
    "ClearBitmapDepth": (2, "usampler2D"),
    "DepthBuffer": (1, "sampler2D"),
    "AttrBuffer": (2, "sampler2D"),
}
PUSH = {
    "3DRenderFS": (("int", "uRenderMode", 0),),
    "3DClearVS": (("uint", "uDepth", 0),),
    "3DClearFS": (("uvec4", "uColor", 16), ("uint", "uOpaquePolyID", 32), ("uint", "uFogFlag", 36)),
    "3DClearBitmapFS": (("vec2", "uClearBitmapOffset", 0), ("uint", "uOpaquePolyID", 8)),
}
PUSH_DECL = re.compile(r"(?m)^\s*uniform\s+(\w+)\s+(\w+)\s*;[^\n]*$")
IO_DECL = re.compile(r"(?m)^([ \t]*)((?:smooth|flat|noperspective)[ \t]+)?(in|out)[ \t]+(\w+)[ \t]+(\w+)[ \t]*;[ \t]*$")
SAMPLER_DECL = re.compile(r"(?m)^uniform\s+([ui]?sampler\w+)\s+(\w+)\s*;")


def replace_once(source, old, new, label):
    if source.count(old) != 1:
        raise ValueError(f"{label}: shader source contract changed")
    return source.replace(old, new)


def translate(name, source, wbuffer=False):
    if name not in {x for _, vs, fs, _ in PROGRAMS for x in (vs, fs)}:
        raise ValueError("Unknown native DS shader")
    vertex = name.endswith("VS")
    source = replace_once(source, "#version 140\n", "#version 450\n" +
                          ("#define WBuffer\n" if wbuffer else ""), name)
    # Exact shared UBO packing. Preserve all std140 array strides.
    source = source.replace("layout(std140) uniform uConfig",
                            "layout(std140, set=0, binding=0) uniform uConfig")
    bindings = {}
    if "uniform uConfig" in source:
        bindings[0] = "uniform-buffer:uConfig"

    def sampler(m):
        kind, identifier = m.groups()
        if identifier not in SAMPLERS or SAMPLERS[identifier][1] != kind:
            raise ValueError(f"{name}: unreviewed sampler {identifier}:{kind}")
        binding = SAMPLERS[identifier][0]
        if binding in bindings:
            raise ValueError(f"{name}: duplicate descriptor binding {binding}")
        bindings[binding] = f"combined-image-sampler:{identifier}:{kind}"
        return f"layout(set=0, binding={binding}) uniform {kind} {identifier};"
    source = SAMPLER_DECL.sub(sampler, source)

    push = PUSH.get(name, ())
    actual = [(m[1], m[2]) for m in PUSH_DECL.finditer(source)]
    if actual != [(kind, identifier) for kind, identifier, _ in push]:
        raise ValueError(f"{name}: unreviewed standalone uniforms {actual}")
    layout = PUSH["3DClearVS"] + PUSH["3DClearFS"] if name in ("3DClearVS", "3DClearFS") else push
    if push:
        source = PUSH_DECL.sub("", source)
        block = "layout(push_constant, std430) uniform DsPush {\n" + "\n".join(
            f"    layout(offset={offset}) {kind} {identifier};"
            for kind, identifier, offset in layout) + "\n};\n"
        line = source.index("\n")+1
        source = source[:line] + block + source[line:]

    locations = {"in": set(), "out": set()}

    def varying(m):
        indent, qualifier, direction, kind, identifier = m.groups()
        table = (VERTICES if vertex else VARYINGS) if direction == "in" else (
            VARYINGS if vertex else OUTPUTS)
        if identifier not in table or table[identifier] in locations[direction]:
            raise ValueError(f"{name}: unreviewed {direction} location {identifier}")
        index = table[identifier]
        locations[direction].add(index)
        return f"{indent}layout(location={index}) {qualifier or ''}{direction} {kind} {identifier};"
    source = IO_DECL.sub(varying, source)

    # Convert OpenGL's homogeneous [-w,+w] clip depth to Vulkan's [0,w].
    # The WBuffer fragment path already writes fZ in [0,1] and is unchanged.
    if name == "3DRenderVS":
        source = replace_once(source, "    gl_Position = fpos;",
            "    fpos.z = (fpos.z + fpos.w) * 0.5;\n    gl_Position = fpos;", name)
    elif name == "3DClearVS":
        source = replace_once(source, "(float(uDepth) / 8388608.0) - 1.0",
                              "float(uDepth) / 16777216.0", name)
    # Bitmap clear uses a fragment depth already in Vulkan's range.
    # Edge taps outside the image were undefined texelFetch in desktop GL;
    # explicitly clamp in the candidate to avoid out-of-bounds GPU access.
    if name == "3DFinalPassEdgeFS":
        source, count = re.subn(
            r"texelFetch\((DepthBuffer|AttrBuffer), coord \+ (ivec2\([^)]*\)), 0\)",
            r"texelFetch(\1, clamp(coord + \2, ivec2(0), textureSize(\1, 0) - ivec2(1)), 0)",
            source)
        if count != 8:
            raise ValueError("Edge shader tap contract changed")
    if re.search(r"(?m)^\s*(?:smooth\s+|flat\s+)?(?:in|out)\s+\w+\s+\w+\s*;", source):
        raise ValueError(f"{name}: implicit shader location survived")
    return source, {"bindings": bindings, "push": push, "push_layout": layout}


def compile_raster(engine, output):
    entry = catalog_entry()["melonds_engine"]
    verify_checkout(engine, entry["commit"])
    output.mkdir(parents=True, exist_ok=True)
    records = []
    shader_dir = engine / "src/OpenGL_shaders"
    for program, vs, fs, wbuffer in PROGRAMS:
        stages = []
        combined = {}
        for shader, stage in ((vs, "vert"), (fs, "frag")):
            path = shader_dir / (shader + ".glsl")
            original = path.read_text()
            source, abi = translate(shader, original, wbuffer)
            target = output / f"{program}.{stage}"
            binary = output / f"{program}.{stage}.spv"
            target.write_text(source)
            subprocess.run(["glslangValidator", "-V", "--target-env", "vulkan1.1",
                            "-S", stage, "-o", str(binary), str(target)], check=True)
            subprocess.run(["spirv-val", "--target-env", "vulkan1.1", str(binary)], check=True)
            for binding, descriptor in abi["bindings"].items():
                if binding in combined and combined[binding] != descriptor:
                    raise ValueError(f"{program}: conflicting stage descriptor ABI")
                combined[binding] = descriptor
            stages.append({"stage": stage, "source": path.name,
                           "source_sha256": hashlib.sha256(original.encode()).hexdigest(),
                           "spirv": binary.name, "sha256": hashlib.sha256(binary.read_bytes()).hexdigest(),
                           **abi})
        # The graphics linker independently checks cross-stage locations/types.
        subprocess.run(["glslangValidator", "-V", "--target-env", "vulkan1.1", "-l",
                        "-o", str(output / f"{program}.linked.spv"),
                        str(output / f"{program}.vert"), str(output / f"{program}.frag")], check=True)
        records.append({"program": program, "stages": stages})
    manifest = {"candidate": "melonds-vulkan-raster-shaders", "publishable": False,
                "engine": entry, "programs": records}
    (output / "raster.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(f"PASS {len(records)} DS Vulkan shader programs compiled, validated and linked")


def main():
    from build_melonds_gles_candidate import checkout
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--engine", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.engine:
        compile_raster(args.engine.resolve(), args.output.resolve())
    else:
        entry = catalog_entry()["melonds_engine"]
        with tempfile.TemporaryDirectory(prefix="ambient-melonds-vulkan-") as directory:
            engine = Path(directory) / "engine"
            checkout(engine, entry["repo"], entry["commit"])
            compile_raster(engine, args.output.resolve())


if __name__ == "__main__":
    main()
