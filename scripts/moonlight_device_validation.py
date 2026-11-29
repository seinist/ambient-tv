#!/usr/bin/env python3
"""Compare two redacted Moonlight diagnostic snapshots from the same real stream.

Optional high-speed camera CSV measurements are kept distinct from decoder telemetry.
No device connection or physical HDR/color measurement is inferred from this report.
"""
import argparse
import csv
import json
import math
from pathlib import Path
import re
import statistics

KEY = re.compile(r"(?:^| )([a-z][a-z0-9_]*)=")
BUCKETS_MS = (1, 2, 4, 8, 12, 16, 25, 33, 50, 75, 100, 250, 500, 1000, 2000, 5000, 10000)
HISTOGRAMS = ("assembly_hist", "release_hist", "presentation_hist", "input_oldest_hist", "input_latest_hist", "input_operation_hist")


def parse_snapshot(text):
    if not text.startswith("Moonlight diagnostics v2\n"):
        raise ValueError("Not a Moonlight diagnostic snapshot")
    fields = {}
    for line in text.splitlines()[1:]:
        matches = list(KEY.finditer(line))
        for index, match in enumerate(matches):
            name = match.group(1)
            if name in fields:
                raise ValueError(f"Duplicate snapshot field: {name}")
            end = matches[index + 1].start() if index + 1 < len(matches) else len(line)
            fields[name] = line[match.end():end].strip()
    return fields


def integer(snapshot, key):
    value = int(snapshot[key])
    if value < 0:
        raise ValueError(f"Negative counter: {key}")
    return value


def interval_histogram(before, after, field):
    def counts(snapshot):
        value = snapshot[field]
        if not value:
            return [0] * len(BUCKETS_MS)
        result = [int(x) for x in value.split(",")]
        if len(result) != len(BUCKETS_MS) or any(x < 0 for x in result):
            raise ValueError(f"Invalid histogram: {field}")
        return result
    delta = [y - x for x, y in zip(counts(before), counts(after))]
    if any(x < 0 for x in delta):
        raise ValueError(f"Histogram reset: {field}")
    total = sum(delta)
    target = total - total // 20
    running = 0
    p95 = None
    if total:
        for bound, count in zip(BUCKETS_MS, delta):
            running += count
            if running >= target:
                p95 = bound
                break
    return {"samples": total, "p95_upper_bound_ms": p95}


