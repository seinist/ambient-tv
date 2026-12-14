#!/usr/bin/env python3
"""Validate and publish a locally built VLC AAR; bind readiness to its bytes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

from check_elf_page_alignment import validate as valid_load_alignment

ABI = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
LIBS = ("libvlc.so", "libvlcjni.so")
MARKERS = {"assets/ambient-vlc-extended-v1": b"AHB DOVI FEL HDR10PLUS\n",
           "assets/ambient-vlc-svp-hdr-v1": b"SVP HDR10PLUS FEL SCENE 1\n"}
AAR = "libvlc-vulkan.aar"
RECEIPT = ".vlc-runtime.json"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            sha.update(chunk)
    return sha.hexdigest()


def identity(source, toolchain, svp, mode, abis):
    require(bool(abis) and len(abis) == len(set(abis)) and all(a in ABI for a in abis),
            "invalid requested ABIs")
    return {"version": 1, "source": source, "toolchain": toolchain, "svp": svp,
            "mode": mode, "abis": sorted(abis)}


def atomic_text(path, value):
    with tempfile.NamedTemporaryFile(mode="w", dir=path.parent, delete=False) as out:
        tmp = Path(out.name)
        try:
            out.write(value)
            out.close()
            tmp.replace(path)
        finally:
            tmp.unlink(missing_ok=True)


def resolve_readelf():
    # The canonical build exports the NDK it actually uses. On macOS, GNU
    # readelf need not be installed; use the matching NDK tool instead.
    ndk = os.environ.get("ANDROID_NDK")
    if ndk:
        tools = [p for p in Path(ndk).glob("toolchains/llvm/prebuilt/*/bin/llvm-readelf")
                 if p.is_file() and os.access(p, os.X_OK)]
        require(len(tools) == 1, "expected one NDK llvm-readelf executable")
        return str(tools[0])
    tool = shutil.which("llvm-readelf") or shutil.which("readelf")
    require(tool is not None, "readelf required for native LOAD verification")
    return tool


def validate_aar(aar, linked, info):
    readelf = resolve_readelf()
    expected = {f"jni/{abi}/{name}" for abi in info["abis"] for name in LIBS}
    with zipfile.ZipFile(aar) as z, tempfile.TemporaryDirectory() as temp:
        names = z.namelist()
        require(len(names) == len(set(names)) and z.testzip() is None, "invalid AAR ZIP")
        actual = {name for name in names if name.startswith("jni/") and name.split("/")[-1] in LIBS}
        require(actual == expected, "AAR native ABI set mismatch")
        for marker, value in MARKERS.items():
            require((marker in names and z.read(marker) == value) if info["mode"] == "1"
                    else marker not in names, "AAR capability mismatch")
        for abi in info["abis"]:
            cls, machine = ABI[abi]
            for name in LIBS:
                data = z.read(f"jni/{abi}/{name}")
                require(hashlib.sha256(data).hexdigest() == digest(linked / abi / name),
                        f"{abi}/{name}: packaged bytes differ from linked output")
                require(len(data) >= (52 if cls == 1 else 64) and data[:4] == b"\x7fELF"
                        and data[4:7] == bytes((cls, 1, 1))
                        and int.from_bytes(data[16:18], "little") == 3
                        and int.from_bytes(data[18:20], "little") == machine,
                        f"{abi}/{name}: invalid ELF identity")
                library = Path(temp) / name
                library.write_bytes(data)
                headers = subprocess.run([readelf, "--program-headers", "--wide", str(library)],
                                         check=True, capture_output=True, text=True)
                require(valid_load_alignment(headers.stdout), f"{abi}/{name}: invalid LOAD alignment")


def publish(aar, dest, linked, info):
    dest.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=dest, delete=False) as out:
        tmp = Path(out.name)
    try:
        shutil.copyfile(aar, tmp)
        validate_aar(tmp, linked, info)
        proof = dict(info, sha256=digest(tmp))
        # Never leave a prior receipt valid across replacement. The AAR is
        # atomic; a failed marker write leaves readiness invalid until retry.
        (dest / RECEIPT).unlink(missing_ok=True)
        tmp.replace(dest / AAR)
        for abi in info["abis"]:
            for prefix, value in ((".svp-vlc-", info["svp"]), (".vlc-source-", info["source"]),
                                  (".vlc-toolchain-", info["toolchain"]), (".projectm-pcm-vlc-", "")):
                atomic_text(dest / (prefix + abi), value + "\n" if value else "")
        atomic_text(dest / RECEIPT, json.dumps(proof, sort_keys=True) + "\n")
    finally:
        tmp.unlink(missing_ok=True)


def check(dest, info):
    proof = json.loads((dest / RECEIPT).read_text())
    require(proof == dict(info, sha256=digest(dest / AAR)), "VLC AAR receipt mismatch")
    for abi in info["abis"]:
        for prefix, value in ((".svp-vlc-", info["svp"]), (".vlc-source-", info["source"]),
                              (".vlc-toolchain-", info["toolchain"])):
            require((dest / (prefix + abi)).read_text().strip() == value, "VLC ABI marker mismatch")
        require((dest / (".projectm-pcm-vlc-" + abi)).is_file(), "VLC PCM marker missing")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("check", "publish"))
    parser.add_argument("dest", type=Path)
    parser.add_argument("source")
    parser.add_argument("toolchain")
    parser.add_argument("svp")
    parser.add_argument("mode", choices=("0", "1"))
    parser.add_argument("abis", nargs="+")
    parser.add_argument("--aar", type=Path)
    parser.add_argument("--linked", type=Path)
    args = parser.parse_args()
    try:
        info = identity(args.source, args.toolchain, args.svp, args.mode, args.abis)
        if args.action == "publish":
            require(args.aar is not None and args.linked is not None, "missing linked AAR inputs")
            publish(args.aar, args.dest, args.linked, info)
        else:
            check(args.dest, info)
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        parser.exit(1, f"VLC runtime: {error}\n")


if __name__ == "__main__":
    main()
