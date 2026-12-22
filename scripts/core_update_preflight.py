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
    if core["core"] == "boom3":
        return {"neo/Makefile", "neo/Makefile.common", "neo/link.T"}
    if core["build"] == "ndk":
        return {(Path(core["jni"]) / "jni/Android.mk").as_posix()}
    if core["build"] == "cmake":
        paths = {(Path(core.get("jni", ".")) / "CMakeLists.txt").as_posix()}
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
            target = path.resolve(strict=True)
        except (OSError, RuntimeError) as error:
            raise ValueError("Invalid tracked source link") from error
        if not target.is_relative_to(root) or target.is_relative_to(root / ".git"):
            raise ValueError("Tracked source link escapes source tree")


SOURCE_COPY_CHUNK = 256 * 1024


def copy_regular_source(source_fd, target_fd, name, observed, limit):
    """Stream exactly the observed bytes through regular, exclusive file FDs."""
    size = observed[3]
    if size > limit:
        raise ValueError(f"Invalid or oversized required upstream file: {name}")
    fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=source_fd)
    with os.fdopen(fd, "rb") as source:
        if source_identity(os.fstat(source.fileno())) != observed:
            raise ValueError("Upstream source changed before copy")
        output = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW,
                         0o600, dir_fd=target_fd)
        with os.fdopen(output, "wb") as target:
            remaining = size
            while remaining:
                chunk = source.read(min(SOURCE_COPY_CHUNK, remaining))
                if not chunk:
                    raise ValueError("Upstream source truncated during copy")
                if target.write(chunk) != len(chunk):
                    raise OSError("Short preflight source copy")
                remaining -= len(chunk)
            if source.read(1) or source_identity(os.fstat(source.fileno())) != observed:
                raise ValueError("Upstream source changed during copy")
            target.flush()
            os.fchmod(target.fileno(), stat.S_IMODE(observed[2]) & 0o777)
            copied = source_identity(os.fstat(target.fileno()))
        if copied[3] != size or source_identity(os.stat(name, dir_fd=target_fd,
                                                       follow_symlinks=False)) != copied:
            raise ValueError("Preflight destination changed during copy")
    if source_identity(os.stat(name, dir_fd=source_fd, follow_symlinks=False)) != observed:
        raise ValueError("Upstream source changed during copy")
    return size, copied


def copy_source_tree(pristine, target, expected=None):
    """Copy the raw-source tree via directory FDs, with bounded streaming reads."""
    if target.resolve().is_relative_to(pristine.resolve()):
        raise ValueError("Profile copy must be outside pristine sources")
    total = count = 0
    observed, destinations = {}, {}
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW

    def visit(source_fd, target_fd, source, depth, identity):
        nonlocal total, count
        if source_identity(os.fstat(source_fd)) != identity:
            raise ValueError("Preflight source directory changed before copy")
        observed[source] = identity
        names = set()
        with os.scandir(source_fd) as entries:
            for entry in entries:
                count += 1
                if count > MAX_SOURCE_ENTRIES or depth >= MAX_SOURCE_DEPTH:
                    raise ValueError("Preflight source tree exceeds entry/depth budget")
                name = entry.name
                names.add(name)
                path = source / name
                attrs = entry.stat(follow_symlinks=False)
                member = source_identity(attrs)
                if stat.S_ISDIR(attrs.st_mode):
                    child_fd = os.open(name, flags, dir_fd=source_fd)
                    try:
                        if source_identity(os.fstat(child_fd)) != member:
                            raise ValueError("Preflight source directory changed before copy")
                        os.mkdir(name, dir_fd=target_fd)
                        initial_target = source_identity(os.stat(name, dir_fd=target_fd,
                                                                  follow_symlinks=False))
                        child_target = os.open(name, flags, dir_fd=target_fd)
                        try:
                            if source_identity(os.fstat(child_target)) != initial_target:
                                raise ValueError("Preflight destination directory changed before copy")
                            visit(child_fd, child_target, path, depth + 1, member)
                            child = os.fstat(child_target)
                            named = os.stat(name, dir_fd=target_fd, follow_symlinks=False)
                            if (child.st_dev, child.st_ino) != (named.st_dev, named.st_ino):
                                raise ValueError("Preflight destination directory changed")
                        finally:
                            os.close(child_target)
                    finally:
                        os.close(child_fd)
                    if source_identity(os.stat(name, dir_fd=source_fd, follow_symlinks=False)) != member:
                        raise ValueError("Preflight source directory changed")
                elif stat.S_ISREG(attrs.st_mode):
                    size, copied = copy_regular_source(
                        source_fd, target_fd, name, member,
                        min(MAX_SOURCE_FILE_BYTES, MAX_SOURCE_TREE_BYTES - total))
                    total += size
                    observed[path] = member
                    destinations[path.relative_to(pristine)] = copied
                else:
                    raise ValueError("Preflight source tree contains a link or special file")
        if source_identity(os.fstat(source_fd)) != identity:
            raise ValueError("Preflight source directory changed")
        # No unexpected entries can become patch inputs. Bound the check by
        # removing only names already observed in the source inventory.
        copied_dir = source_identity(os.fstat(target_fd))
        with os.scandir(target_fd) as entries:
            for entry in entries:
                if entry.name not in names:
                    raise ValueError("Unexpected preflight destination entry")
                names.remove(entry.name)
        if names or source_identity(os.fstat(target_fd)) != copied_dir:
            raise ValueError("Preflight destination directory changed")
        destinations[source.relative_to(pristine)] = copied_dir

    attrs = pristine.lstat()
    if not stat.S_ISDIR(attrs.st_mode):
        raise ValueError("Invalid preflight source directory")
    root_identity = source_identity(attrs)
    source_fd = os.open(pristine, flags)
    try:
        if source_identity(os.fstat(source_fd)) != root_identity:
            raise ValueError("Preflight source directory changed before copy")
        target.mkdir()
        initial_target = source_identity(target.lstat())
        target_fd = os.open(target, flags)
        try:
            if source_identity(os.fstat(target_fd)) != initial_target:
                raise ValueError("Preflight destination directory changed before copy")
            visit(source_fd, target_fd, pristine, 0, root_identity)
            # Root-first order also checks ancestor replacements before leaves.
            if any(source_identity(path.lstat()) != identity for path, identity in observed.items()):
                raise ValueError("Preflight source tree changed during copy")
            if expected is not None and observed != expected:
                raise ValueError("Preflight source tree changed between profiles")
            # Validate destinations from root to leaves, including files
            # copied before later members. No second payload read is needed.
            for relative, identity in sorted(destinations.items(),
                                             key=lambda item: len(item[0].parts)):
                if source_identity((target / relative).lstat()) != identity:
                    raise ValueError("Preflight destination changed during copy")
        finally:
            os.close(target_fd)
    finally:
        os.close(source_fd)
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
