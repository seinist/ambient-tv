"""Run the public source preparation contract on pristine candidate snapshots.

No upstream build scripts are executed. This is a conservative source check,
not evidence that a candidate builds or performs correctly on Android.
"""
from pathlib import Path
import os
import stat
import tempfile

PUBLIC_PROFILES = ("optimized", "baseline", "optimized-a57")
DEFAULT_ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
SAMEBOY_OLD = ".INTERMEDIATE: $(GENERATED_SOURCES)"
SAMEBOY_NEW = ".SECONDARY: $(GENERATED_SOURCES)"
ARMSX2_DEPENDENCIES = ".github/workflows/scripts/android/build-dependencies.sh"
MAX_SOURCE_FILE_BYTES = 16 * 1024 * 1024
MAX_SOURCE_TREE_BYTES = 256 * 1024 * 1024
MAX_SOURCE_ENTRIES = 8192
MAX_SOURCE_DEPTH = 64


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


def source_identity(attrs):
    return (attrs.st_dev, attrs.st_ino, attrs.st_mode, attrs.st_size,
            attrs.st_mtime_ns, attrs.st_ctime_ns)


def read_source_snapshot(path, limit, observed=None):
    """Bound the read and bind it to the observed regular file, not a symlink."""
    before = path.lstat()
    identity = source_identity(before)
    if not stat.S_ISREG(before.st_mode) or before.st_size > limit:
        raise ValueError(f"Invalid or oversized required upstream file: {path.name}")
    if observed is not None and observed != identity:
        raise ValueError("Upstream source changed before read")
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as stream:
        if source_identity(os.fstat(stream.fileno())) != identity:
            raise ValueError("Upstream source changed before read")
        data = stream.read(before.st_size + 1)
        if len(data) != before.st_size or source_identity(os.fstat(stream.fileno())) != identity:
            raise ValueError("Upstream source changed during read")
    if source_identity(path.lstat()) != identity:
        raise ValueError("Upstream source changed during read")
    return data


def require_sources(root, paths):
    root = root.resolve()
    for relative in sorted(paths):
        path = root / relative
        try:
            if not path.resolve(strict=True).is_relative_to(root):
                raise ValueError("Source escapes checkout")
            if not read_source_snapshot(path, MAX_SOURCE_FILE_BYTES).strip():
                raise ValueError("Empty source")
        except (OSError, ValueError, RuntimeError) as error:
            raise ValueError(f"Missing or empty required upstream file: {relative} ({error})") from error


def validate_checkout_links(root, staged):
    """Reject tracked links that can redirect a source patch outside the checkout."""
    root = root.resolve()
    if staged and not staged.endswith("\0"):
        raise ValueError("Invalid Git index inventory")
    for record in staged.split("\0")[:-1]:
        fields, separator, name = record.partition("\t")
        parts = fields.split()
        if not separator or len(parts) != 3 or parts[2] != "0":
            raise ValueError("Invalid Git index entry")
        if parts[0] != "120000":
            continue
        path = root / name
        if not path.is_symlink():
            raise ValueError("Tracked source link changed")
        try:
            target = path.resolve(strict=False)
        except (OSError, RuntimeError) as error:
            raise ValueError("Invalid tracked source link") from error
        if not target.is_relative_to(root) or target.is_relative_to(root / ".git"):
            raise ValueError("Tracked source link escapes source tree")


def copy_source_tree(pristine, target, expected=None):
    """Copy the small raw-source preflight tree without importing links or aliases."""
    total = count = 0
    observed = {}

    def visit(source, destination, depth):
        nonlocal total, count
        before = source.lstat()
        if not stat.S_ISDIR(before.st_mode):
            raise ValueError("Invalid preflight source directory")
        observed[source] = source_identity(before)
        destination.mkdir()
        with os.scandir(source) as entries:
            for entry in entries:
                count += 1
                if count > MAX_SOURCE_ENTRIES or depth >= MAX_SOURCE_DEPTH:
                    raise ValueError("Preflight source tree exceeds entry/depth budget")
                path = Path(entry.path)
                child = destination / entry.name
                attrs = entry.stat(follow_symlinks=False)
                if stat.S_ISDIR(attrs.st_mode):
                    visit(path, child, depth + 1)
                    if source_identity(path.lstat()) != source_identity(attrs):
                        raise ValueError("Preflight source directory changed")
                elif stat.S_ISREG(attrs.st_mode):
                    limit = min(MAX_SOURCE_FILE_BYTES, MAX_SOURCE_TREE_BYTES - total)
                    identity = source_identity(attrs)
                    data = read_source_snapshot(path, limit, identity)
                    observed[path] = identity
                    total += len(data)
                    child.write_bytes(data)
                    child.chmod(stat.S_IMODE(attrs.st_mode) & 0o777)
                else:
                    raise ValueError("Preflight source tree contains a link or special file")
        if source_identity(source.lstat()) != source_identity(before):
            raise ValueError("Preflight source directory changed")

    visit(pristine, target, 0)
    if any(source_identity(path.lstat()) != identity for path, identity in observed.items()):
        raise ValueError("Preflight source tree changed during copy")
    if expected is not None and observed != expected:
        raise ValueError("Preflight source tree changed between profiles")
    return observed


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
            lines = read_source_snapshot(makefile, MAX_SOURCE_FILE_BYTES).split(b"\n")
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
    if scratch.resolve().is_relative_to(pristine.resolve()):
        raise ValueError("Profile scratch must be outside pristine sources")
    scratch.mkdir(parents=True, exist_ok=True)
    if not stat.S_ISDIR(scratch.lstat().st_mode):
        raise ValueError("Invalid profile scratch directory")
    expected = None
    for profile in public_profiles(core):
        try:
            # Own a private directory even if another preflight uses this scratch root.
            with tempfile.TemporaryDirectory(prefix=profile + "-", dir=scratch) as temporary:
                target = Path(temporary) / "source"
                expected = copy_source_tree(pristine, target, expected)
                prepare_public_source(target, core, profile)
                if any(source_identity(path.lstat()) != identity for path, identity in expected.items()):
                    raise ValueError("Preflight source tree changed during profile preparation")
        except (OSError, ValueError) as error:
            raise ValueError(f"{profile}: {error}") from error
