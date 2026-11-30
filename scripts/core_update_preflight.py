"""Run the public source preparation contract on pristine candidate snapshots.

No upstream build scripts are executed. This is a conservative source check,
not evidence that a candidate builds or performs correctly on Android.
"""
from pathlib import Path
import shutil

PUBLIC_PROFILES = ("optimized", "baseline", "optimized-a57")
DEFAULT_ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
SAMEBOY_OLD = ".INTERMEDIATE: $(GENERATED_SOURCES)"
SAMEBOY_NEW = ".SECONDARY: $(GENERATED_SOURCES)"
ARMSX2_DEPENDENCIES = ".github/workflows/scripts/android/build-dependencies.sh"


def public_profiles(core):
    abis = core.get("abis", DEFAULT_ABIS)
    return tuple(profile for profile in PUBLIC_PROFILES
                 if profile != "optimized-a57" or "arm64-v8a" in abis)


def required_entrypoints(core):
    if core["build"] == "ndk":
        return {(Path(core["jni"]) / "jni/Android.mk").as_posix()}
    if core["build"] == "cmake":
        paths = {"CMakeLists.txt"}
        if core["core"] == "armsx2":
            paths.add(ARMSX2_DEPENDENCIES)
        return paths
    raise ValueError("Unsupported core build system")


def require_sources(root, paths):
    for relative in sorted(paths):
        path = root / relative
        if (not path.is_file() or path.is_symlink()
                or not path.resolve().is_relative_to(root.resolve())
                or not path.read_bytes().strip()):
            raise ValueError(f"Missing or empty required upstream file: {relative}")


def prepare_public_source(root, core, profile):
    from core_hotpath_patches import prepare_hotpaths, SUPPORTED
    from core_build_policy import (COMPATIBILITY_HOTPATH_CORES, prepare_remaining,
                                   replace_once, prepare_ndk, prepare_cmake, ndk_flags)

    name = core["core"]
    if profile not in public_profiles(core):
        raise ValueError("Unsupported public core profile")
    require_sources(root, required_entrypoints(core))
    # Match the worker's prepare-hotpaths dispatch for every public profile.
    if profile != "baseline" and name in SUPPORTED:
        prepare_hotpaths(root, name)
    elif name in COMPATIBILITY_HOTPATH_CORES:
        prepare_remaining(root, name, replace_once, compatibility_only=True)
    if core["build"] == "ndk":
        jni_root = root / core["jni"]
        if name == "sameboy":
            # The worker preserves generated boot ROM sources for the source archive.
            makefile = jni_root / "jni/Android.mk"
            # Match grep -Fx/sed in the worker byte-for-byte, including CRLF
            # rejection and preserving unrelated source bytes.
            lines = makefile.read_bytes().split(b"\n")
            old, new = SAMEBOY_OLD.encode("ascii"), SAMEBOY_NEW.encode("ascii")
            if lines.count(old) != 1:
                raise ValueError("SameBoy generated-source anchor changed")
            lines = [new if line == old else line for line in lines]
            if lines.count(new) != 1:
                raise ValueError("SameBoy generated-source retention is ambiguous")
            makefile.write_bytes(b"\n".join(lines))
        prepare_ndk(jni_root, name, profile)
        ndk_flags(jni_root / "jni/Application.mk", profile, core.get("cppflags", ""))
    else:
        prepare_cmake(root, name, profile)


def preflight_public_profiles(pristine, scratch, core):
    """Reuse fetched bytes, never mutations, between Default/Optimized/A57."""
    for profile in public_profiles(core):
        target = scratch / profile
        shutil.copytree(pristine, target)
        try:
            prepare_public_source(target, core, profile)
        except (OSError, ValueError) as error:
            raise ValueError(f"{profile}: {error}") from error
        finally:
            shutil.rmtree(target)
