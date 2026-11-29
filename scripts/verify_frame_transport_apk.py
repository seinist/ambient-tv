#!/usr/bin/env python3
"""Verify the actual packaged native libraries, including stripped ELF build IDs."""
import hashlib
import pathlib
import struct
import sys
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

def verify(apk, source, expected_abis=None):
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
                original = (source / abi / lib).read_bytes()
                actual, expected = elf_identity(packaged), elf_identity(original)
                if actual[:2] != ABIS[abi] or expected[:2] != ABIS[abi]:
                    raise ValueError(f"wrong ABI: {name}")
                if actual[2] is not None and expected[2] is not None:
                    if actual[2] != expected[2]:
                        raise ValueError(f"stale build ID: {name}")
                elif hashlib.sha256(packaged).digest() != hashlib.sha256(original).digest():
                    raise ValueError(f"cannot prove build identity (missing build ID): {name}")
            print(f"Verified APK native MPV/SVP build identities: {abi}")

if __name__ == "__main__":
    if len(sys.argv) not in (3, 4):
        raise SystemExit("usage: verify_frame_transport_apk.py APK SOURCE_JNILIBS [ABI,ABI...]")
    try:
        verify(sys.argv[1], pathlib.Path(sys.argv[2]), set(sys.argv[3].split(",")) if len(sys.argv) == 4 else None)
    except (OSError, ValueError, struct.error, zipfile.BadZipFile) as exc:
        raise SystemExit(f"APK native verification failed: {exc}")
