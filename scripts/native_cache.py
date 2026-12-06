#!/usr/bin/env python3
"""Retention for disposable, source/toolchain-keyed VLC build trees."""
import argparse
import fcntl
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
from dataclasses import dataclass

GIB = 1024 ** 3
PATTERN = re.compile(r"libvlcjni(-ahb-experimental)?-[0-9a-f]{16}-[0-9a-f]{16}")
LOCK = "vlc-build.lock"
STAMP = ".ambient-cache-last-used"
PROTECTED = ".vlc-cache-protected"


@dataclass(frozen=True)
class Entry:
    path: Path
    family: str
    used: int
    size: int


def mountpoints():
    # rmtree does not follow symlinks, but it does cross bind mounts.
    # Linux build hosts expose every mount in this namespace here.
    with open("/proc/self/mountinfo", encoding="utf-8", errors="surrogateescape") as f:
        return [Path(re.sub(r"\\([0-7]{3})", lambda m: chr(int(m[1], 8)),
                            line.split()[4])) for line in f]


def allocated(path):
    out = subprocess.check_output(
        ["du", "-s", "-x", "-B1", "--", str(path)], text=True)
    return int(out.split("\t", 1)[0])


def scan(root, report=False):
    mounts = mountpoints()
    entries = []
    for path in sorted(root.iterdir()):
        if path.is_symlink() or not path.is_dir():
            continue
        match = PATTERN.fullmatch(path.name)
        mounted = any(p == path or path in p.parents for p in mounts)
        if mounted:
            print(f"Protected mount: {path.name}", file=sys.stderr)
            continue
        marker = root / PROTECTED / path.name
        if marker.exists() or marker.is_symlink():
            if report:
                print(f"{allocated(path) / GIB:9.2f} GiB  {path.name}  [caller-owned]")
            continue
        if not match and not report:
            continue
        size = allocated(path)
        stamp = path / STAMP
        used = (stamp.stat().st_mtime_ns if not stamp.is_symlink() and stamp.is_file()
                else path.stat().st_mtime_ns)
        family = ("experimental" if match.group(1) else "legacy") if match else ""
        if report:
            print(f"{size / GIB:9.2f} GiB  {path.name}  "
                  f"[{family or 'unmanaged'}]")
        if match:
            entries.append(Entry(path, family, used, size))
    return entries


def plan(entries, active, keep, budget, purge=False):
    # The active directory is reserved even before its first clone.
    # Never evict the newest entry of either family for a soft size cap.
    protected = {active} if active else set()
    retained = set()
    for family in ("experimental", "legacy"):
        group = sorted((e for e in entries if e.family == family),
                       key=lambda e: (e.used, e.path.name), reverse=True)
        has_active = bool(active and PATTERN.fullmatch(active.name)
                          and ("experimental" if "-ahb-experimental-" in active.name
                               else "legacy") == family)
        if has_active:
            retained.add(active)
        for e in group:
            if len([p for p in retained if
                    ("experimental" if "-ahb-experimental-" in p.name else "legacy")
                    == family]) < keep:
                retained.add(e.path)
        if group and not has_active:
            protected.add(group[0].path)
    if purge:
        return [e for e in entries if e.path != active]
    victims = [e for e in entries if e.path not in retained and e.path not in protected]
    remaining = sum(e.size for e in entries if e not in victims)
    for e in sorted(entries, key=lambda e: (e.used, e.path.name)):
        if remaining <= budget:
            break
        if e.path not in protected and e not in victims:
            victims.append(e)
            remaining -= e.size
    return victims


def lock_root(root, inherited):
    path = root / LOCK
    flags = os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW
    fd = os.open(path, flags, 0o600) if inherited is None else inherited
    info = os.fstat(fd)
    named = path.lstat()
    if not stat.S_ISREG(info.st_mode) or (info.st_dev, info.st_ino) != (
            named.st_dev, named.st_ino):
        raise ValueError("Invalid native cache lock")
    fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    return fd


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["status", "prune", "protect"])
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--keep", type=int,
                        default=os.environ.get("AMBIENT_NATIVE_CACHE_KEEP", "2"))
    parser.add_argument("--max-gib", type=int,
                        default=os.environ.get("AMBIENT_NATIVE_CACHE_MAX_GIB", "50"))
    parser.add_argument("--active", type=Path)
    parser.add_argument("--lock-fd", type=int)
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--all", action="store_true", help="Remove all managed VLC trees")
    args = parser.parse_args()
    if args.keep < 1 or args.max_gib < 1:
        parser.error("keep and max-gib must be positive")
    if args.command == "status" and (args.all or args.dry_run or args.active):
        parser.error("status does not accept cleanup options")
    root = args.root.absolute()
    if not root.exists() and not root.is_symlink():
        print("No native cache")
        return 0
    if root.is_symlink() or not root.is_dir():
        raise ValueError("Refusing non-directory or symlink cache root")
    root = root.resolve()
    active = args.active.resolve() if args.active else None
    if args.command == "protect":
        if active is None:
            parser.error("protect requires --active")
        if active.parent != root or not PATTERN.fullmatch(active.name):
            return 0  # non-managed explicit roots need no marker
    elif active and (active.parent != root or not PATTERN.fullmatch(active.name)):
        raise ValueError("Active path is not a managed VLC tree")
    fd = lock_root(root, args.lock_fd)
    try:
        if args.command == "protect":
            registry = root / PROTECTED
            if registry.is_symlink():
                raise ValueError("Invalid cache protection registry")
            registry.mkdir(exist_ok=True)
            marker = registry / active.name
            if not marker.exists() and not marker.is_symlink():
                marker.touch(exist_ok=False)
            return 0
        if (root / PROTECTED).is_symlink():
            raise ValueError("Invalid cache protection registry")
        entries = scan(root, report=args.command == "status")
        total = sum(e.size for e in entries)
        print(f"Managed VLC trees: {len(entries)}, {total / GIB:.2f} GiB "
              f"(target {args.max_gib} GiB)")
        if args.command == "status":
            return 0
        victims = plan(entries, active, args.keep, args.max_gib * GIB, args.all)
        removed = 0
        for e in victims:
            print(f"{'Would remove' if args.dry_run else 'Removing'} "
                  f"{e.path.name} ({e.size / GIB:.2f} GiB)", flush=True)
            if not args.dry_run:
                # Recheck mount and path type immediately before removal.
                if e.path.is_symlink() or not e.path.is_dir() or any(
                        p == e.path or e.path in p.parents for p in mountpoints()):
                    raise ValueError(f"Cache path changed: {e.path}")
                shutil.rmtree(e.path)
            removed += e.size
        print(f"{'Would reclaim' if args.dry_run else 'Removed'} "
              f"approximately {removed / GIB:.2f} GiB")
        if total - removed > args.max_gib * GIB:
            print("Soft limit exceeded: protected build trees retained.", file=sys.stderr)
        return 0
    finally:
        # Never unlock a descriptor inherited from the running build.
        if args.lock_fd is None:
            os.close(fd)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except BlockingIOError:
        sys.exit("VLC build/cache operation in progress; no cleanup performed.")
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        sys.exit(f"Native cache: {exc}")
