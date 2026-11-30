#!/usr/bin/env python3
"""Fails unless every PT_LOAD segment of the given ELF libraries is aligned to at least 16 KiB
(the page size of newer Android devices). Usage: check_elf_pages.py lib.so [...]"""
import struct
import sys

MIN_ALIGN = 16384
PROGRAM_HEADER_BATCH_BYTES = 16384


def load_alignments(path):
    with open(path, "rb") as f:
        return stream_load_alignments(f, path)


def read_up_to(f, size):
    """Fill a bounded read even when the caller's seekable stream returns short reads."""
    first = f.read(size)
    if len(first) == size or not first:
        return first
    result = bytearray(first)
    while len(result) < size:
        chunk = f.read(size - len(result))
        if not chunk:
            break
        result.extend(chunk)
    return result


def stream_load_alignments(f, path):
    """Read ELF headers from a caller-owned seekable stream without reopening its path."""
    # Read only ELF/program headers. Large emulator DSOs do not need to be
    # allocated again just to verify segment boundaries.
    f.seek(0, 2)
    file_size = f.tell()
    f.seek(0)
    header = read_up_to(f, 64)
    if len(header) < 52 or header[:4] != b"\x7fELF" or header[4] not in (1, 2) or header[5] not in (1, 2) or header[6] != 1:
        raise ValueError(f"{path}: invalid ELF identification")
    is64 = header[4] == 2
    endian = "<" if header[5] == 1 else ">"
    header_size, entry_size = (64, 56) if is64 else (52, 32)
    if len(header) < header_size:
        raise ValueError(f"{path}: truncated ELF header")
    if is64:
        phoff, = struct.unpack_from(endian + "Q", header, 0x20)
        phentsize, phnum = struct.unpack_from(endian + "HH", header, 0x36)
    else:
        phoff, = struct.unpack_from(endian + "I", header, 0x1C)
        phentsize, phnum = struct.unpack_from(endian + "HH", header, 0x2A)
    if (phentsize != entry_size or not phnum or phnum == 0xffff or
            phoff < header_size or phoff + phentsize * phnum > file_size):
        raise ValueError(f"{path}: invalid ELF program header table")
    f.seek(phoff)
    result = []
    found_nonempty_load = False
    # The Android loader rounds the end up to a page. Use the same
    # representable address ceiling as the app's signed Long parser.
    max_page_end = ((1 << (63 if is64 else 32)) - 1) & -MIN_ALIGN
    # Decode fixed-size headers in bounded blocks, not one Python read per
    # entry. The final partial batch is validated just like the first.
    decoder = struct.Struct(endian + ("IIQQQQQQ" if is64 else "IIIIIIII"))
    batch_entries = PROGRAM_HEADER_BATCH_BYTES // phentsize
    remaining = phnum
    while remaining:
        count = min(batch_entries, remaining)
        block = read_up_to(f, count * phentsize)
        if len(block) != count * phentsize:
            raise ValueError(f"{path}: truncated ELF program header")
        remaining -= count
        for entry in decoder.iter_unpack(block):
            if is64:
                p_type, _, offset, vaddr, _, filesz, memsz, align = entry
            else:
                p_type, offset, vaddr, _, filesz, memsz, _, align = entry
            if p_type != 1:
                continue
            if (offset > file_size or filesz > file_size - offset or filesz > memsz or
                    vaddr > max_page_end or memsz > max_page_end - vaddr):
                raise ValueError(f"{path}: invalid PT_LOAD file/memory bounds")
            if (is64 and align >= 1 << 63) or (align > 1 and (align & (align - 1) or (offset - vaddr) % align)):
                raise ValueError(f"{path}: invalid PT_LOAD alignment/congruence")
            found_nonempty_load |= memsz > 0
            result.append(align)
    return result if found_nonempty_load else []

def main(paths):
    if not paths:
        print("No ELF libraries supplied", file=sys.stderr)
        return 1
    bad = False
    for path in paths:
        try:
            aligns = load_alignments(path)
        except (ValueError, OSError) as exc:
            print(exc, file=sys.stderr)
            bad = True
            continue
        low = [a for a in aligns if a < MIN_ALIGN]
        print(f"{path}: PT_LOAD align {sorted(set(aligns))}{' (too small)' if low else ''}")
        bad |= bool(low) or not aligns
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
