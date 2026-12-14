"""Consolidate trusted paired device summaries; not a gameplay/release attestation."""
import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import statistics

ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
PUBLIC = ("baseline", "optimized", "optimized-a57")
JITS = {"citra2018": "citra-arm64-jit", "yabause": "yabause-arm64-jit"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(value, length=64):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{%d}" % length, value) is not None


def run_id(value):
    return isinstance(value, str) and re.fullmatch(r"[1-9][0-9]*", value) is not None


def decode_json(data):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, "Duplicate JSON key")
            result[key] = value
        return result
    def invalid(value):
        raise ValueError("Invalid JSON constant: " + value)
    return json.loads(data.decode("utf-8"), object_pairs_hook=unique, parse_constant=invalid)


def read_json(path):
    return decode_json(path.read_bytes())


def expected_matrix(catalog):
    abis = catalog["abis"]
    require(isinstance(abis, list) and len(abis) == len(ABIS) and set(abis) == set(ABIS), "Unexpected catalog ABI contract")
    pins, expected = {}, set()
    for entry in catalog["cores"]:
        core, pin = entry["core"], entry["commit"]
        require(isinstance(core, str) and re.fullmatch(r"[a-z0-9_]+", core) and core not in pins and digest(pin, 40), "Invalid catalog identity")
        eligible = entry.get("abis", abis)
        require(isinstance(eligible, list) and eligible and len(set(eligible)) == len(eligible) and set(eligible) <= set(ABIS), "Invalid core ABI list")
        pins[core] = pin
        for abi in eligible:
            for page in ((4096, 16384) if abi == "arm64-v8a" else (4096,)):
                expected.add((core, abi, page))
    require(bool(expected), "Empty catalog")
    return pins, expected


def profiles_for(abi):
    return PUBLIC if abi == "arm64-v8a" else PUBLIC[:2]


def verify_proofs(proofs, profiles, state_loaded):
    require(isinstance(proofs, dict) and set(profiles) <= proofs.keys(), "Missing output proof")
    baseline = proofs.get("baseline")
    require(isinstance(baseline, dict), "Missing baseline output proof")
    for profile in profiles:
        proof = proofs[profile]
        require(isinstance(proof, dict) and proof.get("state_loaded") is state_loaded and all(digest(proof.get(k), 16) and proof[k] == baseline.get(k) for k in ("audio_hash", "video_hash")), "Mismatching replay proof")


CAPTURE_BASE = {"metadata.json", "build.json", "capture-summary.json",
                "capture.csv", "capture-thermal.csv"}


