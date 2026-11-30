#!/usr/bin/env python3
"""Make a test-only HEVC frame-coded Picture Timing fixture.

The source is a real x265-coded woven 128x96 image with field_seq_flag=0,
frame_field_info_present_flag=1 and pic_struct=3 or 4. x265 marks its
source scan type progressive; change the VPS/SPS PTL source flags and the
explicit SEI source_scan_type consistently to interlaced. The picture remains
frame-coded; no VCL, picture payload or production decoder is changed.
"""
import re
import sys
from pathlib import Path


def unescape(data):
    out = bytearray()
    zeros = 0
    for b in data:
        if zeros >= 2 and b == 3:
            zeros = 0
            continue
        out.append(b)
        zeros = zeros + 1 if b == 0 else 0
    return out


def escape(data):
    out = bytearray()
    zeros = 0
    for b in data:
        if zeros >= 2 and b <= 3:
            out.append(3)
            zeros = 0
        out.append(b)
        zeros = zeros + 1 if b == 0 else 0
    return out


def extended(data, pos):
    value = 0
    while pos < len(data):
        b = data[pos]
        pos += 1
        value += b
        if b != 255:
            return value, pos
    raise ValueError("truncated SEI")


raw = Path(sys.argv[1]).read_bytes()
want = int(sys.argv[3])
assert want in (3, 4)
parts = re.split(rb"(\x00\x00(?:\x00)?\x01)", raw)
assert not parts[0]
found = 0
parameter_sets = set()
for i in range(2, len(parts), 2):
    nal = parts[i]
    if len(nal) < 3:
        continue
    kind = (nal[0] >> 1) & 63
    if kind in (32, 33):
        rbsp = unescape(nal[2:])
        # PTL starts at bit 32 in VPS and bit 8 in SPS; the source
        # flags follow the first 40 PTL bits (profile + compatibility).
        at = 9 if kind == 32 else 6
        assert len(rbsp) > at and rbsp[at] & 0xc0 == 0x80
        rbsp[at] = (rbsp[at] & 0x3f) | 0x40
        parts[i] = nal[:2] + escape(rbsp)
        parameter_sets.add(kind)
        continue
    if kind != 39:
        continue
    rbsp = unescape(nal[2:])
    pos = 0
    changed = False
    while pos < len(rbsp) and rbsp[pos:] != b"\x80":
        kind, pos = extended(rbsp, pos)
        size, pos = extended(rbsp, pos)
        assert pos + size <= len(rbsp)
        if kind == 1:
            assert size and rbsp[pos] >> 4 == want
            assert (rbsp[pos] >> 1) & 7 == 2  # progressive, not duplicate
            rbsp[pos] &= ~4  # source_scan_type 01 -> 00
            found += 1
            changed = True
        pos += size
    if changed:
        parts[i] = nal[:2] + escape(rbsp)
assert found == 1 and parameter_sets == {32, 33}
Path(sys.argv[2]).write_bytes(b"".join(parts))
