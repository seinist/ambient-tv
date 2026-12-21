#!/usr/bin/env python3
"""Package every engine of a local Full build as signed per-module bundles.

Input: the Full APKs of one `./build.sh` invocation (one APK per ABI) plus the
adapter DEX exports of the same build. The packages are made exactly like the
GitHub module releases (scripts/package_system_modules.py), but the catalog is
signed with the APK signing key instead of the core channel key. The app trusts
such a "modules-local-*" catalog only when it verifies against its own signing
certificate, so a bundle installs exactly on the APKs built with the same key.

Output: one bundle per module and ABI, ambient-tv-modules-<module>-<abi>-<label>.zip
(like the per-module GitHub releases), holding that module's own signed catalog
(manifest.json, manifest.json.sig, tag modules-local-<module>-v<version>) and its
packages for that ABI. The app installs a bundle from a file (Settings, About,
System libraries).
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import package_system_modules as packages  # noqa: E402
import system_module_version as module_version  # noqa: E402
from lang_packs import Signer, verify as verify_signature  # noqa: E402
from module_corresponding_source import NOTICE, ROOTS as SOURCE_ROOTS, source_files  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
LOCAL_TAG_PREFIX = "modules-local-"
BUNDLE_PREFIX = "ambient-tv-modules-"
# Bounds the app enforces for a bundle (SystemModuleLocalBundle).
MAX_BUNDLE_BYTES = 2 * 1024**3
MAX_SIGNATURE_BYTES = 1024
MAX_NOTICE_FILE = 4 * 1024**2
MAX_NOTICES_BYTES = 32 * 1024**2
# Module order: dependencies first, then alphabetical (the catalog order is irrelevant to the app).
MODULE_ORDER = ("shaders", "shadertoy", "svp", "mpv", "vlc", "projectm", "libretrodroid", "moonlight", "spotify", "monogram", "smarttube")


def is_debug_certificate(certificate: Path) -> bool:
    """The SDK debug keystore (CN=Android Debug, O=Android, C=US): its key is effectively public."""
    subject = subprocess.run(["openssl", "x509", "-in", str(certificate), "-noout", "-subject", "-nameopt", "RFC2253"],
                             check=True, capture_output=True, text=True).stdout.strip().removeprefix("subject=").strip()
    fields = dict(part.split("=", 1) for part in subject.split(",") if "=" in part)
    return fields == {"CN": "Android Debug", "O": "Android", "C": "US"}


def apk_libraries(apk: Path) -> dict[str, set[str]]:
    """Native library names per ABI in one APK."""
    result: dict[str, set[str]] = {}
    with zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            parts = name.split("/")
            if len(parts) == 3 and parts[0] == "lib" and parts[2].endswith(".so") and parts[1] in packages.ABIS:
                result.setdefault(parts[1], set()).add(parts[2])
    return result


def available_modules(apks: list[Path], abis: list[str], dex_dirs: dict[str, Path | None], vlc_aar: Path | None) -> list[str]:
    """Modules whose engine this build produced, for every selected ABI (never partially)."""
    libraries: dict[str, set[str]] = {}
    for apk in apks:
        for abi, names in apk_libraries(apk).items():
            if abi in libraries:
                raise ValueError(f"two APKs contain {abi}; pass exactly one Full APK per ABI")
            libraries[abi] = names
    if sorted(libraries) != sorted(abis):
        raise ValueError(f"Full APKs cover {sorted(libraries)}, expected {sorted(abis)}")
    primary = {module: roots[0] for module, roots in packages.NATIVE_ROOTS.items()}
    primary.update({"monogram": "libmonogram_mtproto.so", "smarttube": "libj2v8.so"})
    selected = []
    for module in MODULE_ORDER:
        if module in packages.ASSET_ONLY_MODULES:
            continue
        present = [abi for abi in abis if primary[module] in libraries[abi]]
        if not present:
            continue
        if len(present) != len(abis):
            raise ValueError(f"{module}: engine only built for {present}")
        if module in ("monogram", "smarttube"):
            directory = dex_dirs.get(module)
            if directory is None or not (directory / "classes.dex").is_file():
                print(f"Skipping {module}: no adapter DEX export of this build", file=sys.stderr)
                continue
        if module == "libretrodroid" and dex_dirs.get(module) is not None and \
                not (dex_dirs[module] / "classes.dex").is_file():
            raise ValueError("libretrodroid: the adapter DEX directory has no classes.dex")
        if module == "vlc" and (vlc_aar is None or not vlc_aar.is_file()):
            print("Skipping vlc: the patched LibVLC AAR is missing", file=sys.stderr)
            continue
        selected.append(module)
    # Asset-only modules (the Shadertoy presets) come from the checkout, the same for every ABI;
    # they travel with every build that produced an engine.
    if selected:
        selected += [module for module in MODULE_ORDER if module in packages.ASSET_ONLY_MODULES]
    return selected


def collect_notices(module: str, target: Path) -> Path:
    """License texts of a module's sources, as the GitHub candidate collects them (no source archive)."""
    files: dict[str, bytes] = {"Ambient-TV-LICENSE": (ROOT / "LICENSE").read_bytes()}
    roots = [ROOT / path for path in SOURCE_ROOTS.get(module, ())]
    roots.append(ROOT / "third_party_licenses/system_modules" / module)
    if module == "svp":
        roots.append(ROOT / "app/src/main/assets/licenses/open-svpflow")
    if module == "moonlight":
        roots.append(ROOT / "third_party/moonlight-android/app/protocol-only-assets/moonlight-licenses")
    total = 0
    for index, root in enumerate(roots):
        if not root.is_dir() or root.is_symlink():
            continue
        supplemental = index >= len(SOURCE_ROOTS.get(module, ()))
        for path, relative in source_files(root):
            if not supplemental and not NOTICE.match(path.name):
                continue
            size = path.stat().st_size
            if not 0 < size <= MAX_NOTICE_FILE:
                continue
            total += size
            if total > MAX_NOTICES_BYTES:
                raise ValueError(f"{module}: license notices exceed {MAX_NOTICES_BYTES} bytes")
            files[f"source-{index}/{relative.as_posix()}"] = path.read_bytes()
    notice = target / "notices.zip"
    with zipfile.ZipFile(notice, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, data in sorted(files.items()):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)
    return notice


