#!/usr/bin/env python3
"""Generate independently decoded, exact NV12 field reference for renderaudit.

Use a short, zero-start, constant-rate SDR interlaced test clip. No device
qualification is inferred from this file; actual GPU plane comparison is
mandatory. Requires host ffmpeg and ffprobe.
"""
import argparse
from fractions import Fraction
import json
from pathlib import Path
import re
import subprocess


def generate(source: Path) -> str:
    probe = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", "v:0", "-show_streams",
        "-show_frames", "-show_entries",
        "stream=time_base,pix_fmt:frame=best_effort_timestamp,interlaced_frame,top_field_first,repeat_pict,width,height,pix_fmt",
        "-of", "json", str(source),
    ]))
    stream, = probe["streams"]
    frames = probe.get("frames", [])
    if not 1 <= len(frames) <= 4096:
        raise ValueError("Reference must contain 1..4096 decoded pictures")
    w, h = frames[0]["width"], frames[0]["height"]
    if not (32 <= w <= 3840 and 32 <= h <= 2160 and w % 2 == 0 and h % 4 == 0):
        raise ValueError("Unsupported NV12 field geometry")
    tb = Fraction(stream["time_base"])
    expected = []
    for frame in frames:
        if (frame["width"], frame["height"]) != (w, h) or frame["pix_fmt"] != "yuv420p":
            raise ValueError("Reference requires unchanged 8-bit 4:2:0 geometry")
        if frame.get("interlaced_frame") != 1 or frame.get("repeat_pict") != 0:
            raise ValueError("Reference requires two coded fields per picture, without repeat")
        if frame.get("top_field_first") not in (0, 1):
            raise ValueError("Missing field order")
        pts = Fraction(int(frame["best_effort_timestamp"])) * tb * 1_000_000
        if pts.denominator != 1 or not 0 <= pts <= (2**63 - 1) // 1000:
            raise ValueError("PTS must round-trip exactly to MediaCodec microseconds")
        if expected and pts <= expected[-1][0]:
            raise ValueError("Duplicate or reordered display timestamps")
        expected.append((int(pts), "T" if frame["top_field_first"] else "B"))
    if expected[0][0] != 0:
        raise ValueError("Use a zero-start reference clip")
    result = subprocess.check_output([
        "ffmpeg", "-v", "error", "-hwaccel", "none", "-copyts", "-i", str(source),
        "-map", "0:v:0", "-an", "-sn", "-dn", "-c:v", "rawvideo", "-pix_fmt", "nv12",
        "-threads:v", "1", "-fps_mode", "passthrough", "-enc_time_base", "1:1000000",
        "-f", "framehash", "-hash", "sha256", "-",
    ], text=True)
    if "#tb 0: 1/1000000" not in result.splitlines():
        raise ValueError("Unexpected framehash time base")
    rows = [line.split(",") for line in result.splitlines() if not line.startswith("#") and line.strip()]
    if len(rows) != len(expected):
        raise ValueError("Frame count differs between independent decoder passes")
    output = [f"ambient-ahb-fields-v1 {w} {h} {len(rows)}"]
    for row, (pts, order) in zip(rows, expected):
        if len(row) != 6 or int(row[0]) != 0 or int(row[2]) != pts or int(row[4]) != w*h*3//2:
            raise ValueError("Unexpected framehash layout or timestamp")
        digest = row[5].strip()
        if not re.fullmatch(r"[0-9a-f]{64}", digest):
            raise ValueError("Invalid SHA-256 digest")
        output.append(f"{pts} {order} {digest}")
    return "\n".join(output) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    args.destination.write_text(generate(args.source), encoding="ascii")
