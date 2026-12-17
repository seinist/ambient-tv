#!/usr/bin/env python3
"""Static cost features of MilkDrop presets, to explain the measured audit (projectm_preset_audit.py).

Per preset: CPU work per frame (per-frame code, per-vertex code on the 48x32 mesh, per-point wave
code, per-instance shape code) and GPU work (warp/composite shader size, texture samples, blur
levels, 3D noise, loops). The output is a TSV, one row per preset.

usage: projectm_preset_features.py <preset-root> <out.tsv>
"""
import re
import sys
from pathlib import Path

MESH_VERTICES = 49 * 33
CODE = re.compile(r"^(per_frame_init_|per_frame_|per_pixel_|wave_(\d+)_per_point|wave_(\d+)_per_frame|"
                  r"shape_(\d+)_per_frame|warp_|comp_)", re.I)


def parse(text):
    values, code = {}, {"frame": 0, "pixel": 0, "warp": [], "comp": [], "point": {}, "shape": {}}
    for raw in text.splitlines():
        if "=" not in raw:
            continue
        key, value = raw.split("=", 1)
        key = key.strip().lower()
        if key.startswith("per_frame_init_") or key.startswith("per_frame_"):
            code["frame"] += bool(value.strip())
        elif key.startswith("per_pixel_"):
            code["pixel"] += bool(value.strip())
        elif key.startswith("warp_"):
            code["warp"].append(value.lstrip("`"))
        elif key.startswith("comp_"):
            code["comp"].append(value.lstrip("`"))
        elif (m := re.match(r"wave_(\d+)_per_point\d+", key)):
            code["point"][m.group(1)] = code["point"].get(m.group(1), 0) + bool(value.strip())
        elif (m := re.match(r"shape_(\d+)_per_frame\d+", key)):
            code["shape"][m.group(1)] = code["shape"].get(m.group(1), 0) + bool(value.strip())
        else:
            values[key] = value.strip()
    return values, code


def number(values, key, default=0.0):
    try:
        return float(values.get(key, default))
    except ValueError:
        return default


def features(text):
    values, code = parse(text)
    waves = shapes = point_work = shape_work = 0
    for index in range(4):
        if number(values, f"wavecode_{index}_enabled") >= 1:
            waves += 1
            samples = min(512, max(1, number(values, f"wavecode_{index}_samples", 512)))
            point_work += samples * code["point"].get(str(index), 0)
        if number(values, f"shapecode_{index}_enabled") >= 1:
            shapes += 1
            instances = min(1024, max(1, number(values, f"shapecode_{index}_num_inst", 1)))
            shape_work += instances * max(1, code["shape"].get(str(index), 0))
    shader = "\n".join(code["warp"] + code["comp"])
    lowered = shader.lower()
    blur = max([level for level in (1, 2, 3) if f"getblur{level}" in lowered or f"sampler_blur{level}" in lowered] or [0])
    return {
        "frame_lines": code["frame"],
        "pixel_work": code["pixel"] * MESH_VERTICES,
        "point_work": int(point_work),
        "shape_work": int(shape_work),
        "waves": waves,
        "shapes": shapes,
        "shader_chars": len(shader),
        "samples": len(re.findall(r"\btex[23]d\b|\bgetblur[123]\b|\btex2dlod\b", lowered)),
        "loops": len(re.findall(r"\b(for|while)\s*\(", lowered)),
        "blur": blur,
        "noisevol": int("noisevol" in lowered),
        "motion_vectors": int(number(values, "bmotionvectorson") >= 1),
        "shader_version": int(number(values, "psversion", number(values, "psversion_warp", 0))),
    }


def main():
    root, out = Path(sys.argv[1]), Path(sys.argv[2])
    columns = None
    with out.open("w") as target:
        for path in sorted(p for p in root.rglob("*.milk") if ".git" not in p.parts):
            row = features(path.read_text(errors="replace"))
            if columns is None:
                columns = list(row)
                target.write("path\t" + "\t".join(columns) + "\n")
            target.write(str(path.relative_to(root)) + "\t" + "\t".join(str(row[c]) for c in columns) + "\n")


if __name__ == "__main__":
    main()
