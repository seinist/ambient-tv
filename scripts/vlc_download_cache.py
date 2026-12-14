#!/usr/bin/env python3
"""Share only contrib source archives verified by pinned VLC SHA512SUMS."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import stat
import sys
import tempfile

import native_cache

DIGEST = re.compile(r"[0-9a-f]{128}")
BASENAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._+-]*")


def expected_archives(recipes):
    names = {}
    for manifest in sorted(recipes.glob("*/SHA512SUMS")):
        if manifest.is_symlink() or not manifest.is_file():
            continue
        for line in manifest.read_text(encoding="utf-8").splitlines():
            parts = line.split(maxsplit=1)
            if len(parts) != 2:
                continue
            digest, name = parts[0].lower(), parts[1].removeprefix("*")
            if DIGEST.fullmatch(digest) and BASENAME.fullmatch(name):
                names.setdefault(name, set()).add(digest)
    return {name: next(iter(values)) for name, values in names.items()
            if len(values) == 1}


def regular(path):
    try:
        info = path.lstat()
        return info if stat.S_ISREG(info.st_mode) else None
    except FileNotFoundError:
        return None


def verified_copy(source, destination, expected, limit):
    """Atomically publish a private copy only after checking its actual bytes."""
    if destination.exists() or destination.is_symlink():
        return False
    fd = os.open(source, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    tmp = None
    try:
        with os.fdopen(fd, "rb") as src:
            if not stat.S_ISREG(os.fstat(src.fileno()).st_mode):
                return False
            digest = hashlib.sha512()
            size = 0
            with tempfile.NamedTemporaryFile(dir=destination.parent,
                                             prefix=".archive-", delete=False) as out:
                tmp = Path(out.name)
                for chunk in iter(lambda: src.read(1024 * 1024), b""):
                    size += len(chunk)
                    if size > limit:
                        return False
                    digest.update(chunk)
                    out.write(chunk)
            if digest.hexdigest() != expected:
                return False
            os.link(tmp, destination, follow_symlinks=False)
            return True
    finally:
        if tmp is not None:
            tmp.unlink(missing_ok=True)


def trim(pool, budget, reserve=0):
    entries = []
    for path in pool.iterdir():
        info = regular(path)
        if info is None:
            continue
        if path.name.startswith(".archive-"):
            path.unlink()
        elif DIGEST.fullmatch(path.name):
            entries.append((info.st_mtime_ns, path, info.st_size))
    total = sum(size for _, _, size in entries)
    for _, path, size in sorted(entries):
        if total + reserve <= budget:
            break
        path.unlink()
        total -= size


def transfer(command, recipes, tarballs, pool, budget):
    if recipes.is_symlink() or not recipes.is_dir():
        raise ValueError("Invalid contrib recipes directory")
    if tarballs.is_symlink() or pool.is_symlink():
        raise ValueError("Refusing symlinked archive directories")
    if command == "seed" and not pool.exists():
        return
    if command == "publish" and not tarballs.is_dir():
        return
    pool.mkdir(exist_ok=True)
    tarballs.mkdir(exist_ok=True)
    trim(pool, budget)
    count = 0
    for name, digest in sorted(expected_archives(recipes).items()):
        local, cached = tarballs / name, pool / digest
        if command == "seed":
            if regular(cached) is None or local.exists() or local.is_symlink():
                continue
            if verified_copy(cached, local, digest, budget):
                os.utime(cached, None, follow_symlinks=False)
                count += 1
            else:
                cached.unlink()
        else:
            info = regular(local)
            if info is None or info.st_size > budget:
                continue
            if cached.exists() or cached.is_symlink():
                continue
            trim(pool, budget, info.st_size)
            if verified_copy(local, cached, digest, info.st_size):
                count += 1
    print(f"VLC verified download cache: {command} {count} archive(s)")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["seed", "publish"])
    parser.add_argument("--root", required=True, type=Path)
    parser.add_argument("--active", required=True, type=Path)
    parser.add_argument("--lock-fd", required=True, type=int)
    args = parser.parse_args()
    max_gib = int(os.environ.get("AMBIENT_NATIVE_DOWNLOAD_MAX_GIB", "5"))
    if max_gib < 1:
        raise ValueError("Download cache limit must be positive")
    if args.root.is_symlink():
        raise ValueError("Refusing symlinked native root")
    root, active = args.root.resolve(), args.active.resolve()
    if active.parent != root or not native_cache.PATTERN.fullmatch(active.name):
        raise ValueError("Archive cache requires a default VLC root")
    native_cache.lock_root(root, args.lock_fd)
    contrib = active / "vlc" / "contrib"
    pool = root / "vlc-downloads"
    if contrib.resolve() != contrib or pool.resolve() != pool:
        raise ValueError("Refusing redirected archive directories")
    if any(p == pool or pool in p.parents for p in native_cache.mountpoints()):
        raise ValueError("Refusing mounted shared archive directory")
    transfer(args.command, contrib / "src", contrib / "tarballs",
             pool, max_gib * native_cache.GIB)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as exc:
        sys.exit(f"VLC download cache: {exc}")
