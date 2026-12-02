#!/usr/bin/env python3
"""Check the real filtered Android asset tree or a built APK, not a mock copy."""
import argparse
import hashlib
from pathlib import Path
import zipfile


def optional(name):
    return name.startswith(("upstream/", "hdr-derived/"))


def expected(source):
    files = {p.relative_to(source).as_posix(): hashlib.sha256(p.read_bytes()).digest()
             for p in source.rglob("*") if p.is_file()}
    if not any(optional(n) for n in files):
        raise ValueError("Missing optional source tree; cannot validate exclusion")
    retained = {n: h for n, h in files.items() if not optional(n)}
    if not {"sharp-bilinear.slangp", "sharp-bilinear-pq.slangp",
            "sharp-bilinear-hlg.slangp", "sharp-bilinear-scrgb.slangp"} <= retained.keys():
        raise ValueError("Missing built-in reference presets")
    # A retained preset must not refer to an excluded optional shader.
    for name in retained:
        if not name.endswith(".slangp"):
            continue
        for line in (source / name).read_text().splitlines():
            key, sep, value = line.partition("=")
            if sep and key.strip().startswith("shader") and key.strip()[6:].isdigit():
                dependency = (source / name).parent / value.strip().strip('"')
                relative = dependency.resolve().relative_to(source.resolve()).as_posix()
                if relative not in retained:
                    raise ValueError(f"Retained preset {name} has missing dependency {relative}")
    return retained, sum((source / n).stat().st_size for n in files if optional(n))


def verify(source, filtered=None, apk=None):
    keep, excluded_bytes = expected(source)
    if filtered is not None:
        actual = {p.relative_to(filtered).as_posix(): hashlib.sha256(p.read_bytes()).digest()
                  for p in filtered.rglob("*") if p.is_file()}
    else:
        prefix = "assets/games/slang/"
        with zipfile.ZipFile(apk) as archive:
            entries = [name for name in archive.namelist() if name.startswith(prefix)
                       and not name.endswith("/")]
            if len(entries) != len(set(entries)):
                raise ValueError("Duplicate APK shader assets")
            actual = {name[len(prefix):]: hashlib.sha256(archive.read(name)).digest()
                      for name in entries}
    if set(actual) != set(keep):
        raise ValueError(f"Unexpected shader assets: {sorted(set(actual)-set(keep))}; "
                         f"missing built-in assets: {sorted(set(keep)-set(actual))}")
    if actual != keep:
        raise ValueError("Built-in shader bytes changed during Android packaging")
    print(f"PASS: {len(keep)} built-in shader assets byte-identical; "
          f"{excluded_bytes} optional source bytes excluded from {apk or filtered}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--filtered", type=Path)
    target.add_argument("--apk", type=Path)
    args = parser.parse_args()
    verify(args.source, args.filtered, args.apk)


if __name__ == "__main__":
    main()
