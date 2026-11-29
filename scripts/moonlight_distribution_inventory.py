#!/usr/bin/env python3
"""Inventory actual combined APK native payload and packaged notice candidates.
This is evidence for manual license review, not a license classification or clearance.
"""
import hashlib
import json
from pathlib import Path
import sys
import zipfile


def inventory(dist):
    result = {}
    for apk in sorted(dist.glob("*.apk")):
        with zipfile.ZipFile(apk) as archive:
            names = archive.namelist()
            if len(names) != len(set(names)):
                raise ValueError(f"duplicate archive entry: {apk.name}")
            native = {}
            notices = {}
            for entry in archive.infolist():
                name = entry.filename
                if entry.is_dir():
                    continue
                target = None
                if name.startswith("lib/") and name.endswith(".so"):
                    target = native
                elif "moonlight-licenses/" in name or any(
                    term in Path(name).name.lower() for term in ("license", "notice", "copying", "copyright")
                ):
                    target = notices
                if target is not None:
                    with archive.open(entry) as stream:
                        target[name] = {"size": entry.file_size, "sha256": hashlib.file_digest(stream, "sha256").hexdigest()}
            if not native or not notices:
                raise ValueError(f"missing native or notice inventory: {apk.name}")
            result[apk.name] = {"native_libraries": native, "notice_candidates": notices}
    if len(result) != 4:
        raise ValueError("expected four distribution APKs")
    return {"scope": "inventory only; manual license/source and compatibility review required", "apks": result}


if __name__ == "__main__":
    print(json.dumps(inventory(Path(sys.argv[1])), indent=2, sort_keys=True))
