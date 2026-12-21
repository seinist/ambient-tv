#!/usr/bin/env python3
"""A shared chronological module-build namespace, independent of GitHub run IDs.

Keep the existing signed integer and tag schema readable by older hosts. The
reserved 16-digit range is greater than legacy workflow IDs and Unix seconds,
and remains exactly representable even by IEEE-754 JSON readers.
A build stamp is created once *before* building the APKs and carried inside
those APKs; delayed packaging/publication must not advance it.
"""
import sys
import time
import zipfile
from pathlib import Path

BASE = 8_000_000_000_000_000
MIN_MS = 946_684_800_000  # 2000-01-01
MAX_MS = 253_402_300_799_999  # 9999-12-31
ASSET = "assets/system-module-build-version.txt"


def stamped(version):
    return type(version) is int and BASE + MIN_MS <= version <= BASE + MAX_MS


def new_stamp():
    version = BASE + time.time_ns() // 1_000_000
    if not stamped(version):
        raise ValueError("Invalid system module build clock")
    return version


def apk_stamp(apks):
    """All split APKs must carry an identical build stamp; never use packaging time."""
    versions = set()
    for path in apks:
        with zipfile.ZipFile(path) as apk:
            entries = [info for info in apk.infolist() if info.filename == ASSET]
            if len(entries) != 1 or entries[0].file_size not in (16, 17):
                raise ValueError(f"Missing or invalid module build provenance in {path}")
            value = apk.read(entries[0]).decode("ascii")
            if not value.rstrip("\n").isdigit() or len(value.rstrip("\n")) != 16:
                raise ValueError(f"Invalid system module version in {path}")
            version = int(value)
            if not stamped(version):
                raise ValueError(f"Unknown system module build version in {path}")
            versions.add(version)
    if len(versions) != 1:
        raise ValueError("Full APKs do not share one module build identity")
    return versions.pop()


if __name__ == "__main__":
    if len(sys.argv) == 1:
        print(new_stamp())
    elif len(sys.argv) > 2 and sys.argv[1] == "apk":
        print(apk_stamp(map(Path, sys.argv[2:])))
    else:
        raise SystemExit("Usage: system_module_version.py [apk FULL_APK ...]")
