#!/usr/bin/env python3
"""Capture independent paired runs of the isolated, debuggable UI audit APK.

Only .uiperfaudit packages are reset; never use the installed production app.
The current instrumented workload is diagnostic, not release/device qualification.
"""
import argparse
import json
import re
import subprocess
import sys
import time
from pathlib import Path

from ui_performance_ab import MIN_PAIRS, SCHEMA, compare, digest, manifest, metrics, need, validate_intervals

PACKAGE = "com.ambient.tv.uiperfaudit"
TEST = PACKAGE + ".test"
RUNNER = TEST + "/com.ambient.tv.ui.player.PlaybackAuditInstrumentation"


def command(args, timeout=180):
    return subprocess.run(args, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          timeout=timeout).stdout


def apk_identity(aapt, path, package):
    raw = command([aapt, "dump", "badging", str(path)]).decode("utf-8", errors="replace")
    match = re.search(r"^package: name='([^']+)'", raw, re.MULTILINE)
    need(match is not None and match[1] == package, f"Unexpected APK package: {path}")
    return {"file": str(path.resolve()), "sha256": digest(path), "package": package}


def artifacts(aapt, sha, app, test):
    need(bool(re.fullmatch(r"[0-9a-f]{40}", sha)), "Full lowercase commit SHA required")
    return {"commit": sha, "app": apk_identity(aapt, app, PACKAGE), "test": apk_identity(aapt, test, TEST)}


def boot_identity(shell):
    """Use a per-boot kernel UUID, or Android's persistent boot counter."""
    try:
        boot_id = shell("cat", "/proc/sys/kernel/random/boot_id")
    except subprocess.CalledProcessError:
        boot_id = ""
    if re.fullmatch(r"[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}", boot_id):
        return "uuid:" + boot_id.lower()
    count = shell("settings", "get", "global", "boot_count")
    need(re.fullmatch(r"[0-9]+", count) is not None, "Cannot verify device boot identity")
    return "count:" + str(int(count))


