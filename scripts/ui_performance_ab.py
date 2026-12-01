#!/usr/bin/env python3
"""Strict host-side FrameMetrics A/A calibration and paired A/B comparison.

This is a partial UI gate, not physical-device or whole-programme qualification.
Input files are the raw ui-frames.csv files produced by UiPerformanceAudit.
"""
import argparse
import csv
import hashlib
import io
import json
import math
import re
import statistics
import sys
from pathlib import Path

MIN_PAIRS = 5
MIN_FRAMES = 20
FIELDS = ("total_ns", "layout_ns", "draw_ns", "delay_ns", "sync_ns", "command_ns", "swap_ns")
SCHEMA = 3
VSYNC_FIELDS = ("intended_vsync_ns", "actual_vsync_ns")


def need(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def percentile(values, fraction):
    return sorted(values)[math.ceil(len(values) * fraction) - 1]


def read_metrics(path):
    # Parse and hash the same immutable byte snapshot, not two separate file reads.
    raw = path.read_bytes()
    groups = {}
    first_vsync = last_vsync = None
    with io.StringIO(raw.decode("utf-8"), newline="") as source:
        rows = csv.DictReader(source)
        required = {"phase", "budget_ns", "dropped_reports", *FIELDS, *VSYNC_FIELDS}
        need(required <= set(rows.fieldnames or ()), f"Missing CSV columns: {path}")
        for row in rows:
            need(None not in row and all(row.get(key) is not None for key in required), f"Malformed CSV row: {path}")
            phase = row["phase"]
            need(bool(phase) and phase != "idle", f"Invalid phase: {path}")
            values = {key: int(row[key]) for key in required - {"phase"}}
            need(values["total_ns"] > 0 and values["budget_ns"] > 0, f"Invalid timing: {path}")
            need(values["dropped_reports"] == 0, f"Dropped FrameMetrics reports: {path}")
            need(all(values[key] >= 0 for key in FIELDS), f"Unavailable timing: {path}")
            timestamps = [values[key] for key in VSYNC_FIELDS]
            need(min(timestamps) > 0, f"Unavailable VSYNC timestamp: {path}")
            first_vsync = min(timestamps) if first_vsync is None else min(first_vsync, *timestamps)
            last_vsync = max(timestamps) if last_vsync is None else max(last_vsync, *timestamps)
            groups.setdefault(phase, []).append(values)
    need(bool(groups), f"Empty CSV: {path}")
    result = {}
    for phase, frames in sorted(groups.items()):
        need(len(frames) >= MIN_FRAMES, f"Insufficient frames for {phase}: {path}")
        budgets = [f["budget_ns"] for f in frames]
        need(max(budgets) / min(budgets) <= 1.05, f"Variable frame budget: {path}/{phase}")
        values = {f"{field}.p{p}": percentile([f[field] for f in frames], p / 100)
                  for field in FIELDS for p in (50, 95, 99)}
        values["over_budget_fraction"] = sum(f["total_ns"] > f["budget_ns"] for f in frames) / len(frames)
        values["budget_ns"] = statistics.median(budgets)
        result[phase] = values
    return result, [first_vsync, last_vsync], hashlib.sha256(raw).hexdigest()


def metrics(path):
    return read_metrics(path)[0]


def validate_intervals(intervals):
    # FrameMetrics uses a device-monotonic clock. Separate sequential captures must
    # occupy disjoint intervals, even when a copied CSV has been renamed or edited.
    need(isinstance(intervals, list) and bool(intervals), "Missing capture intervals")
    for interval in intervals:
        need(isinstance(interval, list) and len(interval) == 2
             and all(type(value) is int and value > 0 for value in interval)
             and interval[0] <= interval[1], "Invalid capture interval")
    need(all(previous[1] < current[0] for previous, current in zip(intervals, intervals[1:])),
         "Overlapping VSYNC capture intervals or out-of-order capture")


def manifest(path, mode):
    data = json.loads(path.read_text(encoding="utf-8"))
    need(data.get("mode") == mode, f"Expected {mode} manifest")
    for key in ("baseline_sha", "other_sha"):
        need(isinstance(data.get(key), str) and re.fullmatch(r"[0-9a-f]{40}", data[key]), f"Invalid {key}")
    need((data["baseline_sha"] == data["other_sha"]) == (mode == "aa"), "Unexpected commit relationship")
    config = data.get("configuration")
    need(isinstance(config, dict) and all(isinstance(config.get(key), str) and config[key].strip()
         for key in ("device", "firmware", "scenario", "profile", "resolution", "refresh_rate", "cache", "fixture", "build")),
         "Missing reproducibility configuration")
    phases = data.get("expected_phases")
    need(isinstance(phases, list) and bool(phases) and all(isinstance(p, str) and p and p != "idle" for p in phases)
         and len(set(phases)) == len(phases), "Declare unique expected phases before recording")
    pairs = data.get("pairs")
    need(isinstance(pairs, list) and len(pairs) >= MIN_PAIRS, "At least five independent pairs required")
    seen = set()
    hashes = []
    intervals = []
    seen_hashes = set()
    deltas = []
    runs = []
    phase_set = set(phases)
    for index, pair in enumerate(pairs):
        need(pair.get("order") == ("ab" if index % 2 == 0 else "ba"), "Alternate AB/BA run order")
        paths = [(path.parent / pair[key]).resolve() for key in ("a", "b")]
        need(paths[0] != paths[1] and not any(p in seen for p in paths), "Reused raw file")
        seen.update(paths)
        captured = [read_metrics(p) for p in paths]
        pair_hashes = [item[2] for item in captured]
        need(len(set(pair_hashes)) == 2 and not seen_hashes.intersection(pair_hashes),
             "Reused raw capture content")
        seen_hashes.update(pair_hashes)
        hashes.append(pair_hashes)
        # A/B metric arrays always use a,b order; timestamps use actual capture order.
        intervals.extend(captured[0 if side == "a" else 1][1] for side in pair["order"])
        if "raw_sha256" in pair:
            need(pair["raw_sha256"] == hashes[-1], "Captured raw CSV changed")
        a, b = (item[0] for item in captured)
        need(a.keys() == b.keys(), "Phase coverage mismatch inside pair")
        need(set(a) == phase_set, "Phase coverage mismatch across pairs")
        runs.extend((a, b))
        deltas.append({phase: {key: b[phase][key] - value for key, value in a[phase].items() if key != "budget_ns"} for phase in a})
    if "artifacts_sha256" in data:
        need(data["artifacts_sha256"] == digest(path.parent / "artifacts.json"), "Captured APK identity manifest changed")
    for phase in phases:
        budgets = [run[phase]["budget_ns"] for run in runs]
        need(max(budgets) / min(budgets) <= 1.05, f"Frame budget changed across runs: {phase}")
    validate_intervals(intervals)
    return data, hashes, deltas, runs, intervals


def freeze(path):
    data, hashes, deltas, runs, intervals = manifest(path, "aa")
    noise, centers, budgets, caps = {}, {}, {}, {}
    for phase, values in deltas[0].items():
        noise[phase], centers[phase], caps[phase] = {}, {}, {}
        budgets[phase] = statistics.median(run[phase]["budget_ns"] for run in runs)
        for key in values:
            series = [run[phase][key] for run in runs]
            center = statistics.median(series)
            cap = .03 if key == "over_budget_fraction" else max(500_000, center * .15)
            spread = max(series) - min(series)
            need(spread <= cap, f"Unstable baseline {phase}/{key}: {spread} > {cap}")
            noise[phase][key], centers[phase][key], caps[phase][key] = spread, center, cap
    return {"schema": SCHEMA, "baseline_sha": data["baseline_sha"], "configuration": data["configuration"],
            "calibration_manifest_sha256": digest(path), "calibration_raw_sha256": hashes,
            "calibration_vsync_intervals": intervals,
            "pairs": len(deltas), "noise": noise, "centers": centers, "budgets": budgets, "caps": caps}


def compare(path, frozen_path):
    frozen = json.loads(frozen_path.read_text(encoding="utf-8"))
    data, hashes, deltas, runs, intervals = manifest(path, "ab")
    if "frozen_sha256" in data:
        need(data["frozen_sha256"] == digest(frozen_path), "Frozen calibration differs from capture")
    need(frozen.get("schema") == SCHEMA and frozen.get("pairs", 0) >= MIN_PAIRS, "Invalid calibration")
    need(frozen["baseline_sha"] == data["baseline_sha"] and frozen["configuration"] == data["configuration"],
         "Calibration baseline or configuration differs")
    need(not ({h for pair in hashes for h in pair} & {h for pair in frozen["calibration_raw_sha256"] for h in pair}),
         "Calibration and comparison samples must be independent")
    calibration_intervals = frozen["calibration_vsync_intervals"]
    need(isinstance(calibration_intervals, list) and len(calibration_intervals) == 2 * frozen["pairs"],
         "Missing calibration capture intervals")
    validate_intervals(calibration_intervals + intervals)
    noise = frozen["noise"]
    need(noise.keys() == deltas[0].keys(), "Calibration phase coverage differs")
    results = []
    for phase, values in deltas[0].items():
        need(noise[phase].keys() == values.keys(), "Calibration metric coverage differs")
        budget = frozen["budgets"][phase]
        need(math.isfinite(budget) and budget > 0 and all(abs(run[phase]["budget_ns"] / budget - 1) <= .05 for run in runs),
             f"Frame budget changed since calibration: {phase}")
        for key in values:
            threshold = noise[phase][key]
            need(isinstance(threshold, (int, float)) and math.isfinite(threshold) and threshold >= 0, "Invalid noise threshold")
            samples = [pair[phase][key] for pair in deltas]
            median = statistics.median(samples)
            baseline = [run[phase][key] for run in runs[::2]]
            center, cap = frozen["centers"][phase][key], frozen["caps"][phase][key]
            need(math.isfinite(center) and math.isfinite(cap) and 0 <= threshold <= cap, "Invalid calibration bounds")
            unstable = abs(statistics.median(baseline) - center) > threshold or max(baseline) - min(baseline) > cap
            status = ("unstable_baseline" if unstable else "regression" if median > threshold
                      else "inconclusive" if max(samples) > threshold
                      else "improved" if median < -threshold else "within_noise")
            results.append({"phase": phase, "metric": key, "noise": threshold,
                            "paired_deltas": samples, "median_delta": median, "status": status})
    statuses = {result["status"] for result in results}
    verdict = ("regression" if "regression" in statuses else "inconclusive" if statuses & {"inconclusive", "unstable_baseline"}
               or "improved" not in statuses else "partial_pass")
    return {"schema": SCHEMA, "verdict": verdict, "release_qualified": False, "baseline_sha": data["baseline_sha"],
            "candidate_sha": data["other_sha"], "configuration": data["configuration"], "pairs": len(deltas),
            "manifest_sha256": digest(path), "frozen_sha256": digest(frozen_path), "raw_sha256": hashes,
            "vsync_intervals": intervals,
            "results": results, "unqualified": ["input_to_present", "GPU", "CPU", "RAM", "visual_parity", "full_device_matrix"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    for command in ("freeze", "compare"):
        p = sub.add_parser(command)
        p.add_argument("manifest", type=Path)
        if command == "compare":
            p.add_argument("frozen", type=Path)
        p.add_argument("output", type=Path)
    args = parser.parse_args()
    try:
        result = freeze(args.manifest) if args.command == "freeze" else compare(args.manifest, args.frozen)
        with args.output.open("x", encoding="utf-8") as output:
            json.dump(result, output, indent=2, allow_nan=False)
            output.write("\n")
        return 0 if args.command == "freeze" or result["verdict"] == "partial_pass" else 1
    except (OSError, ValueError, TypeError, KeyError, AttributeError) as error:
        print(f"INVALID/UNKNOWN: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
