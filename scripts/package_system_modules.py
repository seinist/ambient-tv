#!/usr/bin/env python3
"""Build engine packages and their catalog for the downloadable system libraries.

An engine package is cut out of the matching Full APKs, never built from other binaries: the
package then contains exactly the libraries the Full build ships. This tool writes one ZIP per
ABI and the catalog (manifest.json). Signing is separate; this tool never handles a private key.

Engines are added here together with their app-side migration (docs/system-modules.md). So far:
the Spotify receiver, the Moonlight core, the Vulkan Slang runtime, MPV, SVP, projectM, the game engine (LibretroDroid), FFmpeg, VLC and the YouTube engine's JavaScript runtime (J2V8).
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import zipfile

ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
SEGMENT = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_. -]{0,127}\Z")
# Libraries the package provides, and APK-owned libraries it may link against.
NATIVE_ROOTS = {
    "spotify": ("libspotify_receiver_core.so",),
    "moonlight": ("libmoonlight-core.so",),
    "shaders": ("liblibrashader_capi.so",),
    "mpv": ("libmpv.so", "libambientmpv.so"),
    "svp": ("libambientsvp.so",),
    "projectm": ("libprojectM-4.so", "libambientprojectm.so"),
    "libretrodroid": ("liblibretrodroid.so",),
    "vlc": ("libvlc.so", "libvlcjni.so"),
    "smarttube": ("libj2v8.so",),
    "ffmpeg": ("libavcodec.so", "libavformat.so", "libavfilter.so", "libavutil.so", "libswresample.so", "libswscale.so"),
}
# Parts of an engine that exist only in some builds; packaged when the Full APK contains them.
OPTIONAL_ROOTS = {
    "ffmpeg": ("libavdevice.so", "libpostproc.so", "libplacebo.so"),
}
HOST_LIBRARIES = {
    "spotify": {"libc++_shared.so"},
    "moonlight": set(),
    "shaders": set(),
    # FFmpeg stays in the APK (local audio uses it too); the package pins these by hash.
    # Allowed, not required: whichever of these the build produced as shared libraries.
    "mpv": {"libc++_shared.so", "libavcodec.so", "libavdevice.so", "libavfilter.so", "libavformat.so",
            "libavutil.so", "libswresample.so", "libswscale.so", "libpostproc.so", "libass.so",
            "libplacebo.so", "libfreetype.so", "libharfbuzz.so", "libfribidi.so", "libssl.so", "libcrypto.so"},
    "svp": set(),
    "projectm": {"libc++_shared.so"},
    "libretrodroid": {"libc++_shared.so", "libadrenotools.so", "liboboe.so"},
    "vlc": {"libc++_shared.so"},
    "smarttube": set(),
    "ffmpeg": {"libc++_shared.so", "libass.so", "libfreetype.so", "libharfbuzz.so", "libfribidi.so",
               "libssl.so", "libcrypto.so"},
}
PLATFORM = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
    "libjnigraphics.so", "libz.so", "libEGL.so", "libGLESv1_CM.so",
    "libGLESv2.so", "libGLESv3.so", "libvulkan.so", "libOpenSLES.so",
    "libaaudio.so", "libmediandk.so", "libnativewindow.so", "libcamera2ndk.so", "libsync.so",
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def write_package(out, module, abi, version, files, shared=None, interface=None):
    if not files or len(files) > 4096 or sum(map(len, files.values())) > 512 * 1024**2:
        raise ValueError("package expansion exceeds limits")
    validate_package_paths(files, abi)
    asset = f"{module}--{abi}--baseline.zip"
    path = out / asset
    with zipfile.ZipFile(path, "x", compression=zipfile.ZIP_DEFLATED, allowZip64=False) as archive:
        for name, data in sorted(files.items()):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100444 << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data, compresslevel=9)
    raw = path.read_bytes()
    if not 0 < len(raw) <= 256 * 1024**2:
        raise ValueError("compressed package exceeds limits")
    return dict(module=module, abi=abi, profile="baseline", version=version,
                hostApi=1, minSdk=29, asset=asset, size=len(raw), sha256=digest(raw),
                hostNativeSha256=shared or {}, **({"hostInterface": interface} if interface else {}))


def validate_package_paths(names, abi):
    folded = set()
    payload = False
    for name in names:
        parts = name.split("/")
        if (len(name) > 512 or not 2 <= len(parts) <= 12 or
                (name != "lib/libc++_shared.so" and any(not SEGMENT.fullmatch(p) or p.endswith((".", " ")) for p in parts)) or
                name.lower() in folded):
            raise ValueError(f"unsafe package path: {name}")
        folded.add(name.lower())
        if parts[0] == "lib":
            if abi == "any" or len(parts) != 2 or not name.endswith(".so"):
                raise ValueError("Invalid native module path")
            payload = True
        elif parts[0] == "code":
            if len(parts) != 2 or not re.fullmatch(r"classes([2-9]|[1-9][0-9]+)?[.]dex", parts[-1]):
                raise ValueError("Invalid DEX module path")
            payload = True
        elif parts[0] == "assets":
            payload = True
        elif parts[0] != "licenses":
            raise ValueError("Unknown module ZIP entry root")
    for name in folded:
        parent = name.rpartition("/")[0]
        while parent:
            if parent in folded:
                raise ValueError("Module ZIP path collision")
            parent = parent.rpartition("/")[0]
    if not payload:
        raise ValueError("Module ZIP contains no payload")


# Data files of an engine, taken from the Full APK as one deterministic ZIP inside the package:
# engine -> (APK folder, path of the pack inside the package). The file names inside can contain
# characters a package path may not, so they are never package paths themselves.
ASSET_PACKS = {
    "projectm": ("assets/projectm/", "assets/projectm/pack.zip"),
}


def asset_pack(archive, names, folder):
    """All APK entries below [folder] as one stored, sorted ZIP with fixed timestamps; None if empty."""
    members = sorted(name for name in names if name.startswith(folder) and not name.endswith("/"))
    if not members:
        return None
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_STORED, allowZip64=False) as pack:
        for name in members:
            relative = name[len(folder):]
            if relative.startswith("/") or "\\" in relative or any(part in ("", ".", "..") for part in relative.split("/")):
                raise ValueError(f"unsafe asset path: {name}")
            info = zipfile.ZipInfo(relative, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100444 << 16
            pack.writestr(info, archive.read(name))
    return buffer.getvalue()


SONAME_EXCEPTIONS = {"libj2v8.so"}


def native_dependencies(data, name):
    import tempfile
    with tempfile.NamedTemporaryFile() as f:
        f.write(data)
        f.flush()
        dynamic = subprocess.check_output(["readelf", "-d", f.name], text=True)
    needed = set(re.findall(r"\(NEEDED\).*?\[(.*?)\]", dynamic))
    sonames = re.findall(r"\(SONAME\).*?\[(.*?)\]", dynamic)
    # Upstream J2V8 ships libj2v8.so with a per-ABI SONAME (libj2v8-android-<abi>.so).
    if sonames and sonames != [name] and name not in SONAME_EXCEPTIONS:
        raise ValueError(f"unexpected SONAME: {name}: {sonames}")
    return needed


def native_module(out, module, version, apks, licenses, interface, abis=ABIS):
    """One package per ABI in [abis]. [interface] is the app's interface number for the engine."""
    if not isinstance(interface, int) or isinstance(interface, bool) or interface <= 0:
        raise ValueError(f"{module} requires its host interface number")
    if not abis or not set(abis) <= set(ABIS):
        raise ValueError("unknown ABI")
    entries = []
    seen = set()
    required = NATIVE_ROOTS[module]
    allowed = HOST_LIBRARIES[module]
    for apk in apks:
        with zipfile.ZipFile(apk) as archive:
            names = archive.namelist()
            if len(names) != len(set(names)):
                raise ValueError(f"duplicate APK entries: {apk}")
            for abi in ABIS:
                prefix = f"lib/{abi}/"
                if prefix + required[0] not in names:
                    continue
                roots = required + tuple(name for name in OPTIONAL_ROOTS.get(module, ()) if prefix + name in names)
                if abi in seen:
                    raise ValueError(f"duplicate APK ABI: {abi}")
                seen.add(abi)
                files = {"lib/" + name: archive.read(prefix + name) for name in roots}
                if module in ASSET_PACKS:
                    folder, target = ASSET_PACKS[module]
                    pack = asset_pack(archive, names, folder)
                    if pack is not None:
                        files[target] = pack
                shared = {}
                visited = set()

                def visit(name):
                    if name in PLATFORM or name in visited:
                        return
                    visited.add(name)
                    if name not in roots and name not in allowed:
                        raise ValueError(f"unapproved native dependency: {name}")
                    data = archive.read(prefix + name)
                    if name not in roots:
                        shared[name] = digest(data)
                    for dependency in native_dependencies(data, name):
                        if name not in roots and dependency in roots:
                            raise ValueError(f"host dependency links back into module: {name}")
                        visit(dependency)

                for name in roots:
                    visit(name)
                for license in licenses:
                    path = "licenses/" + license.name
                    if path in files:
                        raise ValueError("duplicate license filename")
                    files[path] = license.read_bytes()
                entries.append(write_package(out, module, abi, version, files, shared, interface))
    if seen != set(abis):
        raise ValueError(f"{module} needs matching Full APKs for exactly: {', '.join(sorted(abis))}")
    return entries


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--module", choices=sorted(NATIVE_ROOTS), required=True)
    parser.add_argument("--tag", required=True, help="modules-<module>-<name>")
    parser.add_argument("--version", type=int, required=True, help="monotonic package version")
    parser.add_argument("--interface", type=int, required=True,
                        help="the app's interface number for this engine (SystemModuleHost)")
    parser.add_argument("--output", type=Path, required=True, help="new directory for ZIPs and manifest.json")
    parser.add_argument("--apk", type=Path, action="append", default=[], help="matching Full APK (repeatable)")
    parser.add_argument("--license", type=Path, action="append", default=[], help="licence notice (repeatable)")
    parser.add_argument("--abi", action="append", choices=ABIS, default=[],
                        help="ABIs to package (repeatable). Default: all four, as a publication needs. "
                             "A local build passes the ABIs it built.")
    args = parser.parse_args()
    if args.version <= 0 or not re.fullmatch(r"modules-" + args.module + r"-[A-Za-z0-9._-]{1,70}", args.tag):
        parser.error("invalid tag or version")
    if not args.apk or not args.license:
        parser.error("Engine packages require the matching Full APKs and their licence notices")
    args.output.mkdir(parents=True, exist_ok=False)
    entries = native_module(args.output, args.module, args.version, args.apk, args.license,
                            args.interface, tuple(args.abi) or ABIS)
    manifest = dict(schema=1, tag=args.tag, modules=entries)
    (args.output / "manifest.json").write_text(json.dumps(manifest, sort_keys=True, separators=(",", ":")) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
