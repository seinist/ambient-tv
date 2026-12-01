"""Run all available profiles in rotated, paired rounds on one Android device."""
import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import time
from types import SimpleNamespace
from run_core_benchmark import run, sha
from core_benchmark_capture import (MAX_FRAMES, MAX_REPORT_BYTES, snapshot, snapshot_digest,
                                    frame_window, parse_jit_counters, validate_thermal)
from core_benchmark_fixture import validate_output_location
from compare_core_profiles import compare, PUBLIC, unique_object, valid_digest


CAPTURE_REQUIRED = {"capture.csv", "capture-thermal.csv", "capture-summary.json"}
CAPTURE_OPTIONAL = {"capture-output.json", "capture-state.bin", "jit-counters.txt"}


def require_capture_digest(meta, name, actual):
    if meta["capture_sha256"].get(name) != actual:
        raise ValueError("Capture differs from verified transfer: " + name)
    return actual


def read_matrix_capture(target, warmup, measured):
    """Bind the runner's metadata, exact build report and workload window."""
    def object_snapshot(name):
        data, digest = snapshot(target, name, MAX_REPORT_BYTES)
        obj = json.loads(data.decode("utf-8"), object_pairs_hook=unique_object)
        if not isinstance(obj, dict):
            raise ValueError(f"Invalid capture JSON object: {name}")
        return obj, digest

    meta, metadata_sha = object_snapshot("metadata.json")
    summary, summary_digest = object_snapshot("capture-summary.json")
    build, report_sha = object_snapshot("build.json")
    if meta.get("build_report_sha256") != report_sha:
        raise ValueError("Build report differs from verified runner receipt")
    receipt = meta.get("capture_sha256")
    if (not isinstance(receipt, dict) or not CAPTURE_REQUIRED <= receipt.keys()
            or not receipt.keys() <= CAPTURE_REQUIRED | CAPTURE_OPTIONAL
            or any(not valid_digest(digest) for digest in receipt.values())):
        raise ValueError("Missing or invalid capture transfer receipt")
    require_capture_digest(meta, "capture-summary.json", summary_digest)
    # JSON serialization preserves type distinctions (e.g. true vs 1)
    # that ordinary Python dict equality would otherwise erase.
    def canonical(value):
        return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False)
    if not isinstance(meta.get("build"), dict) or canonical(meta["build"]) != canonical(build):
        raise ValueError("Capture metadata does not match the observed build report")
    for obj in (meta, summary):
        for key, expected in (("warmup_frames", warmup), ("measured_frames", measured),
                              ("frames", warmup + measured)):
            if type(obj.get(key)) is not int or obj[key] != expected:
                raise ValueError(f"Incorrect capture window: {key}")
    if type(summary.get("page_size")) is not int or summary["page_size"] not in (4096, 16384, 65536):
        raise ValueError("Invalid runtime page size")
    evidence = {**receipt, "metadata.json": metadata_sha, "build.json": report_sha}
    return meta, summary, report_sha, evidence


def read_verified_window(target, meta, summary, warmup, measured):
    """Validate transferred trace and thermal evidence and bind per-frame A/V timing."""
    trace, trace_hash = snapshot(target, "capture.csv")
    require_capture_digest(meta, "capture.csv", trace_hash)
    frames, _, _ = frame_window(trace, summary["fps"], warmup, measured, diagnostic=True)
    del trace
    first, last = frames[0][0], frames[-1][0] + frames[-1][1]
    schedule = hashlib.sha256()
    for _, _, rate, samples in frames:
        schedule.update((repr((rate, samples)) + "\n").encode("ascii"))
    del frames
    thermal, thermal_hash = snapshot(target, "capture-thermal.csv")
    require_capture_digest(meta, "capture-thermal.csv", thermal_hash)
    validate_thermal(thermal, first, last, True)
    return {"trace_sha256": trace_hash, "thermal_sha256": thermal_hash,
            "timing_sha256": schedule.hexdigest(), "first_ns": first, "last_ns": last}


def verify_capture_evidence(output, captures):
    """Recheck every observed receipt, including earlier replays, before acceptance."""
    for directory, receipt in captures.items():
        for name, expected in receipt.items():
            limit = MAX_REPORT_BYTES if name.endswith((".json", ".txt")) else None
            relative = directory + "/" + name
            actual = (snapshot_digest(output, relative, limit) if limit is not None
                      else snapshot_digest(output, relative))
            if actual != expected:
                raise ValueError("Benchmark evidence changed before acceptance: " + relative)


