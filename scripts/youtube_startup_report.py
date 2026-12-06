#!/usr/bin/env python3
"""Summarize YouTube startup diagnostics without mixing different frame evidence.

Use one non-overlapping capture file per device boot/test run. No raw log messages,
video IDs, URLs or launch IDs are printed. Missing evidence is not a zero latency.
"""
import argparse
from collections import defaultdict
import math
from pathlib import Path
import re
import statistics

TRACE = re.compile(
    r"\brenderer=(youtube(?:-media3|-vlc|-mpv)?) stage=([a-z0-9_]+) "
    r"open=([0-9]+) elapsed_ms=([0-9]+)(?=\s|$)"
)
VISUAL = re.compile(
    r"\bYOUTUBE_STARTUP_SURFACE_MOTION trace_ns=([0-9]+) "
    r"elapsed_upper_bound_ms=([0-9]+) backend=(media3|vlc|mpv) "
    r"output=(media3|vlc|mediacodec_embed|gpu|gpu-next_/_Vulkan|gpu-next_/_OpenGL) "
    r"composed_motion_verified=true(?=\s|$)"
)
METRICS = {
    ("youtube", "source_published"): "source_published_ms",
    ("youtube-media3", "first_frame_callback"): "media3_first_frame_callback_ms",
    ("youtube-vlc", "first_picture_observed"): "vlc_displayed_counter_observed_ms",
    ("youtube-mpv", "native_playback_restart"): "mpv_decoder_restart_ms",
}
OUTPUTS = {
    "media3": {"media3"},
    "vlc": {"vlc"},
    "mpv": {"mediacodec_embed", "gpu", "gpu-next_/_Vulkan", "gpu-next_/_OpenGL"},
}


def parse_capture(lines):
    """Deduplicate by immutable launch; keep unlike evidence in separate groups."""
    stages = {}
    visual = defaultdict(set)
    for line in lines:
        if match := TRACE.search(line):
            renderer, stage, launch, elapsed = match.groups()
            metric = METRICS.get((renderer, stage))
            if metric and int(launch) > 0:
                key = (int(launch), metric)
                value = int(elapsed)
                # Reopen/fallback events can repeat. The earliest observation per
                # renderer and launch is the relevant startup stage.
                stages[key] = min(stages.get(key, value), value)
        if match := VISUAL.search(line):
            launch, elapsed, backend, output = match.groups()
            if int(launch) > 0 and output in OUTPUTS[backend]:
                visual[int(launch)].add((backend, output, int(elapsed)))

    groups = defaultdict(list)
    for (_, metric), elapsed in stages.items():
        groups[metric].append(elapsed)
    ambiguous = 0
    for observations in visual.values():
        # Identical duplicate lines (instrument stream + logcat) are harmless;
        # contradictory visual evidence is not silently selected as the fastest.
        if len(observations) != 1:
            ambiguous += 1
            continue
        backend, output, elapsed = next(iter(observations))
        groups[f"surface_motion_upper_bound_ms/{backend}/{output}"].append(elapsed)
    return dict(groups), ambiguous


def summarize(values):
    if not values:
        raise ValueError("No observations")
    ordered = sorted(values)
    return len(ordered), statistics.median(ordered), ordered[math.ceil(0.95 * len(ordered)) - 1]


def collect(paths):
    groups = defaultdict(list)
    ambiguous = 0
    for path in paths:
        with Path(path).open(encoding="utf-8", errors="replace") as stream:
            captured, rejected = parse_capture(stream)
        ambiguous += rejected
        for metric, values in captured.items():
            groups[metric].extend(values)
    return dict(groups), ambiguous


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("captures", nargs="+", type=Path)
    args = parser.parse_args()
    groups, ambiguous = collect(args.captures)
    print("metric\tn\tp50_ms\tp95_ms")
    for metric, values in sorted(groups.items()):
        n, p50, p95 = summarize(values)
        print(f"{metric}\t{n}\t{p50:g}\t{p95:g}")
    print(f"ambiguous_visual_launches={ambiguous}")
    print("Missing evidence omitted; decoder restart and surface motion are not first-display timestamps.")
    if not groups:
        parser.exit(2, "No supported startup evidence found\n")


if __name__ == "__main__":
    main()
