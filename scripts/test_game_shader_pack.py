#!/usr/bin/env python3
"""Build both public formats with an ephemeral key; never use release secrets."""
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import zipfile

from build_game_shader_pack import build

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
        assert set(archive.namelist()) == expected
        assert len(archive.namelist()) == len(expected)
        return {p["id"]: p for p in manifest["presets"]}

def main():
    with tempfile.TemporaryDirectory() as folder:
        tmp = Path(folder)
        private = tmp / "key.pem"
        public = tmp / "public.pem"
        subprocess.run(["openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout",
                        "-out", str(private)], check=True)
        subprocess.run(["openssl", "ec", "-in", str(private), "-pubout", "-out", str(public)], check=True)
        for version in (1, 2):
            build(ROOT, tmp / f"v{version}.zip", private, extended=version == 2)
        v1 = inspect(tmp / "v1.zip", public, tmp, 1)
        v2 = inspect(tmp / "v2.zip", public, tmp, 2)
        assert all(v2[key] == value for key, value in v1.items()), "Legacy presets changed"
        expected = {p["id"] for p in json.loads((ROOT / "upscalers/catalog.json").read_text())["presets"]}
        assert set(v2) - set(v1) == expected
        assert all(v2[p]["sourceFormat"] == "retroarch-glsl" for p in expected)
        print(f"Verified legacy and extended packs; {len(expected)} optional upscalers.")

if __name__ == "__main__":
    main()