def validate_capture_receipts(comparison, selected, seen_traces=None):
    """Bind the current runner's complete receipt inventory to paired and replay proofs.

    Receipts are digests emitted by the trusted runner, not independent signatures
    or a substitute for inspecting the original capture bytes.
    """
    receipts = comparison.get("capture_evidence_sha256")
    timing = comparison.get("measured_timing_sha256")
    require(isinstance(receipts, dict) and digest(timing), "Missing current capture receipt evidence")
    expected = set()
    traces = set()
    reports = {}

    def take(name, files):
        require(name not in expected, "Duplicate capture identity")
        expected.add(name)
        receipt = receipts.get(name)
        require(isinstance(receipt, dict) and set(receipt) == files
                and all(digest(value) for value in receipt.values()), "Invalid capture receipt: " + name)
        trace = receipt["capture.csv"]
        require(trace not in traces, "Repeated trace artifact within capture receipts")
        traces.add(trace)
        return receipt

    def bind(receipt, row, fields):
        require(isinstance(row, dict) and all(row.get(key) == receipt[file] for key, file in fields),
                "Capture proof differs from receipt")

    common_fields = (("trace_sha256", "capture.csv"), ("thermal_sha256", "capture-thermal.csv"),
                     ("build_report_sha256", "build.json"))
    for profile in selected:
        runs = comparison["profiles"][profile]["runs"]
        for index, row in zip(comparison["rounds"], runs, strict=True):
            receipt = take(f"round-{index:02d}-{profile}", CAPTURE_BASE)
            bind(receipt, row, common_fields)
            report = receipt["build.json"]
            require(reports.setdefault(profile, report) == report, "Inconsistent measured receipt build")

    def replay(name, profile, proof, state_input=None, export=False):
        files = CAPTURE_BASE | {"capture-output.json"}
        if export:
            files.add("capture-state.bin")
        if profile in JITS.values():
            files.add("jit-counters.txt")
        receipt = take(name, files)
        bind(receipt, proof, common_fields + (("output_proof_sha256", "capture-output.json"),))
        require(receipt["build.json"] == reports[profile] and digest(proof.get("timing_sha256")),
                "Replay build or timing evidence mismatch")
        require("state_input_sha256" in proof and proof["state_input_sha256"] == state_input
                and proof.get("state_loaded") is (state_input is not None),
                "Replay state input provenance mismatch")
        if export:
            require(proof.get("state_output_sha256") == receipt["capture-state.bin"],
                    "Exported state differs from receipt")
        else:
            require("state_output_sha256" not in proof, "Unexpected exported state proof")
        if profile in JITS.values():
            require(isinstance(proof.get("jit_counters"), dict), "Missing JIT counter proof")
        else:
            require("jit_counters" not in proof, "Unexpected JIT counter proof")
        return proof["timing_sha256"]

    cold = comparison.get("output_correctness")
    require(isinstance(cold, dict) and set(cold) == set(selected), "Incomplete cold replay receipt set")
    verify_proofs(cold, selected, False)
    interchange = "state_interchange" in comparison
    require(interchange == ("reverse_state_interchange" in comparison), "Incomplete state interchange receipts")
    for profile in selected:
        require(replay("verify-" + profile, profile, cold[profile], export=interchange) == timing,
                "Cold replay timing differs from measured timing")
    if interchange:
        forward = comparison["state_interchange"]
        reverse = comparison["reverse_state_interchange"]
        require(isinstance(forward, dict) and set(forward) == set(selected)
                and isinstance(reverse, dict) and set(reverse) == set(selected) - {"baseline"},
                "Incomplete bidirectional state receipt set")
        verify_proofs(forward, selected, True)
        baseline_state = cold["baseline"]["state_output_sha256"]
        schedules = {replay("restore-" + profile, profile, forward[profile], baseline_state)
                     for profile in selected}
        require(len(schedules) == 1, "Forward state replay timing mismatch")
        for profile in selected:
            if profile == "baseline":
                continue
            pair = reverse[profile]
            require(isinstance(pair, dict) and set(pair) == {"baseline", profile}, "Invalid reverse state receipt pair")
            verify_proofs(pair, ("baseline", profile), True)
            candidate_state = cold[profile]["state_output_sha256"]
            own = replay("restore-own-" + profile, profile, pair[profile], candidate_state)
            base = replay("restore-base-from-" + profile, "baseline", pair["baseline"], candidate_state)
            require(own == base, "Reverse state replay timing mismatch")
    require(set(receipts) == expected, "Unexpected capture receipt inventory")
    if seen_traces is not None:
        require(not traces.intersection(seen_traces), "Repeated trace artifact across device summaries")
        seen_traces.update(traces)
    return {name: dict(receipts[name]) for name in sorted(expected)}


def retain_replay_provenance(comparison, selected):
    """Keep the replay-to-build, trace and state links even for limited rewind coverage."""
    fields = ("audio_hash", "video_hash", "state_loaded", "timing_sha256",
              "trace_sha256", "thermal_sha256", "build_report_sha256",
              "output_proof_sha256", "state_input_sha256", "state_output_sha256",
              "rewind_checked", "rewind_history_frames")
    result = {}

    def add(name, proof):
        result[name] = {key: proof[key] for key in fields if key in proof}

    for profile in selected:
        add("verify-" + profile, comparison["output_correctness"][profile])
        if "state_interchange" in comparison:
            add("restore-" + profile, comparison["state_interchange"][profile])
            if profile != "baseline":
                pair = comparison["reverse_state_interchange"][profile]
                add("restore-own-" + profile, pair[profile])
                add("restore-base-from-" + profile, pair["baseline"])
    return dict(sorted(result.items()))


