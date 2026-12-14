#!/usr/bin/env python3
"""Verify 16-KiB Android ELF LOAD alignment without relying on GNU awk.

Pass a path to the NDK llvm-readelf executable followed by one or more .so files.
Fail closed if a binary has no LOAD segments or if readelf exits with an error.
"""
from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path


LOAD = re.compile(r"^\s*LOAD(?:\s|$)")
NUMBER = re.compile(r"(?:0[xX][0-9A-Fa-f]+|[0-9]+)")
MIN_ALIGNMENT = 16 * 1024


def load_segments(program_headers: str) -> list[tuple[int, int, int]]:
    """Return (offset, virtual address, alignment) for every wide LOAD row."""
    result: list[tuple[int, int, int]] = []
    for line in program_headers.splitlines():
        if not LOAD.match(line):
            continue
        fields = line.split()
        # Type, five numeric fields, optional R/W/E flags, alignment.
        numbers = fields[1:6] + fields[-1:]
        if (len(fields) < 7 or not all(NUMBER.fullmatch(x) for x in numbers)
                or any(not re.fullmatch(r"[RWE]+", x) for x in fields[6:-1])):
            return []  # Never silently ignore a malformed LOAD row.
        offset, address, _, _, _, alignment = (
            int(x, 16 if x.lower().startswith("0x") else 10) for x in numbers
        )
        result.append((offset, address, alignment))
    return result


def alignments(program_headers: str) -> list[int]:
    return [alignment for _, _, alignment in load_segments(program_headers)]


def validate(program_headers: str) -> bool:
    segments = load_segments(program_headers)
    return bool(segments) and all(
        alignment >= MIN_ALIGNMENT
        and alignment & (alignment - 1) == 0
        and offset % alignment == address % alignment
        for offset, address, alignment in segments
    )


def main(argv: list[str]) -> int:
    if len(argv) < 3:
        print("Usage: check_elf_page_alignment.py /path/to/llvm-readelf lib.so [lib.so ...]", file=sys.stderr)
        return 2
    readelf = argv[1]
    bad = False
    for filename in argv[2:]:
        lib = Path(filename)
        if not lib.is_file():
            print(f"ERROR: missing native library: {lib}", file=sys.stderr)
            bad = True
            continue
        try:
            command = subprocess.run(
                [readelf, "--program-headers", "--wide", str(lib)],
                check=True, capture_output=True, text=True,
            )
        except (subprocess.CalledProcessError, OSError) as error:
            print(f"ERROR: llvm-readelf failed for {lib}: {error}", file=sys.stderr)
            bad = True
            continue
        values = alignments(command.stdout)
        if not validate(command.stdout):
            print(f"ERROR: {lib}: LOAD alignments {values!r}; require power-of-two >= {MIN_ALIGNMENT} and congruent offset/address", file=sys.stderr)
            bad = True
        else:
            print(f"OK: {lib}: LOAD alignments {values!r}")
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
