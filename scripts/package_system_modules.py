#!/usr/bin/env python3
"""Build a deterministic signed-catalog candidate for the first migrated modules.

Signing is separate; this tool never handles a private key. ProjectM inputs
must be the matching, verified Full APKs, not arbitrary binaries.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import zipfile

from check_elf_pages import MIN_ALIGN, stream_load_alignments

ROOT = Path(__file__).resolve().parents[1]
ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
SEGMENT = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_. -]{0,127}\Z")
NATIVE_ROOTS = {
    "projectm": ("libprojectM-4.so", "libambientprojectm.so"),
    "mpv": ("libmpv.so", "libambientmpv.so"),
    "spotify": ("libspotify_receiver_core.so",),
    "vlc": ("libvlc.so", "libvlcjni.so"),
    "svp": ("libambientsvp.so",),
    "libretrodroid": ("liblibretrodroid.so",),
    "moonlight": ("libmoonlight-core.so",),
    "shaders": ("liblibrashader_capi.so",),
}
HOST_LIBRARIES = {
    "projectm": {"libc++_shared.so"},
    "spotify": {"libc++_shared.so"},
    "vlc": {"libc++_shared.so"},
    "svp": set(),
    "libretrodroid": {"libc++_shared.so", "libadrenotools.so", "liboboe.so"},
    "moonlight": set(),
    "shaders": {"libc++_shared.so"},
    "mpv": {"libc++_shared.so", "libavcodec.so", "libavdevice.so", "libavfilter.so",
            "libavformat.so", "libavutil.so", "libswresample.so", "libswscale.so",
            "libpostproc.so", "libass.so", "libplacebo.so", "libfreetype.so",
            "libharfbuzz.so", "libfribidi.so", "libssl.so", "libcrypto.so"},
}
PLATFORM = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
    "libjnigraphics.so", "libz.so", "libEGL.so", "libGLESv1_CM.so",
    "libGLESv2.so", "libGLESv3.so", "libvulkan.so", "libOpenSLES.so",
    "libaaudio.so", "libmediandk.so", "libnativewindow.so", "libcamera2ndk.so", "libsync.so",
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


class UnalignedLibraryError(ValueError):
    """A packaged library the app would refuse: PT_LOAD segments below 16 KiB."""


def check_page_alignment(module, abi, files):
    """The app loads module libraries only with 16 KiB-aligned segments, on every ABI
    (SystemModuleBinary); refuse such a package here instead of on the device."""
    for name, data in sorted(files.items()):
        if not (name.startswith("lib/") and name.endswith(".so")):
            continue
        aligns = stream_load_alignments(io.BytesIO(data), name)
        low = sorted({align for align in aligns if align < MIN_ALIGN})
        if not aligns or low:
            raise UnalignedLibraryError(
                f"{module}/{abi}: {name[4:]} is not 16 KiB aligned (PT_LOAD align {[hex(a) for a in low]}); "
                "rebuild it with -Wl,-z,max-page-size=16384")


def write_package(out, module, abi, version, files, shared=None, binding=None):
    if not files or len(files) > 4096 or sum(map(len, files.values())) > 512 * 1024**2:
        raise ValueError("package expansion exceeds limits")
    validate_package_paths(files, abi)
    check_page_alignment(module, abi, files)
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
                hostNativeSha256=shared or {}, **({"hostBindingSha256": binding} if binding else {}))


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


# Asset trees packaged as modules: the games' built-in Slang presets (also inside the native
# shaders module) and the Shadertoy visualizer's presets, a module of its own. A changed file
# changes the package, so the next release publishes it.
ASSET_ROOTS = {"shaders": "games/slang", "shadertoy": "visualizer/shadertoy"}
# Modules that are nothing but assets: one ABI-independent ("any") package, no native code.
ASSET_ONLY_MODULES = ("shadertoy",)


def asset_files(module):
    root = ASSET_ROOTS[module]
    source = ROOT / "app/src/main/assets" / root
    if module == "shadertoy":
        from check_shadertoy_presets import validate_list
        validate_list(source)
    files = {}
    for path in sorted(source.rglob("*")):
        if path.is_symlink():
            raise ValueError(f"symlink in {module} assets: {path}")
        if path.is_file():
            files[f"assets/{root}/" + path.relative_to(source).as_posix()] = path.read_bytes()
    if module == "shaders" and not any(name.endswith(".slangp") for name in files):
        raise ValueError("no shader presets found")
    if module == "shadertoy" and f"assets/{root}/presets.json" not in files:
        raise ValueError("no Shadertoy presets found")
    return files


def shader_assets():
    return asset_files("shaders")


def shadertoy_assets():
    return asset_files("shadertoy")


def shaders(out, version):
    return [write_package(out, "shaders", "any", version, shader_assets())]


def asset_module(out, module, version):
    """An asset-only module: one "any" package, the same for every ABI and build."""
    return [write_package(out, module, "any", version, asset_files(module))]


def native_dependencies(data, name, *, alternate_soname=None):
    import tempfile
    with tempfile.NamedTemporaryFile() as f:
        f.write(data)
        f.flush()
        dynamic = subprocess.check_output(["readelf", "-d", f.name], text=True)
    needed = set(re.findall(r"\(NEEDED\).*?\[(.*?)\]", dynamic))
    sonames = re.findall(r"\(SONAME\).*?\[(.*?)\]", dynamic)
    if sonames and sonames not in ([name], [alternate_soname]):
        raise ValueError(f"unexpected SONAME: {name}: {sonames}")
    return needed


NATIVE_JNI_BINDING_INPUTS = {
    "mpv": [
        "app/src/main/java/com/ambient/tv/ui/player/backend/MpvNativeBridge.kt",
        "native/ambientmpv/ambientmpv.c",
        "native/ambientaudiotap/ambient_audio_tap.h",
        "native/ambientsvp/include/ambientsvp.h"
    ],
    "projectm": [
        "app/src/main/java/com/ambient/tv/ui/common/projectm/ProjectMNativeBridge.kt",
        "native/ambientprojectm/ambientprojectm.cpp",
        "native/ambientaudiotap/ambient_audio_tap.h"
    ],
    "spotify": [
        "app/src/main/java/dev/rusty/app/NativeBridge.kt",
        "app/src/main/java/dev/rusty/app/SpotifyService.kt",
        "app/src/main/java/dev/rusty/app/audio/PcmOutput.kt",
        "scripts/patches/rusty-token-login.patch"
    ]
}


def native_jni_binding(module):
    return digest(b"".join((ROOT / path).read_bytes() + b"\x00" for path in NATIVE_JNI_BINDING_INPUTS[module]))


def native_module(out, module, version, apks, licenses, binding=None, abis=ABIS):
    if module in {"vlc", "svp", "shaders", "libretrodroid", "moonlight", "mpv", "projectm", "spotify"} and not re.fullmatch(r"[0-9a-f]{64}", binding or ""):
        raise ValueError(f"{module} requires exact host binding fingerprint")
    entries = []
    seen = set()
    roots = NATIVE_ROOTS[module]
    allowed = HOST_LIBRARIES[module]
    for apk in apks:
        with zipfile.ZipFile(apk) as archive:
            names = archive.namelist()
            if len(names) != len(set(names)):
                raise ValueError(f"duplicate APK entries: {apk}")
            for abi in ABIS:
                prefix = f"lib/{abi}/"
                if prefix + roots[0] not in names:
                    continue
                if abi in seen:
                    raise ValueError(f"duplicate APK ABI: {abi}")
                seen.add(abi)
                files = {"lib/" + name: archive.read(prefix + name) for name in roots}
                if module == "shaders":
                    files.update(shader_assets())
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
                entries.append(write_package(out, module, abi, version, files, shared, binding))
    if seen != set(abis):
        raise ValueError(f"{module} publication requires matching Full APKs for exactly {sorted(abis)}")
    return entries


def vlc_binding(aar, abis=ABIS):
    with zipfile.ZipFile(aar) as archive:
        classes = archive.read("classes.jar")
        with zipfile.ZipFile(io.BytesIO(classes)) as jar:
            if "org/videolan/libvlc/AmbientNativeLibraryLoader.class" not in jar.namelist():
                raise ValueError("VLC AAR lacks the verified module loader")
        for abi in abis:
            for name in NATIVE_ROOTS["vlc"]:
                if f"jni/{abi}/{name}" not in archive.namelist():
                    raise ValueError(f"VLC AAR lacks {abi}/{name}")
    return digest(classes)


def monogram(out, version, aar, licenses):
    """Package Rust only; pair it with the exact generated host binding JAR."""
    entries = []
    with zipfile.ZipFile(aar) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError("duplicate Monogram AAR entries")
        classes = archive.read("classes.jar")
        if not classes:
            raise ValueError("empty Monogram language bindings")
        binding = digest(classes)
        for abi in ABIS:
            name = "libmonogram_mtproto.so"
            data = archive.read(f"jni/{abi}/{name}")
            needed = native_dependencies(data, name)
            if needed - PLATFORM:
                raise ValueError(f"unapproved Monogram native dependencies: {needed - PLATFORM}")
            files = {"lib/" + name: data}
            for license in licenses:
                path = "licenses/" + license.name
                if path in files:
                    raise ValueError("duplicate license filename")
                files[path] = license.read_bytes()
            entries.append(write_package(out, "monogram", abi, version, files, binding=binding))
    return entries


def adapter_dex(out, module, version, dex_dir, apks, licenses, abis=ABIS):
    """Package isolated adapter and native roots from matching Full APKs."""
    binding = (dex_dir / "host-binding.sha256").read_text(encoding="ascii").strip()
    if not re.fullmatch(r"[0-9a-f]{64}", binding):
        raise ValueError("invalid Monogram adapter host fingerprint")
    dex = {path.name: path.read_bytes() for path in dex_dir.glob("*.dex")}
    expected = {"classes.dex"} | {f"classes{i}.dex" for i in range(2, len(dex) + 1)}
    if not dex or set(dex) != expected or any(
            len(data) < 112 or not data.startswith(b"dex\n") for data in dex.values()):
        raise ValueError("invalid or noncontiguous Monogram adapter DEX")
    primary, roots = {
        "monogram": ("libmonogram_mtproto.so", {"libmonogram_mtproto.so", "libjnidispatch.so"}),
        "smarttube": ("libj2v8.so", {"libj2v8.so"}),
        "libretrodroid": ("liblibretrodroid.so", {"liblibretrodroid.so"}),
    }[module]
    entries = []
    seen = set()
    for apk in apks:
        with zipfile.ZipFile(apk) as archive:
            names = archive.namelist()
            if len(names) != len(set(names)):
                raise ValueError(f"duplicate APK entries: {apk}")
            for abi in ABIS:
                prefix = f"lib/{abi}/"
                if prefix + primary not in names:
                    continue
                if abi in seen:
                    raise ValueError(f"duplicate APK ABI: {abi}")
                seen.add(abi)
                files = {"code/" + name: data for name, data in dex.items()}
                allowed = roots | (HOST_LIBRARIES["libretrodroid"] if module == "libretrodroid" else set())
                def visit(name):
                    if name in PLATFORM or "lib/" + name in files:
                        return
                    if name not in allowed:
                        raise ValueError(f"unapproved adapter native dependency: {name}")
                    data = archive.read(prefix + name)
                    files["lib/" + name] = data
                    if module == "smarttube" and name == "libj2v8.so":
                        needed = native_dependencies(data, name, alternate_soname=f"libj2v8-android-{abi}.so")
                    else:
                        needed = native_dependencies(data, name)
                    for dependency in sorted(needed):
                        visit(dependency)
                for name in sorted(roots):
                    visit(name)
                for license in licenses:
                    path = "licenses/" + license.name
                    if path in files:
                        raise ValueError("duplicate license filename")
                    files[path] = license.read_bytes()
                entries.append(write_package(out, module, abi, version, files, binding=binding))
    if seen != set(abis):
        raise ValueError(f"{module} adapter requires matching Full APKs for exactly {sorted(abis)}")
    return entries


def monogram_dex(out, version, dex_dir, apks, licenses, abis=ABIS):
    return adapter_dex(out, "monogram", version, dex_dir, apks, licenses, abis)


class UsageError(ValueError):
    """Missing or contradictory inputs, as opposed to an invalid payload."""


MODULES = ("shaders", "shadertoy", "projectm", "mpv", "spotify", "monogram", "smarttube", "vlc", "svp", "libretrodroid", "moonlight")


def host_binding(module, vlc_aar=None, *, abis=ABIS):
    """The exact host fingerprint the APK embeds for a native module (app/build.gradle.kts)."""
    if module == "vlc":
        if not vlc_aar:
            raise UsageError("VLC requires the matching patched AAR")
        return vlc_binding(vlc_aar, abis)
    if module == "moonlight":
        from patch_moonlight_module_loader import binding as moonlight_binding
        return moonlight_binding(ROOT / "third_party/moonlight-android")
    if module == "libretrodroid":
        source = ROOT / "third_party/libretrodroid"
        marker = (source / ".ambient-libretrodroid").read_bytes()
        java = (source / "src/main/java/com/swordfish/libretrodroid/LibretroDroid.java").read_bytes()
        if b"ambient.libretrodroid.native.directory" not in java:
            raise ValueError("unpatched LibretroDroid bindings")
        return digest(marker + b"\x00" + java)
    if module in NATIVE_JNI_BINDING_INPUTS:
        return native_jni_binding(module)
    if module == "svp":
        return digest((ROOT / "native/ambientsvp/include/ambientsvp.h").read_bytes())
    if module == "shaders":
        return digest((ROOT / "scripts/native_libretro_vulkan/librashader.h").read_bytes())
    return None


def build_entries(module, output, version, apks, licenses, *, vlc_aar=None, monogram_aar=None,
                  monogram_dex_dir=None, smarttube_dex_dir=None, libretrodroid_dex_dir=None, abis=ABIS):
    """Package one module into [output]; returns its catalog entries. Raises ValueError."""
    if module not in MODULES:
        raise UsageError(f"unknown module: {module}")
    if module == "shaders" and not apks:
        return shaders(output, version)
    if module in ASSET_ONLY_MODULES:
        # Assets only: no APK, notices or host binding (the license texts travel in the assets).
        return asset_module(output, module, version)
    if module == "monogram":
        if not licenses or bool(monogram_aar) == bool(monogram_dex_dir):
            raise UsageError("Monogram requires one adapter format and corresponding license notices")
        if monogram_dex_dir:
            if not apks:
                raise UsageError("Monogram DEX requires matching Full APKs")
            return monogram_dex(output, version, monogram_dex_dir, apks, licenses, abis)
        return monogram(output, version, monogram_aar, licenses)
    if module == "libretrodroid" and libretrodroid_dex_dir:
        if not apks or not licenses:
            raise UsageError("LibretroDroid DEX requires matching Full APKs and notices")
        return adapter_dex(output, "libretrodroid", version, libretrodroid_dex_dir, apks, licenses, abis)
    if module == "smarttube":
        if not smarttube_dex_dir or not apks or not licenses:
            raise UsageError("SmartTube requires matching DEX, Full APKs and license notices")
        return adapter_dex(output, "smarttube", version, smarttube_dex_dir, apks, licenses, abis)
    if not apks or not licenses:
        raise UsageError("Native modules require verified Full APKs and corresponding license notices")
    return native_module(output, module, version, apks, licenses, host_binding(module, vlc_aar, abis=abis), abis)


def write_manifest(output, tag, entries):
    manifest = dict(schema=1, tag=tag, modules=entries)
    data = (json.dumps(manifest, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")
    (output / "manifest.json").write_bytes(data)
    return data


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--module", choices=MODULES, required=True)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--version", type=int, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--apk", type=Path, action="append", default=[])
    parser.add_argument("--license", type=Path, action="append", default=[])
    parser.add_argument("--monogram-aar", type=Path)
    parser.add_argument("--vlc-aar", type=Path)
    parser.add_argument("--monogram-dex-dir", type=Path)
    parser.add_argument("--smarttube-dex-dir", type=Path)
    parser.add_argument("--libretrodroid-dex-dir", type=Path)
    args = parser.parse_args()
    if args.version <= 0 or not re.fullmatch(r"modules-" + args.module + r"-[A-Za-z0-9._-]{1,70}", args.tag):
        parser.error("invalid tag or version")
    args.output.mkdir(parents=True, exist_ok=False)
    try:
        entries = build_entries(args.module, args.output, args.version, args.apk, args.license,
                                vlc_aar=args.vlc_aar, monogram_aar=args.monogram_aar,
                                monogram_dex_dir=args.monogram_dex_dir, smarttube_dex_dir=args.smarttube_dex_dir,
                                libretrodroid_dex_dir=args.libretrodroid_dex_dir)
    except UsageError as error:
        parser.error(str(error))
    write_manifest(args.output, args.tag, entries)


if __name__ == "__main__":
    main()
