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
- every library a package carries passes the ELF rules the app applies before loading it
  (SystemModuleBinary, SystemModuleMaterializer): matching machine, no interpreter, no executable
  stack, no writable+executable or unaligned segments, no RPATH/RUNPATH or text relocations, and a
  SONAME equal to the file name or the contract's alias.

The pinned hashes are what the app compares on the device before it loads a package, so a
mismatch here means the packages of a release could never load in its Modular APKs.
"""
import argparse
import hashlib
from pathlib import Path
import re
import subprocess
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


# SystemModuleHost contracts: library -> SONAME it may carry instead of its own name.
SONAME_ALIASES = {"libj2v8.so": "libj2v8-android-{abi}.so"}
MACHINES = {"arm64-v8a": ("ELF64", "AArch64"), "armeabi-v7a": ("ELF32", "ARM"),
            "x86": ("ELF32", "Intel 80386"), "x86_64": ("ELF64", "Advanced Micro Devices X86-64")}


def readelf(data, *flags):
    with tempfile.NamedTemporaryFile() as f:
        f.write(data)
        f.flush()
        return subprocess.check_output(["readelf", "-W", *flags, f.name], text=True)


def elf_findings(data, name, abi):
    """(problems, notes) for one package library, with the app's load-time rules.

    The app requires LOAD alignment of at least the device's page size; 64-bit devices may use
    16 KiB pages, so a 64-bit library below 16 KiB is noted: it loads on 4 KiB-page devices only,
    exactly like an embedded copy of it.
    """
    problems, notes = [], []
    header = readelf(data, "-h")
    elf_class, machine = MACHINES[abi]
    if f"Class:                             {elf_class}" not in header or f"Machine:                           {machine}" not in header \
            or "DYN (Shared object file)" not in header:
        problems.append("not a shared object for this ABI")
    segments = readelf(data, "-l")
    if re.search(r"^\s*INTERP\s", segments, re.M):
        problems.append("ELF interpreter")
    stack = re.search(r"^\s*GNU_STACK\s.*\s(R?W?E)\s+0x[0-9a-f]+$", segments, re.M)
    if stack and "E" in stack.group(1):
        problems.append("executable stack")
    loads = re.findall(r"^\s*LOAD\s+(?:0x[0-9a-f]+\s+){5}(R?\s?W?\s?E?)\s+(0x[0-9a-f]+)$", segments, re.M)
    if not loads:
        problems.append("no LOAD segment")
    for flags, align in loads:
        alignment = int(align, 16)
        if "W" in flags and "E" in flags:
            problems.append("writable and executable segment")
        if alignment < 4096 or alignment & (alignment - 1):
            problems.append(f"LOAD alignment {align}")
        elif alignment < 16384 and elf_class == "ELF64":
            notes.append(f"LOAD alignment {align}: loads on 4 KiB-page devices only")
    dynamic = readelf(data, "-d")
    for tag in ("RPATH", "RUNPATH", "TEXTREL"):
        if re.search(rf"\({tag}\)", dynamic):
            problems.append(tag)
    flags = re.search(r"\(FLAGS\)\s+(.*)$", dynamic, re.M)
    if flags and "TEXTREL" in flags.group(1):
        problems.append("TEXTREL flag")
    sonames = re.findall(r"\(SONAME\).*?\[(.*?)\]", dynamic)
    allowed = {name, SONAME_ALIASES.get(name, name).replace("{abi}", abi)}
    if len(sonames) > 1 or (sonames and sonames[0] not in allowed):
        problems.append(f"SONAME {sonames}")
    return sorted(set(problems)), sorted(set(notes))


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
                summary.append(f"{module}: {'external' if module in external else 'embedded'}, not in this build")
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
                    for name in sorted(libs):
                        bad, notes = elf_findings(archive.read("lib/" + name), name, entry["abi"])
                        problems.extend(f"{module}/{entry['abi']}/{name}: {line}" for line in bad)
                        summary.extend(f"note: {module}/{entry['abi']}/{name}: {line}" for line in notes)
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
