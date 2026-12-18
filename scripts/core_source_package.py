"""Capture prepared core sources, license files and build recipes for distribution.

This captures local build trees; it does not certify external dependencies
or determine license obligations. Retain a per-core review.
"""
import argparse
import hashlib
import gzip
from functools import lru_cache
from collections import deque
import subprocess
import json
import os
from pathlib import Path, PurePosixPath
import posixpath
import re
import stat
import tarfile
import tempfile

EXCLUDED = {".git", ".ccache", ".gradle", "__pycache__", "CMakeScratch"}
BINARY_SUFFIX = {".o", ".obj", ".a", ".so", ".dll", ".dylib", ".profraw", ".profdata", ".pdb"}
LICENSE = re.compile(r"^(?:licen[cs]es?|copying|copyright|notice|authors)(?:[._-].*)?$", re.I)
ARM_DEPS = {"SDL3":"sdl3","freetype":"freetype","jpeg":"libjpeg-turbo","lz4":"lz4",
            "plutosvg":"plutosvg","plutovg":"plutovg","png16":"libpng","shaderc_combined":"shaderc",
            "sharpyuv":"libwebp","webp":"libwebp","zstd":"zstd"}
CEMU_DEPS = {"boost_container":"boost-container","boost_context":"boost-context",
             "boost_nowide":"boost-nowide","boost_program_options":"boost-program-options",
             "crypto":"openssl","ssl":"openssl","curl":"curl","fmt":"fmt","glm":"glm",
             "glslang":"glslang","pugixml":"pugixml","usb-1.0":"libusb","z":"zlib",
             "zip":"libzip","zstd":"zstd"}
SOURCE_ASSET_LIMIT = 2 * 1024**3
SOURCE_SUFFIX = {".c",".cc",".cpp",".cxx",".h",".hh",".hpp",".s",".asm",".inl",".inc"}

def scan_dependency_tree(base):
    """Inventory only files eligible for the source archive, once per tree."""
    has_source = False
    licenses = []
    # The archive does not traverse symlink directories or treat symlink
    # entries as regular source/license members. Match that inventory contract.
    if base.is_symlink():
        return has_source, licenses
    for current, dirs, files in os.walk(base, followlinks=False):
        dirs[:] = [d for d in dirs if d not in EXCLUDED and Path(d).suffix.lower() not in BINARY_SUFFIX]
        for name in files:
            path = Path(current) / name
            if name in EXCLUDED or path.suffix.lower() in BINARY_SUFFIX:
                continue
            is_source = path.suffix.lower() in SOURCE_SUFFIX
            is_license = LICENSE.match(name)
            if (is_source or is_license) and not path.is_symlink() and path.is_file():
                has_source |= is_source
                if is_license:
                    licenses.append(path)
    return has_source, licenses


def has_plain_path(root, path):
    """Match the archive's no-follow traversal, including intermediate components."""
    try:
        relative = path.relative_to(root)
    except ValueError:
        return False
    if ".." in relative.parts:
        return False
    current = root
    for part in relative.parts:
        current = current / part
        if current.is_symlink():
            return False
    return True


def dependency_sources(root, data, observed_archives=None):
    inventory = {}

    @lru_cache(maxsize=None)
    def scan(base):
        if not has_plain_path(root, base):
            return False, []
        return scan_dependency_tree(base)
    for archive, evidence in sorted(data.get("external_archive_evidence", {}).items()):
        path = root/archive
        relative = PurePosixPath(archive)
        if relative.is_absolute() or ".." in relative.parts or not path.resolve().is_relative_to(root):
            raise ValueError("External linked archive outside build tree: "+archive)
        name = path.name.removeprefix("lib").removesuffix(".a")
        resolved, observed, actual_digest = linked_archive_snapshot(root, path)
        if actual_digest != evidence["sha256"]:
            raise ValueError("External linked archive changed: "+archive)
        if observed_archives is not None:
            observed_archives[path] = (resolved, observed)
        if data.get("core") == "armsx2":
            port = ARM_DEPS[name]
            candidates = [root/"src/deps-build"/port]
            license_roots = candidates
        elif data.get("core") == "cemu":
            port = CEMU_DEPS[name]
            candidates = [base/port/"src" for base in
                          (root/"src/dependencies/vcpkg/buildtrees",root/"build/vcpkg_buildtrees",root/"build/buildtrees")]
            license_roots = [path.parent.parent/"share"/port, *candidates]
        else:
            raise ValueError("Unmapped external archive: "+archive)
        source = next((p for p in candidates if scan(p)[0]), None)
        if source is None:
            raise ValueError("Missing linked dependency source: "+archive)
        licenses = sorted({str(x.relative_to(root)) for base in license_roots for x in scan(base)[1]})
        if not licenses:
            raise ValueError("Missing linked dependency licenses: "+archive)
        inventory[archive] = {"sha256":evidence["sha256"],"source_root":str(source.relative_to(root)),
                              "licenses":licenses}
    return inventory