def compare(before, after, expected_hdr=None, minimum_seconds=60, expected_input_path=None):
    if not math.isfinite(minimum_seconds) or minimum_seconds <= 0:
        raise ValueError("Minimum interval must be positive")
    session = integer(before, "session_generation")
    if not session or session != integer(after, "session_generation"):
        raise ValueError("Snapshots must be from the same running stream generation")
    identity = before.get("measurement_id", "")
    if not re.fullmatch(r"[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}", identity) or identity != after.get("measurement_id"):
        raise ValueError("Snapshots must have the same process-independent measurement identity")
    for field in ("decoder_generation", "audio_generation"):
        generation = integer(before, field)
        if not generation or generation != integer(after, field):
            raise ValueError(f"Renderer generation changed or unavailable: {field}")
    if any(snapshot.get("hdr_pending") != "false" for snapshot in (before, after)):
        raise ValueError("HDR transition in progress")
    for field in ("decoder", "mime", "size", "fps", "hdr_signaled", "display_mode"):
        if not before[field] or before[field] != after[field]:
            raise ValueError(f"Stream profile changed during measurement: {field}")
    elapsed = (integer(after, "sample_ns") - integer(before, "sample_ns")) / 1e9
    if elapsed < minimum_seconds:
        raise ValueError(f"Measurement interval too short: {elapsed:.3f}s")
    deltas = {}
    for field in ("received", "missing", "released", "dropped", "presented", "underruns", "dropped_samples"):
        delta = integer(after, field) - integer(before, field)
        if delta < 0:
            raise ValueError(f"Counter reset during measurement: {field}")
        deltas[field] = delta
    if not deltas["received"]:
        raise ValueError("No received video frames during measurement")
    split_fields = ("input_rejected", "output_discarded", "decoder_render_callbacks")
    split_deltas = None
    if any(field in snapshot for snapshot in (before, after) for field in split_fields):
        if not all(field in snapshot for snapshot in (before, after) for field in split_fields):
            raise ValueError("Incomplete decoder-specific counters")
        split_deltas = {field: integer(after, field) - integer(before, field) for field in split_fields}
        if any(value < 0 for value in split_deltas.values()):
            raise ValueError("Decoder-specific counter reset")
    discard_fraction = None
    callback_fps = None
    if split_deltas is not None:
        discarded = split_deltas["output_discarded"]
        denominator = discarded + deltas["released"]
        discard_fraction = discarded / denominator if denominator else None
        if integer(before, "decoder_render_callbacks") > 0:
            callback_fps = split_deltas["decoder_render_callbacks"] / elapsed
    elif integer(before, "presented") > 0:
        # Legacy reports have session-wide callbacks only; no generation-scoped proof.
        callback_fps = deltas["presented"] / elapsed
    # Optional fields preserve compatibility with older v2 diagnostic snapshots.
    copy_fields = ("native_direct_pictures", "native_array_fallback_pictures", "legacy_array_pictures")
    input_path = before.get("compressed_input_path")
    block_capability = before.get("linear_block_copy_free_compatible")
    if expected_input_path and any(snapshot.get("compressed_input_path") != expected_input_path for snapshot in (before, after)):
        raise ValueError(f"Expected active input path {expected_input_path}, not fallback or unknown")
    copy_deltas = None
    if any(field in snapshot for snapshot in (before, after) for field in copy_fields):
        if not all(field in snapshot for snapshot in (before, after) for field in copy_fields):
            raise ValueError("Incomplete compressed input counters")
        if input_path != after.get("compressed_input_path") or block_capability != after.get("linear_block_copy_free_compatible"):
            raise ValueError("Compressed input path or capability changed during measurement")
        copy_deltas = {field: integer(after, field) - integer(before, field) for field in copy_fields}
        if any(value < 0 for value in copy_deltas.values()):
            raise ValueError("Compressed input counter reset")
    evidence = None
    if expected_hdr:
        def color_evidence(snapshot):
            if expected_hdr == "hdr10":
                if (snapshot.get("hdr_signaled") == "false" or
                        snapshot.get("display_hdr10_capable") == "false" or
                        snapshot.get("decoder_hdr_evidence") == "mismatch"):
                    return False
                if (snapshot.get("hdr_signaled") == "true" and
                        snapshot.get("display_hdr10_capable") == "true" and
                        snapshot.get("decoder_hdr_evidence") == "confirmed" and
                        snapshot.get("hdr_negotiated") == "true" and snapshot.get("hdr_configured") == "true"):
                    return True
            else:
                if snapshot.get("hdr_signaled") == "true" or snapshot.get("color_transfer") in {"6", "7"}:
                    return False
                if snapshot.get("hdr_signaled") == "false" and snapshot.get("color_transfer") in {"1", "3"}:
                    return True
            return None
        observations = [color_evidence(snapshot) for snapshot in (before, after)]
        evidence = False if False in observations else True if all(value is True for value in observations) else None
    return {
        "elapsed_seconds": elapsed,
        "profile": {field: after[field] for field in ("decoder", "mime", "size", "fps", "display_mode")},
        "counter_deltas": deltas,
        "compressed_input": {
            "path": input_path if input_path not in (None, "unknown") else None,
            "linear_block_copy_free_compatible": {"true": True, "false": False}.get(block_capability),
            "picture_copy_counts": copy_deltas,
            "end_to_end_zero_copy": "not established",
        },
        "released_fps": deltas["released"] / elapsed,
        # Backwards-compatible key: this is a codec callback, not a physical present.
        "presented_fps": callback_fps,
        "decoder_observations": {
            "counter_deltas": split_deltas,
            "output_discard_fraction": discard_fraction,
            "render_callback_fps": callback_fps,
            "callback_scope": "decoder_generation" if split_deltas is not None else "legacy_session",
            "physical_display_drops": None,
        },
        "missing_frame_fraction": deltas["missing"] / (deltas["received"] + deltas["missing"]),
        "interval_latency": {field: interval_histogram(before, after, field) for field in HISTOGRAMS},
        "latest_decoder_telemetry": {
            field: None if after.get(field) in (None, "null") else after[field]
            for field in ("assembly_p95_ms", "release_p95_ms", "presentation_p95_ms",
                          "rtt_ms", "rtt_variance_ms", "input_dispatch_p95_ms", "queue_ms")
        },
        "expected_hdr": expected_hdr,
        "decoder_and_display_capability_evidence": evidence,
        "physical_hdr_and_color_validation": "not established by snapshots",
        "input_to_photon": None,
    }


def camera_latency(csv_text, camera_fps):
    if not math.isfinite(camera_fps) or camera_fps <= 0:
        raise ValueError("Camera FPS must be positive")
    reader = csv.DictReader(csv_text.splitlines())
    if not reader.fieldnames or not {"input_frame", "presented_frame"} <= set(reader.fieldnames):
        raise ValueError("Camera CSV requires input_frame,presented_frame")
    durations = []
    for row in reader:
        start, end = int(row["input_frame"]), int(row["presented_frame"])
        if start < 0 or end < start:
            raise ValueError("Invalid measured frame indices")
        durations.append((end - start) * 1000 / camera_fps)
    if not durations:
        raise ValueError("No measured camera events")
    values = sorted(durations)
    return {
        "method": "externally measured camera frame indices supplied by operator",
        "camera_fps": camera_fps,
        "camera_frame_resolution_ms": 1000 / camera_fps,
        "samples": len(values),
        "minimum_30_samples": len(values) >= 30,
        "median_ms": statistics.median(values),
        "p95_ms": values[math.ceil(.95 * len(values)) - 1],
        "min_ms": values[0],
        "max_ms": values[-1],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--expected-hdr", choices=("sdr", "hdr10"))
    parser.add_argument("--expected-input-path", choices=("codec_input_buffer", "linear_block"))
    parser.add_argument("--minimum-seconds", type=float, default=60)
    parser.add_argument("--camera-csv", type=Path)
    parser.add_argument("--camera-fps", type=float)
    args = parser.parse_args()
    if (args.camera_csv is None) != (args.camera_fps is None):
        parser.error("--camera-csv and --camera-fps must be supplied together")
    try:
        report = compare(parse_snapshot(args.before.read_text()), parse_snapshot(args.after.read_text()),
                         args.expected_hdr, args.minimum_seconds, args.expected_input_path)
        if args.camera_csv:
            report["input_to_photon"] = camera_latency(args.camera_csv.read_text(), args.camera_fps)
        print(json.dumps(report, indent=2, allow_nan=False))
    except (OSError, KeyError, ValueError) as error:
        parser.exit(1, f"Invalid measurement: {error}\n")


if __name__ == "__main__":
    main()
