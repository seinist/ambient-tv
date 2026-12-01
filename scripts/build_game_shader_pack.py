#!/usr/bin/env python3
"""Create a reproducible, SIGNED compact shader pack from reviewed GLSL ES 100 sources.

Usage:
  python3 scripts/build_game_shader_pack.py --input assets/game-shaders --output /tmp/pack.zip --key signing-private.pem

Input catalog.json declares id/title/presets (id/title/category/license/sourceUrl).
Each preset's fragment is input/shaders/<id>.frag, <=16 KiB, GLSL ES 100.
No binary shaders, archives, native code, external LUTs or arbitrary file trees are accepted.
"""
import argparse
import hashlib
import json
import re
import subprocess
import tempfile
import zipfile
from pathlib import Path

ALLOWED = {"scaling", "crt", "handheld", "signal", "effects"}
ID = re.compile(r"^[a-z0-9][a-z0-9_-]{0,39}$")
MAX_SOURCE = 16 * 1024

def build(root: Path, output: Path, signing_key: Path, extended: bool = False, native: bool = False) -> None:
    assert not native or extended
    catalog = json.loads((root / "catalog.json").read_text("utf-8"))
    if extended:
        extra = json.loads((root / "upscalers/catalog.json").read_text("utf-8"))
        catalog["presets"] += extra["presets"]
    assert ID.fullmatch(catalog["id"]) and catalog["title"]
    assert 0 < len(catalog["presets"]) <= 32
    assert len({p["id"] for p in catalog["presets"]}) == len(catalog["presets"])
    entries = {}
    manifest_presets = []
    for p in catalog["presets"]:
        name = p["id"]
        assert ID.fullmatch(name) and p["category"] in ALLOWED
        assert p["license"] and p["sourceUrl"].startswith("https://")
        kind = p.get("sourceFormat", "fragment")
        assert kind in ("fragment", "retroarch-glsl")
        assert extended or kind == "fragment"
        path = root / ("upscalers" if kind == "retroarch-glsl" else "shaders") / (name + ".frag")
        data = path.read_bytes()
        assert 0 < len(data) <= MAX_SOURCE
        source = data.decode("utf-8")
        assert "void main" in source
        if kind == "fragment":
            assert "sampler2D texture" in source and "varying" in source
        else:
            assert p["category"] == "scaling" and p["scale"] in (1, 2, 3)
            assert p["scale"] > 1 or not p["resolveLinear"]
            assert "VERTEX" in source and "FRAGMENT" in source
            assert re.search(r"sampler2D\s+Texture\b", source)
            with tempfile.TemporaryDirectory() as tmp:
                stages = []
                for stage, define in (("vert", "VERTEX"), ("frag", "FRAGMENT")):
                    file = Path(tmp) / (name + "." + stage)
                    file.write_text("#version 100\n#define " + define + "\n" + source, encoding="utf-8")
                    stages.append(str(file))
                subprocess.run(["glslangValidator", "-l", *stages], check=True)
        assert not re.search(r"(?m)^\s*#\s*(include|extension|version)", source)
        entries["shaders/" + name + ".frag"] = data
        manifest_presets.append({
            "id": name, "title": p["title"], "category": p["category"],
            "sha256": hashlib.sha256(data).hexdigest(),
            "license": p["license"], "sourceUrl": p["sourceUrl"]
        })
        if kind == "retroarch-glsl":
            manifest_presets[-1].update({k: p[k] for k in ("sourceFormat", "scale", "inputLinear", "resolveLinear")})
        if native and p.get("nativePasses"):
            passes = p["nativePasses"]
            assert kind == "retroarch-glsl" and len(passes) in (1, 2)
            assert ([stage["scale"] for stage in passes] == [1] and p["scale"] == 1) or (
                p["scale"] in (2, 3) and [stage["scale"] for stage in passes] == [p["scale"], 1])
            native_manifest = []
            for index, stage in enumerate(passes):
                filename = name + "-" + str(index) + ".slang"
                data = (root / "slang" / filename).read_bytes()
                assert 0 < len(data) <= MAX_SOURCE
                source = data.decode("utf-8")
                assert source.startswith("#version 450") and not re.search(
                    r"(?m)^\s*#\s*(include|extension|reference|pragma\s+format)\b", source)
                assert not re.search(r"\b(?:OriginalHistory|PassFeedback)\d*\b", source)
                header, rest = source.split("#pragma stage vertex")
                vertex, fragment = rest.split("#pragma stage fragment")
                with tempfile.TemporaryDirectory() as tmp:
                    for suffix, code in (("vert", vertex), ("frag", fragment)):
                        path = Path(tmp) / (filename + "." + suffix)
                        path.write_text(header + code, encoding="utf-8")
                        subprocess.run(["glslangValidator", "-V", "--target-env", "vulkan1.0",
                                        "-S", suffix, "-o", str(path) + ".spv", str(path)], check=True)
                entries["slang/" + filename] = data
                native_manifest.append({"sha256": hashlib.sha256(data).hexdigest(),
                                        "scale": stage["scale"], "linear": stage["linear"]})
            manifest_presets[-1]["nativePasses"] = native_manifest
    manifest = {"version": 3 if native else 2 if extended else 1, "id": catalog["id"], "title": catalog["title"],
                "presets": manifest_presets}
    raw = json.dumps(manifest, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    assert len(raw) <= 32 * 1024
    assert len(raw) + 512 + sum(map(len, entries.values())) <= 256 * 1024
    with tempfile.TemporaryDirectory() as folder:
        tmp = Path(folder)
        (tmp / "manifest.json").write_bytes(raw)
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(signing_key),
                        "-out", str(tmp / "manifest.sig"), str(tmp / "manifest.json")], check=True)
        signature = (tmp / "manifest.sig").read_bytes()
        assert len(signature) <= 512
    output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zipf:
        for name, data in [("manifest.json", raw), ("manifest.sig", signature)] + sorted(entries.items()):
            info = zipfile.ZipInfo(name, date_time=(2020, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            zipf.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    assert output.stat().st_size <= 512 * 1024
    print(f"Pack {manifest['id']}: {len(entries)} shaders, {output.stat().st_size} archive bytes")

if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", required=True, type=Path)
    ap.add_argument("--output", required=True, type=Path)
    ap.add_argument("--key", required=True, type=Path)
    ap.add_argument("--extended", action="store_true", help="Include validated RetroArch GLES programs (V2)")
    ap.add_argument("--native", action="store_true", help="Include signed Slang dependencies (V3)")
    a = ap.parse_args()
    build(a.input, a.output, a.key, a.extended or a.native, a.native)