def checkout_inventory(root):
    records = {}
    for base in (root/"src",root/"build"):
        if not has_plain_path(root, base) or not base.is_dir():
            continue
        for current, dirs, files in os.walk(base, followlinks=False):
            # Record both ordinary checkouts and worktree/submodule gitfiles,
            # but never descend into Git's object store or excluded caches.
            has_git = ".git" in dirs or ".git" in files
            dirs[:] = sorted(d for d in dirs if d not in EXCLUDED and Path(d).suffix.lower() not in BINARY_SUFFIX)
            if not has_git:
                continue
            directory = Path(current)
            if (directory / ".git").is_symlink():
                raise ValueError("Symlinked Git metadata in source checkout: " + str(directory.relative_to(root)))
            sha = checkout_head(directory)
            # No credentials or remote URLs in the distributable inventory.
            records[str(directory.relative_to(root))] = sha
    return records


def checkout_head(directory):
    metadata = path_identity(directory / ".git")
    if metadata is not None and stat.S_ISLNK(metadata[2]):
        raise ValueError("Symlinked Git metadata in source checkout: " + str(directory))
    if metadata is None or not (stat.S_ISDIR(metadata[2]) or stat.S_ISREG(metadata[2])):
        raise ValueError("Missing or invalid Git metadata in source checkout: " + str(directory))
    sha = subprocess.check_output(["git","-C",str(directory),"rev-parse","HEAD"],text=True).strip()
    if not re.fullmatch(r"[0-9a-f]{40,64}",sha):
        raise ValueError("Invalid nested source checkout")
    return sha


def verify_checkouts(root, checkouts, archived_checkouts):
    if checkouts.keys() != archived_checkouts:
        raise ValueError("Source checkout inventory changed during packaging")
    for relative, expected in checkouts.items():
        directory = root / relative
        if not has_plain_path(root, directory) or checkout_head(directory) != expected:
            raise ValueError("Source checkout HEAD changed: " + relative)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


class BoundedAssetWriter:
    """Stop compression before the release asset size limit is reached."""
    def __init__(self, stream, limit):
        self.stream = stream
        self.limit = limit
        self.sha256 = hashlib.sha256()
        self.size = 0

    def write(self, data):
        if self.size + len(data) >= self.limit:
            raise ValueError("Core source package exceeds GitHub release asset limit")
        written = self.stream.write(data)
        if written != len(data):
            raise OSError("Short write while creating core source package")
        self.sha256.update(data)
        self.size += written
        return written

    def flush(self):
        return self.stream.flush()

    def tell(self):
        return self.size


def repair_filtered_hardlink(info, root, members):
    # TarFile.gettarinfo registers an inode before calling the archive filter.
    # An excluded earlier file can therefore become a dangling hardlink
    # target. Materialize the included alias instead of losing its bytes.
    # License aliases must also remain independently readable regular files.
    if not info.islnk() or (info.linkname in members and not LICENSE.match(PurePosixPath(info.name).name)):
        return
    name = PurePosixPath(info.name)
    relative = name.relative_to("recipe") if name.parts[0] == "recipe" else name
    source_stat = (root / relative).lstat()
    if not stat.S_ISREG(source_stat.st_mode):
        raise ValueError("Source hardlink no longer a regular file: " + info.name)
    info.type = tarfile.REGTYPE
    info.linkname = ""
    info.size = source_stat.st_size


