#!/usr/bin/env python3
"""Paired diagnostic UI audit; isolated APK only, never release qualification."""
import argparse
import csv
import hashlib
import json
import math
from pathlib import Path
import statistics
import subprocess
import time

BASELINE = "8499add417bc4f6966e0de698aec9205b2ea89ff"
PACKAGE = "com.ambient.tv.uiperfaudit"
RUNNER = PACKAGE + ".test/com.ambient.tv.ui.player.PlaybackAuditInstrumentation"
DURATIONS = ("total_ns", "layout_ns", "draw_ns", "delay_ns", "sync_ns", "command_ns", "swap_ns")
SCENARIOS = ("all", "home", "home-depth", "home-static", "library-grid", "library-landscape",
             "library-info", "library-cinematic", "library-grid-density")


def command(args, cwd=None, timeout=120):
    return subprocess.check_output(args, cwd=cwd, stderr=subprocess.STDOUT, text=True, timeout=timeout).strip()


def write_json(path, data):
    path.write_text(json.dumps(data, indent=2, sort_keys=True, allow_nan=False) + "\n")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def percentile(values, fraction):
    ordered = sorted(values)
    return ordered[max(0, math.ceil(len(ordered) * fraction) - 1)]


def summarize_csv(path, min_frames):
    groups = {}
    with path.open(newline="") as stream:
        reader = csv.DictReader(stream)
        required = {"phase", "budget_ns", "dropped_reports", *DURATIONS}
        if not required.issubset(reader.fieldnames or []):
            raise ValueError(f"Missing frame columns in {path}")
        for row in reader:
            phase = row["phase"]
            if not phase or phase == "idle":
                raise ValueError(f"Unexpected phase: {phase!r}")
            if None in row or any(row.get(key) is None for key in required):
                raise ValueError(f"Malformed frame row in {path}: {phase}")
            values = {key: int(row[key]) for key in required - {"phase"}}
            if values["total_ns"] <= 0 or values["budget_ns"] <= 0 or values["dropped_reports"] != 0:
                raise ValueError(f"Invalid or dropped frame reports in {path}: {phase}")
            groups.setdefault(phase, []).append(values)
    if not groups:
        raise ValueError(f"No frame data: {path}")
    metrics = {}
    for phase, rows in groups.items():
        if len(rows) < min_frames:
            raise ValueError(f"Insufficient frames for {phase}: {len(rows)} < {min_frames}")
        budgets = [row["budget_ns"] for row in rows]
        if max(budgets) / min(budgets) > 1.05:
            raise ValueError(f"Variable frame budget for {phase}")
        # Budget is a control variable, not a performance improvement metric.
        values = {"budget_ns": statistics.median(budgets),
                  "over_budget_rate": sum(row["total_ns"] > row["budget_ns"] for row in rows) / len(rows)}
        for column in DURATIONS:
            samples = [row[column] for row in rows]
            if any(value < 0 for value in samples):
                raise ValueError(f"Required {column} unavailable in {phase}")
            for label, fraction in (("p50", .50), ("p95", .95), ("p99", .99)):
                values[f"{column.removesuffix('_ns')}_ms_{label}"] = percentile(samples, fraction) / 1e6
        metrics[phase] = values
    return metrics


def require_scenario_coverage(metrics, scenario):
    home = ("home-depth", "home-static")
    library = ("library-grid", "library-landscape", "library-info", "library-cinematic")
    if scenario == "all":
        expected = set(home + library)
    elif scenario == "home":
        expected = set(home)
    elif scenario == "library-grid-density":
        expected = {f"library-grid-{columns}-{movement}" for columns in (4, 8, 12)
                    for movement in ("horizontal", "vertical", "held")}
    else:
        expected = {scenario}
    for tag in tuple(expected):
        if tag in home:
            expected.update((f"{tag}-rapid", f"{tag}-held"))
    observed = {phase.split("/", 1)[0] for phase in metrics}
    if not expected.issubset(observed):
        raise ValueError(f"Missing required scenario phases: {sorted(expected - observed)}")


