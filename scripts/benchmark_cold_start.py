"""Capture paired process-cold TTID samples for two pinned APKs with adb."""
import argparse
import hashlib
import json
import math
import random
import re
import statistics
import subprocess
import time
import uuid
from contextlib import contextmanager, nullcontext
from pathlib import Path


LAUNCH_TIMEOUT_SECONDS = 60
TRACE_START_MARGIN_SECONDS = 15
LEGACY_TRACE_ARM_SECONDS = 3


def run(*args, timeout=60):
    return subprocess.run(args, text=True, capture_output=True, check=True, timeout=timeout).stdout


def apk_metadata(apk, aapt):
    badging = run(aapt, "dump", "badging", str(apk))
    package = re.search(r"^package: name='([\w.]+)' versionCode='(\d+)' versionName='([^']*)'", badging, re.M)
    if not package:
        raise ValueError(f"Missing package metadata in {apk}")
    with apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    native = re.search(r"^native-code: (.+)$", badging, re.M)
    return {
        "apk": str(apk.resolve()), "sha256": digest, "package": package[1],
        "version_code": int(package[2]), "version_name": package[3],
        "abis": re.findall(r"'([^']+)'", native[1]) if native else [],
    }


def component_name(activity):
    package, name = activity.split("/", 1)
    return package, package + name if name.startswith(".") else name


def ttid(launch, activity):
    def field(name):
        match = re.search(rf"^{name}: (.+)$", launch, re.M)
        return match[1].strip() if match else None

    value = field("TotalTime")
    if field("Status") != "ok" or field("LaunchState") != "COLD" or not value or not value.isdecimal() or int(value) == 0:
        raise ValueError("am start did not report a successful COLD start with TotalTime")
    reported = field("Activity")
    if not reported or "/" not in reported or component_name(reported) != component_name(activity):
        raise ValueError("am start timed a different Activity")
    return int(value)


def distribution(values):
    return {"median_ms": statistics.median(values), "p95_ms": sorted(values)[math.ceil(.95 * len(values)) - 1]}


@contextmanager
def perfetto_trace(adb, package, output, duration):
    remote = f"/data/misc/perfetto-traces/ambient-startup-{uuid.uuid4().hex}.pftrace"
    config = ("--time", f"{duration}s", "--buffer", "32mb", "--app", package, "--out", remote,
              "am", "wm", "gfx", "view", "input", "sched/sched_switch")
    try:
        pid = adb("shell", "perfetto", "--background-wait", *config, timeout=40)
    except subprocess.CalledProcessError:
        # Android 12 and older lack --background-wait. --background returns before the data
        # sources are armed, so wait out their startup before the timed launch.
        pid = adb("shell", "perfetto", "--background", *config, timeout=40)
        time.sleep(LEGACY_TRACE_ARM_SECONDS)
    if not pid.isdecimal() or int(pid) <= 1:
        raise ValueError("Perfetto did not return a session PID")
    started = time.monotonic()
    try:
        yield
    finally:
        # The duration is a fallback if adb disconnects. SIGTERM finalizes the trace promptly.
        try:
            if time.monotonic() - started < duration - 1:
                adb("shell", "kill", "-TERM", pid)
            deadline = time.monotonic() + 10
            while pid in adb("shell", "ps", "-A", "-o", "PID").split():
                if time.monotonic() >= deadline:
                    raise ValueError("Perfetto did not finish")
                time.sleep(.2)
            adb("pull", remote, str(output))
            if not output.is_file() or output.stat().st_size == 0:
                raise ValueError("Empty Perfetto trace")
        finally:
            adb("shell", "rm", "-f", remote)


