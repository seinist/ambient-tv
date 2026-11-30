"""Compare repeated on-device Perfetto captures of Libretro build profiles.

The manifest fixes the same game, input trace, app build, device, renderer and FPS.
Each run supplies its own build report and thermal CSV. Incomparable or incomplete
runs fail rather than being silently averaged together.
"""
import argparse
import hashlib
import json
import math
import re
from pathlib import Path
import statistics
from analyze_libretro_trace import percentile
from core_benchmark_capture import MAX_FRAMES, MAX_REPORT_BYTES, snapshot, frame_window, validate_thermal

PUBLIC = ("baseline", "optimized", "optimized-a57")


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def valid_digest(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) is not None


def valid_fps(value):
    return type(value) in (int, float) and 1 <= value <= 240 and math.isfinite(value)


def measured_identity(rows):
    # Bind parsed frame values, not CSV formatting or unrelated trace rows.
    # A copied capture with a different filename or encoding of the same rows
    # must not contribute another independent paired measurement.
    digest = hashlib.sha256()
    for row in rows:
        digest.update((repr(row) + "\n").encode("ascii"))
    return digest.digest()

def compare(manifest, directory):
    required = ("core", "abi", "commit", "ndk", "device_fingerprint", "app_commit",
                "content_sha256", "input_sha256", "settings_sha256", "renderer", "fps")
    if not isinstance(manifest, dict) or any(
            not isinstance(manifest.get(key), str) or not manifest[key].strip()
            for key in required if key != "fps"):
        raise ValueError("Missing workload/build/device identity")
    for key in ("content_sha256", "input_sha256", "settings_sha256"):
        if not valid_digest(manifest[key]):
            raise ValueError(f"Invalid digest: {key}")
    if not valid_fps(manifest.get("fps")):
        raise ValueError("Invalid FPS")
    fps = float(manifest["fps"])
    if "page_size" in manifest:
        if type(manifest["page_size"]) is not int or manifest["page_size"] not in (4096, 16384, 65536):
            raise ValueError("Invalid runtime page size")
        required += ("page_size",)
    warmup = manifest.get("warmup_frames", 300)
    count = manifest.get("frames", 1800)
    if type(warmup) is not int or type(count) is not int or warmup < 0 or count < 60 or warmup + count > MAX_FRAMES:
        raise ValueError("Invalid measurement window")
    profiles = manifest.get("profiles", PUBLIC)
    if (not isinstance(profiles, (list, tuple)) or not profiles
            or any(not isinstance(p, str) or not re.fullmatch(r"[a-z0-9-]+", p) for p in profiles)
            or len(set(profiles)) != len(profiles) or "baseline" not in profiles):
        raise ValueError("Unique profiles including baseline are required")
    runs = manifest.get("runs")
    if not isinstance(runs, list):
        raise ValueError("Invalid capture run list")
    pairs = set()
    require_report_digest = any(isinstance(run, dict) and "build_report_sha256" in run for run in runs)
    capture_digest_keys = ("trace_sha256", "thermal_sha256")
    require_capture_digests = any(isinstance(run, dict) and any(key in run for key in capture_digest_keys)
                                  for run in runs)
    for run in runs:
        if not isinstance(run, dict):
            raise ValueError("Invalid capture run")
        profile = run.get("profile")
        round_id = run.get("round")
        if not isinstance(profile, str) or profile not in profiles:
            raise ValueError("Unexpected profile")
        if type(round_id) is not int or round_id < 0:
            raise ValueError("Invalid paired round identity")
        if (round_id, profile) in pairs:
            raise ValueError("Duplicate profile/round")
        pairs.add((round_id, profile))
        for key in required:
            if run.get(key) != manifest[key] or (key == "fps" and not valid_fps(run.get(key))):
                raise ValueError(f"Incomparable run: {key}")
        if ("page_size" in run) != ("page_size" in manifest) or (
                "page_size" in run and type(run["page_size"]) is not int):
            raise ValueError("Incomparable run: page_size")
        if require_report_digest and not valid_digest(run.get("build_report_sha256")):
            raise ValueError("Missing or invalid captured build report digest")
        if require_capture_digests and any(not valid_digest(run.get(key)) for key in capture_digest_keys):
            raise ValueError("Missing or invalid captured trace/thermal digest")
        if not valid_digest(run.get("binary_sha256")):
            raise ValueError("Missing or invalid binary digest")
        for key in ("build_report", "slices", "thermal"):
            if not isinstance(run.get(key), str) or not run[key]:
                raise ValueError(f"Invalid capture path: {key}")
    rounds = sorted({n for n, _ in pairs})
    if len(rounds) < 3 or len(pairs) != len(rounds) * len(profiles):
        raise ValueError("Need at least three complete, comparable paired rounds")
    repetitions = {}
    seen_measurements = set()
    native_windows = []
    kinds = set()
    binaries = {}
    schedule = None
    reports = {}
    diagnostic_required = manifest.get('diagnostic_runner', False)
    if type(diagnostic_required) is not bool:
        raise ValueError('Invalid diagnostic runner mode')
    runner_timing = set()
    for run in runs:
        profile = run["profile"]
        report_bytes, report_sha = snapshot(directory, run["build_report"], MAX_REPORT_BYTES)
        if require_report_digest and report_sha != run["build_report_sha256"]:
            raise ValueError("Build report changed after capture")
        build = json.loads(report_bytes.decode("utf-8"), object_pairs_hook=unique_object)
        if not isinstance(build, dict):
            raise ValueError("Invalid build report")
        if reports.setdefault(profile, report_sha) != report_sha:
            raise ValueError("Different build reports within a profile")
        for key in ("core", "abi", "commit", "ndk"):
            if build.get(key) != manifest[key]:
                raise ValueError(f"Build identity mismatch: {key}")
        if build.get("profile") != profile or build.get("binary_sha256") != run.get("binary_sha256"):
            raise ValueError("Build profile or binary digest mismatch")
        previous = binaries.setdefault(profile, run["binary_sha256"])
        if previous != run["binary_sha256"]:
            raise ValueError("Different binaries within a profile")
        trace_bytes, trace_sha = snapshot(directory, run["slices"])
        if require_capture_digests and trace_sha != run["trace_sha256"]:
            raise ValueError("Trace changed after capture")
        measured, kind, diagnostic = frame_window(trace_bytes, fps, warmup, count, diagnostic_required)
        del trace_bytes
        if any(duration <= 0 for _, duration, _, _ in measured):
            raise ValueError("Nonpositive measured frame duration")
        measurement = measured_identity(measured)
        if measurement in seen_measurements:
            raise ValueError("Repeated measured capture is not an independent run")
        seen_measurements.add(measurement)
        kinds.add(kind)
        timing = tuple((rate, samples) for _, _, rate, samples in measured)
        if schedule is None:
            schedule = timing
        elif timing != schedule:
            raise ValueError("Incomparable dynamic A/V timing schedule")
        runner_timing.add(diagnostic)
        first, last = measured[0][0], measured[-1][0] + measured[-1][1]
        # The native runner uses device-wide CLOCK_MONOTONIC, not a per-run
        # relative clock. Two intersecting measured windows cannot be separate
        # serial experiments. Legacy Perfetto captures may use other clocks.
        if diagnostic:
            native_windows.append((first, last))
        thermal_bytes, thermal_sha = snapshot(directory, run["thermal"])
        if require_capture_digests and thermal_sha != run["thermal_sha256"]:
            raise ValueError("Thermal evidence changed after capture")
        validate_thermal(thermal_bytes, first, last, diagnostic)
        del thermal_bytes
        durations = sorted(d for _, d, _, _ in measured)
        key = (run["round"], profile)
        repetitions[key] = {"p50_ms": percentile(durations, 50)/1e6,
                            "p95_ms": percentile(durations, 95)/1e6,
                            "p99_ms": percentile(durations, 99)/1e6,
                            "overruns": sum(d > 1e9/rate for _, d, rate, _ in measured),
                            "trace_sha256": trace_sha,
                            "thermal_sha256": thermal_sha,
                            "build_report_sha256": report_sha}
    if schedule is None or len(runner_timing)!=1:
        raise ValueError("Incomparable dynamic A/V timing schedule")
    if len(kinds) != 1 or set(repetitions) != pairs:
        raise ValueError("Need at least three complete, comparable paired rounds")
    native_windows.sort()
    if any(a[1] > b[0] for a, b in zip(native_windows, native_windows[1:])):
        raise ValueError("Overlapping native measurement windows")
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
    report = json.dumps(compare(json.loads(args.manifest.read_text(encoding="utf-8"), object_pairs_hook=unique_object), args.manifest.parent), indent=2)
    if args.output:
        args.output.write_text(report+"\n")
    else:
        print(report)