def require_sequential_window(previous_end, window):
    if previous_end is not None and window["first_ns"] < previous_end:
        raise ValueError("Overlapping or reversed benchmark capture windows")
    return window["last_ns"]


def require_replay_schedule(windows, expected=None):
    if not windows:
        raise ValueError("Missing correctness replay timing schedule")
    reference = expected if expected is not None else windows[0]
    if any(value != reference for value in windows):
        raise ValueError("Incomparable correctness replay A/V timing schedule")


def validate_workload(results, warmup=None, measured=None, diagnostic=False):
    """Reject apparent speedups caused by less rendering or missing audio."""
    if not isinstance(results, (list, tuple)) or not results:
        raise ValueError("Missing paired workload")
    counts_by_pair = {}
    geometry = None
    timing = None
    for row in results:
        if not isinstance(row, dict):
            raise ValueError("Invalid workload row")
        round_id, profile = row.get("round"), row.get("profile")
        if (type(round_id) is not int or round_id < 0 or not isinstance(profile, str)
                or not re.fullmatch(r"[a-z0-9-]+", profile)):
            raise ValueError("Invalid workload round/profile identity")
        pair = (round_id, profile)
        if pair in counts_by_pair:
            raise ValueError("Duplicate paired workload")
        if warmup is not None:
            for key, expected in (("warmup_frames", warmup), ("measured_frames", measured),
                                  ("frames", warmup + measured)):
                if type(row.get(key)) is not int or row[key] != expected:
                    raise ValueError("Missing or incorrect measured workload window")
        values = [row.get(k) for k in ("video_frames", "fresh_frames", "duplicate_frames", "audio_frames")]
        if any(type(n) is not int or n < 0 for n in values):
            raise ValueError("Invalid workload counters")
        video, fresh, duplicate, audio = values
        if not fresh or fresh + duplicate != video or any(type(row.get(k)) is not int or row[k] <= 0 for k in ("width", "height")) or type(row.get("hardware")) is not bool:
            raise ValueError("Incomplete rendered workload")
        if diagnostic:
            if not isinstance(row.get("av_hash"), str) or not re.fullmatch(r"[0-9a-f]{16}", row["av_hash"]) or any(type(row.get(k)) not in (int, float) or not 0 < row[k] <= limit or not math.isfinite(row[k]) for k, limit in (("fps", 240), ("sample_rate", 384000))):
                raise ValueError("Missing or invalid diagnostic A/V configuration")
            if type(row.get("state_valid")) is not bool or not isinstance(row.get("state_hash"), str) or not re.fullmatch(r"[0-9a-f]{16}", row["state_hash"]):
                raise ValueError("Invalid diagnostic state evidence")
        row_geometry = (row["width"], row["height"], row["hardware"])
        row_timing = (row.get("av_hash"), row.get("sample_rate"), row.get("fps") if diagnostic else None)
        if geometry is None:
            geometry, timing = row_geometry, row_timing
        elif row_geometry != geometry or row_timing != timing:
            raise ValueError("Incomparable render geometry, hardware or dynamic A/V configuration across workload rounds")
        counts_by_pair[pair] = (video, fresh, audio)

    rounds = {n for n, _ in counts_by_pair}
    profiles = {p for _, p in counts_by_pair}
    if "baseline" not in profiles or len(counts_by_pair) != len(rounds) * len(profiles):
        raise ValueError("Incomplete paired workload or missing baseline")
    def compare_counts(actual_counts, expected_counts):
        for actual, expected, percent in zip(actual_counts, expected_counts, (1, 1, 2)):
            # Same 1%/1%/2% tolerances and one-count floor, using integer
            # arithmetic instead of rounding or overflowing float products.
            if expected == 0:
                if actual != 0:
                    raise ValueError("Incomparable workload: unexpected output")
            elif actual == 0 or abs(actual - expected) * 100 > max(100, expected * percent):
                raise ValueError("Incomparable workload: output count differs")

    reference = counts_by_pair[min(rounds), "baseline"]
    for round_id in rounds:
        compare_counts(counts_by_pair[round_id, "baseline"], reference)
    for (round_id, _), actual_counts in counts_by_pair.items():
        compare_counts(actual_counts, counts_by_pair[round_id, "baseline"])


