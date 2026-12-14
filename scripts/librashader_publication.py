#!/usr/bin/env python3
"""Validate and publish the canonical librashader Android binary and receipt."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import tempfile


ABI_HEADERS = {
    "arm64-v8a": (2, 183, 64, 52),
    "armeabi-v7a": (1, 40, 52, 40),
    "x86": (1, 3, 52, 40),
    "x86_64": (2, 62, 64, 52),
}


def verify_header(path: Path, abi: str) -> None:
    elf_class, machine, size, size_offset = ABI_HEADERS[abi]
    with path.open("rb") as stream:
        header = stream.read(size)
    if (len(header) != size or header[:7] != b"\x7fELF" + bytes((elf_class, 1, 1))
            or struct.unpack_from("<HHI", header, 16) != (3, machine, 1)
            or struct.unpack_from("<H", header, size_offset)[0] != size):
        raise ValueError(f"Invalid ELF header for {abi}: {path}")


def receipt(path: Path, expected: str) -> str:
    with path.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return f"{expected} sha256={digest}\n"


def cached(abi: str, dest: Path, stamp: Path, expected: str) -> bool:
    try:
        verify_header(dest, abi)
        return stamp.read_bytes() == receipt(dest, expected).encode("utf-8")
    except (OSError, ValueError):
        return False


def publish(abi: str, source: Path, dest: Path, stamp: Path, expected: str,
            strip: str, readelf: str) -> None:
    # The caller serializes the shared build/cache. Keep both staged files on
    # the output filesystem, and never modify the live binary during validation.
    dest.parent.mkdir(parents=True, exist_ok=True)
    if stamp.parent != dest.parent:
        raise ValueError("Receipt must share the output directory")
    with tempfile.TemporaryDirectory(prefix=".librashader-stage-", dir=dest.parent) as tmp:
        # Do not expose a second .so to a concurrent APK packaging scan.
        staged = Path(tmp) / "payload.tmp"
        staged_stamp = Path(tmp) / "receipt.tmp"
        shutil.copyfile(source, staged)
        subprocess.run([strip, "--strip-unneeded", str(staged)], check=True)
        verify_header(staged, abi)
        subprocess.run([sys.executable, "-E", str(Path(__file__).with_name("check_elf_page_alignment.py")),
                        readelf, str(staged)], check=True)
        staged_stamp.write_text(receipt(staged, expected))
        # Publish the validated payload first, then its digest-bound receipt.
        # Interruption between renames leaves a cache miss, never a false hit.
        os.replace(staged, dest)
        os.replace(staged_stamp, stamp)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("cached", "publish"):
        command = sub.add_parser(name)
        command.add_argument("abi", choices=ABI_HEADERS)
        command.add_argument("dest", type=Path)
        command.add_argument("stamp", type=Path)
        command.add_argument("expected")
        if name == "publish":
            command.add_argument("source", type=Path)
            command.add_argument("strip")
            command.add_argument("readelf")
    args = parser.parse_args()
    if args.command == "cached":
        return 0 if cached(args.abi, args.dest, args.stamp, args.expected) else 1
    publish(args.abi, args.source, args.dest, args.stamp, args.expected, args.strip, args.readelf)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
