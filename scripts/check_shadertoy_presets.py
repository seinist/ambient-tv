#!/usr/bin/env python3
"""Validate the Shadertoy visualizer presets shipped as a standalone module.

Checks the preset list (ids, files, channels, licenses) and, when glslangValidator is
installed, compiles every shader as GLSL ES 3.00 with the same header and footer the
app's renderer uses (ShadertoyProgram.kt). A shader that does not compile here would
be skipped on every device, so it fails the build instead.
"""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
PRESETS = ROOT / "app/src/main/assets/visualizer/shadertoy"
RENDERER = ROOT / "app/src/main/java/com/ambient/tv/ui/common/shadertoy/ShadertoyProgram.kt"
CHANNEL = re.compile(r"(audio|textures/[A-Za-z0-9_.-]+[.]png)?\Z")
ID = re.compile(r"[a-z0-9][a-z0-9_-]{0,63}\Z")
LICENSES = {"CC BY-NC-SA 3.0", "CC BY-SA 3.0", "MIT", "CC0"}


def renderer_source(name):
    """The header/footer string constants of ShadertoyProgram.kt, so CI checks what devices compile."""
    text = RENDERER.read_text()
    match = re.search(rf'const val {name} = """(.*?)"""', text, re.S)
    if not match:
        raise ValueError(f"{name} not found in {RENDERER.name}")
    return match.group(1).replace("\\$", "$")


def validate_list(root=PRESETS):
    data = json.loads((root / "presets.json").read_text())
    if data.get("schema") != 1 or not isinstance(data.get("presets"), list) or not data["presets"]:
        raise ValueError("presets.json: schema 1 with a preset list expected")
    seen = set()
    for preset in data["presets"]:
        pid = preset.get("id")
        if not isinstance(pid, str) or not ID.fullmatch(pid) or pid in seen:
            raise ValueError(f"invalid or duplicate preset id: {pid!r}")
        seen.add(pid)
        if not preset.get("name") or preset.get("license") not in LICENSES:
            raise ValueError(f"{pid}: name and a known license required")
        if preset.get("load") not in (1, 2, 3, 4):
            raise ValueError(f"{pid}: load 1-4 required (scripts/shadertoy_preset_bench.py)")
        if not re.fullmatch(r"shaders/[a-z0-9_-]+[.]glsl", preset.get("shader", "")):
            raise ValueError(f"{pid}: shader path unsupported by the player")
        shader = root / preset["shader"]
        if not shader.is_file() or shader.suffix != ".glsl":
            raise ValueError(f"{pid}: shader file missing")
        channels = preset.get("channels")
        if not isinstance(channels, list) or len(channels) != 4:
            raise ValueError(f"{pid}: four channels expected")
        for channel in channels:
            if not isinstance(channel, str) or not CHANNEL.fullmatch(channel):
                raise ValueError(f"{pid}: invalid channel {channel!r}")
            if channel.startswith("textures/") and not (root / channel).is_file():
                raise ValueError(f"{pid}: texture missing: {channel}")
    referenced = {preset["shader"] for preset in data["presets"]} | {
        channel for preset in data["presets"] for channel in preset["channels"] if channel.startswith("textures/")}
    shipped = {path.relative_to(root).as_posix() for path in root.rglob("*")
               if path.is_file() and path.name not in ("presets.json", "LICENSE.md")}
    if shipped - referenced:
        raise ValueError(f"unreferenced files: {sorted(shipped - referenced)}")
    license_text = (root / "LICENSE.md").read_text()
    for preset in data["presets"]:
        if preset["name"] not in license_text:
            raise ValueError(f"{preset['id']}: missing from LICENSE.md")
    return data["presets"]


def stage_sources(code, optimized=True):
    """Match ShadertoyProgram.create, including its legacy fragment-only fallback."""
    header, footer = renderer_source("IMAGE_HEADER"), renderer_source("IMAGE_FOOTER")
    vertex = renderer_source("VERTEX")
    if optimized and "#ifdef AMBIENT_VERTEX" in code:
        vertex = (header.split("out vec4 ambientFragColor;")[0] + "#define AMBIENT_VERTEX 1\n" +
                  code + "\n" + vertex.split("\n", 1)[1])
        header += "#define AMBIENT_PREPARED 1\n"
    return vertex, header + "\n" + code + "\n" + footer


def compile_all(presets, root=PRESETS):
    validator = shutil.which("glslangValidator")
    if not validator:
        print("glslangValidator not installed: skipped GLSL compilation")
        return 0
    failed = []
    with tempfile.TemporaryDirectory() as work:
        vertex = Path(work) / "preset.vert"
        fragment = Path(work) / "preset.frag"
        for preset in presets:
            code = (root / preset["shader"]).read_text()
            for optimized in ([True, False] if "#ifdef AMBIENT_VERTEX" in code else [False]):
                vs, fs = stage_sources(code, optimized)
                vertex.write_text(vs)
                fragment.write_text(fs)
                result = subprocess.run([validator, "-l", str(vertex), str(fragment)], capture_output=True, text=True)
                if result.returncode != 0:
                    failed.append(f"{preset['id']} (optimized={optimized}): {result.stdout.strip().splitlines()[-8:]}")
    if failed:
        raise ValueError("GLSL ES 3.00 compile errors:\n" + "\n".join(failed))
    return len(presets)


def main():
    argparse.ArgumentParser(description=__doc__).parse_args()
    presets = validate_list()
    compiled = compile_all(presets)
    print(f"{len(presets)} Shadertoy presets valid, {compiled} compiled as GLSL ES 3.00")


if __name__ == "__main__":
    main()
