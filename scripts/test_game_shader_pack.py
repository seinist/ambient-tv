#!/usr/bin/env python3
"""Build both public formats with an ephemeral key; never use release secrets."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import shutil
import tempfile
import zipfile

from build_game_shader_pack import build
from build_advanced_game_shader_pack import build as build_advanced

ROOT = Path(__file__).resolve().parents[1] / "shader_packs"

def inspect(path, public, tmp, version):
    with zipfile.ZipFile(path) as archive:
        raw = archive.read("manifest.json")
        signature = archive.read("manifest.sig")
        manifest = json.loads(raw)
        assert manifest["version"] == version
        assert manifest["id"] == "ambient-extras"
        (tmp / "manifest.json").write_bytes(raw)
        (tmp / "manifest.sig").write_bytes(signature)
        subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(public),
                        "-signature", str(tmp / "manifest.sig"), str(tmp / "manifest.json")], check=True)
        expected = {"manifest.json", "manifest.sig"}
        for preset in manifest["presets"]:
            name = "shaders/" + preset["id"] + ".frag"
            expected.add(name)
            assert hashlib.sha256(archive.read(name)).hexdigest() == preset["sha256"]
            for i, stage in enumerate(preset.get("nativePasses", [])):
                name = "slang/" + preset["id"] + "-" + str(i) + ".slang"
                expected.add(name)
                assert hashlib.sha256(archive.read(name)).hexdigest() == stage["sha256"]
            for i, stage in enumerate(preset.get("glesPasses", [])):
                name = f"gles/{preset['id']}-{i}.glsl"
                expected.add(name)
                assert hashlib.sha256(archive.read(name)).hexdigest() == stage["sha256"]
            for transfer, graph in preset.get("nativeGraphs", {}).items():
                for i, stage in enumerate(graph["passes"]):
                    name = f"graph/{preset['id']}-{transfer}-{i}.slang"
                    expected.add(name)
                    assert hashlib.sha256(archive.read(name)).hexdigest() == stage["sha256"]
                for i, texture in enumerate(graph["textures"]):
                    name = f"graph/{preset['id']}-{transfer}-lut{i}.png"
                    expected.add(name)
                    assert hashlib.sha256(archive.read(name)).hexdigest() == texture["sha256"]
        assert set(archive.namelist()) == expected
        assert len(archive.namelist()) == len(expected)
        return {p["id"]: p for p in manifest["presets"]}

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--upstream', type=Path)
    parser.add_argument('--output-dir', type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as folder:
        tmp = Path(folder)
        private = tmp / "key.pem"
        public = tmp / "public.pem"
        subprocess.run(["openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout",
                        "-out", str(private)], check=True)
        subprocess.run(["openssl", "ec", "-in", str(private), "-pubout", "-out", str(public)], check=True)
        for version in (1, 2, 3):
            build(ROOT, tmp / f"v{version}.zip", private, extended=version >= 2, native=version == 3)
        v1 = inspect(tmp / "v1.zip", public, tmp, 1)
        v2 = inspect(tmp / "v2.zip", public, tmp, 2)
        assert all(v2[key] == value for key, value in v1.items()), "Legacy presets changed"
        expected = {p["id"] for p in json.loads((ROOT / "upscalers/catalog.json").read_text())["presets"]}
        assert set(v2) - set(v1) == expected
        assert all(v2[p]["sourceFormat"] == "retroarch-glsl" for p in expected)
        v3 = inspect(tmp / "v3.zip", public, tmp, 3)
        assert set(v2) == set(v3)
        assert all({k: v for k, v in v3[key].items() if k != "nativePasses"} == value for key, value in v2.items())
        expected_native = {p["id"] for p in json.loads((ROOT / "upscalers/catalog.json").read_text())["presets"] if p.get("nativePasses")}
        assert {k for k, v in v3.items() if v.get("nativePasses")} == expected_native
        print(f"Verified all three formats; {len(expected)} optional GLES and {len(expected_native)} native Slang upscalers.")
        if args.upstream:
            build_advanced(tmp / "v3.zip", args.upstream, tmp / "v4.zip", private)
            v4 = inspect(tmp / "v4.zip", public, tmp, 4)
            assert all({k:v for k,v in v4[key].items() if k != "nativeGraphs"} == value for key, value in v3.items())
            for ident in ("artcnn-c4f16", "cunny-nvl-veryfast", "nnedi3-nns16-luma"):
                assert set(v4[ident]["nativeGraphs"]) == {"sdr","pq","hlg","scrgb"}
                assert all(g["passes"] for g in v4[ident]["nativeGraphs"].values())
                assert all(v4[ident]["nativeGraphs"][x]["method"] == "hdr-guided" for x in ("pq","hlg","scrgb"))
            for ident in ("native-scalefx", "native-sabr", "native-xbrz-freescale"):
                assert set(v4[ident]["nativeGraphs"]) == {"sdr", "pq", "hlg", "scrgb"}
            for ident in ("mmpx","ddt","jinc2","sharp-shimmerless","cleanedge","omniscale-legacy","scale2x","scale3x","bandlimit-pixel","fsr-easu","fsr1","nis","vectorscale","vectorscale-single-aa"):
                assert all(v4[ident]["nativeGraphs"][x]["method"] == "direct" for x in ("pq","hlg","scrgb"))
            # Jinc2 keeps the original distance, reconstruction, parameters
            # and anti-ringing; only the four-lane weight calculation changes.
            from build_advanced_game_shader_pack import optimize_jinc2, optimize_scale3x, expand
            from game_shader_hdr_graphs import add_direct
            root = args.upstream
            jinc_original = expand(root, root / "interpolation/shaders/jinc2.slang")
            jinc = optimize_jinc2(jinc_original)
            assert hashlib.sha256(jinc.encode()).hexdigest() == "3434913e1a55f169c5b9d8d4d9346fefe15408886c16a0e5e6e1ddd9c58a2373"
            assert jinc.split("#pragma stage vertex", 1)[1] == jinc_original.split("#pragma stage vertex", 1)[1]
            assert jinc.count("texture(Source,") == 16
            for changed in (jinc, jinc_original + "\n", jinc_original.replace("vec4 resampler", "vec4 resampler2"),
                            jinc_original.replace("0.44", "0.45")):
                try:
                    optimize_jinc2(changed)
                except ValueError:
                    pass
                else:
                    raise AssertionError("Unexpected Jinc2 pin accepted")
            with zipfile.ZipFile(tmp / "v4.zip") as archive:
                sdr = archive.read("graph/jinc2-sdr-0.slang").decode("utf-8")
                assert sdr == jinc + "\n\n"
                for transfer in ("sdr", "pq", "hlg", "scrgb"):
                    stages = v4["jinc2"]["nativeGraphs"][transfer]["passes"]
                    assert len(stages) == 1
                    stage = stages[0]
                    assert (stage["typeX"], stage["typeY"], stage["scaleX"],
                            stage["scaleY"], stage["linear"], stage["wrap"]) == (
                                "viewport", "viewport", 1.0, 1.0, False, "clamp_to_edge")
                    if transfer != "sdr":
                        assert archive.read(f"graph/jinc2-{transfer}-0.slang") == add_direct(sdr, transfer, "jinc2").encode()
            # The optimized native Scale3x first pass is generated only from
            # the exact pin. All transfer variants retain its seven selected
            # taps, and the original bicubic viewport pass remains unchanged.
            original = expand(root, root / "edge-smoothing/scalenx/shaders/scale3x.slang")
            optimized = optimize_scale3x(original)
            assert hashlib.sha256(optimized.encode()).hexdigest() == "c3dda818cc8098e51bb852399d1ad8223e4a149b599bee0d47e6b3163dc19c3e"
            assert optimized.count("tex2D(decal,") == 7
            assert optimized.partition("#pragma stage fragment")[0] == original.partition("#pragma stage fragment")[0]
            for changed in (optimized, original + "\n", original.replace("t1.xw", "t1.zw")):
                try:
                    optimize_scale3x(changed)
                except ValueError:
                    pass
                else:
                    raise AssertionError("Unexpected Scale3x pin accepted")
            second = expand(root, root / "interpolation/shaders/bicubic.slang")
            with zipfile.ZipFile(tmp / "v4.zip") as archive:
                sdr = archive.read("graph/scale3x-sdr-0.slang").decode("utf-8")
                assert sdr.startswith(optimized)
                assert archive.read("graph/scale3x-sdr-1.slang") == second.encode()
                for transfer in ("sdr", "pq", "hlg", "scrgb"):
                    stages = v4["scale3x"]["nativeGraphs"][transfer]["passes"]
                    assert len(stages) == 2
                    assert (stages[0]["typeX"], stages[0]["typeY"], stages[0]["scaleX"],
                            stages[0]["scaleY"], stages[0]["linear"], stages[0]["wrap"]) == (
                                "source", "source", 3.0, 3.0, False, "clamp_to_edge")
                    if transfer != "sdr":
                        assert archive.read(f"graph/scale3x-{transfer}-0.slang") == add_direct(sdr, transfer, "scale3x").encode()
                        assert archive.read(f"graph/scale3x-{transfer}-1.slang") == add_direct(second, transfer, "bicubic").encode()
            with zipfile.ZipFile(tmp / "v4.zip") as archive:
                for transfer in ("pq","hlg","scrgb"):
                    for ident,count in (("vectorscale",14),("vectorscale-single-aa",13)):
                        native=v4[ident]["nativeGraphs"][transfer]
                        sdr=v4[ident]["nativeGraphs"]["sdr"]
                        assert len(native["passes"])==count
                        for i in (0,1,3,4,5,6,7,8,9,10):
                            assert native["passes"][i]["sha256"] == sdr["passes"][i]["sha256"]
                        assert b"bool exactEqual" in archive.read(f"graph/{ident}-{transfer}-2.slang")
                        assert b"#pragma format R16G16B16A16_SFLOAT" in archive.read(f"graph/{ident}-{transfer}-11.slang")
                        if count==14:
                            code=archive.read(f"graph/{ident}-{transfer}-13.slang")
                            assert b"vec3 fb_p" in code and b"unpackUnorm4x8(" not in code
                    fsr=v4["fsr1"]["nativeGraphs"][transfer]
                    nis=v4["nis"]["nativeGraphs"][transfer]
                    assert len(fsr["passes"]) == 2 and len(nis["passes"]) == 3
                    assert fsr["parameters"]["FSR_FILMGRAIN"] == 0.0
                    assert nis["passes"][1]["sha256"] == v4["nis"]["nativeGraphs"]["sdr"]["passes"][1]["sha256"]
                    assert b"ambientFsrTap" in archive.read(f"graph/fsr1-{transfer}-0.slang")
                    assert b"lobe*(b.r+d.r+h.r+f.r)" in archive.read(f"graph/fsr1-{transfer}-1.slang")
                    assert b"kDetectThres      = 32.0 / 1024.0;" in archive.read(f"graph/nis-{transfer}-2.slang")
            from import_game_upscalers import presets as original_chains
            names = {"scalefx": "SCALEFX", "sabr": "SABR", "xbr-lv2": "XBR_LV2",
                     "xbrz-freescale": "XBRZ_FREESCALE", "xsal-2x": "XSAL_2X",
                     "super-2xsai": "SUPER_2XSAI", "super-eagle": "SUPER_EAGLE", "scalehq-2x": "SCALEHQ2X"}
            for ident, original in names.items():
                p = v4["native-" + ident]
                assert not p["nativeOnly"]
                assert [(x["scale"], x["linear"], x["floatFramebuffer"]) for x in p["glesPasses"]] == [
                    (scale, linear, floating) for _, scale, linear, floating in original_chains()[original]]
            # xSaL keeps its exact original kernel/geometry; only the two
            # quarter-texel reciprocals are specialized in the GLES closure.
            from import_game_upscalers import adapted_sources, adapt_glsl, originals
            baseline = adapt_glsl(originals()["XSAL_2X"])
            optimized = adapted_sources()["XSAL_2X"]
            expected = baseline.replace("pow(texsize.x, -1.0) * 0.25",
                                        "(1.0 / texsize.x) * 0.25").replace(
                                            "pow(texsize.y, -1.0) * 0.25",
                                            "(1.0 / texsize.y) * 0.25")
            assert expected != baseline and optimized == expected
            with zipfile.ZipFile(tmp / "v4.zip") as archive:
                # The stock normalization pass precedes the original 2x kernel.
                assert archive.read("gles/native-xsal-2x-1.glsl") == optimized.encode("utf-8")
            for graph in v4["native-scalefx"]["nativeGraphs"].values():
                assert graph["passes"][-2]["scaleX"] == graph["passes"][-2]["scaleY"] == 3.0
                assert graph["passes"][-1]["typeX"] == graph["passes"][-1]["typeY"] == "viewport"
            print(f"V4 verified: {len(v4)-len(v3)} additional native presets")
        if args.output_dir:
            args.output_dir.mkdir(parents=True, exist_ok=True)
            for path in [public, *tmp.glob("v*.zip")]:
                shutil.copyfile(path, args.output_dir / path.name)

if __name__ == "__main__":
    main()