def safe_archive_symlink(info, root):
    """Check every traversed link against the actual archive namespace/filter."""
    name = PurePosixPath(info.name)
    recipe = name.parts[0] == "recipe"
    relative = name.relative_to("recipe") if recipe else name
    prefixes = (("scripts", "native_core_candidates"),) if recipe else (("src",), ("build",))

    def in_namespace(parts):
        return any(parts[:len(prefix)] == prefix for prefix in prefixes)

    def allowed_path(parts):
        return in_namespace(parts) or any(prefix[:len(parts)] == parts for prefix in prefixes)

    def included(parts):
        return not any(part in EXCLUDED or PurePosixPath(part).suffix.lower() in BINARY_SUFFIX
                       for part in parts)

    def link_parts(parent, link):
        if not link or link.startswith("/") or "\\" in link:
            raise ValueError("Invalid archive symlink")
        lexical = tuple(PurePosixPath(posixpath.normpath(posixpath.join(*parent, link))).parts)
        if not in_namespace(lexical) or not included(lexical):
            raise ValueError("Symlink leaves archived namespace")
        return link.split("/")

    try:
        resolved = list(relative.parts[:-1])
        pending = deque(link_parts(resolved, info.linkname))
        # Count the original link as well as every intermediate link.
        links = 1
        while pending:
            part = pending.popleft()
            if part in ("", "."):
                continue
            if part == "..":
                if not resolved:
                    return False
                resolved.pop()
                continue
            parts = (*resolved, part)
            if not allowed_path(parts) or not included(parts):
                return False
            path = root.joinpath(*parts)
            mode = path.lstat().st_mode
            if stat.S_ISLNK(mode):
                if not in_namespace(parts) or links >= 40:
                    return False
                links += 1
                pending.extendleft(reversed(link_parts(resolved, os.readlink(path))))
                continue
            if pending and not stat.S_ISDIR(mode):
                return False
            if not (stat.S_ISDIR(mode) or stat.S_ISREG(mode)):
                return False
            resolved.append(part)
        return in_namespace(tuple(resolved))
    except (OSError, RuntimeError, ValueError):
        return False


def member_identity(st):
    # atime is intentionally ignored: reading the source may change it.
    return (st.st_dev, st.st_ino, st.st_mode, st.st_nlink, st.st_size,
            st.st_mtime_ns, st.st_ctime_ns)


def path_identity(path):
    try:
        return member_identity(path.lstat())
    except FileNotFoundError:
        return None


def require_identity(path, expected, message):
    if path_identity(path) != expected:
        raise ValueError(message + ": " + str(path))


def resolve_linked_archive(path):
    try:
        return path.resolve(strict=True)
    except (OSError, RuntimeError) as exc:
        raise ValueError("External linked archive changed: " + str(path)) from exc


