#!/usr/bin/env python3
"""One GitHub release for the engines, like the Retro Cores: "Ambient TV Engines – <date>".

Each engine is still made and verified on its own (prepare_native_module_release.py, one candidate
per engine). The bundle only puts the verified candidates side by side under one tag,
modules-<YYYYMMDD>-<run ID>, with one signed catalog (manifest.json) listing every engine's
packages. Package names are already unique (<engine>--<abi>--baseline.zip); the per-engine
provenance.json and corresponding-source.tar.gz become <engine>--provenance.json and
<engine>--corresponding-source.tar.gz.

build   candidates -> bundle directory
verify  bundle -> every engine re-checked exactly as its own candidate (and the file set exact)
notes   release notes naming the engines and their versions
title   "Ambient TV Engines – <date>"
"""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))

BUNDLE_TAG = re.compile(r"modules-(\d{4})(\d{2})(\d{2})-([1-9][0-9]{0,17})")
MODULE_TAG = re.compile(r"modules-([a-z]+)-v([1-9][0-9]{0,17})")
LEGACY_SHADERS = "shaders--any--baseline.zip"
# Asset-only packages: built without a Full APK, so without provenance or corresponding source.
ASSET_PACKAGES = {"shaders": LEGACY_SHADERS, "shadertoy": "shadertoy--any--baseline.zip"}


def asset_package(module, rows):
    return module in ASSET_PACKAGES and [row["asset"] for row in rows] == [ASSET_PACKAGES[module]]
SIDE_FILES = ("provenance.json", "corresponding-source.tar.gz")
# SmartTube's legacy J2V8 provenance is not cleared for publication (system-modules.yml).
BLOCKED_MODULES = {"smarttube": "J2V8 source correspondence and runtime validation incomplete"}


def bundle_tag(run_id, day=None):
    day = day or datetime.datetime.now(datetime.timezone.utc).date()
    tag = f"modules-{day:%Y%m%d}-{run_id}"
    if not BUNDLE_TAG.fullmatch(tag):
        raise ValueError("Invalid bundle run ID")
    return tag


def is_bundle_tag(tag):
    match = BUNDLE_TAG.fullmatch(tag or "")
    if not match:
        return False
    try:
        datetime.date(*map(int, match.groups()[:3]))
    except ValueError:
        return False
    return True


def title(tag):
    """Like the Retro Cores' "Ambient TV Retro Cores – <date>"."""
    if not is_bundle_tag(tag):
        raise ValueError("Invalid bundle tag")
    year, month, day = BUNDLE_TAG.fullmatch(tag).groups()[:3]
    return f"Ambient TV Engines – {year}-{month}-{day}"


def link_or_copy(source, target):
    try:
        os.link(source, target)
    except OSError:
        shutil.copyfile(source, target)


def candidate_module(root):
    manifest = json.loads((root / "manifest.json").read_text())
    match = MODULE_TAG.fullmatch(manifest.get("tag", ""))
    rows = manifest.get("modules")
    if manifest.get("schema") != 1 or not match or not isinstance(rows, list) or not rows:
        raise ValueError(f"Not a module candidate: {root}")
    module = match.group(1)
    if any(row.get("module") != module for row in rows):
        raise ValueError(f"Candidate {root} mixes modules")
    return module, int(match.group(2)), manifest


def build(out, tag, candidates):
    if not is_bundle_tag(tag):
        raise ValueError("Invalid bundle tag")
    if out.exists() and any(out.iterdir()):
        raise ValueError(f"{out} is not empty")
    out.mkdir(parents=True, exist_ok=True)
    rows, modules = [], set()
    for root in candidates:
        module, version, manifest = candidate_module(root)
        if module in BLOCKED_MODULES:
            raise ValueError(f"{module} may not be published: {BLOCKED_MODULES[module]}")
        if module in modules:
            raise ValueError(f"Engine {module} twice in one bundle")
        modules.add(module)
        expected = {row["asset"] for row in manifest["modules"]} | {"manifest.json"}
        legacy = asset_package(module, manifest["modules"])
        if not legacy:
            expected |= set(SIDE_FILES)
        present = {path.name for path in root.iterdir()} - {"manifest.json.sig"}
        if present != expected:
            raise ValueError(f"Unexpected files in the {module} candidate: {sorted(present ^ expected)}")
        for row in manifest["modules"]:
            if row.get("version") != version:
                raise ValueError(f"{module} entries disagree with its tag")
            link_or_copy(root / row["asset"], out / row["asset"])
        if not legacy:
            for name in SIDE_FILES:
                link_or_copy(root / name, out / f"{module}--{name}")
        rows.extend(manifest["modules"])
    rows.sort(key=lambda row: (row["module"], row["abi"], row["profile"]))
    (out / "manifest.json").write_text(json.dumps({"schema": 1, "tag": tag, "modules": rows},
                                                  indent=2, sort_keys=True) + "\n")
    return sorted(modules)


