"""Reconcile successful public-profile builds against the entire pinned catalog.

Build jobs bind their exact report to the bytes they uploaded. The catalog job
collects only small evidence artifacts, not every Android shared library.
This gate does not attest gameplay, performance, or device/renderer correctness.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import sys

from check_elf_pages import MIN_ALIGN, load_alignments
from core_catalog_artifacts import artifact_reference, bind_inventory, proof_ids

ABIS = {"arm64-v8a": (64, 183), "armeabi-v7a": (32, 40),
        "x86_64": (64, 62), "x86": (32, 3)}
PROFILES = {
    "baseline": ([], []),
    "optimized": (["-O3", "-flto=thin"], ["-flto=thin"]),
    "optimized-a57": (["-O3", "-flto=thin", "-mtune=cortex-a57"], ["-flto=thin"]),
}
HEX = re.compile(r"[0-9a-f]{64}")
PIN = re.compile(r"[0-9a-f]{40}")


def digest(data):
    return hashlib.sha256(data).hexdigest()


def strict_json(data, *, object_only=True):
    def pairs(items):
        result = {}
        for key, value in items:
            if key in result:
                raise ValueError(f"Duplicate JSON key: {key}")
            result[key] = value
        return result

    def invalid(value):
        raise ValueError(f"Invalid JSON constant: {value}")

    result = json.loads(data, object_pairs_hook=pairs, parse_constant=invalid)
    if object_only and not isinstance(result, dict):
        raise ValueError("Expected JSON object")
    return result


def positive(value):
    return type(value) is int and value > 0


def nonnegative(value):
    return type(value) is int and value >= 0


def matches(pattern, value):
    return isinstance(value, str) and pattern.fullmatch(value) is not None


def expected_jobs(catalog):
    declared = catalog.get("abis")
    entries = catalog.get("cores")
    if (not isinstance(declared, list) or not declared
            or any(not isinstance(abi, str) or abi not in ABIS for abi in declared)
            or len(set(declared)) != len(declared)
            or not isinstance(entries, list) or not entries):
        raise ValueError("Invalid catalog ABI/core inventory")
    jobs, seen = {}, set()
    for entry in entries:
        if not isinstance(entry, dict):
            raise ValueError("Invalid catalog core entry")
        core = entry.get("core")
        commit = entry.get("commit")
        abis = entry.get("abis", declared)
        if (not matches(re.compile(r"[a-z0-9_]+"), core) or core in seen
                or not matches(PIN, commit) or not isinstance(abis, list) or not abis
                or any(not isinstance(abi, str) or abi not in declared for abi in abis)
                or len(set(abis)) != len(abis)):
            raise ValueError("Invalid or duplicate catalog core")
        seen.add(core)
        for abi in abis:
            for profile in PROFILES:
                if profile == "optimized-a57" and abi != "arm64-v8a":
                    continue
                artifact = ("core" if profile == "baseline" else "candidate-" + profile) + f"-{core}-{abi}"
                jobs[artifact] = dict(core=core, abi=abi, commit=commit, profile=profile)
    return jobs


def context(catalog_bytes, head, run_id, attempt, ndk):
    if (not matches(PIN, head) or not matches(re.compile(r"[1-9][0-9]*"), run_id)
            or not positive(attempt) or not matches(re.compile(r"[0-9]+\.[0-9]+\.[0-9]+"), ndk)):
        raise ValueError("Invalid build evidence run identity")
    return dict(head_sha=head, run_id=run_id, run_attempt=attempt,
                catalog_sha256=digest(catalog_bytes), ndk=ndk)


def verify_report(report, job, ndk):
    identity = dict(job, ndk=ndk)
    abi, profile = job["abi"], job["profile"]
    elf_class, elf_machine = ABIS[abi]
    if (any(report.get(key) != value for key, value in identity.items())
            or report.get("elf_class") != elf_class or report.get("elf_machine") != elf_machine
            or not matches(HEX, report.get("binary_sha256")) or not positive(report.get("binary_bytes"))
            or not positive(report.get("export_count")) or report["export_count"] < 25
            or not positive(report.get("linked_compile_commands"))
            or report.get("unresolved_local_inputs") != []
            or not isinstance(report.get("patched_source_evidence"), dict)
            or any(value is not True for value in report["patched_source_evidence"].values())
            or not isinstance(report.get("needed_libraries"), list)
            or any(not isinstance(lib, str) for lib in report["needed_libraries"])):
        raise ValueError("Build report identity or link evidence mismatch")
    cflags, ldflags = PROFILES[profile]
    if report.get("requested_cflags") != cflags or report.get("requested_ldflags") != ldflags:
        raise ValueError("Build report requested profile flags mismatch")
    if profile != "baseline":
        compiles = report.get("compile_commands")
        links = report.get("shared_link_commands")
        offsets = report.get("native_offset_helpers")
        simd = report.get("native_simd_sources")
        if (not positive(compiles) or not positive(links) or not nonnegative(offsets)
                or not nonnegative(report.get("thinlto_compiles"))
                or not nonnegative(report.get("thinlto_links"))
                or not nonnegative(report.get("cortex_a57_compiles"))
                or offsets > 1 or (offsets and job["core"] != "mupen64plus_next_gles3")
                or not isinstance(simd, list) or any(not isinstance(s, str) for s in simd)
                or len(set(simd)) != len(simd) or (simd and job["core"] != "dolphin")
                or compiles < offsets + len(simd)
                or report.get("optimization_levels") != {"-O3": compiles}
                or report.get("thinlto_compiles") != compiles - offsets - len(simd)
                or report.get("thinlto_links") != links
                or (profile == "optimized-a57" and report.get("cortex_a57_compiles") != compiles)):
            raise ValueError("Build report effective optimization evidence mismatch")


def valid_alignments(alignments):
    return (isinstance(alignments, list) and bool(alignments)
            and all(type(value) is int and value >= MIN_ALIGN
                    and not value & (value - 1) for value in alignments))


def make_proof(catalog_bytes, identity, artifact, report_path, binary):
    jobs = expected_jobs(strict_json(catalog_bytes.decode("utf-8")))
    if artifact not in jobs:
        raise ValueError("Unexpected public build artifact")
    report_bytes = report_path.read_bytes()
    report_text = report_bytes.decode("utf-8")
    report = strict_json(report_text)
    verify_report(report, jobs[artifact], identity["ndk"])
    with binary.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
        stream.seek(0)
        header = stream.read(64)
    if actual != report["binary_sha256"] or binary.stat().st_size != report["binary_bytes"]:
        raise ValueError("Actual build binary does not match report")
    elf_class, elf_machine = ABIS[jobs[artifact]["abi"]]
    if (len(header) < (64 if elf_class == 64 else 52)
            or header[:7] != b"\x7fELF" + bytes((elf_class // 32, 1, 1))
            or struct.unpack_from("<HHI", header, 16) != (3, elf_machine, 1)):
        raise ValueError("Actual build binary ELF identity mismatch")
    alignments = load_alignments(binary)
    if not valid_alignments(alignments):
        raise ValueError("Actual build binary lacks 16 KiB PT_LOAD alignment")
    return dict(schema=1, **identity, artifact=artifact, pt_load_alignments=alignments,
                report_sha256=digest(report_bytes), report_json=report_text)


def reconcile(catalog_bytes, identity, directory):
    jobs = expected_jobs(strict_json(catalog_bytes.decode("utf-8")))
    found = {}
    for folder in sorted(directory.iterdir()):
        if not folder.name.startswith("catalog-proof-") or folder.is_symlink() or not folder.is_dir():
            raise ValueError(f"Unexpected evidence directory: {folder.name}")
        artifact = folder.name.removeprefix("catalog-proof-")
        if artifact not in jobs or artifact in found:
            raise ValueError(f"Unexpected or duplicate build evidence: {artifact}")
        proof_path = folder / "proof.json"
        if proof_path.is_symlink() or not proof_path.is_file() or set(folder.iterdir()) != {proof_path}:
            raise ValueError(f"Invalid evidence artifact contents: {artifact}")
        proof = strict_json(proof_path.read_text(encoding="utf-8"))
        # Selective job reruns may reuse successful proofs from earlier attempts
        # of this exact run and checkout; never accept another run or revision.
        attempt = proof.get("run_attempt")
        if (type(proof.get("schema")) is not int or proof["schema"] != 1
                or proof.get("artifact") != artifact
                or not positive(attempt) or attempt > identity["run_attempt"]
                or any(proof.get(k) != v for k, v in identity.items() if k != "run_attempt")):
            raise ValueError(f"Build evidence run identity mismatch: {artifact}")
        raw = proof.get("report_json")
        if not isinstance(raw, str) or digest(raw.encode("utf-8")) != proof.get("report_sha256"):
            raise ValueError(f"Build report digest mismatch: {artifact}")
        report = strict_json(raw)
        verify_report(report, jobs[artifact], identity["ndk"])
        alignments = proof.get("pt_load_alignments")
        if not valid_alignments(alignments):
            raise ValueError(f"Missing or invalid 16 KiB ELF evidence: {artifact}")
        found[artifact] = dict(jobs[artifact], run_attempt=attempt, pt_load_alignments=alignments,
                               report_sha256=proof["report_sha256"],
                               binary_sha256=report["binary_sha256"], binary_bytes=report["binary_bytes"])
        if "artifact_ref" in proof:
            reference = proof["artifact_ref"]
            if not isinstance(reference, dict) or set(reference) != {"id", "sha256"}:
                raise ValueError(f"Malformed artifact reference: {artifact}")
            normalized = artifact_reference(reference["id"], reference["sha256"])
            if type(reference["id"]) is not int or normalized != reference:
                raise ValueError(f"Noncanonical artifact reference: {artifact}")
            found[artifact]["artifact_ref"] = normalized
    missing = sorted(jobs.keys() - found.keys())
    if missing:
        raise ValueError(f"Missing {len(missing)} public build proofs: {', '.join(missing)}")
    abi_profiles = {abi: {profile: 0 for profile in PROFILES} for abi in ABIS}
    for job in found.values():
        abi_profiles[job["abi"]][job["profile"]] += 1
    totals = {profile: sum(counts[profile] for counts in abi_profiles.values()) for profile in PROFILES}
    return dict(schema=1, **identity, core_count=len({j["core"] for j in jobs.values()}),
                build_count=len(jobs), profiles=totals, abi_profiles=abi_profiles, builds=found,
                scope="Android build/link evidence only; no gameplay, performance or device qualification")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("proof", "proof-ids", "reconcile"))
    parser.add_argument("--catalog", type=Path, default=Path("cores/cores.json"))
    parser.add_argument("--head", required=True)
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--attempt", required=True, type=int)
    parser.add_argument("--ndk", required=True)
    parser.add_argument("--artifact")
    parser.add_argument("--report", type=Path)
    parser.add_argument("--binary", type=Path)
    parser.add_argument("--artifact-id")
    parser.add_argument("--artifact-digest")
    parser.add_argument("--inventory", type=Path)
    parser.add_argument("--directory", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    catalog = args.catalog.read_bytes()
    identity = context(catalog, args.head, args.run_id, args.attempt, args.ndk)
    if args.action == "proof-ids":
        if args.inventory is None:
            parser.error("proof-ids requires --inventory")
        jobs = expected_jobs(strict_json(catalog.decode("utf-8")))
        ids = proof_ids(jobs, identity["run_id"], strict_json(args.inventory.read_bytes().decode("utf-8"), object_only=False))
        args.output.write_text(",".join(map(str, ids)) + "\n", encoding="ascii")
        return
    if args.action == "proof":
        if (not args.artifact or args.report is None or args.binary is None
                or not args.artifact_id or not args.artifact_digest):
            parser.error("proof requires --artifact, --report, --binary, --artifact-id and --artifact-digest")
        result = make_proof(catalog, identity, args.artifact, args.report, args.binary)
        result["artifact_ref"] = artifact_reference(args.artifact_id, args.artifact_digest)
    else:
        if args.directory is None or args.inventory is None:
            parser.error("reconcile requires --directory and --inventory")
        result = reconcile(catalog, identity, args.directory)
        inventory = args.inventory.read_bytes()
        # REST pagination returns an array of pages; reject duplicate keys and
        # nonfinite numbers within the entire listing.
        pages = strict_json(inventory.decode("utf-8"), object_only=False)
        result = bind_inventory(result, pages)
        result["artifact_inventory_sha256"] = digest(inventory)
    args.output.write_text(json.dumps(result, indent=2, sort_keys=True, allow_nan=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, TypeError, KeyError) as error:
        sys.exit(f"Core catalog build evidence: {error}")