def validate_output_proofs(proofs, require_video=False, state_loaded=False):
    if not proofs or "baseline" not in proofs:
        raise ValueError("Missing correctness baseline")
    baseline=proofs["baseline"]
    for proof in proofs.values():
        for key in ("audio_hash","video_hash"):
            value=proof.get(key)
            if value is None and key=="video_hash" and not require_video:
                continue
            if not isinstance(value,str) or not re.fullmatch(r"[0-9a-f]{16}",value):
                raise ValueError("Missing or invalid output hash: "+key)
        if proof.get("state_loaded") is not state_loaded:
            raise ValueError("Incorrect state interchange execution")
        if (proof["audio_hash"],proof.get("video_hash"))!=(baseline["audio_hash"],baseline.get("video_hash")):
            raise ValueError("Core output differs from baseline")


def correctness_requested(config):
    for key in ("verify_output", "verify_states", "verify_rewind", "require_video_hash"):
        if key in config and type(config[key]) is not bool:
            raise ValueError(f"Invalid correctness flag: {key}")
    return (config.get("verify_output", True) or config.get("verify_states", False)
            or config.get("verify_rewind", False) or config.get("require_video_hash", False))


def validate_performance(report):
    """Fixed conservative regression limits; never infer a speedup from missing data."""
    baseline = report["profiles"]["baseline"]["median"]
    measured = report["measured_frames"]
    for profile, result in report["profiles"].items():
        if profile == "baseline":
            continue
        stats = result["median"]
        for metric, ceiling in (("p50_ms", 10), ("p95_ms", 10), ("p99_ms", 15)):
            delta = stats[metric+"_delta_pct"]
            if not math.isfinite(delta) or delta > ceiling:
                raise ValueError(f"{profile}: {metric} regressed {delta:.2f}% (limit {ceiling}%)")
        if stats["overruns"] > baseline["overruns"] + max(1, measured*0.01):
            raise ValueError(f"{profile}: excessive frame budget overruns")
        # Paired rounds must also satisfy a wider hard limit. A single
        # severely regressed run must not disappear into the median.
        paired = list(zip(report["profiles"]["baseline"]["runs"], result["runs"], strict=True))
        if len(paired) < 3:
            raise ValueError("Incomplete paired performance evidence")
        for before, after in paired:
            for metric, ceiling in (("p50_ms",25),("p95_ms",30),("p99_ms",40)):
                if before[metric] <= 0 or not math.isfinite(after[metric]):
                    raise ValueError("Invalid paired frame time")
                if (after[metric]/before[metric]-1)*100 > ceiling:
                    raise ValueError(f"{profile}: single-round {metric} regression")
            if after["overruns"] > before["overruns"] + max(2, measured*0.03):
                raise ValueError(f"{profile}: single-round frame budget regression")
        # A noisy session is not a trusted measurement, even when median passes.
        for metric in ("p50_ms","p95_ms","p99_ms"):
            values = [after[metric]/before[metric] for before,after in paired]
            middle = sorted(values)[len(values)//2]
            if middle <= 0 or (max(values)-min(values))/middle > 0.35:
                raise UnstablePerformance(f"{profile}: unstable paired {metric} ratios")
    return {"verified": True, "p50_pct":10, "p95_pct":10, "p99_pct":15, "overrun_fraction":0.01,
            "single_round_pct":[25,30,40],"max_relative_spread":0.35}


class UnstablePerformance(ValueError):
    pass


def matrix(args):
    # Retry a noisy session once in a fresh directory, never overwrite evidence.
    out = args.output.resolve()
    if out.exists():
        raise ValueError('Measurement output already exists')
    try:
        return matrix_once(args)
    except UnstablePerformance:
        if not out.is_dir():
            raise
        retry = out.with_name(out.name + '-unstable-first')
        if retry.exists():
            raise
        out.rename(retry)
        time.sleep(max(args.cooldown,30))
        return matrix_once(args)


def matrix_once(args):
    fixture=args.fixture.resolve()
    root=fixture.parent
    data,_=snapshot(root, fixture.name, MAX_REPORT_BYTES)
    config=json.loads(data.decode("utf-8"), object_pairs_hook=unique_object)
    if not isinstance(config, dict):
        raise ValueError("Invalid benchmark fixture")
    def resolve(value):
        return (root/value).resolve()
    profiles=config.get("profiles")
    expected=config.get("required_profiles",list(PUBLIC))
    if (not isinstance(profiles, dict) or not isinstance(expected, list)
            or any(not isinstance(p, str) or not re.fullmatch(r"[a-z0-9-]+",p) for p in expected)
            or any(not isinstance(p, str) or not re.fullmatch(r"[a-z0-9-]+",p) for p in profiles)
            or len(profiles)!=len(expected) or set(expected)!=set(profiles) or "baseline" not in profiles):
        raise ValueError("Invalid, missing or unexpected requested profile")
    try:
        valid_cooldown = (type(args.cooldown) in (int,float) and 0<=args.cooldown
                          and math.isfinite(args.cooldown))
    except OverflowError:
        valid_cooldown = False
    if type(args.rounds) is not int or args.rounds<3 or not valid_cooldown:
        raise ValueError("At least three paired rounds and a finite nonnegative cooldown required")
    warmup=config.get("warmup_frames",300)
    measured=config.get("frames",1800)
    if type(warmup) is not int or type(measured) is not int or warmup<0 or measured<60 or warmup+measured>MAX_FRAMES:
        raise ValueError("Invalid measurement window")
    verify_correctness=correctness_requested(config)
    out=validate_output_location(args.output, resolve(config["content"]), resolve(config["system"]))
    out.mkdir(parents=True,exist_ok=False)
    identity=None
    initial_fixture=None
    previous_end=None
    measured_schedule=None
    captures={}
    runs=[]
    results=[]
    ordered=list(expected)
    # Rotate first position to avoid systematically giving baseline the
    # coolest device. A fixed delay is not a substitute for thermal evidence.
    for i in range(args.rounds):
        order=ordered[i%len(ordered):]+ordered[:i%len(ordered)]
        if (i//len(ordered))%2:
            order.reverse()
        for profile in order:
            record=profiles[profile]
            name=f"round-{i+1:02d}-{profile}"
            target=out/name
            run(SimpleNamespace(
                runner=resolve(config["runner"]),binary=resolve(record["binary"]),
                report=resolve(record["report"]),content=resolve(config["content"]),
                system=resolve(config["system"]),input=resolve(config["input"]),
                options=resolve(config["options"]),output=target,
                runtime=resolve(config["runtime"]) if config.get("runtime") else None,
                rom=config["rom"],serial=initial_fixture["device_serial"] if initial_fixture is not None else args.serial,frames=warmup+measured,warmup_frames=warmup,training=False,renderer=config.get("renderer","auto")))
            meta, summary, report_hash, evidence = read_matrix_capture(target, warmup, measured)
            build=meta["build"]
            if (build["profile"]!=profile or not summary["video_frames"]
                    or meta.get("verify_output") is not False or meta.get("verify_rewind") is not False
                    or meta.get("state_input_sha256") is not None
                    or set(meta["capture_sha256"]) != CAPTURE_REQUIRED):
                raise ValueError("Incorrect profile or incomplete rendered workload")
            common={key:build[key] for key in ("core","abi","commit","ndk")}
            common.update({key:meta[key] for key in ("device_fingerprint","content_sha256","input_sha256","settings_sha256")})
            common.update({"app_commit":meta["runner_sha256"],"renderer":summary["renderer"],
                           "fps":summary["fps"],"page_size":summary["page_size"]})
            fixture={"files":meta["fixture_files"],"bios":meta["bios_files"],
                     "directories":meta["fixture_directories"],"bios_directories":meta["bios_directories"],
                     "runner":meta["runner_sha256"],"runtime":meta["runtime_sha256"],
                     "device_serial":meta["device_serial"]}
            if identity is None:
                identity=common
                initial_fixture=fixture
            if common!=identity or fixture!=initial_fixture:
                raise ValueError("Fixture, device, renderer or build changed between measurements")
            window = read_verified_window(target, meta, summary, warmup, measured)
            previous_end = require_sequential_window(previous_end, window)
            if measured_schedule is None:
                measured_schedule = window["timing_sha256"]
            require_replay_schedule([window["timing_sha256"]], measured_schedule)
            runs.append({**common,"round":i+1,"profile":profile,
                         "binary_sha256":build["binary_sha256"],"build_report_sha256":report_hash,
                         "trace_sha256":window["trace_sha256"],
                         "thermal_sha256":window["thermal_sha256"],
                         "build_report":name+"/build.json","slices":name+"/capture.csv",
                         "thermal":name+"/capture-thermal.csv"})
            captures[target.name] = evidence
            results.append({**summary,"round":i+1,"profile":profile})
            manifest={**identity,"profiles":ordered,"warmup_frames":warmup,"frames":measured,"runs":runs,"diagnostic_runner":True}
            (out/"manifest.json").write_text(json.dumps(manifest,indent=2)+"\n")
            (out/"workload-results.json").write_text(json.dumps(results,indent=2)+"\n")
            if args.cooldown:
                time.sleep(args.cooldown)
    validate_workload(results,warmup,measured,diagnostic=True)
    result=compare(manifest,out)
    result["page_size"]=identity["page_size"]
    result["performance_acceptance"]=validate_performance(result)
    result["runner_mode"]=True
    result["fixture"]=initial_fixture
    # Save-state hashes are diagnostic, not a universal correctness gate:
    # some cores include nondeterministic metadata or do not serialize.
    hashes={x["state_hash"] for x in results if x["state_valid"]}
    result["state_hash_diagnostic"]={"valid_runs":sum(x["state_valid"] for x in results),
                                     "distinct_hashes":len(hashes)}
    # Optional strict deterministic correctness replay, outside the timed rounds.
    result["correctness_verified"]=False
    if verify_correctness:
        def correctness(profile, target, state_input=None, export_state=False, verify_rewind=False, expected_state=None):
            nonlocal previous_end
            record=profiles[profile]
            if state_input is not None and (expected_state is None or sha(state_input) != expected_state):
                raise ValueError("Exported interchange state changed before replay")
            run(SimpleNamespace(
                runner=resolve(config["runner"]),binary=resolve(record["binary"]),
                report=resolve(record["report"]),content=resolve(config["content"]),
                system=resolve(config["system"]),input=resolve(config["input"]),
                options=resolve(config["options"]),output=target,
                runtime=resolve(config["runtime"]) if config.get("runtime") else None,
                rom=config["rom"],serial=initial_fixture["device_serial"],
                frames=warmup+measured,warmup_frames=warmup,training=False,
                renderer=config.get("renderer","auto"),verify_output=True,
                export_state=export_state,state_input=state_input,
                verify_rewind=verify_rewind,rewind_budget_mib=config.get("rewind_budget_mib",256)))
            meta, summary, report_hash, evidence = read_matrix_capture(target, warmup, measured)
            if (meta["build"]["binary_sha256"]!=result["profiles"][profile]["binary_sha256"] or
                any(meta["build"].get(k)!=identity[k] for k in ("core","abi","commit","ndk")) or
                meta["build"].get("profile")!=profile or
                meta["device_serial"]!=initial_fixture["device_serial"] or
                meta["content_sha256"]!=identity["content_sha256"] or
                meta.get("verify_output") is not True or
                meta.get("verify_rewind") is not verify_rewind or
                meta["device_fingerprint"]!=identity["device_fingerprint"] or
                meta["fixture_files"]!=initial_fixture["files"] or meta["bios_files"]!=initial_fixture["bios"] or
                meta["fixture_directories"]!=initial_fixture["directories"] or
                meta["bios_directories"]!=initial_fixture["bios_directories"] or
                meta["runner_sha256"]!=initial_fixture["runner"] or meta["runtime_sha256"]!=initial_fixture["runtime"] or
                meta["input_sha256"]!=identity["input_sha256"] or meta["settings_sha256"]!=identity["settings_sha256"] or
                summary["renderer"]!=identity["renderer"] or summary["page_size"]!=identity["page_size"] or
                meta.get("state_input_sha256") != expected_state or
                (state_input is not None and sha(state_input) != expected_state)):
                raise ValueError("Correctness replay identity mismatch")
            if any(row["build_report_sha256"] != report_hash for row in result["profiles"][profile]["runs"]):
                raise ValueError("Correctness build report differs from measured report")
            expected_files = CAPTURE_REQUIRED | {"capture-output.json"}
            if export_state:
                expected_files.add("capture-state.bin")
            if profile in {"citra-arm64-jit", "yabause-arm64-jit"}:
                expected_files.add("jit-counters.txt")
            if set(meta["capture_sha256"]) != expected_files:
                raise ValueError("Incorrect correctness capture transfer inventory")
            window = read_verified_window(target, meta, summary, warmup, measured)
            previous_end = require_sequential_window(previous_end, window)
            validate_workload([{**summary,"round":0,"profile":"baseline"}],warmup,measured,diagnostic=True)
            proof_bytes, proof_hash = snapshot(target, "capture-output.json", MAX_REPORT_BYTES)
            require_capture_digest(meta, "capture-output.json", proof_hash)
            proof=json.loads(proof_bytes.decode("utf-8"), object_pairs_hook=unique_object)
            if (not isinstance(proof, dict) or not proof.keys() <=
                    {"audio_hash", "video_hash", "state_loaded", "rewind_checked", "rewind_history_frames"}):
                raise ValueError("Invalid native output proof fields")
            proof.update(trace_sha256=window["trace_sha256"], thermal_sha256=window["thermal_sha256"],
                         timing_sha256=window["timing_sha256"], build_report_sha256=report_hash,
                         output_proof_sha256=proof_hash, state_input_sha256=expected_state)
            if export_state:
                state_bytes, state_hash = snapshot(target, "capture-state.bin")
                require_capture_digest(meta, "capture-state.bin", state_hash)
                if not state_bytes:
                    raise ValueError("Empty exported interchange state")
                proof["state_output_sha256"] = state_hash
                del state_bytes
            if "jit-counters.txt" in expected_files:
                counters, counters_hash = snapshot(target, "jit-counters.txt", MAX_REPORT_BYTES)
                require_capture_digest(meta, "jit-counters.txt", counters_hash)
                proof["jit_counters"] = parse_jit_counters(counters)
            if verify_rewind and (meta.get("verify_rewind") is not True or
                                  type(proof.get("rewind_checked")) is not int or proof["rewind_checked"]<4 or
                                  type(proof.get("rewind_history_frames")) is not int or proof["rewind_history_frames"]<4):
                raise ValueError("Missing complete rewind proof")
            captures[target.name] = evidence
            return proof,summary
        def compare_replay(records, state_loaded=False):
            proofs={p:record[0] for p,record in records.items()}
            validate_output_proofs(proofs,require_video,state_loaded)
            require_replay_schedule([proof["timing_sha256"] for proof in proofs.values()],
                                    None if state_loaded else measured_schedule)
            replay_rows = [{**record[1],"round":0,"profile":p} for p,record in records.items()]
            # Cold replays use the same content and input as timed captures.
            # A restored state may legitimately start with different A/V geometry.
            validate_workload(replay_rows if state_loaded else results + replay_rows,
                              warmup, measured, diagnostic=True)
            return proofs
        require_video=bool(config.get("require_video_hash",True))
        interchange=bool(config.get("verify_states"))
        records={p:correctness(p,out/("verify-"+p),export_state=interchange,
                               verify_rewind=bool(config.get("verify_rewind"))) for p in ordered}
        result["output_correctness"]=compare_replay(records)
        if interchange:
            baseline_state=out/"verify-baseline"/"capture-state.bin"
            baseline_digest=records["baseline"][0]["state_output_sha256"]
            restored={p:correctness(p,out/("restore-"+p),state_input=baseline_state,
                                    expected_state=baseline_digest) for p in ordered}
            result["state_interchange"]=compare_replay(restored,state_loaded=True)
            # Reverse direction: compare the candidate's own restored output
            # with baseline loading the identical candidate-generated state.
            reverse={}
            for p in ordered:
                if p=="baseline":
                    continue
                candidate_state=out/("verify-"+p)/"capture-state.bin"
                candidate_digest=records[p][0]["state_output_sha256"]
                own=correctness(p,out/("restore-own-"+p),state_input=candidate_state,expected_state=candidate_digest)
                base=correctness("baseline",out/("restore-base-from-"+p),state_input=candidate_state,expected_state=candidate_digest)
                reverse[p]=compare_replay({"baseline":base,p:own},state_loaded=True)
            result["reverse_state_interchange"]=reverse
        result["correctness_verified"]=True
    verify_capture_evidence(out, captures)
    result["measured_timing_sha256"] = measured_schedule
    result["capture_evidence_sha256"] = captures
    (out/"comparison.json").write_text(json.dumps(result,indent=2,allow_nan=False)+"\n")

if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--fixture",required=True,type=Path)
    p.add_argument("--output",required=True,type=Path)
    p.add_argument("--serial")
    p.add_argument("--rounds",type=int,default=3)
    p.add_argument("--cooldown",type=float,default=30)
    matrix(p.parse_args())