def same_schema(reference, sample):
    if reference.keys() != sample.keys():
        raise ValueError("Phase set changed between runs")
    for phase in reference:
        if reference[phase].keys() != sample[phase].keys():
            raise ValueError(f"Metric set changed for {phase}")
        if abs(sample[phase]["budget_ns"] / reference[phase]["budget_ns"] - 1) > .05:
            raise ValueError(f"Frame budget changed for {phase}")


def freeze_noise(calibrations):
    if len(calibrations) < 5:
        raise ValueError("At least five baseline-only calibrations required")
    reference = calibrations[0]
    for sample in calibrations[1:]:
        same_schema(reference, sample)
    frozen = {}
    for phase, values in reference.items():
        frozen[phase] = {"budget_ns": values["budget_ns"], "metrics": {}}
        for metric in values.keys() - {"budget_ns"}:
            series = [sample[phase][metric] for sample in calibrations]
            center = statistics.median(series)
            # Fixed policy, independent of candidate. Excessive baseline variation is
            # inconclusive, not permission to widen the regression threshold.
            floor, cap = (.005, .03) if metric == "over_budget_rate" else (.05, max(.5, center * .15))
            noise = max(floor, max(series) - min(series))
            if noise > cap:
                raise ValueError(f"Unstable baseline {phase}/{metric}: noise {noise:.6g} > {cap:.6g}")
            frozen[phase]["metrics"][metric] = {"center": center, "noise": noise, "cap": cap,
                                                 "calibration": series}
    return frozen


def evaluate_pairs(frozen, pairs):
    if len(pairs) < 5:
        raise ValueError("At least five complete A/B pairs required")
    reference = {phase: {"budget_ns": spec["budget_ns"], **{key: rule["center"]
                 for key, rule in spec["metrics"].items()}} for phase, spec in frozen.items()}
    for base, candidate in pairs:
        same_schema(reference, base)
        same_schema(reference, candidate)
    results = []
    for phase, spec in frozen.items():
        for metric, rule in spec["metrics"].items():
            baseline = [base[phase][metric] for base, _ in pairs]
            candidate = [cand[phase][metric] for _, cand in pairs]
            delta = [b - a for a, b in zip(baseline, candidate)]
            median_delta = statistics.median(delta)
            noise = rule["noise"]
            if (abs(statistics.median(baseline) - rule["center"]) > noise or
                    max(baseline) - min(baseline) > rule["cap"]):
                status = "unstable_baseline"
            elif median_delta > noise:
                status = "regression"
            elif sum(value > noise for value in delta) >= 2:
                status = "possible_regression"
            elif median_delta < -noise:
                status = "benefit"
            else:
                status = "within_noise"
            results.append(dict(phase=phase, metric=metric, baseline=baseline, candidate=candidate,
                                paired_delta=delta, median_delta=median_delta, noise=noise, status=status))
    statuses = {row["status"] for row in results}
    if "regression" in statuses:
        verdict = "regression"
    elif statuses & {"unstable_baseline", "possible_regression"} or "benefit" not in statuses:
        verdict = "inconclusive"
    else:
        verdict = "diagnostic_benefit_no_detected_regression"
    return {"verdict": verdict, "release_qualified": False, "metrics": results,
            "unqualified": ["physical scenario matrix", "release-like build", "actual input-to-present",
                            "GPU raw counters", "CPU/PSS/RSS/native/graphics/GC paired metrics", "visual parity"]}


