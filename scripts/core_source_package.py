"""Capture prepared core sources, license files and build recipes for distribution.

This captures local build trees; it does not certify external dependencies
or determine license obligations. Retain a per-core review.
"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import posixpath
import re
import tarfile

EXCLUDED = {".git", ".ccache", ".gradle", "__pycache__", "CMakeScratch"}
BINARY_SUFFIX = {".o", ".obj", ".a", ".so", ".dll", ".dylib", ".profraw", ".profdata", ".pdb"}
LICENSE = re.compile(r"^(?:licen[cs]e|copying|copyright|notice|authors)(?:[._-].*)?$", re.I)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def package(root, destination, report):
    root, destination = root.resolve(), destination.resolve()
    data = json.loads(report.read_text())
    source = root / "src"
    if not source.is_dir():
        raise ValueError("Missing patched source checkout")
    licenses = []
    def include(info):
        name = PurePosixPath(info.name)
        if set(name.parts) & EXCLUDED or name.suffix.lower() in BINARY_SUFFIX:
            return None
        if not (info.isfile() or info.isdir() or info.issym() or info.islnk()):
            raise ValueError("Unexpected source archive member: " + info.name)
        if info.issym() or info.islnk():
            link = info.linkname
            resolved = posixpath.normpath(posixpath.join(posixpath.dirname(info.name), link)) if info.issym() else posixpath.normpath(link)
            if link.startswith("/") or resolved == ".." or resolved.startswith("../"):
                return None
        if info.isfile() and LICENSE.match(name.name):
            licenses.append(info.name)
        info.uid = info.gid = 0
        info.uname = info.gname = ""
        return info
    try:
        with tarfile.open(destination, "w:gz", compresslevel=3, dereference=False) as archive:
            archive.add(source, arcname="src", filter=include)
            if (root/"build").is_dir():
                archive.add(root/"build", arcname="build", filter=include)
            for relative in ("cores/cores.json", ".github/workflows/cores.yml",
                             "scripts/check_elf_pages.py"):
                archive.add(root/relative, arcname="recipe/"+relative, filter=include)
            for script in sorted((root/"scripts").glob("core_*.py")):
                archive.add(script, arcname="recipe/scripts/"+script.name, filter=include)
            archive.add(root/"scripts/native_core_candidates",
                        arcname="recipe/scripts/native_core_candidates", filter=include)
        if not any(path.startswith("src/") for path in licenses):
            raise ValueError("No license/notice file found in core sources; review required")
        size = destination.stat().st_size
        if not 0 < size < 2 * 1024**3:
            raise ValueError("Core source package exceeds GitHub release asset limit")
        data.update(source_sha256=digest(destination), source_size=size,
                    source_license_files=sorted(set(licenses)))
        report.write_text(json.dumps(data, indent=2)+"\n")
    except BaseException:
        destination.unlink(missing_ok=True)
        raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path.cwd())
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    package(args.root, args.output, args.report)
