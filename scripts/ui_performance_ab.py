#!/usr/bin/env python3
"""Strict host-side FrameMetrics A/A calibration and paired A/B comparison.

This is a partial UI gate, not physical-device or whole-programme qualification.
Input files are the raw ui-frames.csv files produced by UiPerformanceAudit.
"""
import argparse
import csv
import hashlib
import json
import math
import re
import statistics
import sys
from pathlib import Path

MIN_PAIRS = 5
MIN_FRAMES = 20
FIELDS = ("total_ns", "layout_ns", "draw_ns", "delay_ns", "sync_ns", "command_ns", "swap_ns")
SCHEMA = 1


def need(condition, message):
    if not condition:
        raise ValueError(message)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def percentile(values, fraction):
    return sorted(values)[math.ceil(len(values) * fraction) - 1]


def metrics(path):
    groups = {}
    with path.open(newline="", encoding="utf-8") as source:
        rows = csv.DictReader(source)
        required = {"phase", "budget_ns", "dropped_reports", *FIELDS}
        need(required <= set(rows.fieldnames or ()), f"Missing CSV columns: {path}")
        for row in rows:
            phase = row["phase"]
            need(bool(phase) and phase != "idle", f"Invalid phase: {path}")
            values = {key: int(row[key]) for key in required - {"phase"}}
            need(values["total_ns"] > 0 and values["budget_ns"] > 0, f"Invalid timing: {path}")
            need(values["dropped_reports"] == 0, f"Dropped FrameMetrics reports: {path}")
            need(all(values[key] >= 0 for key in FIELDS), f"Unavailable timing: {path}")
            groups.setdefault(phase, []).append(values)
    need(bool(groups), f"Empty CSV: {path}")
    result = {}
    for phase, frames in sorted(groups.items()):
        need(len(frames) >= MIN_FRAMES, f"Insufficient frames for {phase}: {path}")
        values = {f"{field}.p{p}": percentile([f[field] for f in frames], p / 100)
                  for field in FIELDS for p in (50, 95, 99)}
        values["over_budget_fraction"] = sum(f["total_ns"] > f["budget_ns"] for f in frames) / len(frames)
        result[phase] = values
    return result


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
    deltas = []
    phase_set = set(phases)
    for index, pair in enumerate(pairs):
        need(pair.get("order") == ("ab" if index % 2 == 0 else "ba"), "Alternate AB/BA run order")
        paths = [(path.parent / pair[key]).resolve() for key in ("a", "b")]
        need(paths[0] != paths[1] and not any(p in seen for p in paths), "Reused raw file")
        seen.update(paths)
        hashes.append([digest(p) for p in paths])
        if "raw_sha256" in pair:
            need(pair["raw_sha256"] == hashes[-1], "Captured raw CSV changed")
        a, b = map(metrics, paths)
        need(a.keys() == b.keys(), "Phase coverage mismatch inside pair")
        need(set(a) == phase_set, "Phase coverage mismatch across pairs")
        deltas.append({phase: {key: b[phase][key] - value for key, value in a[phase].items()} for phase in a})
    if "artifacts_sha256" in data:
        need(data["artifacts_sha256"] == digest(path.parent / "artifacts.json"), "Captured APK identity manifest changed")
    return data, hashes, deltas


def freeze(path):
    data, hashes, deltas = manifest(path, "aa")
    noise = {phase: {key: max(abs(pair[phase][key]) for pair in deltas) for key in values}
             for phase, values in deltas[0].items()}
    return {"schema": SCHEMA, "baseline_sha": data["baseline_sha"], "configuration": data["configuration"],
            "calibration_manifest_sha256": digest(path), "calibration_raw_sha256": hashes,
            "pairs": len(deltas), "noise": noise}


def compare(path, frozen_path):
    frozen = json.loads(frozen_path.read_text(encoding="utf-8"))
    data, hashes, deltas = manifest(path, "ab")
    if "frozen_sha256" in data:
        need(data["frozen_sha256"] == digest(frozen_path), "Frozen calibration differs from capture")
    need(frozen.get("schema") == SCHEMA and frozen.get("pairs", 0) >= MIN_PAIRS, "Invalid calibration")
    need(frozen["baseline_sha"] == data["baseline_sha"] and frozen["configuration"] == data["configuration"],
         "Calibration baseline or configuration differs")
    need(not ({h for pair in hashes for h in pair} & {h for pair in frozen["calibration_raw_sha256"] for h in pair}),
         "Calibration and comparison samples must be independent")
    noise = frozen["noise"]
    need(noise.keys() == deltas[0].keys(), "Calibration phase coverage differs")
    results = []
    for phase, values in deltas[0].items():
        need(noise[phase].keys() == values.keys(), "Calibration metric coverage differs")
        for key in values:
            threshold = noise[phase][key]
            need(isinstance(threshold, (int, float)) and math.isfinite(threshold) and threshold >= 0, "Invalid noise threshold")
            samples = [pair[phase][key] for pair in deltas]
            median = statistics.median(samples)
            status = ("regression" if median > threshold else "inconclusive" if max(samples) > threshold
                      else "improved" if median < -threshold else "within_noise")
            results.append({"phase": phase, "metric": key, "noise": threshold,
                            "paired_deltas": samples, "median_delta": median, "status": status})
    statuses = {result["status"] for result in results}
    verdict = ("regression" if "regression" in statuses else "inconclusive" if "inconclusive" in statuses
               or "improved" not in statuses else "partial_pass")
    return {"schema": SCHEMA, "verdict": verdict, "baseline_sha": data["baseline_sha"],
            "candidate_sha": data["other_sha"], "configuration": data["configuration"], "pairs": len(deltas),
            "manifest_sha256": digest(path), "frozen_sha256": digest(frozen_path), "raw_sha256": hashes,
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
