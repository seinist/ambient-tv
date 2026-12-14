#!/usr/bin/env python3
"""Catalog-driven native Vulkan raster and display shader candidate for melonDS.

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

from core_melonds_gles import catalog_entry, verify_checkout, correct_sprite_capture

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
    ("bg-layer", "2DLayerPreVS", "2DLayerPreFS", False),
    ("sprite-pre", "2DSpritePreVS", "2DSpritePreFS", False),
    ("sprite", "2DSpriteVS", "2DSpriteFS", False),
    ("compositor", "2DCompositorVS", "2DCompositorFS", False),
    ("display", "FinalPassVS", "FinalPassFS", False),
    ("capture", "CaptureVS", "CaptureFS", False),
    ("capture-downscale", "CaptureDownscaleVS", "CaptureDownscaleFS", False),
)
VERTICES = {"vPosition": 0, "vColor": 1, "vTexcoord": 2, "vPolygonAttr": 3, "vSpriteIndex": 4}
VARYINGS = {"fColor": 0, "fTexcoord": 1, "fPolygonAttr": 2, "fZ": 3, "fSpriteIndex": 4, "fPosition": 5}
OUTPUTS = {"oColor": 0, "oAttr": 1, "oFlags": 1, "oTopColor": 0, "oBottomColor": 1}
# Descriptor numbers are stable across the shaders; binding reuse between
# unrelated 3D programs remains unchanged. 2D blocks have distinct identities.
UBOS = {"uConfig": 0, "ubBGConfig": 4, "ubScanlineConfig": 5, "ubCompositorConfig": 6,
        "ubSpriteConfig": 7, "ubSpriteScanlineConfig": 8, "ubCaptureConfig": 9,
        "ubFinalPassConfig": 10}
SAMPLERS = {
    "CurTexture": (1, "usampler2DArray"),
    "Capture128Texture": (2, "sampler2DArray"),
    "Capture256Texture": (3, "sampler2DArray"),
    "ClearBitmapColor": (1, "usampler2D"),
    "ClearBitmapDepth": (2, "usampler2D"),
    "DepthBuffer": (1, "sampler2D"),
    "AttrBuffer": (2, "sampler2D"),
    "VRAMTex": (11, "usampler2D"), "PalTex": (12, "sampler2D"),
    "BGLayerTex": (13, "sampler2D", 4), "OBJLayerTex": (14, "sampler2DArray"),
    "Capture128Tex": (15, "sampler2DArray"), "Capture256Tex": (16, "sampler2DArray"),
    "MosaicTex": (17, "isampler2D"), "SpriteTex": (18, "sampler2D"),
    "InputTexA": (19, "sampler2D"), "InputTexB": (20, "sampler2DArray"),
    "InputTex": (21, "sampler2DArray"), "MainInputTexA": (22, "sampler2D"),
    "MainInputTexB": (23, "sampler2D"), "AuxInputTex": (24, "sampler2DArray"),
}
PUSH = {
    "3DRenderFS": (("int", "uRenderMode", 0),),
    "3DClearVS": (("uint", "uDepth", 0),),
    "3DClearFS": (("uvec4", "uColor", 16), ("uint", "uOpaquePolyID", 32), ("uint", "uFogFlag", 36)),
    "3DClearBitmapFS": (("vec2", "uClearBitmapOffset", 0), ("uint", "uOpaquePolyID", 8)),
    "2DLayerPreVS": (("int", "uCurBG", 0),),
    "2DLayerPreFS": (("int", "uCurBG", 0),),
    "2DCompositorVS": (("int", "uScaleFactor", 0),),
    "2DCompositorFS": (("int", "uScaleFactor", 0),),
    "2DSpriteFS": (("bool", "uRenderTransparent", 0),),
    "CaptureDownscaleFS": (("int", "uInputLayer", 0),),
}
PUSH_DECL = re.compile(r"(?m)^\s*uniform\s+(\w+)\s+(\w+)\s*;[^\n]*$")
IO_DECL = re.compile(r"(?m)^([ \t]*)((?:smooth|flat|noperspective)[ \t]+)?(in|out)[ \t]+(\w+)[ \t]+(\w+)[ \t]*;[ \t]*$")
SAMPLER_DECL = re.compile(r"(?m)^uniform\s+([ui]?sampler\w+)\s+(\w+)(?:\[(\d+)\])?\s*;")
UBO_DECL = re.compile(r"(?m)^layout\(std140\) uniform (\w+)\b")


def replace_once(source, old, new, label):
    if source.count(old) != 1:
        raise ValueError(f"{label}: shader source contract changed")
    return source.replace(old, new)


def translate(name, source, wbuffer=False):
    if name not in {x for _, vs, fs, _ in PROGRAMS for x in (vs, fs)}:
        raise ValueError("Unknown native DS shader")
    vertex = name.endswith("VS")
    if name == "2DSpriteFS":
        source = correct_sprite_capture(source)
    source = replace_once(source, "#version 140\n", "#version 450\n" +
                          ("#define WBuffer\n" if wbuffer else ""), name)
    # Exact shared UBO packing. Preserve all std140 array strides.
    bindings = {}
    descriptor_counts = {}

    def block(m):
        identifier = m[1]
        if identifier not in UBOS or UBOS[identifier] in bindings:
            raise ValueError(f"{name}: unreviewed uniform block {identifier}")
        binding = UBOS[identifier]
        bindings[binding] = f"uniform-buffer:{identifier}"
        descriptor_counts[binding] = 1
        return f"layout(std140, set=0, binding={binding}) uniform {identifier}"
    source = UBO_DECL.sub(block, source)

    def sampler(m):
        kind, identifier, array = m.groups()
        spec = SAMPLERS.get(identifier)
        if spec is None or spec[1] != kind or array != (str(spec[2]) if len(spec) == 3 else None):
            raise ValueError(f"{name}: unreviewed sampler {identifier}:{kind}[{array}]")
        binding = spec[0]
        if binding in bindings:
            raise ValueError(f"{name}: duplicate descriptor binding {binding}")
        bindings[binding] = f"combined-image-sampler:{identifier}:{kind}"
        descriptor_counts[binding] = int(array) if array else 1
        suffix = f"[{array}]" if array else ""
        return f"layout(set=0, binding={binding}) uniform {kind} {identifier}{suffix};"
    source = SAMPLER_DECL.sub(sampler, source)

    push = PUSH.get(name, ())
    actual = [(m[1], m[2]) for m in PUSH_DECL.finditer(source)]
    if actual != [(kind, identifier) for kind, identifier, _ in push]:
        raise ValueError(f"{name}: unreviewed standalone uniforms {actual}")
    layout = PUSH["3DClearVS"] + PUSH["3DClearFS"] if name in ("3DClearVS", "3DClearFS") else push
    if push:
        source = PUSH_DECL.sub("", source)
        block = "layout(push_constant, std430) uniform DsPush {\n" + "\n".join(
            f"    layout(offset={offset}) {'uint' if kind == 'bool' else kind} {identifier};"
            for kind, identifier, offset in layout) + "\n};\n"
        line = source.index("\n")+1
        source = source[:line] + block + source[line:]
        if name == "2DSpriteFS":
            # Vulkan externally stored booleans use a 32-bit integer ABI.
            source = replace_once(source, "if (uRenderTransparent)", "if (uRenderTransparent != 0u)", name)

    locations = {"in": set(), "out": set()}
    interfaces = {"in": {}, "out": {}}

    def varying(m):
        indent, qualifier, direction, kind, identifier = m.groups()
        table = (VERTICES if vertex else VARYINGS) if direction == "in" else (
            VARYINGS if vertex else OUTPUTS)
        if identifier not in table or table[identifier] in locations[direction]:
            raise ValueError(f"{name}: unreviewed {direction} location {identifier}")
        index = table[identifier]
        locations[direction].add(index)
        interfaces[direction][index] = {"name": identifier, "type": kind, "interpolation": (qualifier or "").strip()}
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
    elif name == "2DSpriteVS":
        # Preserve the desktop window-depth value (including the GL 0.5 bias).
        source = replace_once(source, " - 1, z, 1);", " - 1, (z + 1.0) * 0.5, 1);", name)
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
    # Expose the real storage type to native code; GLSL bool is not a
    # native host ABI type for push constants.
    storage = lambda fields: tuple(("uint" if kind == "bool" else kind, ident, off)
                                   for kind, ident, off in fields)
    return source, {"bindings": bindings, "descriptor_counts": descriptor_counts,
                    "push": storage(push), "push_layout": storage(layout), "interfaces": interfaces}


# Match the pinned engine's actual packed vertex arrays, not the expanded
# GLSL input types. Location numbers are the translated Vulkan ABI.
VERTEX_LAYOUTS = {
    "melondsds.vert": (20, ((0, "R32G32_SFLOAT", 0), (1, "R32G32B32_SFLOAT", 8))),
    "3DRenderVS": (28, ((0, "R16G16B16A16_UINT", 0), (1, "R8G8B8A8_UINT", 8),
                        (2, "R16G16_SINT", 12), (3, "R32G32B32_SINT", 16))),
    "2DSpritePreVS": (6, ((0, "R16G16_SINT", 0), (4, "R16_SINT", 4))),
    "2DSpriteVS": (10, ((0, "R16G16_SINT", 0), (2, "R16G16_SINT", 4),
                        (4, "R16_SINT", 8))),
    "CaptureVS": (8, ((0, "R16G16_SINT", 0), (2, "R16G16_SINT", 4))),
}
PUSH_SIZE = {"uint": 4, "int": 4, "vec2": 8, "uvec4": 16}


def write_native_abi(records, output, namespace="generated", header="raster_abi.h"):
    """Emit the actual compiled shader words and layouts consumed by C++."""
    import struct
    lines = ["// Generated from the catalog engine; do not edit.",
             "#pragma once", '#include "ambient_vulkan_raster.h"',
             "namespace ambient::melonds::vk {", f"namespace {namespace} {{"]
    for program in records:
        name = program["program"].replace("-", "_")
        vs, fs = program["stages"]
        for stage in (vs, fs):
            data = (output / stage["spirv"]).read_bytes()
            if len(data) < 20 or len(data) % 4:
                raise ValueError("Invalid compiled SPIR-V size")
            words = struct.unpack(f"<{len(data)//4}I", data)
            if words[0] != 0x07230203:
                raise ValueError("Invalid SPIR-V magic")
            symbol = name + "_" + stage["stage"]
            lines.append(f"inline constexpr uint32_t {symbol}[] = {{")
            for i in range(0, len(words), 8):
                lines.append("    " + ",".join(f"0x{x:08x}u" for x in words[i:i+8]) + ",")
            lines.append("};")
        stride, attributes = VERTEX_LAYOUTS.get(vs["source"].removesuffix(".glsl"),
                                                (8, ((0, "R32G32_SFLOAT", 0),)))
        outputs = validate_raster_interfaces(name, vs["source"].removesuffix(".glsl"), vs, fs)
        lines.append(f"inline constexpr VkVertexInputAttributeDescription {name}_attributes[] = {{")
        for location, fmt, offset in attributes:
            lines.append(f"    {{{location},0,VK_FORMAT_{fmt},{offset}}},")
        lines.append("};")
        bindings = program["bindings"]
        if bindings:
            lines.append(f"inline constexpr VkDescriptorSetLayoutBinding {name}_bindings[] = {{")
            for binding, descriptor in sorted(bindings.items()):
                flags = " | ".join(flag for stage, flag in ((vs, "VK_SHADER_STAGE_VERTEX_BIT"),
                    (fs, "VK_SHADER_STAGE_FRAGMENT_BIT")) if binding in stage["bindings"])
                kind = "UNIFORM_BUFFER" if descriptor.startswith("uniform-buffer:") else "COMBINED_IMAGE_SAMPLER"
                lines.append(f"    {{{binding},VK_DESCRIPTOR_TYPE_{kind},{program['descriptor_counts'][binding]},{flags},nullptr}},")
            lines.append("};")
        push = {}
        for stage, flag in ((vs, "VK_SHADER_STAGE_VERTEX_BIT"), (fs, "VK_SHADER_STAGE_FRAGMENT_BIT")):
            if stage["push_layout"]:
                size = max(offset + PUSH_SIZE[kind] for kind, _, offset in stage["push_layout"])
                push.setdefault(size, []).append(flag)
        if len(push) > 1:
            raise ValueError(f"{name}: inconsistent cross-stage push layout")
        size = next(iter(push), 0)
        flags = " | ".join(push.get(size, [])) or "0"
        bindings_expr = f"{name}_bindings, {len(bindings)}" if bindings else "nullptr, 0"
        lines.append(f'inline constexpr RasterSpec {name} = {{"{program["program"]}", '
                     f'{{{name}_vert,sizeof({name}_vert)}}, {{{name}_frag,sizeof({name}_frag)}}, '
                     f'{bindings_expr}, {name}_attributes, {len(attributes)}, {stride}, '
                     f'{{{flags},0,{size}}}, {len(outputs)}}};')
    lines.append("inline constexpr const RasterSpec* programs[] = {")
    lines.extend("    &" + p["program"].replace("-", "_") + "," for p in records)
    lines += ["};", f"}} // namespace {namespace}", "} // namespace ambient::melonds::vk"]
    (output / header).write_text("\n".join(lines) + "\n")


# Source-only updater preflight must cover every original shader used by
# the native renderer, including both Z/W variants. This does not replace
# the full checkout's shader catalog check or SPIR-V compile/link gate.
RASTER_SOURCES = tuple(sorted({"src/OpenGL_shaders/" + name + ".glsl"
                               for _, vs, fs, _ in PROGRAMS for name in (vs, fs)}))


def preflight_raster_sources(engine):
    shader_dir = Path(engine) / "src/OpenGL_shaders"
    for program, vs, fs, wbuffer in PROGRAMS:
        combined = {}
        counts = {}
        stages = []
        for shader in (vs, fs):
            _, abi = translate(shader, (shader_dir / (shader + ".glsl")).read_text(), wbuffer)
            stages.append(abi)
            for binding, descriptor in abi["bindings"].items():
                count = abi["descriptor_counts"][binding]
                if binding in combined and (combined[binding] != descriptor or counts[binding] != count):
                    raise ValueError(f"{program}: conflicting stage descriptor ABI")
                combined[binding] = descriptor
                counts[binding] = count
        validate_raster_interfaces(program, vs, *stages)


def validate_raster_interfaces(program, vertex_name, vertex, fragment):
    """Check identical packed vertex and stage contracts before pinning or emitting ABI."""
    _, attributes = VERTEX_LAYOUTS.get(vertex_name, (8, ((0, "R32G32_SFLOAT", 0),)))
    if {x[0] for x in attributes} != set(vertex["interfaces"]["in"]):
        raise ValueError(f"{program}: packed vertex ABI mismatch")
    if vertex["interfaces"]["out"] != fragment["interfaces"]["in"]:
        raise ValueError(f"{program}: vertex/fragment interface mismatch")
    outputs = sorted(fragment["interfaces"]["out"])
    if outputs != list(range(len(outputs))):
        raise ValueError(f"{program}: sparse output attachments")
    return outputs


def compile_raster(engine, output):
    entry = catalog_entry()["melonds_engine"]
    verify_checkout(engine, entry["commit"])
    output.mkdir(parents=True, exist_ok=True)
    records = []
    shader_dir = engine / "src/OpenGL_shaders"
    expected = {name + ".glsl" for _, vs, fs, _ in PROGRAMS for name in (vs, fs)}
    if {p.name for p in shader_dir.glob("*.glsl")} != expected:
        raise ValueError("Upstream raster/display shader catalog changed")
    for program, vs, fs, wbuffer in PROGRAMS:
        stages = []
        combined = {}
        counts = {}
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
                count = abi["descriptor_counts"][binding]
                if binding in counts and counts[binding] != count:
                    raise ValueError(f"{program}: conflicting descriptor array size")
                combined[binding] = descriptor
                counts[binding] = count
            stages.append({"stage": stage, "source": path.name,
                           "source_sha256": hashlib.sha256(original.encode()).hexdigest(),
                           "spirv": binary.name, "sha256": hashlib.sha256(binary.read_bytes()).hexdigest(),
                           **abi})
        # The graphics linker independently checks cross-stage locations/types.
        subprocess.run(["glslangValidator", "-V", "--target-env", "vulkan1.1", "-l",
                        "-o", str(output / f"{program}.linked.spv"),
                        str(output / f"{program}.vert"), str(output / f"{program}.frag")], check=True)
        records.append({"program": program, "stages": stages,
                        "bindings": combined, "descriptor_counts": counts})
    manifest = {"candidate": "melonds-vulkan-raster-shaders", "abi_version": 2, "publishable": False,
                "engine": entry, "programs": records}
    write_native_abi(records, output)
    (output / "raster.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(f"PASS {len(records)} DS Vulkan raster/display shader programs compiled, validated and linked")



def translate_wrapper_screen(stage, original):
    if stage not in ("vert", "frag"):
        raise ValueError("Unknown wrapper shader stage")
    name = f"melondsds.{stage}"
    source = replace_once(original, "#version 140", "#version 450", name)
    source = replace_once(source, "layout(std140) uniform uConfig",
                          "layout(std140,set=0,binding=0) uniform uConfig", name)
    bindings = {0: "uniform-buffer:uConfig"}
    interfaces = {"in": {}, "out": {}}
    locations = {"vPosition": 0, "vTexcoord": 1, "fTexcoord": 0, "oColor": 0}
    def io(m):
        indent, qualifier, direction, kind, identifier = m.groups()
        location = locations[identifier]
        if location in interfaces[direction]:
            raise ValueError("Duplicate wrapper shader location")
        interfaces[direction][location] = {"name": identifier, "type": kind,
                                           "interpolation": (qualifier or "").strip()}
        return f"{indent}layout(location={location}) {qualifier or ''}{direction} {kind} {identifier};"
    source = IO_DECL.sub(io, source)
    if stage == "vert":
        source = replace_once(source, "    fpos.y *= -1;", "", name)
    else:
        source = replace_once(source, "uniform sampler2DArray ScreenTex;",
                              "layout(set=0,binding=1) uniform sampler2DArray ScreenTex;", name)
        source = replace_once(source, "vec2(gl_FragCoord.x, uScreenSize.y - gl_FragCoord.y)",
                              "gl_FragCoord.xy", name)
        bindings[1] = "combined-image-sampler:ScreenTex:sampler2DArray"
    expected = {"in": {0, 1} if stage == "vert" else {0}, "out": {0}}
    if any(set(interfaces[direction]) != locations for direction, locations in expected.items()):
        raise ValueError(f"{name}: wrapper stage interface changed")
    if PUSH_DECL.search(source):
        raise ValueError(f"{name}: unsupported standalone uniform")
    return source, bindings, interfaces


def compile_wrapper_screen(wrapper, output):
    """Preserve the actual libretro layout and cursor shader on Vulkan."""
    entry = catalog_entry()
    verify_checkout(wrapper, entry["commit"])
    output.mkdir(parents=True, exist_ok=True)
    stages = []
    combined = {}
    counts = {}
    for stage in ("vert", "frag"):
        path = wrapper / "src/libretro/glsl" / f"melondsds.{stage}"
        original = path.read_text()
        source, bindings, interfaces = translate_wrapper_screen(stage, original)
        target = output / f"wrapper-screen.{stage}"
        binary = output / f"wrapper-screen.{stage}.spv"
        target.write_text(source)
        subprocess.run(["glslangValidator", "-V", "--target-env", "vulkan1.1",
                        "-S", stage, "-o", str(binary), str(target)], check=True)
        subprocess.run(["spirv-val", "--target-env", "vulkan1.1", str(binary)], check=True)
        combined.update(bindings)
        counts.update({binding: 1 for binding in bindings})
        stages.append({"stage": stage, "source": path.name, "spirv": binary.name,
                       "source_sha256": hashlib.sha256(original.encode()).hexdigest(),
                       "sha256": hashlib.sha256(binary.read_bytes()).hexdigest(),
                       "bindings": bindings, "descriptor_counts": {binding: 1 for binding in bindings},
                       "push_layout": (), "interfaces": interfaces})
    subprocess.run(["glslangValidator", "-V", "--target-env", "vulkan1.1", "-l",
                    "-o", str(output / "wrapper-screen.linked.spv"),
                    str(output / "wrapper-screen.vert"), str(output / "wrapper-screen.frag")], check=True)
    records = [{"program": "wrapper-screen", "stages": stages, "bindings": combined,
                "descriptor_counts": counts}]
    write_native_abi(records, output, "wrapper_generated", "wrapper_abi.h")
    (output / "wrapper.json").write_text(json.dumps({"wrapper": entry["commit"],
        "publishable": False, "programs": records}, indent=2) + "\n")
    print("PASS original libretro screen/cursor Vulkan shader compiled, validated and linked")


def main():
    from build_melonds_gles_candidate import checkout
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--engine", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.engine:
        compile_raster(args.engine.resolve(), args.output.resolve())
    else:
        entry = catalog_entry()
        with tempfile.TemporaryDirectory(prefix="ambient-melonds-vulkan-") as directory:
            engine = Path(directory) / "engine"
            checkout(engine, entry["melonds_engine"]["repo"], entry["melonds_engine"]["commit"])
            compile_raster(engine, args.output.resolve())
            wrapper = Path(directory) / "wrapper"
            checkout(wrapper, entry["repo"], entry["commit"])
            compile_wrapper_screen(wrapper, args.output.resolve())


if __name__ == "__main__":
    main()
