#!/usr/bin/env python3
"""Check that a Modular APK is exactly its Full APK minus the engine packages cut from it.

Both APKs come from the same commit, ABI and version, built in two separate Gradle runs, as the
release does. For every engine the Full APK contains, the package is cut with the same code the
release uses (package_system_modules.py), then:

- an engine the Modular build declares external (BuildConfig.EXTERNAL_MODULES) has no library and
  no data left in the Modular APK, and every APK library its package pins by hash is in the
  Modular APK with exactly that hash, or comes from another external engine's package with it;
- an engine that stays embedded is in the Modular APK byte for byte;
- every other library is in both APKs byte for byte, and the Modular APK has no library of its own.

The pinned hashes are what the app compares on the device before it loads a package, so a
mismatch here means the packages of a release could never load in its Modular APKs.
"""
import argparse
import hashlib
from pathlib import Path
import sys
import tempfile
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import package_system_modules as packages  # noqa: E402


def libraries(apk):
    """{abi: {name: sha256}} of the native libraries in [apk]."""
    found = {}
    with zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            parts = name.split("/")
            if len(parts) == 3 and parts[0] == "lib" and parts[2].endswith(".so"):
                found.setdefault(parts[1], {})[parts[2]] = hashlib.sha256(archive.read(name)).hexdigest()
    return found


def asset_names(apk, folder):
    with zipfile.ZipFile(apk) as archive:
        return [name for name in archive.namelist() if name.startswith(folder)]


def check(full_apk, modular_apk, external):
    """Returns (problems, summary lines)."""
    problems, summary = [], []
    unknown = set(external) - set(packages.NATIVE_ROOTS)
    if unknown:
        problems.append(f"EXTERNAL_MODULES names unknown engines: {', '.join(sorted(unknown))}")
    full, modular = libraries(full_apk), libraries(modular_apk)
    if set(modular) != set(full):
        problems.append(f"ABIs differ: Full {sorted(full)}, Modular {sorted(modular)}")
    with tempfile.TemporaryDirectory() as root:
        notice = Path(root) / "NOTICE"
        notice.write_text("check\n")
        # Engine -> {abi: package entry and the libraries it carries}.
        cut = {}
        for module, roots in packages.NATIVE_ROOTS.items():
            abis = tuple(abi for abi in packages.ABIS if roots[0] in full.get(abi, {}))
            if not abis:
                summary.append(f"{module}: not in this build")
                continue
            out = Path(root) / module
            out.mkdir()
            try:
                entries = packages.native_module(out, module, 1, [full_apk], [notice], 1, abis)
            except ValueError as error:
                problems.append(f"{module}: cannot be packaged from the Full APK: {error}")
                continue
            cut[module] = {}
            for entry in entries:
                with zipfile.ZipFile(out / entry["asset"]) as archive:
                    libs = {name[4:] for name in archive.namelist() if name.startswith("lib/")}
                cut[module][entry["abi"]] = (entry, libs)
        for module, per_abi in cut.items():
            where = "external" if module in external else "embedded"
            for abi, (entry, libs) in per_abi.items():
                kept = modular.get(abi, {})
                if module in external:
                    left = sorted(libs & set(kept))
                    if left:
                        problems.append(f"{module}/{abi}: external, but the Modular APK still has {', '.join(left)}")
                    for name, sha in sorted(entry["hostNativeSha256"].items()):
                        if kept.get(name) == sha:
                            continue
                        providers = [other for other, other_abis in cut.items()
                                     if other != module and other in external and abi in other_abis
                                     and name in other_abis[abi][1] and full[abi].get(name) == sha]
                        if name not in kept and providers:
                            continue
                        actual = kept.get(name, "missing")
                        problems.append(f"{module}/{abi}: pins {name} {sha[:12]}, Modular APK has {actual[:12]}")
                else:
                    for name in sorted(libs):
                        if kept.get(name) != full[abi][name]:
                            problems.append(f"{module}/{abi}: embedded, but {name} differs or is missing in the Modular APK")
            if module in packages.ASSET_PACKS:
                folder = packages.ASSET_PACKS[module][0]
                if module in external and asset_names(modular_apk, folder):
                    problems.append(f"{module}: external, but the Modular APK still has {folder}")
                if module not in external and len(asset_names(modular_apk, folder)) != len(asset_names(full_apk, folder)):
                    problems.append(f"{module}: embedded, but {folder} differs in the Modular APK")
            summary.append(f"{module}: {where}, {', '.join(sorted(per_abi))}")
        for module in sorted(set(external) & set(packages.NATIVE_ROOTS) - set(cut)):
            summary.append(f"{module}: external, not in this build")
        packaged = {(abi, name) for module, per_abi in cut.items() if module in external
                    for abi, (_, libs) in per_abi.items() for name in libs}
        for abi in sorted(set(full) | set(modular)):
            for name in sorted(set(full.get(abi, {})) | set(modular.get(abi, {}))):
                if (abi, name) in packaged:
                    continue
                a, b = full.get(abi, {}).get(name), modular.get(abi, {}).get(name)
                if a is None:
                    problems.append(f"{abi}/{name}: only in the Modular APK")
                elif a != b:
                    problems.append(f"{abi}/{name}: {'missing' if b is None else 'differs'} in the Modular APK")
    return problems, summary


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--full", type=Path, required=True)
    parser.add_argument("--modular", type=Path, required=True)
    parser.add_argument("--external", required=True, help="BuildConfig.EXTERNAL_MODULES of the Modular build")
    args = parser.parse_args()
    external = {name for name in args.external.split(",") if name}
    if not external:
        parser.error("the Modular build declares no external engine")
    problems, summary = check(args.full, args.modular, external)
    for line in summary:
        print(line)
    for line in problems:
        print(f"ERROR: {line}", file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
