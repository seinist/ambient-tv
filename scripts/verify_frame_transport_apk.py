#!/usr/bin/env python3
"""Verify the actual packaged native libraries, including stripped ELF build IDs."""
import argparse
import glob
import hashlib
import os
import pathlib
import shutil
import struct
import subprocess
import tempfile
import zipfile

ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
LIBS = ("libmpv.so", "libambientmpv.so", "libambientsvp.so", "libavcodec.so", "libavfilter.so")

def elf_identity(data):
    if data[:4] != b"\x7fELF" or data[4] not in (1, 2) or data[5] != 1:
        raise ValueError("not a supported little-endian ELF")
    cls = data[4]
    machine = struct.unpack_from("<H", data, 18)[0]
    off = struct.unpack_from("<I" if cls == 1 else "<Q", data, 28 if cls == 1 else 32)[0]
    size, count = struct.unpack_from("<HH", data, 42 if cls == 1 else 54)
    for i in range(count):
        p = off + i * size
        if struct.unpack_from("<I", data, p)[0] != 4:
            continue
        if cls == 1:
            start, _, _, length = struct.unpack_from("<IIII", data, p + 4)
        else:
            start, _, _, length = struct.unpack_from("<QQQQ", data, p + 8)
        end = start + length
        if end > len(data):
            raise ValueError("invalid ELF note segment")
        while start + 12 <= end:
            namesz, descsz, kind = struct.unpack_from("<III", data, start)
            start += 12
            desc = start + ((namesz + 3) & ~3)
            nxt = desc + ((descsz + 3) & ~3)
            if nxt > end:
                raise ValueError("invalid ELF note")
            if kind == 3 and data[start:start+namesz] == b"GNU\0" and descsz:
                return cls, machine, data[desc:desc+descsz]
            start = nxt
    return cls, machine, None

def find_strip_tool():
    """Locate llvm-strip like the Gradle release build: NDK first, then PATH."""
    roots = [os.environ.get("ANDROID_NDK_HOME"), os.environ.get("ANDROID_NDK_ROOT")]
    for sdk in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT")):
        if sdk:
            roots.extend(sorted(glob.glob(os.path.join(sdk, "ndk", "*")), reverse=True))
    for root in filter(None, roots):
        found = sorted(glob.glob(os.path.join(root, "toolchains", "llvm", "prebuilt", "*", "bin", "llvm-strip")))
        if found:
            return found[0]
    return shutil.which("llvm-strip")

def _strip(strip_tool, source, target):
    result = subprocess.run(
        [strip_tool, "--strip-unneeded", "-o", str(target), str(source)],
        capture_output=True, text=True,
    )
    return result.returncode == 0

def matches_stripped_library(packaged, original, strip_tool):
    if not strip_tool:
        return False
    with tempfile.TemporaryDirectory() as directory:
        root = pathlib.Path(directory)
        stripped = root / original.name
        if not _strip(strip_tool, original, stripped):
            return False
        if stripped.read_bytes() == packaged:
            return True
        # The release build may strip with a different llvm-strip (AGP plus the NDK pinned by
        # the app). Normalize the packaged copy with the same tool: --strip-unneeded is
        # idempotent, so identical sources converge to identical bytes.
        packaged_copy = root / ("packaged-" + original.name)
        packaged_copy.write_bytes(packaged)
        normalized = root / ("normalized-" + original.name)
        return _strip(strip_tool, packaged_copy, normalized) and normalized.read_bytes() == stripped.read_bytes()


def verify(apk, source, expected_abis=None, strip_tool=None):
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        abis = {name.split("/")[1] for name in names if name.startswith("lib/") and name.endswith(".so")}
        if not abis or not abis.issubset(ABIS):
            raise ValueError(f"unexpected APK ABIs: {abis}")
        if expected_abis is not None and abis != expected_abis:
            raise ValueError(f"APK ABIs {abis} differ from expected {expected_abis}")
        for abi in sorted(abis):
            for lib in LIBS:
                name = f"lib/{abi}/{lib}"
                if names.count(name) != 1:
                    raise ValueError(f"missing/duplicate {name}")
                packaged = z.read(name)
                original_path = source / abi / lib
                original = original_path.read_bytes()
                actual, expected = elf_identity(packaged), elf_identity(original)
                if actual[:2] != ABIS[abi] or expected[:2] != ABIS[abi]:
                    raise ValueError(f"wrong ABI: {name}")
                if actual[2] is not None and expected[2] is not None:
                    if actual[2] != expected[2]:
                        raise ValueError(f"stale build ID: {name}")
                elif packaged != original and not matches_stripped_library(packaged, original_path, strip_tool):
                    raise ValueError(
                        f"cannot prove build identity (missing build ID): {name} "
                        f"(packaged {len(packaged)} B sha256 {hashlib.sha256(packaged).hexdigest()[:16]}, "
                        f"source {original_path} {len(original)} B sha256 {hashlib.sha256(original).hexdigest()[:16]}, "
                        f"strip tool {strip_tool or 'none'})")
            print(f"Verified APK native MPV/SVP build identities: {abi}")

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk")
    parser.add_argument("source", type=pathlib.Path)
    parser.add_argument("abis", nargs="?")
    parser.add_argument("--strip-tool")
    args = parser.parse_args()
    try:
        verify(args.apk, args.source, set(args.abis.split(",")) if args.abis else None,
               args.strip_tool or find_strip_tool())
    except (OSError, ValueError, struct.error, zipfile.BadZipFile) as exc:
        raise SystemExit(f"APK native verification failed: {exc}")
