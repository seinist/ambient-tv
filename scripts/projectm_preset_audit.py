#!/usr/bin/env python3
"""Runs the projectM preset audit (native/ambientprojectm/tests/preset_audit.cpp) over a whole
preset pack, resumably and crash-tolerant: a preset that crashes or hangs the renderer is
recorded as such and the run continues with the next one.

usage: projectm_preset_audit.py <audit-binary> <preset-root> <texture-dir> <out.tsv>
       [--timeout S] [--size WxH] [--frames N] [--only list.txt]
Environment for Mesa: EGL_PLATFORM=surfaceless LIBGL_ALWAYS_SOFTWARE=1 (set here if unset).
"""
import argparse
import os
from pathlib import Path
import selectors
import subprocess
import sys
import tempfile


def presets(root):
    return sorted(str(p.relative_to(root)) for p in Path(root).rglob("*.milk") if ".git" not in p.parts)


def done(out):
    if not out.exists():
        return set()
    return {line.split("\t", 1)[0] for line in out.read_text().splitlines() if "\t" in line}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("binary")
    parser.add_argument("root")
    parser.add_argument("textures")
    parser.add_argument("out", type=Path)
    parser.add_argument("--timeout", type=float, default=60, help="seconds for one preset")
    parser.add_argument("--size", default="480x270")
    parser.add_argument("--frames", type=int, default=24)
    parser.add_argument("--only", type=Path, help="file listing the presets to audit (default: the whole pack)")
    args = parser.parse_args()
    wanted = set(args.only.read_text().splitlines()) - {""} if args.only else None
    env = dict(os.environ)
    env.setdefault("EGL_PLATFORM", "surfaceless")
    env.setdefault("LIBGL_ALWAYS_SOFTWARE", "1")
    width, height = args.size.split("x")
    while True:
        pending = [p for p in presets(args.root) if p not in done(args.out) and (wanted is None or p in wanted)]
        if not pending:
            break
        with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as listing:
            listing.write("\n".join(pending) + "\n")
        current = None
        # Bounded per batch: every preset is announced on stderr before it is loaded.
        process = subprocess.Popen([args.binary, args.root, args.textures, listing.name, str(args.out),
                                    width, height, str(args.frames)], stderr=subprocess.PIPE, text=True, env=env)
        selector = selectors.DefaultSelector()
        selector.register(process.stderr, selectors.EVENT_READ)
        hung = False
        while process.poll() is None:
            if not selector.select(timeout=args.timeout):
                process.kill()
                hung = True
                break
            line = process.stderr.readline()
            if line.startswith("AUDIT "):
                current = line[6:].rstrip("\n")
        process.wait()
        os.unlink(listing.name)
        if process.returncode == 0 and not hung:
            continue
        if current is None or current in done(args.out):
            sys.exit(f"Audit failed without a preset to blame (exit {process.returncode})")
        status = "hang" if hung else f"crash{-process.returncode if process.returncode < 0 else process.returncode}"
        with args.out.open("a") as out:
            out.write(f"{current}\t{status}\t0\t0\t0\t0\t0\t0\n")
        print(f"{status}: {current}", file=sys.stderr, flush=True)
    print(f"Audited {len(done(args.out))} presets into {args.out}")


if __name__ == "__main__":
    main()
