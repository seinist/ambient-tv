"""Compare repeated on-device Perfetto captures of Libretro build profiles.

The manifest fixes the same game, input trace, app build, device, renderer and FPS.
Each run supplies its own build report and thermal CSV. Incomparable or incomplete
runs fail rather than being silently averaged together.
"""
import argparse
import json
import math
from pathlib import Path
import statistics
from analyze_libretro_trace import percentile
from core_benchmark_capture import MAX_FRAMES, MAX_REPORT_BYTES, snapshot, frame_window, validate_thermal

PUBLIC = ("baseline", "optimized", "optimized-a57")

def compare(manifest, directory):
    required = ("core", "abi", "commit", "ndk", "device_fingerprint", "app_commit",
                "content_sha256", "input_sha256", "settings_sha256", "renderer", "fps")
    if any(not manifest.get(key) for key in required):
        raise ValueError("Missing workload/build/device identity")
    for key in ("content_sha256", "input_sha256", "settings_sha256"):
        if len(manifest[key]) != 64 or any(c not in "0123456789abcdef" for c in manifest[key]):
            raise ValueError(f"Invalid digest: {key}")
    fps = float(manifest["fps"])
    if not math.isfinite(fps) or not 1 <= fps <= 240:
        raise ValueError("Invalid FPS")
    warmup = manifest.get("warmup_frames", 300)
    count = manifest.get("frames", 1800)
    if type(warmup) is not int or type(count) is not int or warmup < 0 or count < 60 or warmup + count > MAX_FRAMES:
        raise ValueError("Invalid measurement window")
    profiles = tuple(manifest.get("profiles", PUBLIC))
    if len(set(profiles)) != len(profiles) or not profiles or "baseline" not in profiles:
        raise ValueError("Unique profiles including baseline are required")
    repetitions = {}
    kinds = set()
    binaries = {}
    schedule = None
    reports = {}
    diagnostic_required = manifest.get('diagnostic_runner', False)
    if type(diagnostic_required) is not bool:
        raise ValueError('Invalid diagnostic runner mode')
    runner_timing = set()
    for run in manifest["runs"]:
        profile = run["profile"]
        if profile not in profiles:
            raise ValueError("Unexpected profile")
        # Every capture attests its identity, not merely a global label.
        for key in required:
            if run.get(key) != manifest[key]:
                raise ValueError(f"Incomparable run: {key}")
        report_bytes, report_sha = snapshot(directory, run["build_report"], MAX_REPORT_BYTES)
        build = json.loads(report_bytes.decode("utf-8"))
        if reports.setdefault(profile, report_sha) != report_sha:
            raise ValueError("Different build reports within a profile")
        for key in ("core", "abi", "commit", "ndk"):
            if build.get(key) != manifest[key]:
                raise ValueError(f"Build identity mismatch: {key}")
        if build.get("profile") != profile or build.get("binary_sha256") != run.get("binary_sha256"):
            raise ValueError("Build profile or binary digest mismatch")
        if not run.get("binary_sha256") or len(run["binary_sha256"]) != 64 or any(c not in "0123456789abcdef" for c in run["binary_sha256"]):
            raise ValueError("Missing binary digest")
        previous = binaries.setdefault(profile, run["binary_sha256"])
        if previous != run["binary_sha256"]:
            raise ValueError("Different binaries within a profile")
        trace_bytes, trace_sha = snapshot(directory, run["slices"])
        measured, kind, diagnostic = frame_window(trace_bytes, fps, warmup, count, diagnostic_required)
        del trace_bytes
        kinds.add(kind)
        timing = tuple((rate, samples) for _, _, rate, samples in measured)
        if schedule is None:
            schedule = timing
        elif timing != schedule:
            raise ValueError("Incomparable dynamic A/V timing schedule")
        runner_timing.add(diagnostic)
        thermal_bytes, thermal_sha = snapshot(directory, run["thermal"])
        validate_thermal(thermal_bytes, measured[0][0], measured[-1][0]+measured[-1][1], diagnostic)
        del thermal_bytes
        durations = sorted(d for _, d, _, _ in measured)
        if type(run["round"]) is not int or run["round"] < 0:
            raise ValueError("Invalid paired round identity")
        key = (run["round"], profile)
        if key in repetitions:
            raise ValueError("Duplicate profile/round")
        repetitions[key] = {"p50_ms": percentile(durations, 50)/1e6,
                            "p95_ms": percentile(durations, 95)/1e6,
                            "p99_ms": percentile(durations, 99)/1e6,
                            "overruns": sum(d > 1e9/rate for _, d, rate, _ in measured),
                            "trace_sha256": trace_sha,
                            "thermal_sha256": thermal_sha,
                            "build_report_sha256": report_sha}
    if schedule is None or len(runner_timing)!=1:
        raise ValueError("Incomparable dynamic A/V timing schedule")
    rounds = sorted({round_id for round_id, _ in repetitions})
    if len(kinds) != 1 or len(rounds) < 3 or set(repetitions) != {(n,p) for n in rounds for p in profiles}:
        raise ValueError("Need at least three complete, comparable paired rounds")
    result = {}
    for profile in profiles:
        stats = [repetitions[n, profile] for n in rounds]
        med = {key: statistics.median(run[key] for run in stats)
               for key in ("p50_ms", "p95_ms", "p99_ms", "overruns")}
        for key in ("p50_ms", "p95_ms", "p99_ms"):
            baseline = [repetitions[n, "baseline"][key] for n in rounds]
            if any(value <= 0 for value in baseline):
                raise ValueError("Zero-duration baseline")
            med[key + "_delta_pct"] = statistics.median(
                (repetitions[n, profile][key]/repetitions[n,"baseline"][key]-1)*100 for n in rounds)
        result[profile] = {"binary_sha256": binaries[profile], "median": med, "runs": stats}
    return {"identity": {key: manifest[key] for key in required}, "trace_kind": next(iter(kinds)),
            "warmup_frames": warmup, "measured_frames": count, "rounds": rounds,
            "profiles": result, "measurement": ("Diagnostic core-call plus synchronous GPU work when hardware-backed; not end-to-end input latency"
                 if next(iter(runner_timing)) else "App core-call trace; not end-to-end input latency")}

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    report = json.dumps(compare(json.loads(args.manifest.read_text()), args.manifest.parent), indent=2)
    if args.output:
        args.output.write_text(report+"\n")
    else:
        print(report)