def verify_performance(comparison, profiles):
    """Recalculate the paired regression policy from raw timing evidence."""
    measured_frames = comparison["measured_frames"]
    data = comparison["profiles"]
    baseline = data["baseline"]["runs"]
    for profile in profiles:
        if profile == "baseline":
            continue
        candidate = data[profile]["runs"]
        paired = list(zip(baseline, candidate, strict=True))
        require(len(paired) >= 3, "Incomplete paired performance evidence")
        for metric, median_limit, round_limit in (
                ("p50_ms", 10, 25), ("p95_ms", 10, 30), ("p99_ms", 15, 40)):
            ratios = [after[metric] / before[metric] for before, after in paired]
            require(all(math.isfinite(ratio) and ratio > 0 for ratio in ratios), "Invalid paired timing ratio")
            require(statistics.median((ratio - 1) * 100 for ratio in ratios) <= median_limit,
                    f"{profile}: median {metric} regression")
            require(all((ratio - 1) * 100 <= round_limit for ratio in ratios),
                    f"{profile}: single-round {metric} regression")
            middle = sorted(ratios)[len(ratios) // 2]
            require((max(ratios) - min(ratios)) / middle <= 0.35,
                    f"{profile}: unstable paired {metric} ratios")
        require(statistics.median(row["overruns"] for row in candidate) <=
                statistics.median(row["overruns"] for row in baseline) + max(1, measured_frames * 0.01),
                f"{profile}: median frame budget regression")
        require(all(after["overruns"] <= before["overruns"] + max(2, measured_frames * 0.03)
                    for before, after in paired), f"{profile}: single-round frame budget regression")


def device_run_evidence(run, attempt, comparison, selected, state, limitation):
    """Retain the validated workload and paired evidence without trusting summary labels."""
    identity = comparison["identity"]
    # Allow different legal workloads on different devices; never collapse them
    # into a claim of equivalent workloads or hardware-model coverage.
    evidence = {
        "device_run_id": run,
        "device_run_attempt": attempt,
        "identity": {k: identity[k] for k in (
            "core", "abi", "commit", "device_fingerprint", "renderer", "ndk",
            "app_commit", "content_sha256", "input_sha256", "settings_sha256")},
        "fixture_sha256": comparison["fixture_sha256"],
        "app_fixture_sha256": comparison["app_fixture_sha256"],
        "page_size": comparison["page_size"],
        "warmup_frames": comparison["warmup_frames"],
        "measured_frames": comparison["measured_frames"],
        "rounds": list(comparison["rounds"]),
        "state_validation": state,
        "profiles": {},
    }
    # The current capture producer includes FPS; older summaries and existing
    # offline consumers may omit it. Do not invent a default for those runs.
    if "fps" in identity:
        fps = identity["fps"]
        require(type(fps) in (int, float) and 1 <= fps <= 240,
                "Invalid workload FPS")
        evidence["identity"]["fps"] = fps
    if state == "limited":
        evidence["state_validation_limitation"] = limitation
    for profile in sorted(selected):
        data = comparison["profiles"][profile]
        proof = comparison["output_correctness"][profile]
        item = {
            "binary_sha256": data["binary_sha256"],
            "runs": [
                {"round": round_id, **{k: row[k] for k in (
                    "p50_ms", "p95_ms", "p99_ms", "overruns",
                    "trace_sha256", "thermal_sha256", "build_report_sha256")}}
                for round_id, row in zip(comparison["rounds"], data["runs"], strict=True)
            ],
            "output_hashes": {k: proof[k] for k in ("audio_hash", "video_hash")},
        }
        if state == "verified":
            item["rewind_checked"] = proof["rewind_checked"]
            item["rewind_history_frames"] = proof["rewind_history_frames"]
            item["state_interchange_hashes"] = {
                k: comparison["state_interchange"][profile][k]
                for k in ("audio_hash", "video_hash")}
            if profile != "baseline":
                item["reverse_state_interchange_hashes"] = {
                    p: {k: comparison["reverse_state_interchange"][profile][p][k]
                        for k in ("audio_hash", "video_hash")}
                    for p in ("baseline", profile)}
        evidence["profiles"][profile] = item
    return evidence


def qualify(catalog, summaries, source_sha, catalog_run, runner_run, *, require_receipts=False):
    require(digest(source_sha, 40) and run_id(catalog_run) and run_id(runner_run), "Invalid source or artifact run identity")
    pins, expected = expected_matrix(catalog)
    seen_runs, cells, binaries, runners = {}, {}, {}, {}
    seen_traces = set()
    seen_capture_traces = set()
    for summary in summaries:
        run = summary["device_run_id"]
        require(run_id(run) and run not in seen_runs and summary.get("source_sha") == source_sha and summary.get("catalog_run_id") == catalog_run and summary.get("runner_run_id") == runner_run and summary.get("complete") is True, "Untrusted, duplicate or incomplete summary identity")
        attempt = summary.get("device_run_attempt")
        require(type(attempt) is int and attempt > 0, "Missing device run attempt")
        seen_runs[run] = attempt
        abi = summary["abi"]
        require(abi in ABIS, "Unknown summary ABI")
        expected_page = summary.get("expected_page_size")
        require(type(expected_page) is int and expected_page in ((4096, 16384) if abi == "arm64-v8a" else (4096,)), "Invalid requested page size")
        public = profiles_for(abi)
        requested, results = summary["requested_cores"], summary["results"]
        require(isinstance(requested, list) and requested and len(set(requested)) == len(requested) and isinstance(results, dict) and set(requested) == results.keys(), "Incomplete requested core set")
        device = None
        for core in requested:
            record = results[core]
            comparison = record["comparison"]
            page = comparison["page_size"]
            key = (core, abi, page)
            require(type(page) is int and page == expected_page and key in expected, "Unexpected core/ABI/page size")
            identity = comparison["identity"]
            require(identity.get("core") == core and identity.get("abi") == abi and identity.get("commit") == pins[core], "Mismatching core build identity")
            require(all(digest(identity.get(k)) for k in ("content_sha256", "input_sha256", "settings_sha256", "app_commit")) and all(isinstance(identity.get(k), str) and identity[k] for k in ("device_fingerprint", "renderer", "ndk")), "Incomplete workload identity")
            require(all(digest(comparison.get(k)) for k in ("fixture_sha256", "app_fixture_sha256")), "Missing fixture evidence")
            device_identity = (page, identity["device_fingerprint"], identity["app_commit"], identity["ndk"])
            if device is None:
                device = device_identity
            require(device == device_identity, "Mixed device identity within one run")
            require(runners.setdefault(abi, (identity["app_commit"], identity["ndk"])) == (identity["app_commit"], identity["ndk"]), "Different benchmark runners for the same ABI")
            require(record.get("status") == "pass" and comparison.get("runner_mode") is True and comparison.get("correctness_verified") is True and comparison.get("performance_acceptance", {}).get("verified") is True, "Missing functional or performance evidence")
            selected, measured = record["profiles"], comparison["profiles"]
            require(isinstance(selected, list) and len(set(selected)) == len(selected) and set(selected) == measured.keys() and set(public) <= set(selected), "Incomplete public profile set")
            allowed = set(public) | ({JITS[core]} if abi == "arm64-v8a" and core in JITS else set())
            require(set(selected) <= allowed, "Unexpected internal profile")
            rounds = comparison["rounds"]
            require(isinstance(rounds, list) and len(rounds) >= 3 and all(type(n) is int and n > 0 for n in rounds) and rounds == sorted(set(rounds)), "Incomplete or unordered paired rounds")
            require(type(comparison.get("measured_frames")) is int and comparison["measured_frames"] >= 60 and type(comparison.get("warmup_frames")) is int and comparison["warmup_frames"] >= 0, "Invalid measured window")
            verify_proofs(comparison["output_correctness"], selected, False)
            for profile in selected:
                data = measured[profile]
                binary, runs = data["binary_sha256"], data["runs"]
                require(digest(binary) and isinstance(runs, list) and len(runs) == len(rounds), "Invalid binary or paired run evidence")
                reports = set()
                for row in runs:
                    require(all(digest(row.get(k)) for k in ("trace_sha256", "thermal_sha256", "build_report_sha256")), "Missing trace or build digest")
                    trace = row["trace_sha256"]
                    require(trace not in seen_traces, "Repeated trace artifact is not independent device evidence")
                    seen_traces.add(trace)
                    reports.add(row["build_report_sha256"])
                    require(all(type(row.get(k)) in (int, float) and math.isfinite(row[k]) and row[k] > 0 for k in ("p50_ms", "p95_ms", "p99_ms")) and row["p50_ms"] <= row["p95_ms"] <= row["p99_ms"] and type(row.get("overruns")) is int and 0 <= row["overruns"] <= comparison["measured_frames"], "Invalid frame timing")
                require(len(reports) == 1, "Inconsistent build reports")
                artifact = (binary, next(iter(reports)))
                if profile in public:
                    require(binaries.setdefault((core, abi, profile), artifact) == artifact, "Different binaries/build reports across device runs")
            verify_performance(comparison, selected)
            state = record.get("state_validation")
            limitation = record.get("state_validation_limitation")
            require(state in ("verified", "limited"), "Unknown state coverage")
            if state == "verified":
                verify_proofs(comparison["state_interchange"], selected, True)
                for profile in selected:
                    if profile != "baseline":
                        verify_proofs(comparison["reverse_state_interchange"][profile], ("baseline", profile), True)
                require(all(type(comparison["output_correctness"][p].get("rewind_checked")) is int and comparison["output_correctness"][p]["rewind_checked"] >= 4 and type(comparison["output_correctness"][p].get("rewind_history_frames")) is int and comparison["output_correctness"][p]["rewind_history_frames"] >= 4 for p in selected), "Missing rewind evidence")
            else:
                require(isinstance(limitation, str) and limitation.strip(), "Missing explicit state limitation")
            receipt_evidence = None
            if (require_receipts or "capture_evidence_sha256" in comparison
                    or "measured_timing_sha256" in comparison):
                receipt_evidence = validate_capture_receipts(comparison, selected, seen_capture_traces)
            # Multiple successful device runs for the same cell are permitted;
            # a verified state run may supersede a limited one, never the reverse.
            cell = cells.setdefault(key, {"runs": [], "state_verified": False, "limitations": [], "run_evidence": []})
            cell["runs"].append(run)
            retained = device_run_evidence(run, attempt, comparison, selected, state, limitation)
            if receipt_evidence is not None:
                retained["capture_evidence_sha256"] = receipt_evidence
                retained["measured_timing_sha256"] = comparison["measured_timing_sha256"]
                retained["replay_provenance"] = retain_replay_provenance(comparison, selected)
            cell["run_evidence"].append(retained)
            cell["state_verified"] |= state == "verified"
            if state == "limited" and limitation not in cell["limitations"]:
                cell["limitations"].append(limitation)
    def label(key):
        return dict(zip(("core", "abi", "page_size"), key))
    # Stable reports regardless of input artifact order. Retain all runs, not
    # just the most recent or the first one with state coverage.
    for cell in cells.values():
        cell["runs"].sort(key=int)
        cell["limitations"].sort()
        cell["run_evidence"].sort(key=lambda row: int(row["device_run_id"]))
    missing = expected - cells.keys()
    return {"source_sha": source_sha, "catalog_run_id": catalog_run, "runner_run_id": runner_run,
            "required_cells": len(expected), "covered_cells": len(cells),
            "required_profile_cells": sum(len(profiles_for(abi)) for _, abi, _ in expected),
            "covered_profile_cells": sum(len(profiles_for(abi)) for _, abi, _ in cells),
            "shell_matrix_complete": not missing,
            "current_capture_receipts_complete": bool(cells) and not missing and all(
                "capture_evidence_sha256" in run for cell in cells.values() for run in cell["run_evidence"]),
            "full_state_coverage": not missing and all(c["state_verified"] for c in cells.values()),
            "device_run_ids": sorted(seen_runs, key=int),
            "device_run_attempts": {run: seen_runs[run] for run in sorted(seen_runs, key=int)},
            "runner_sha256_by_abi": {abi: value[0] for abi, value in sorted(runners.items())},
            "ndk_by_abi": {abi: value[1] for abi, value in sorted(runners.items())},
            "binaries": [{"core": k[0], "abi": k[1], "profile": k[2], "binary_sha256": v[0], "build_report_sha256": v[1]} for k, v in sorted(binaries.items())],
            "missing": [label(k) for k in sorted(missing)],
            "coverage": [{**label(k), **cells[k]} for k in sorted(cells)],
            "scope": "Paired shell runner only; not app, renderer, controller, NAS, hardware-model or release qualification."}


def bind_catalog_builds(report, catalog, evidence, catalog_sha, evidence_sha, attempt):
    """Bind every device proof to the independently reconciled build artifact set."""
    require(digest(catalog_sha) and digest(evidence_sha), "Invalid catalog evidence digest")
    pins, cells = expected_matrix(catalog)
    expected = {(core, abi, profile) for core, abi, _ in cells for profile in profiles_for(abi)}
    require(type(attempt) is int and attempt > 0 and type(evidence.get("schema")) is int and evidence["schema"] == 1 and evidence.get("head_sha") == report["source_sha"] and evidence.get("run_id") == report["catalog_run_id"] and type(evidence.get("run_attempt")) is int and evidence["run_attempt"] == attempt and evidence.get("catalog_sha256") == catalog_sha, "Catalog build evidence identity mismatch")
    require(type(evidence.get("core_count")) is int and evidence["core_count"] == len(pins) and type(evidence.get("build_count")) is int and evidence["build_count"] == len(expected), "Incomplete catalog build evidence")
    builds = {}
    for artifact, item in evidence["builds"].items():
        key = (item["core"], item["abi"], item["profile"])
        core, abi, profile = key
        name = ("core" if profile == "baseline" else "candidate-" + profile) + f"-{core}-{abi}"
        require(key in expected and key not in builds and artifact == name and item.get("commit") == pins[core], "Unexpected catalog build proof")
        require(digest(item.get("binary_sha256")) and digest(item.get("report_sha256")) and type(item.get("binary_bytes")) is int and item["binary_bytes"] > 0 and type(item.get("run_attempt")) is int and 0 < item["run_attempt"] <= attempt, "Invalid catalog build proof")
        alignments = item.get("pt_load_alignments")
        require(isinstance(alignments, list) and alignments and all(type(n) is int and n >= 16384 and n & (n-1) == 0 for n in alignments), "Invalid catalog ELF page alignment")
        builds[key] = (item["binary_sha256"], item["report_sha256"])
    require(builds.keys() == expected, "Missing public build proof")
    for item in report["binaries"]:
        key = (item["core"], item["abi"], item["profile"])
        require(builds.get(key) == (item["binary_sha256"], item["build_report_sha256"]), "Device binary/build report differs from catalog proof")
    require(isinstance(evidence.get("ndk"), str) and evidence["ndk"] and all(value == evidence["ndk"] for value in report["ndk_by_abi"].values()), "Device NDK differs from catalog proof")
    report.update(catalog_run_attempt=attempt, catalog_sha256=catalog_sha,
                  catalog_build_evidence_sha256=evidence_sha, catalog_builds_bound=True)
    return report


def bind_runner_artifacts(report, root, attempt):
    """Authenticate the measured runner against the independent ABI artifacts."""
    require(type(attempt) is int and attempt > 0, "Invalid runner attempt")
    runners = report["runner_sha256_by_abi"]
    require(isinstance(runners, dict) and set(runners) <= set(ABIS), "Invalid runner ABI set")
    for abi, expected in runners.items():
        binary = root / abi / "core-benchmark-runner"
        require(digest(expected) and binary.is_file() and not binary.is_symlink(),
                "Missing benchmark runner artifact")
        with binary.open("rb") as stream:
            actual = hashlib.file_digest(stream, "sha256").hexdigest()
        require(actual == expected, f"Benchmark runner artifact differs for {abi}")
    report.update(runner_run_attempt=attempt, runner_artifacts_bound=True)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog", type=Path, required=True)
    parser.add_argument("--source-sha", required=True)
    parser.add_argument("--catalog-run-id", required=True)
    parser.add_argument("--runner-run-id", required=True)
    parser.add_argument("--catalog-run-attempt", required=True, type=int)
    parser.add_argument("--runner-artifacts", type=Path, required=True)
    parser.add_argument("--runner-run-attempt", required=True, type=int)
    parser.add_argument("--build-evidence", required=True, type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("summaries", type=Path, nargs="+")
    args = parser.parse_args()
    catalog_bytes = args.catalog.read_bytes()
    evidence_bytes = args.build_evidence.read_bytes()
    catalog = decode_json(catalog_bytes)
    report = qualify(catalog, (read_json(p) for p in args.summaries), args.source_sha, args.catalog_run_id, args.runner_run_id, require_receipts=True)
    bind_catalog_builds(report, catalog, decode_json(evidence_bytes), hashlib.sha256(catalog_bytes).hexdigest(), hashlib.sha256(evidence_bytes).hexdigest(), args.catalog_run_attempt)
    bind_runner_artifacts(report, args.runner_artifacts, args.runner_run_attempt)
    with args.output.open("x", encoding="utf-8") as stream:
        json.dump(report, stream, indent=2, allow_nan=False)
        stream.write("\n")
    return 0 if report["shell_matrix_complete"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