def write_bundle(path: Path, manifest: bytes, signature: bytes, assets: list[Path]) -> None:
    """Packages stay as stored entries: they are already compressed and hash-verified by the app."""
    temporary = path.with_name("." + path.name + ".tmp")
    with zipfile.ZipFile(temporary, "w", compression=zipfile.ZIP_STORED, allowZip64=True) as archive:
        for name, data in (("manifest.json", manifest), ("manifest.json.sig", signature)):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            archive.writestr(info, data)
        for asset in assets:
            info = zipfile.ZipInfo(asset.name, (1980, 1, 1, 0, 0, 0))
            with asset.open("rb") as source, archive.open(info, "w", force_zip64=True) as target:
                shutil.copyfileobj(source, target, 1024 * 1024)
    if temporary.stat().st_size > MAX_BUNDLE_BYTES:
        temporary.unlink()
        raise ValueError(f"{path.name} exceeds {MAX_BUNDLE_BYTES} bytes")
    temporary.replace(path)


def build(args: argparse.Namespace, signer: Signer) -> list[Path]:
    abis = args.abis.split()
    if not abis or any(abi not in packages.ABIS for abi in abis) or len(set(abis)) != len(abis):
        raise ValueError(f"invalid ABI selection: {args.abis}")
    if args.version <= 0 or not re.fullmatch(r"[A-Za-z0-9._-]{1,40}", args.label):
        raise ValueError("invalid version or label")
    dex_dirs = {"monogram": args.monogram_dex_dir, "smarttube": args.smarttube_dex_dir,
                "libretrodroid": args.libretrodroid_dex_dir}
    modules = available_modules(args.apk, abis, dex_dirs, args.vlc_aar)
    if args.only:
        wanted = set(args.only.split(","))
        unknown = wanted - set(MODULE_ORDER)
        if unknown:
            raise ValueError(f"unknown modules: {sorted(unknown)}")
        missing = wanted - set(modules)
        if missing:
            raise ValueError(f"not built in these Full APKs: {sorted(missing)}")
        modules = [module for module in modules if module in wanted]
    if not modules:
        raise ValueError("this build contains no module engine")
    # The legacy manual builder accepted Unix seconds for APKs without a build
    # marker. Once a Full APK carries a marker, only its exact stamp is valid.
    def carries_stamp(path):
        with zipfile.ZipFile(path) as apk:
            return module_version.ASSET in apk.namelist()
    if (module_version.stamped(args.version) or any(carries_stamp(path) for path in args.apk)) and module_version.apk_stamp(args.apk) != args.version:
        raise ValueError("Local bundle version differs from the signed Full APK build")
    args.output.mkdir(parents=True, exist_ok=True)
    stale = [path for path in args.output.glob(BUNDLE_PREFIX + "*.zip")]
    stale += [path for path in args.output.glob(BUNDLE_PREFIX + "*.json")]
    for path in stale:
        path.unlink()
    apk_for = {abi: apk for apk in args.apk for abi in apk_libraries(apk)}
    bundles = []
    summary = []
    skipped = []
    with tempfile.TemporaryDirectory(prefix="ambient-modules-") as temp:
        for module in modules:
            # One signed catalog per module, like the GitHub releases (modules-<module>-v<run>).
            tag = f"{LOCAL_TAG_PREFIX}{module}-v{args.version}"
            staging = Path(temp, "packages", module)
            staging.mkdir(parents=True)
            notices = Path(temp, "notices", module)
            notices.mkdir(parents=True)
            licenses = [collect_notices(module, notices)]
            # Package ABI by ABI: a library the app would refuse (below 16 KiB alignment)
            # leaves out that ABI's bundle only, with a warning, never the whole build.
            entries = []
            if module in packages.ASSET_ONLY_MODULES:
                entries = packages.build_entries(module, staging, args.version, [], [])
            for abi in ([] if module in packages.ASSET_ONLY_MODULES else abis):
                try:
                    entries += packages.build_entries(
                        module, staging, args.version, [apk_for[abi]], licenses,
                        vlc_aar=args.vlc_aar, monogram_dex_dir=args.monogram_dex_dir,
                        smarttube_dex_dir=args.smarttube_dex_dir,
                        libretrodroid_dex_dir=args.libretrodroid_dex_dir, abis=[abi])
                except packages.UnalignedLibraryError as error:
                    print(f"Skipping {module} for {abi}: {error}", file=sys.stderr)
                    skipped.append({"module": module, "abi": abi, "reason": str(error)})
            if not entries:
                continue
            sizes = sum(entry["size"] for entry in entries)
            print(f"{module}: {len(entries)} package(s), {sizes / 1024**2:.1f} MiB")
            manifest = packages.write_manifest(staging, tag, entries)
            signature = signer.sign(manifest)
            if not 0 < len(signature) <= MAX_SIGNATURE_BYTES:
                raise ValueError("unsupported signing key: signature exceeds the app's bound")
            if signer.certificate is not None and not verify_signature(manifest, signature, signer.certificate):
                raise ValueError("signature does not verify against the signing certificate")
            # A module with ABI-independent packages only (e.g. a DEX adapter) gets one "any" bundle.
            targets = abis if any(entry["abi"] != "any" for entry in entries) else ["any"]
            module_bundles = []
            for abi in targets:
                assets = [staging / entry["asset"] for entry in entries if entry["abi"] in (abi, "any")]
                if not assets:
                    continue
                bundle = args.output / f"{BUNDLE_PREFIX}{module}-{abi}-{args.label}.zip"
                write_bundle(bundle, manifest, signature, assets)
                module_bundles.append(bundle)
                print(f"Bundle {bundle.name}: {bundle.stat().st_size / 1024**2:.1f} MiB")
            bundles.extend(module_bundles)
            summary.append({"module": module, "tag": tag, "bundles": [bundle.name for bundle in module_bundles]})
    (args.output / f"{BUNDLE_PREFIX}{args.label}.json").write_text(json.dumps({
        "version": args.version, "abis": abis, "modules": summary, "skipped": skipped,
    }, indent=2, sort_keys=True) + "\n")
    return bundles


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--apk", type=Path, action="append", required=True, help="Full APK of this build (one per ABI)")
    parser.add_argument("--abis", required=True, help="space-separated ABIs of the Full APKs")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--version", type=int, required=True)
    parser.add_argument("--label", required=True, help="file name label, e.g. the app version")
    parser.add_argument("--vlc-aar", type=Path)
    parser.add_argument("--monogram-dex-dir", type=Path)
    parser.add_argument("--smarttube-dex-dir", type=Path)
    parser.add_argument("--libretrodroid-dex-dir", type=Path,
                        help="LibretroDroid adapter DEX (only for a LIBRETRO_DEX_MODULE=1 build)")
    parser.add_argument("--only", help="comma-separated module ids (default: every engine of the build)")
    # Release keystore only: no free-standing local keys, and the Android debug key is refused.
    parser.add_argument("--keystore", type=Path, required=True,
                        help="release keystore; passwords from AMBIENT_TV_KEYSTORE_PASSWORD/AMBIENT_TV_KEY_PASSWORD")
    parser.add_argument("--alias", required=True)
    args = parser.parse_args()
    try:
        signer = Signer(keystore=args.keystore, alias=args.alias,
                        store_password=os.environ.get("AMBIENT_TV_KEYSTORE_PASSWORD", ""),
                        key_password=os.environ.get("AMBIENT_TV_KEY_PASSWORD", ""))
    except ValueError as error:
        sys.exit(f"Module bundles not built: {error}")
    if signer.certificate is None or is_debug_certificate(signer.certificate):
        signer.close()
        sys.exit("Module bundles not built: refusing the Android debug key; bundles are signed with the release key only")
    try:
        build(args, signer)
    except ValueError as error:
        sys.exit(f"Module bundles not built: {error}")
    finally:
        signer.close()


if __name__ == "__main__":
    main()