def capture(args):
    def adb(*command, timeout=60):
        return run("adb", "-s", args.serial, *command, timeout=timeout).strip()

    apks = {"baseline": apk_metadata(args.baseline_apk, args.aapt),
            "candidate": apk_metadata(args.candidate_apk, args.aapt)}
    baseline, candidate = apks.values()
    if baseline["package"] != candidate["package"] or baseline["version_code"] != candidate["version_code"]:
        raise ValueError("APK package and version code must match")
    if baseline["sha256"] == candidate["sha256"]:
        raise ValueError("Use distinct APKs")
    package = baseline["package"]
    if not package.endswith((".uiperfaudit", ".profilecapture")) and not args.replace_on_dedicated_device:
        raise ValueError("Production package changes require --replace-on-dedicated-device")
    expected_activity = args.expected_activity or args.activity
    for component in (args.activity, expected_activity):
        if not re.fullmatch(r"[a-zA-Z0-9_.]+/[a-zA-Z0-9_.]+", component) or component.split("/", 1)[0] != package:
            raise ValueError("Both launch and expected activity must belong to the benchmark APK")
    launch_args = ["shell", "am", "start", "-W", "-n", args.activity, "-a", "android.intent.action.MAIN"]
    if args.category:
        launch_args += ["-c", args.category]
    device = {name: adb("shell", "getprop", prop) for name, prop in {
        "model": "ro.product.model", "fingerprint": "ro.build.fingerprint",
        "sdk": "ro.build.version.sdk", "abi": "ro.product.cpu.abi",
    }.items()}
    if not all(device.values()) or any(apk["abis"] and device["abi"] not in apk["abis"] for apk in apks.values()):
        raise ValueError("Device metadata or matching APK ABI missing")
    args.output.mkdir(parents=True, exist_ok=False)
    metadata = {
        "apks": apks, "device": device, "activity": args.activity, "expected_activity": expected_activity,
        "category": args.category, "fixture": args.fixture,
        "compile_filter": "verify", "rounds": args.rounds, "seed": args.seed,
        "settle_seconds": args.settle_seconds, "metric": "adb am start -W TotalTime (TTID)",
        "perfetto": args.perfetto,
        "trace_tail_seconds": args.trace_tail_seconds if args.perfetto else 0,
    }
    (args.output / "metadata.json").write_text(json.dumps(metadata, indent=2) + "\n")

    rng = random.Random(args.seed)
    samples = []
    with (args.output / "samples.jsonl").open("x", encoding="utf-8") as log:
        for index in range(args.rounds):
            order = list(apks)
            rng.shuffle(order)
            for arm in order:
                sample = {"pair": index, "arm": arm, "ttid_ms": None}
                try:
                    apk = apks[arm]["apk"]
                    with Path(apk).open("rb") as stream:
                        if hashlib.file_digest(stream, "sha256").hexdigest() != apks[arm]["sha256"]:
                            raise ValueError("APK changed during capture")
                    if adb("install", "-r", apk, timeout=240).splitlines()[-1:] != ["Success"]:
                        raise ValueError("APK install failed")
                    if adb("shell", "cmd", "package", "compile", "-f", "-m", "verify", package) != "Success":
                        raise ValueError("ART verify compilation failed")
                    adb("shell", "am", "force-stop", package)
                    time.sleep(args.settle_seconds)
                    trace = args.output / f"{index:03d}-{arm}.pftrace"
                    duration = LAUNCH_TIMEOUT_SECONDS + TRACE_START_MARGIN_SECONDS + args.trace_tail_seconds
                    trace_context = perfetto_trace(adb, package, trace, duration=duration) if args.perfetto else nullcontext()
                    with trace_context:
                        sample["launch"] = adb(*launch_args, timeout=LAUNCH_TIMEOUT_SECONDS)
                        launch_ttid = ttid(sample["launch"], expected_activity)
                        if args.perfetto and args.trace_tail_seconds:
                            time.sleep(args.trace_tail_seconds)
                    if args.perfetto:
                        sample["perfetto"] = trace.name
                    sample["ttid_ms"] = launch_ttid
                except (OSError, ValueError, subprocess.SubprocessError) as error:
                    sample["error"] = str(error)
                samples.append(sample)
                log.write(json.dumps(sample) + "\n")
                log.flush()
    failed = sum(sample["ttid_ms"] is None for sample in samples)
    result = {"failed_samples": failed, "status": "incomplete" if failed else "captured", "release_qualified": False}
    if not failed:
        groups = {arm: [sample["ttid_ms"] for sample in samples if sample["arm"] == arm] for arm in apks}
        result["ttid"] = {arm: distribution(values) for arm, values in groups.items()}
        result["paired_candidate_minus_baseline"] = distribution([
            candidate_ms - baseline_ms for baseline_ms, candidate_ms in zip(groups["baseline"], groups["candidate"])
        ])
    (args.output / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    return 2 if failed else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--activity", required=True, help="Explicit package/component used to launch the app")
    parser.add_argument("--expected-activity", help="Expected timed component, including an intentional launcher redirect")
    parser.add_argument("--category", choices=("android.intent.category.LAUNCHER", "android.intent.category.LEANBACK_LAUNCHER"),
                        help="Launcher intent category used by the fixture")
    parser.add_argument("--fixture", required=True, help="Label of the seeded device and route configuration")
    parser.add_argument("--aapt", default="aapt")
    parser.add_argument("--baseline-apk", type=Path, required=True)
    parser.add_argument("--candidate-apk", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--rounds", type=int, default=30)
    parser.add_argument("--settle-seconds", type=float, default=30)
    parser.add_argument("--seed", type=int, default=772)
    parser.add_argument("--perfetto", action="store_true", help="Save a bounded Perfetto trace for each sample")
    parser.add_argument("--trace-tail-seconds", type=int, default=15, metavar="0–60",
                        help="Keep Perfetto recording after the first frame (default: 15 seconds)")
    parser.add_argument("--replace-on-dedicated-device", action="store_true")
    args = parser.parse_args()
    if args.rounds < 2 or not math.isfinite(args.settle_seconds) or args.settle_seconds < 0:
        parser.error("Use at least two pairs and a nonnegative finite cooldown")
    if not 0 <= args.trace_tail_seconds <= 60:
        parser.error("Use a Perfetto trace tail between 0 and 60 seconds")
    try:
        return capture(args)
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    raise SystemExit(main())