def build(worktree, sha, abi, output):
    def verify():
        if command(["git", "rev-parse", "HEAD"], worktree) != sha:
            raise ValueError(f"Wrong commit in {worktree}")
        if command(["git", "status", "--porcelain", "--untracked-files=normal"], worktree):
            raise ValueError(f"Dirty worktree: {worktree}")
    verify()
    args = ["./gradlew", ":app:assembleDebug", ":app:assembleDebugAndroidTest", f"-PAPK_ABI={abi}",
            "-PAUDIT_APP_SUFFIX=.uiperfaudit", "-PtestBuildType=debug", "--no-daemon", "--console=plain"]
    with (output / "build.log").open("w") as log:
        subprocess.run(args, cwd=worktree, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=7200)
    verify()
    paths = [worktree / f"app/build/outputs/apk/debug/app-{abi}-debug.apk",
             worktree / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"]
    manifest = {"sha": sha, "worktree": str(worktree), "args": args,
                "artifacts": [{"path": str(path), "sha256": digest(path)} for path in paths]}
    write_json(output / "build.json", manifest)
    return manifest


def device_identity(adb):
    return {key: command(adb + ["shell", *args]) for key, args in {
        "fingerprint": ["getprop", "ro.build.fingerprint"], "abi": ["getprop", "ro.product.cpu.abi"],
        "size": ["wm", "size"], "density": ["wm", "density"],
        "peak_refresh": ["settings", "get", "system", "peak_refresh_rate"],
        "min_refresh": ["settings", "get", "system", "min_refresh_rate"],
    }.items()}


def capture_device(adb, output, label):
    for service in ("thermalservice", "display", "meminfo", "gfxinfo"):
        args = ["shell", "dumpsys", service]
        if service in ("meminfo", "gfxinfo"):
            args.append(PACKAGE)
        try:
            result = command(adb + args)
        except subprocess.CalledProcessError as error:
            result = f"UNAVAILABLE: {error.output}"
        (output / f"{label}-{service}.txt").write_text(result + "\n")


def run_sample(adb, manifest, identity, output, profile, scenario, cache, min_frames, settle):
    output.mkdir()
    if device_identity(adb) != identity:
        raise ValueError("Device identity or display controls changed")
    for artifact in manifest["artifacts"]:
        path = Path(artifact["path"])
        if digest(path) != artifact["sha256"]:
            raise ValueError(f"APK changed after build: {path}")
    for artifact in manifest["artifacts"]:
        command(adb + ["install", "-r", "-d", artifact["path"]])
    # Never clear the regular application or a user-supplied package.
    if command(adb + ["shell", "pm", "clear", PACKAGE]) != "Success":
        raise ValueError("Could not reset isolated audit fixture")
    command(adb + ["shell", "input", "keyevent", "KEYCODE_WAKEUP"])
    args = adb + ["shell", "am", "instrument", "-w", "-e", "uiPerformance", "true",
                  "-e", "uiProfile", profile, "-e", "uiScenario", scenario, RUNNER]

    def instrument(label):
        try:
            result = command(args, timeout=1800)
        except subprocess.CalledProcessError as error:
            (output / f"{label}.log").write_text(error.output or "")
            raise
        (output / f"{label}.log").write_text(result + "\n")
        if "UI PERFORMANCE AUDIT PASSED" not in result or "FAIL:" in result:
            raise ValueError(f"Functional audit did not pass: {label}")
    if cache == "warm-disk":
        instrument("warmup")
        command(adb + ["shell", "am", "force-stop", PACKAGE])
    capture_device(adb, output, "before")
    time.sleep(settle)
    # A failed run must never be able to reuse a warmup CSV.
    command(adb + ["shell", "run-as", PACKAGE, "rm", "-f", "files/ui-frames.csv"])
    instrument("measured")
    raw = subprocess.check_output(adb + ["exec-out", "run-as", PACKAGE, "cat", "files/ui-frames.csv"], timeout=120)
    frame_path = output / "ui-frames.csv"
    frame_path.write_bytes(raw)
    capture_device(adb, output, "after")
    if device_identity(adb) != identity:
        raise ValueError("Device identity or display controls changed during audit")
    metrics = summarize_csv(frame_path, min_frames)
    require_scenario_coverage(metrics, scenario)
    write_json(output / "sample.json", {"sha": manifest["sha"], "raw_sha256": digest(frame_path), "metrics": metrics})
    return metrics


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--allow-reset-isolated-audit", action="store_true",
                        help="Permit clearing only com.ambient.tv.uiperfaudit before each run")
    parser.add_argument("--baseline-worktree", required=True, type=Path)
    parser.add_argument("--candidate-worktree", required=True, type=Path)
    parser.add_argument("--candidate-sha", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--profile", choices=("balanced", "low", "maximum", "auto"), default="balanced")
    parser.add_argument("--scenario", choices=SCENARIOS, default="all")
    parser.add_argument("--cache", choices=("cold", "warm-disk"), default="cold")
    parser.add_argument("--rounds", type=int, default=5)
    parser.add_argument("--calibrations", type=int, default=5)
    parser.add_argument("--min-frames", type=int, default=10)
    parser.add_argument("--settle-seconds", type=float, default=10)
    options = parser.parse_args()
    if not options.allow_reset_isolated_audit:
        parser.error("Explicit --allow-reset-isolated-audit required")
    if (options.rounds < 5 or options.calibrations < 5 or options.min_frames < 10 or
            not math.isfinite(options.settle_seconds) or options.settle_seconds < 0):
        parser.error("Require >=5 pairs/calibrations, at least 10 frames per phase and nonnegative settle time")
    if len(options.candidate_sha) != 40 or any(c not in "0123456789abcdef" for c in options.candidate_sha):
        parser.error("Use the exact 40-character candidate SHA")
    output = options.output.resolve()
    baseline_tree, candidate_tree = options.baseline_worktree.resolve(), options.candidate_worktree.resolve()
    if baseline_tree == candidate_tree or any(output.is_relative_to(tree) for tree in (baseline_tree, candidate_tree)):
        parser.error("Use separate clean worktrees and output outside both")
    output.mkdir(parents=True, exist_ok=False)
    adb = ["adb", "-s", options.serial]
    try:
        identity = device_identity(adb)
        abi = identity["abi"]
        if abi not in ("x86", "x86_64", "arm64-v8a", "armeabi-v7a"):
            raise ValueError(f"Unsupported ABI {abi}")
        write_json(output / "run.json", {**vars(options), "baseline_worktree": str(baseline_tree),
                   "candidate_worktree": str(candidate_tree), "output": str(output), "baseline_sha": BASELINE,
                   "device": identity, "release_qualified": False})
        for name in ("baseline", "candidate"):
            (output / name).mkdir()
        base = build(baseline_tree, BASELINE, abi, output / "baseline")
        cand = build(candidate_tree, options.candidate_sha, abi, output / "candidate")
        def sample(manifest, directory):
            print(f"Audit {directory.name}", flush=True)
            return run_sample(adb, manifest, identity, directory, options.profile, options.scenario,
                              options.cache, options.min_frames, options.settle_seconds)
        calibration = [sample(base, output / f"calibration-{index:02d}") for index in range(options.calibrations)]
        frozen = freeze_noise(calibration)
        write_json(output / "frozen-noise.json", frozen)
        pairs = []
        for index in range(options.rounds):
            measured = {}
            order = (("baseline", base), ("candidate", cand)) if index % 2 == 0 else (("candidate", cand), ("baseline", base))
            for name, manifest in order:
                measured[name] = sample(manifest, output / f"pair-{index:02d}-{name}")
            pairs.append((measured["baseline"], measured["candidate"]))
        result = evaluate_pairs(frozen, pairs)
        write_json(output / "result.json", result)
        print(result["verdict"])
        return 0 if result["verdict"] == "diagnostic_benefit_no_detected_regression" else 1
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        write_json(output / "result.json", {"verdict": "blocked", "release_qualified": False, "error": str(error)})
        print(f"Blocked: {error}")
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
