"""Promote only exact optimized artifacts from successful trusted device runs."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile

from core_device_qualification import bind_catalog_builds, bind_runner_artifacts, decode_json, expected_matrix, profiles_for, qualify, read_json
from run_core_benchmark import sha
from validate_core_device_matrix import artifact_name

HEX = re.compile(r"[0-9a-f]{64}")
PROFILES = {"optimized", "optimized-a57"}


def optimized_proof(summary, source, run, job, attempt):
    core, abi, profile = (job[k] for k in ("core", "abi", "profile"))
    if (profile not in PROFILES or summary.get("source_sha") != source or
            summary.get("device_run_id") != run or summary.get("abi") != abi or
            summary.get("complete") is not True or type(attempt) is not int or attempt < 1 or
            type(summary.get("device_run_attempt")) is not int or summary["device_run_attempt"] != attempt):
        raise ValueError("Device run does not cover this release")
    catalog = summary.get("catalog_run_id", "")
    if not re.fullmatch(r"[0-9]+", catalog):
        raise ValueError("Missing catalog artifact run")
    entry = summary["results"][core]
    comparison = entry["comparison"]
    identity = comparison["identity"]
    if (entry.get("status") != "pass" or profile not in entry["profiles"] or
            comparison.get("correctness_verified") is not True or
            comparison.get("performance_acceptance", {}).get("verified") is not True or
            any(identity.get(k) != job[k] for k in ("core", "abi", "commit"))):
        raise ValueError("Incomplete functional or performance evidence")
    if entry.get("state_validation") != "verified":
        if entry.get("state_validation") != "limited" or not str(entry.get("state_validation_limitation") or "").strip():
            raise ValueError("Missing state validation or explicit fixture limitation")
    measured = comparison["profiles"][profile]
    hashes = {x["build_report_sha256"] for x in measured["runs"]}
    binary = measured["binary_sha256"]
    if len(measured["runs"]) < 3 or len(hashes) != 1 or not HEX.fullmatch(next(iter(hashes))) or not HEX.fullmatch(binary):
        raise ValueError("Inconsistent measured artifact")
    page = comparison.get("page_size")
    if type(page) is not int or page != summary.get("expected_page_size") or page not in ((4096, 16384) if abi == "arm64-v8a" else (4096,)):
        raise ValueError("Missing or mismatching requested runtime page size")
    return dict(core=core, abi=abi, profile=profile, source_sha=source, device_run_id=run,
                device_run_attempt=attempt, catalog_run_id=catalog, binary_sha256=binary, build_report_sha256=next(iter(hashes)),
                release_fingerprint=job["fingerprint"], page_size=comparison["page_size"],
                state_validation=entry["state_validation"],
                state_validation_limitation=entry.get("state_validation_limitation"),
                performance_acceptance=comparison["performance_acceptance"])


def proof_traces(proof):
    """Trace identities of the baseline and candidate measurements for one page."""
    return {row["trace_sha256"]
            for profile in proof["qualification_evidence"]["profiles"].values()
            for row in profile["runs"]}


def select_independent_pages(pages, required, proof):
    """Add one passing run and find disjoint evidence for the supported page set.

    Runs arrive newest first. Keep alternatives for each page: a newer run
    that reuses a trace must not hide an older independent measurement.
    """
    page = proof["page_size"]
    if page not in required or len(required) not in (1, 2):
        raise ValueError("Unexpected device page requirement")
    if len(required) == 1:
        return {page: proof}
    other = next(iter(required - {page}))
    traces = proof_traces(proof)
    for candidate, candidate_traces in pages.get(other, ()):
        if traces.isdisjoint(candidate_traces):
            return {page: proof, other: candidate}
    pages.setdefault(page, []).append((proof, traces))
    return None


def combine_page_proofs(pages, required):
    """Retain page-specific evidence and report only state coverage shared by all pages."""
    selected = [pages[page] for page in sorted(required)]
    seen_traces = set()
    for page in selected:
        traces = proof_traces(page)
        if not traces.isdisjoint(seen_traces):
            raise ValueError("Repeated trace artifact across page sizes")
        seen_traces.update(traces)
    proof = dict(max(selected, key=lambda p: int(p["device_run_id"])))
    # The newly retained workload is specific to its page; avoid duplicating it
    # at the aggregate level where state coverage has a different scope.
    proof.pop("qualification_evidence", None)
    proof["qualified_page_sizes"] = sorted(required)
    proof["device_page_evidence"] = [dict(p) for p in selected]
    limited = [p for p in selected if p["state_validation"] != "verified"]
    proof["state_validation"] = "limited" if limited else "verified"
    proof["state_validation_limitation"] = "; ".join(
        f'{p["page_size"]} bytes: {p["state_validation_limitation"]}' for p in limited
    ) if limited else None
    return proof


def gh(*args):
    return subprocess.check_output(["gh", *args], text=True)


def trusted_runs(repo, source, workflow):
    path = f"repos/{repo}/actions/workflows/{workflow}/runs?head_sha={source}&status=success&per_page=100"
    pages = json.loads(gh("api", "--paginate", "--slurp", path))
    return {str(r["id"]): r["run_attempt"] for page in pages for r in page["workflow_runs"]
            if type(r.get("id")) is int and r["id"] > 0
            and r.get("event") == "workflow_dispatch" and r.get("head_branch") == "main"
            and r.get("head_sha") == source and r.get("status") == "completed" and r.get("conclusion") == "success"
            and type(r.get("run_attempt")) is int and r["run_attempt"] > 0
            and r.get("head_repository", {}).get("full_name") == repo
            and r.get("repository", {}).get("full_name") == repo
            and r.get("path") == ".github/workflows/" + workflow}


def collect(repo, source, matrix, directory, catalog_path=None):
    jobs = matrix["include"]
    if not jobs:
        return {}
    catalog_bytes = (catalog_path or Path(__file__).resolve().parents[1] / "cores/cores.json").read_bytes()
    catalog = decode_json(catalog_bytes)
    catalog_sha = hashlib.sha256(catalog_bytes).hexdigest()
    pins, cells = expected_matrix(catalog)
    pages_by_pair = {}
    for core, abi, page in cells:
        pages_by_pair.setdefault((core, abi), set()).add(page)
    names = set()
    for job in jobs:
        core, abi, profile, name = (job[k] for k in ("core", "abi", "profile", "artifact"))
        if ((core, abi) not in pages_by_pair or profile not in PROFILES or profile not in profiles_for(abi)
                or name != artifact_name(core, abi, profile) or name in names or job.get("commit") != pins[core]):
            raise ValueError("Invalid or duplicate planned optimized artifact")
        names.add(name)
    candidates = trusted_runs(repo, source, "core-catalog-validation.yml")
    runners = trusted_runs(repo, source, "core-benchmark-runner.yml")
    devices = trusted_runs(repo, source, "core-device-validation.yml")
    proofs = {}
    directory.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as temp:
        temp = Path(temp)
        catalog_proofs = {}
        runner_paths = set()
        for abi in sorted({job["abi"] for job in jobs}):
            needed = {job["artifact"]: job for job in jobs if job["abi"] == abi}
            groups = {name: {} for name in needed}
            for run in sorted(devices, key=int, reverse=True):
                folder = temp / (run+"-"+abi)
                folder.mkdir()
                try:
                    gh("run", "download", run, "--repo", repo, "-n", "core-device-validation-summary-"+abi, "-D", str(folder))
                    summary = read_json(folder/"summary.json")
                    catalog_run, runner_run = summary["catalog_run_id"], summary["runner_run_id"]
                    if (summary.get("abi") != abi or type(summary.get("device_run_attempt")) is not int or
                            summary["device_run_attempt"] != devices[run] or catalog_run not in candidates or runner_run not in runners):
                        continue
                    report = qualify(catalog, [summary], source, catalog_run, runner_run)
                    if catalog_run not in catalog_proofs:
                        proof_dir = temp / ("catalog-" + catalog_run)
                        gh("run", "download", catalog_run, "--repo", repo, "-n", "catalog-build-evidence", "-D", str(proof_dir))
                        evidence_bytes = (proof_dir / "catalog-build-evidence.json").read_bytes()
                        catalog_proofs[catalog_run] = (decode_json(evidence_bytes), hashlib.sha256(evidence_bytes).hexdigest())
                    evidence, evidence_sha = catalog_proofs[catalog_run]
                    bind_catalog_builds(report, catalog, evidence, catalog_sha, evidence_sha, candidates[catalog_run])
                    runner_root = temp / ("runner-" + runner_run)
                    if (runner_run, abi) not in runner_paths:
                        gh("run", "download", runner_run, "--repo", repo, "-n", "core-benchmark-runner-" + abi, "-D", str(runner_root / abi))
                        runner_paths.add((runner_run, abi))
                    bind_runner_artifacts(report, runner_root, runners[runner_run])
                    qualified_cells = {(cell["core"], cell["page_size"]): cell["run_evidence"][0]
                                       for cell in report["coverage"]}
                except (OSError, KeyError, TypeError, ValueError, subprocess.CalledProcessError):
                    continue
                for name, job in list(needed.items()):
                    try:
                        proof = optimized_proof(summary, source, run, job, devices[run])
                        cell = qualified_cells[(job["core"], proof["page_size"])]
                        workload = {k: v for k, v in cell.items() if k != "profiles"}
                        workload["profiles"] = {p: cell["profiles"][p] for p in ("baseline", job["profile"])}
                        proof.update(qualification_evidence=workload,
                                     runner_run_id=runner_run, runner_run_attempt=runners[runner_run],
                                     runner_sha256=report["runner_sha256_by_abi"][abi],
                                     catalog_run_attempt=candidates[catalog_run],
                                     catalog_build_evidence_sha256=evidence_sha)
                    except (KeyError, TypeError, ValueError):
                        continue
                    # Never combine page-size coverage for different builds or runner runs.
                    identity = (catalog_run, runner_run, proof["binary_sha256"], proof["build_report_sha256"])
                    pages = groups[name].setdefault(identity, {})
                    required = pages_by_pair[(job["core"], abi)]
                    selected_pages = select_independent_pages(pages, required, proof)
                    if selected_pages is None:
                        continue
                    proof = combine_page_proofs(selected_pages, required)
                    target = directory / name
                    target.mkdir()
                    gh("run", "download", proof["catalog_run_id"], "--repo", repo, "-n", name, "-D", str(target))
                    if (sha(target/"build.json") != proof["build_report_sha256"] or
                            sha(target/(job["core"]+"_libretro_android.so")) != proof["binary_sha256"] or
                            not (target/"source.tar.gz").is_file()):
                        raise ValueError("Device-tested candidate is missing or changed")
                    proofs[name] = proof
                    del needed[name]
                if not needed:
                    break
            if needed:
                raise ValueError("Missing successful same-commit optimized device evidence for all required page sizes: "+", ".join(sorted(needed)))
    return proofs


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--repo", required=True)
    p.add_argument("--source", required=True)
    p.add_argument("--matrix", required=True)
    p.add_argument("--directory", type=Path, required=True)
    p.add_argument("--proof", type=Path, required=True)
    args = p.parse_args()
    args.proof.write_text(json.dumps(collect(args.repo, args.source, json.loads(args.matrix), args.directory), indent=2)+"\n")