def linked_archive_snapshot(root, path):
    resolved = resolve_linked_archive(path)
    if not resolved.is_relative_to(root):
        raise ValueError("External linked archive outside build tree: " + str(path))
    expected = path_identity(resolved)
    if expected is None or not stat.S_ISREG(expected[2]):
        raise ValueError("External linked archive changed: " + str(path))
    fd = os.open(resolved, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as stream:
        if member_identity(os.fstat(stream.fileno())) != expected:
            raise ValueError("External linked archive changed: " + str(path))
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
        if member_identity(os.fstat(stream.fileno())) != expected:
            raise ValueError("External linked archive changed: " + str(path))
    verify_linked_archives({path: (resolved, expected)})
    return resolved, expected, actual


def verify_linked_archives(observed):
    for path, (resolved, expected) in observed.items():
        if resolve_linked_archive(path) != resolved:
            raise ValueError("External linked archive target changed: " + str(path))
        require_identity(resolved, expected, "External linked archive changed")


def read_report(path, expected):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as stream:
        if member_identity(os.fstat(stream.fileno())) != expected:
            raise ValueError("Build provenance report changed before read")
        raw = stream.read(expected[4] + 1)
        if len(raw) != expected[4] or member_identity(os.fstat(stream.fileno())) != expected:
            raise ValueError("Build provenance report changed during read")
    require_identity(path, expected, "Build provenance report changed")
    data = json.loads(raw.decode("utf-8"))
    if not isinstance(data, dict):
        raise ValueError("Invalid build provenance report object")
    return data


def directory_key(path):
    info = path.lstat()
    if not stat.S_ISDIR(info.st_mode):
        raise ValueError("Invalid source package output directory: " + str(path))
    return (info.st_dev, info.st_ino, info.st_mode)


def owned_unlink(path, expected, parent, *, inode_only=False):
    """Do not remove an observed replacement path during failure cleanup."""
    try:
        if directory_key(path.parent) != parent:
            return
        actual = path_identity(path)
        if actual is not None and expected is not None and (
                actual[:3] == expected[:3] if inode_only else actual == expected):
            path.unlink()
    except (FileNotFoundError, NotADirectoryError, ValueError):
        pass


class SourceSnapshotTar(tarfile.TarFile):
    """Stream members without following replaced leaves or accepting changed bytes."""
    def verify_members(self):
        for path, observed in getattr(self, "observed_members", {}).items():
            require_identity(Path(path), observed, "Source archive member changed")

    def add(self, name, arcname=None, recursive=True, *, filter=None):
        name = os.fspath(name)
        arcname = os.fspath(arcname if arcname is not None else name)
        observed = member_identity(os.lstat(name))
        info = self.gettarinfo(name, arcname)
        if info is None:
            raise ValueError("Unsupported source archive member: " + arcname)
        if filter is not None:
            info = filter(info)
            if info is None:
                return

        def require_same(st):
            if member_identity(st) != observed:
                raise ValueError("Source archive member changed: " + arcname)

        require_same(os.lstat(name))
        if not hasattr(self, "observed_members"):
            self.observed_members = {}
        if self.observed_members.setdefault(name, observed) != observed:
            raise ValueError("Source archive member changed: " + arcname)
        if info.isreg() or info.islnk():
            if not hasattr(self, "source_identities"):
                self.source_identities = {}
            inode = observed[:2]
            previous = self.source_identities.get(inode)
            if (previous is not None and previous != observed) or (info.islnk() and previous is None):
                raise ValueError("Source hardlink changed: " + arcname)
        if info.isreg():
            fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            with os.fdopen(fd, "rb") as stream:
                require_same(os.fstat(stream.fileno()))
                self.addfile(info, stream)
                require_same(os.fstat(stream.fileno()))
            self.source_identities[inode] = observed
        elif info.islnk():
            self.addfile(info)
        elif info.isdir():
            self.addfile(info)
            if recursive:
                for child in sorted(os.listdir(name)):
                    require_same(os.lstat(name))
                    self.add(os.path.join(name, child), os.path.join(arcname, child),
                             recursive, filter=filter)
        else:
            self.addfile(info)
        require_same(os.lstat(name))


def publish_report(report, data, expected, parent, verify_output):
    """Replace provenance only after a complete report has been written."""
    temporary = None
    owned = None
    try:
        if directory_key(report.parent) != parent:
            raise ValueError("Build provenance report directory changed")
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8",
                                         dir=report.parent, prefix=".core-report-",
                                         delete=False) as stream:
            temporary = Path(stream.name)
            owned = member_identity(os.fstat(stream.fileno()))
            stream.write(json.dumps(data, indent=2)+"\n")
            stream.flush()
            complete = member_identity(os.fstat(stream.fileno()))
        if directory_key(report.parent) != parent:
            raise ValueError("Build provenance report directory changed")
        require_identity(temporary, complete, "Build provenance report stage changed")
        require_identity(report, expected, "Build provenance report changed")
        verify_output()
        os.replace(temporary, report)
        temporary = None
        published = path_identity(report)
        if published is None or published[:-1] != complete[:-1]:
            raise ValueError("Build provenance report changed during publication")
        return published
    finally:
        if temporary is not None:
            owned_unlink(temporary, owned, parent, inode_only=True)


