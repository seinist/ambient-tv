#!/usr/bin/env python3
"""Build pinned worktrees and run the shared paired UI diagnostic engine."""
import argparse
import json
import math
import re
import shutil
import subprocess
import sys
from pathlib import Path

from capture_ui_performance_ab import capture, command
from ui_performance_ab import compare, digest, freeze, need, MIN_PAIRS

BASELINE = "8499add417bc4f6966e0de698aec9205b2ea89ff"
SCENARIOS = ("all", "home", "home-depth", "home-static", "library-grid", "library-landscape",
             "library-info", "library-cinematic", "library-grid-density")


def write_json(path, data):
    with path.open("x", encoding="utf-8") as stream:
        json.dump(data, stream, indent=2, allow_nan=False)
        stream.write("\n")


def require_scenario_coverage(phases, scenario):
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
    observed = {phase.split("/", 1)[0] for phase in phases}
    need(expected <= observed, f"Missing required scenario phases: {sorted(expected - observed)}")


def build(worktree, sha, abi, output):
    def verify():
        need(subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=worktree, text=True).strip() == sha,
             f"Wrong commit in {worktree}")
        need(not subprocess.check_output(["git", "status", "--porcelain", "--untracked-files=normal"],
                                         cwd=worktree, text=True).strip(), f"Dirty worktree: {worktree}")
    output.mkdir()
    verify()
    paths = [worktree / f"app/build/outputs/apk/debug/app-{abi}-debug.apk",
             worktree / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"]
    # A clean Git status does not cover ignored Gradle output. Never archive an APK
    # left behind by a previous build if an expected task silently produces no file.
    need(all(path.resolve() == path for path in paths), "Audit APK output path uses a symlink")
    relative_paths = [str(path.relative_to(worktree)) for path in paths]
    need(not subprocess.check_output(["git", "ls-files", "--", *relative_paths],
                                     cwd=worktree, text=True).strip(), "Audit APK output is tracked by Git")
    for path in paths:
        path.unlink(missing_ok=True)
    args = ["./gradlew", ":app:assembleDebug", ":app:assembleDebugAndroidTest", f"-PAPK_ABI={abi}",
            "-PAUDIT_APP_SUFFIX=.uiperfaudit", "-PtestBuildType=debug", "--no-daemon", "--console=plain",
            "--rerun-tasks", "--no-build-cache"]
    with (output / "build.log").open("w") as log:
        subprocess.run(args, cwd=worktree, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=7200)
    verify()
    need(all(path.resolve() == path and path.is_file() and path.stat().st_size > 0 for path in paths),
         "Build did not produce both fresh audit APKs")
    saved = [output / "app.apk", output / "test.apk"]
    for source, target in zip(paths, saved):
        shutil.copyfile(source, target)
    verify()
    write_json(output / "build.json", {"sha": sha, "worktree": str(worktree), "args": args,
               "artifacts": [{"path": str(path), "sha256": digest(path)} for path in saved]})
    return saved


def execute(options):
    output = options.output.resolve()
    baseline, candidate = options.baseline_worktree.resolve(), options.candidate_worktree.resolve()
    need(baseline != candidate and not any(output.is_relative_to(tree) for tree in (baseline, candidate)),
         "Use separate clean worktrees and output outside both")
    need(options.allow_reset_isolated_audit, "Explicit --allow-reset-isolated-audit required")
    need(options.rounds >= MIN_PAIRS and options.calibrations >= MIN_PAIRS and
         math.isfinite(options.settle_seconds) and options.settle_seconds >= 0, "Invalid run counts or cooldown")
    need(all(re.fullmatch(r"[0-9a-f]{40}", sha) for sha in (options.baseline_sha, options.candidate_sha))
         and options.baseline_sha != options.candidate_sha, "Distinct exact commit SHAs required")
    phases = json.loads(options.phases.read_text())
    need(isinstance(phases, list) and all(isinstance(p, str) and p for p in phases), "Invalid phase declaration")
    require_scenario_coverage(phases, options.scenario)
    output.mkdir(parents=True, exist_ok=False)
    try:
        abi = command(["adb", "-s", options.serial, "shell", "getprop", "ro.product.cpu.abi"]).decode().strip()
        need(abi in ("x86", "x86_64", "arm64-v8a", "armeabi-v7a"), f"Unsupported ABI: {abi}")
        phase_file = output / "phases.json"
        write_json(phase_file, phases)
        base_app, base_test = build(baseline, options.baseline_sha, abi, output / "baseline")
        cand_app, cand_test = build(candidate, options.candidate_sha, abi, output / "candidate")
        common = dict(serial=options.serial, aapt=options.aapt, baseline_sha=options.baseline_sha,
                      baseline_app=base_app, baseline_test=base_test, scenario=options.scenario,
                      profile=options.profile, refresh_rate=options.refresh_rate, fixture=options.fixture,
                      build=options.build_id, phases=phase_file, cache=options.cache,
                      cooldown=options.settle_seconds, confirm_reset_audit_app=True)
        aa = capture(argparse.Namespace(**common, mode="aa", candidate_sha=None, candidate_app=None,
                                       candidate_test=None, frozen=None, pairs=options.calibrations), output / "aa")
        frozen = output / "frozen-noise.json"
        write_json(frozen, freeze(aa))
        ab = capture(argparse.Namespace(**common, mode="ab", candidate_sha=options.candidate_sha,
                                       candidate_app=cand_app, candidate_test=cand_test, frozen=frozen,
                                       pairs=options.rounds), output / "ab")
        result = compare(ab, frozen)
        write_json(output / "result.json", result)
        print(result["verdict"])
        return 0 if result["verdict"] == "partial_pass" else 1
    except (OSError, ValueError, TypeError, KeyError, subprocess.SubprocessError) as error:
        write_json(output / "result.json", {"verdict": "blocked", "release_qualified": False, "error": str(error)})
        print(f"Blocked: {error}")
        return 2


def main():
    if sys.argv[1:2] == ["cold-start"]:
        from benchmark_cold_start import main as cold_start
        del sys.argv[1]
        return cold_start()

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--allow-reset-isolated-audit", action="store_true")
    parser.add_argument("--aapt", default="aapt")
    parser.add_argument("--baseline-worktree", required=True, type=Path)
    parser.add_argument("--baseline-sha", default=BASELINE)
    parser.add_argument("--candidate-worktree", required=True, type=Path)
    parser.add_argument("--candidate-sha", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--profile", choices=("balanced", "low", "maximum", "auto"), default="balanced")
    parser.add_argument("--scenario", choices=SCENARIOS, default="all")
    parser.add_argument("--cache", choices=("cold", "warm-disk"), default="cold")
    parser.add_argument("--rounds", type=int, default=5)
    parser.add_argument("--calibrations", type=int, default=5, help="Independent A/A pairs")
    parser.add_argument("--settle-seconds", type=float, default=30)
    parser.add_argument("--refresh-rate", required=True)
    parser.add_argument("--fixture", required=True)
    parser.add_argument("--build-id", required=True)
    parser.add_argument("--phases", required=True, type=Path)
    try:
        return execute(parser.parse_args())
    except (OSError, ValueError, TypeError, KeyError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    raise SystemExit(main())