def capture(args, output, run=command, sleep=time.sleep):
    def adb(*parts, timeout=180):
        return run(["adb", "-s", args.serial, *parts], timeout=timeout)

    def shell(*parts):
        return adb("shell", *parts).decode("utf-8", errors="replace").strip()

    def save(path, data):
        path.write_bytes(data)

    cache = getattr(args, "cache", "cold")
    need(cache in ("cold", "warm-disk"), "Unsupported cache mode")

    def configuration():
        return {"device": args.serial, "boot_identity": boot_identity(shell),
                "firmware": shell("getprop", "ro.build.fingerprint"),
                "abi": shell("getprop", "ro.product.cpu.abi"), "sdk": shell("getprop", "ro.build.version.sdk"),
                "scenario": args.scenario, "profile": args.profile, "resolution": shell("wm", "size"),
                "density": shell("wm", "density"), "refresh_rate": args.refresh_rate,
                "peak_refresh_setting": shell("settings", "get", "system", "peak_refresh_rate"),
                "min_refresh_setting": shell("settings", "get", "system", "min_refresh_rate"),
                "cache": cache + "/internal-scenario-warmup", "fixture": args.fixture,
                "build": args.build, "cooldown_seconds": str(args.cooldown),
                "baseline_app_sha256": baseline["app"]["sha256"], "baseline_test_sha256": baseline["test"]["sha256"]}

    need(args.confirm_reset_audit_app, "Explicit --confirm-reset-audit-app required")
    need(args.pairs >= MIN_PAIRS and args.cooldown >= 0, "Invalid pair count or cooldown")
    phases = json.loads(args.phases.read_text(encoding="utf-8"))
    need(isinstance(phases, list) and bool(phases) and all(isinstance(p, str) and p for p in phases)
         and len(set(phases)) == len(phases), "Declare unique expected phases")
    baseline = artifacts(args.aapt, args.baseline_sha, args.baseline_app, args.baseline_test)
    if args.mode == "aa":
        need(args.candidate_sha is None and args.candidate_app is None and args.candidate_test is None,
             "Calibration accepts baseline APKs only")
        candidate = baseline
    else:
        need(all((args.candidate_sha, args.candidate_app, args.candidate_test)), "Candidate SHA and both APKs required")
        candidate = artifacts(args.aapt, args.candidate_sha, args.candidate_app, args.candidate_test)
        need(candidate["commit"] != baseline["commit"], "Comparison requires distinct commits")
    config = configuration()
    need(all(config.values()), "Missing device/configuration values")
    frozen_sha = None
    if args.mode == "ab":
        need(args.frozen is not None, "Freeze independent A/A calibration before collecting candidate data")
        frozen = json.loads(args.frozen.read_text(encoding="utf-8"))
        need(frozen.get("schema") == SCHEMA and frozen.get("pairs", 0) >= MIN_PAIRS
             and frozen.get("baseline_sha") == baseline["commit"] and frozen.get("configuration") == config
             and set(frozen.get("noise", {})) == set(phases), "Frozen calibration does not match this capture")
        intervals = frozen.get("calibration_vsync_intervals")
        need(isinstance(intervals, list) and len(intervals) == 2 * frozen["pairs"],
             "Missing calibration capture intervals")
        validate_intervals(intervals)
        frozen_sha = digest(args.frozen)
    else:
        need(args.frozen is None, "A/A calibration must not consume a frozen gate")
    output.mkdir(parents=True, exist_ok=False)
    (output / "artifacts.json").write_text(json.dumps({"a": baseline, "b": candidate}, indent=2) + "\n")
    pairs = []
    for i in range(args.pairs):
        order = "ab" if i % 2 == 0 else "ba"
        pair = {"order": order}
        for side in order:
            build = baseline if side == "a" else candidate
            folder = output / f"pair-{i+1:02d}-{side}"
            folder.mkdir()
            for kind in ("app", "test"):
                need(digest(Path(build[kind]["file"])) == build[kind]["sha256"], "APK changed during capture")
            need(boot_identity(shell) == config["boot_identity"], "Device rebooted before audit run")
            installed = set(shell("pm", "list", "packages").splitlines())
            for package in (TEST, PACKAGE):
                if f"package:{package}" in installed:
                    need("Success" in adb("uninstall", package).decode(), f"Cannot reset {package}")
            for kind in ("app", "test"):
                need("Success" in adb("install", build[kind]["file"]).decode(), f"Cannot install {kind}")
            need(RUNNER in shell("pm", "list", "instrumentation", PACKAGE), "Expected instrumentation not installed")
            adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
            if cache == "warm-disk":
                warmup = adb("shell", "am", "instrument", "-w", "-e", "uiPerformance", "true",
                             "-e", "uiProfile", args.profile, "-e", "uiScenario", args.scenario, RUNNER, timeout=1800)
                save(folder / "warmup.txt", warmup)
                need(b"UI PERFORMANCE AUDIT PASSED" in warmup and b"FAIL:" not in warmup, "Warmup did not pass")
                adb("shell", "am", "force-stop", PACKAGE)
                adb("shell", "run-as", PACKAGE, "rm", "-f", "files/ui-frames.csv")
            sleep(args.cooldown)
            need(configuration() == config, "Device configuration changed during capture")
            for service in ("display", "thermalservice", "battery"):
                save(folder / f"before-{service}.txt", adb("shell", "dumpsys", service))
            log = adb("shell", "am", "instrument", "-w", "-e", "uiPerformance", "true",
                      "-e", "uiProfile", args.profile, "-e", "uiScenario", args.scenario, RUNNER, timeout=1800)
            save(folder / "instrumentation.txt", log)
            need(b"UI PERFORMANCE AUDIT PASSED" in log and b"FAIL:" not in log, "Audit did not pass")
            csv_path = folder / "ui-frames.csv"
            save(csv_path, adb("exec-out", "run-as", PACKAGE, "cat", "files/ui-frames.csv"))
            need(set(metrics(csv_path)) == set(phases), "Unexpected/missing frame phases")
            for service in ("display", "thermalservice", "battery"):
                save(folder / f"after-{service}.txt", adb("shell", "dumpsys", service))
            need(configuration() == config, "Device configuration changed during audit")
            pair[side] = str(csv_path.relative_to(output))
        pair["raw_sha256"] = [digest(output / pair[side]) for side in ("a", "b")]
        pairs.append(pair)
    result = {"mode": args.mode, "baseline_sha": baseline["commit"], "other_sha": candidate["commit"],
              "configuration": config, "expected_phases": phases, "pairs": pairs,
              "artifacts_sha256": digest(output / "artifacts.json")}
    if frozen_sha is not None:
        need(digest(args.frozen) == frozen_sha, "Frozen calibration changed during capture")
        result["frozen_sha256"] = frozen_sha
    target = output / "manifest.json"
    # Do not publish a completed manifest until the complete capture validates.
    pending = output / "manifest.pending.json"
    pending.write_text(json.dumps(result, indent=2) + "\n")
    if args.mode == "ab":
        # Regression/inconclusive is a valid completed measurement; invalid provenance is not.
        compare(pending, args.frozen)
    else:
        manifest(pending, args.mode)
    pending.replace(target)
    return target


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("aa", "ab"))
    parser.add_argument("--serial", required=True)
    parser.add_argument("--aapt", default="aapt")
    parser.add_argument("--baseline-sha", required=True)
    parser.add_argument("--baseline-app", type=Path, required=True)
    parser.add_argument("--baseline-test", type=Path, required=True)
    parser.add_argument("--candidate-sha")
    parser.add_argument("--candidate-app", type=Path)
    parser.add_argument("--candidate-test", type=Path)
    parser.add_argument("--scenario", required=True)
    parser.add_argument("--profile", choices=("balanced", "low", "maximum", "auto"), required=True)
    parser.add_argument("--refresh-rate", required=True, help="Verified actual display refresh rate")
    parser.add_argument("--fixture", required=True, help="Pinned workload/fixture identity")
    parser.add_argument("--build", required=True, help="Matching build/toolchain configuration")
    parser.add_argument("--phases", type=Path, required=True, help="JSON array of expected frame phase names")
    parser.add_argument("--frozen", type=Path, help="Required frozen A/A calibration for ab")
    parser.add_argument("--pairs", type=int, default=5)
    parser.add_argument("--cache", choices=("cold", "warm-disk"), default="cold")
    parser.add_argument("--cooldown", type=float, default=30)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--confirm-reset-audit-app", action="store_true")
    args = parser.parse_args()
    try:
        print(capture(args, args.output))
        return 0
    except (OSError, ValueError, TypeError, KeyError, subprocess.SubprocessError) as error:
        print(f"CAPTURE FAILED/UNKNOWN: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