def package(root, destination, report):
    # Resolve only after checking the caller-selected leaf entries. Otherwise a
    # dangling or existing symlink silently redirects writes and failure cleanup.
    if destination.is_symlink() or report.is_symlink():
        raise ValueError("Source archive and report must not be symlinks")
    root = root.resolve()
    destination = destination.parent.resolve() / destination.name
    report = report.parent.resolve() / report.name
    # Do not archive an output that is growing during traversal, or overwrite
    # a source/recipe/report file through an accidentally selected output path.
    archived_roots = (root/"src", root/"build", root/"scripts", root/"cores", root/".github")
    if (destination == report or
            any(destination.is_relative_to(p) or report.is_relative_to(p) for p in archived_roots)):
        raise ValueError("Source archive and report must be distinct and outside packaged trees")
    output_parent, report_parent = directory_key(destination.parent), directory_key(report.parent)
    initial_output, initial_report = path_identity(destination), path_identity(report)
    for observed in (initial_output, initial_report):
        if observed is not None and (not stat.S_ISREG(observed[2]) or observed[3] != 1):
            raise ValueError("Source archive and report must be regular, unshared files")
    if initial_report is None:
        raise ValueError("Missing build provenance report")
    data = read_report(report, initial_report)
    source = root / "src"
    build = root / "build"
    if not has_plain_path(root, source) or not source.is_dir():
        raise ValueError("Missing or symlinked patched source checkout")
    if not has_plain_path(root, build) or (build.exists() and not build.is_dir()):
        raise ValueError("Invalid source package build tree")
    # Explicit archive.add() paths can follow symlinked ancestors even with
    # dereference=False. Require the exact recipe tree from this checkout.
    input_roots = {path: path_identity(path) for path in (
        source, build, root/"cores", root/".github", root/".github/workflows", root/"scripts",
        root/"scripts/native_core_candidates",
    )}
    recipes = [root / relative for relative in (
        "cores/cores.json", ".github/workflows/cores.yml",
        ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py",
    )]
    recipes.extend(sorted((root / "scripts").glob("core_*.py")))
    candidates = root / "scripts/native_core_candidates"
    if not has_plain_path(root, candidates) or not candidates.is_dir():
        raise ValueError("Missing or symlinked native core candidate recipe tree")
    for recipe in recipes:
        if not has_plain_path(root, recipe) or not recipe.is_file():
            raise ValueError("Missing or symlinked core build recipe: " + str(recipe.relative_to(root)))
    required_recipes = {"recipe/" + p.relative_to(root).as_posix() for p in recipes}
    licenses = []
    regular_members = set()
    observed_archives = {}
    inventory = dependency_sources(root, data, observed_archives)
    checkouts = checkout_inventory(root)
    archived_checkouts = set()
    def include(info):
        name = PurePosixPath(info.name)
        if name.parts[0] in ("src", "build") and name.name == ".git":
            archived_checkouts.add(name.parent.as_posix())
        if set(name.parts) & EXCLUDED or name.suffix.lower() in BINARY_SUFFIX:
            return None
        if not (info.isfile() or info.isdir() or info.issym() or info.islnk()):
            raise ValueError("Unexpected source archive member: " + info.name)
        repair_filtered_hardlink(info, root, regular_members)
        if info.issym() and not safe_archive_symlink(info, root):
            return None
        if info.islnk() and info.linkname not in regular_members:
            raise ValueError("Source hardlink target absent from archive: " + info.name)
        # xrick's source headers point to the upstream README for its terms.
        # Keep the original file and record it as a notice in the source report.
        is_xrick_notice = data.get("core") == "xrick" and name.as_posix() == "src/README"
        if info.isfile() and (LICENSE.match(name.name) or is_xrick_notice):
            licenses.append(info.name)
        if info.isfile() or info.islnk():
            regular_members.add(info.name)
        info.uid = info.gid = 0
        info.uname = info.gname = ""
        info.mtime = 0
        return info
    staged_archive = None
    stage_owner = None
    output_owner = initial_output
    try:
        # Keep partially compressed archives private until all package
        # completeness checks succeed. Use the same filesystem for rename.
        with tempfile.NamedTemporaryFile(mode="wb", dir=destination.parent,
                                         prefix=".core-source-", delete=False) as stream:
            staged_archive = Path(stream.name)
            stage_owner = member_identity(os.fstat(stream.fileno()))
            writer = BoundedAssetWriter(stream, SOURCE_ASSET_LIMIT)
            with gzip.GzipFile(filename="", mode="wb", fileobj=writer, compresslevel=3, mtime=0) as compressed, SourceSnapshotTar.open(fileobj=compressed, mode="w|", dereference=False) as archive:
                archive.add(source, arcname="src", filter=include)
                if build.is_dir():
                    archive.add(build, arcname="build", filter=include)
                for recipe in recipes:
                    archive.add(recipe, arcname="recipe/" + recipe.relative_to(root).as_posix(), filter=include)
                archive.add(candidates, arcname="recipe/scripts/native_core_candidates", filter=include)
                import io
                payload = json.dumps({"external_archives":inventory,"checkouts":checkouts,"linked_sources":data.get("linked_source_files",[])},sort_keys=True,indent=2).encode()
                entry = tarfile.TarInfo("recipe/source-inventory.json")
                entry.size = len(payload)
                archive.addfile(entry,io.BytesIO(payload))
            stream.flush()
            stage_complete = member_identity(os.fstat(stream.fileno()))
        if not required_recipes <= regular_members:
            raise ValueError("Incomplete core build recipe package")
        missing = set(data.get("linked_source_files",[])) - regular_members
        if missing:
            raise ValueError("Linked source files absent from archive: "+", ".join(sorted(missing)[:20]))
        for archive_name, dependency in inventory.items():
            if (not any(p.startswith(dependency["source_root"]+"/") and PurePosixPath(p).suffix.lower() in SOURCE_SUFFIX
                        for p in regular_members) or not set(dependency["licenses"]) <= regular_members):
                raise ValueError("Incomplete external dependency package: "+archive_name)
        if not any(path.startswith("src/") for path in licenses):
            raise ValueError("No license/notice file found in core sources; review required")
        size = stage_complete[4]
        if not 0 < size < SOURCE_ASSET_LIMIT or size != writer.size:
            raise ValueError("Invalid core source package size")
        data.update(source_sha256=writer.sha256.hexdigest(), source_size=size,
                    source_license_files=sorted(set(licenses)), source_inventory=inventory,
                    source_checkouts=checkouts, linked_source_count=len(data.get("linked_source_files",[])))
        verify_checkouts(root, checkouts, archived_checkouts)
        verify_linked_archives(observed_archives)
        archive.verify_members()
        for path, expected in input_roots.items():
            require_identity(path, expected, "Source or recipe root changed")
        if (directory_key(destination.parent) != output_parent or
                directory_key(report.parent) != report_parent):
            raise ValueError("Source package output directory changed")
        require_identity(report, initial_report, "Build provenance report changed")
        require_identity(destination, initial_output, "Source package destination changed")
        require_identity(staged_archive, stage_complete, "Source package stage changed")
        os.replace(staged_archive, destination)
        staged_archive = None
        # rename can change ctime, but must preserve the stage inode and bytes.
        output_owner = path_identity(destination)
        if output_owner is None or output_owner[:-1] != stage_complete[:-1]:
            output_owner = None
            raise ValueError("Source package destination changed during publication")
        def verify_output():
            if directory_key(destination.parent) != output_parent:
                raise ValueError("Source package output directory changed")
            require_identity(destination, output_owner, "Source package destination changed")

        published_report = publish_report(report, data, initial_report, report_parent, verify_output)
        verify_output()
        require_identity(report, published_report, "Build provenance report changed")
    except BaseException:
        # Keep the existing fail-closed contract: no archive with stale or
        # missing provenance survives an unsuccessful packaging attempt.
        owned_unlink(destination, output_owner, output_parent)
        raise
    finally:
        if staged_archive is not None:
            owned_unlink(staged_archive, stage_owner, output_parent, inode_only=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path.cwd())
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    package(args.root, args.output, args.report)