def members(root):
    """{engine: version} of a bundle's catalog."""
    manifest = json.loads((root / "manifest.json").read_text())
    if manifest.get("schema") != 1 or not is_bundle_tag(manifest.get("tag")) or set(manifest) != {"schema", "tag", "modules"}:
        raise ValueError("Not an engine bundle catalog")
    versions = {}
    for row in manifest["modules"]:
        if versions.setdefault(row["module"], row["version"]) != row["version"]:
            raise ValueError("Mixed versions of one engine in a bundle")
    if not versions:
        raise ValueError("Empty engine bundle")
    return manifest, versions


def verify(root, sha, tag=None, verify_module=None, verify_legacy=None):
    """Re-checks every engine as the candidate it came from; returns the bundle tag."""
    manifest, versions = members(root)
    if tag is not None and manifest["tag"] != tag:
        raise ValueError("Bundle catalog names another tag")
    if set(versions) & set(BLOCKED_MODULES):
        raise ValueError(f"Engines that may not be published: {sorted(set(versions) & set(BLOCKED_MODULES))}")
    if verify_module is None:
        from prepare_native_module_release import verify as verify_module
    verify_legacy = verify_legacy or legacy_shaders
    expected = {"manifest.json"}
    for module, version in sorted(versions.items()):
        rows = [row for row in manifest["modules"] if row["module"] == module]
        legacy = asset_package(module, rows)
        with tempfile.TemporaryDirectory() as temp:
            candidate = Path(temp)
            own_tag = f"modules-{module}-v{version}"
            (candidate / "manifest.json").write_text(json.dumps({"schema": 1, "tag": own_tag, "modules": rows},
                                                                indent=2, sort_keys=True) + "\n")
            for row in rows:
                expected.add(row["asset"])
                link_or_copy(root / row["asset"], candidate / row["asset"])
            if legacy:
                verify_legacy(candidate, rows[0])
                continue
            for name in SIDE_FILES:
                expected.add(f"{module}--{name}")
                link_or_copy(root / f"{module}--{name}", candidate / name)
            provenance = json.loads((candidate / "provenance.json").read_text())
            verify_module(candidate, module, provenance["runId"], sha)
    present = {path.name for path in root.iterdir()} - {"manifest.json.sig"}
    if present != expected or any(not path.is_file() or path.is_symlink() for path in root.iterdir()):
        raise ValueError(f"Unexpected bundle files: {sorted(present ^ expected)}")
    return manifest["tag"]


def legacy_shaders(candidate, row):
    """An asset-only package (system-modules.yml): exact hash, and nothing but its own assets."""
    import zipfile
    import package_system_modules as packages
    module = row["module"]
    blob = (candidate / row["asset"]).read_bytes()
    if module not in ASSET_PACKAGES or row["abi"] != "any" or row["asset"] != ASSET_PACKAGES[module] or \
            len(blob) != row["size"] or hashlib.sha256(blob).hexdigest() != row["sha256"] or \
            row.get("hostNativeSha256") or row.get("hostBindingSha256") is not None or row.get("dependencies"):
        raise ValueError(f"Invalid {module} assets")
    with zipfile.ZipFile(candidate / row["asset"]) as archive:
        names = archive.namelist()
        if len(names) > 4096 or sum(info.file_size for info in archive.infolist()) > 512 * 1024**2:
            raise ValueError("Asset package expansion exceeds limits")
        packages.validate_package_paths(names, "any")
        prefix = f"assets/{packages.ASSET_ROOTS[module]}/"
        if module == "shadertoy" and prefix + "presets.json" not in names:
            raise ValueError("Missing Shadertoy preset index")
        if any(not name.startswith(prefix) for name in names) or archive.testzip() is not None:
            raise ValueError(f"{module} package holds files outside its assets")


def notes(root, runs=None):
    _, versions = members(root)
    lines = ["Optional engines for the Modular app, signed together; the app installs each one on demand.", ""]
    for module, version in sorted(versions.items()):
        lines.append(f"- {module} (version {version})")
    if runs:
        lines += ["", f"Reviewed optional native modules. Full APK build run: {', '.join(runs)}."]
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="action", required=True)
    tag = sub.add_parser("tag")
    tag.add_argument("--run-id", required=True)
    name = sub.add_parser("title")
    name.add_argument("--tag", required=True)
    make = sub.add_parser("build")
    make.add_argument("--out", type=Path, required=True)
    make.add_argument("--tag", required=True)
    make.add_argument("candidates", type=Path, nargs="+")
    check = sub.add_parser("verify")
    check.add_argument("--dir", type=Path, required=True)
    check.add_argument("--sha", required=True)
    check.add_argument("--tag")
    text = sub.add_parser("notes")
    text.add_argument("--dir", type=Path, required=True)
    text.add_argument("--runs", nargs="*", default=[])
    args = parser.parse_args()
    if args.action == "tag":
        print(bundle_tag(args.run_id))
    elif args.action == "title":
        print(title(args.tag))
    elif args.action == "build":
        print(" ".join(build(args.out, args.tag, args.candidates)))
    elif args.action == "verify":
        print(verify(args.dir, args.sha, args.tag))
    else:
        sys.stdout.write(notes(args.dir, args.runs))


if __name__ == "__main__":
    main()
