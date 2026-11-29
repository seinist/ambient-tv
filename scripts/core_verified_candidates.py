"""Promote only exact optimized artifacts from successful trusted device runs."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile

from run_core_benchmark import sha
from validate_core_device_matrix import artifact_name

HEX = re.compile(r"[0-9a-f]{64}")
PROFILES = {"optimized", "optimized-a57"}


def optimized_proof(summary, source, run, job):
    core, abi, profile = (job[k] for k in ("core", "abi", "profile"))
    if (profile not in PROFILES or summary.get("source_sha") != source or
            summary.get("device_run_id") != run or summary.get("abi") != abi or
            summary.get("complete") is not True):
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
    if comparison.get("page_size") not in (4096, 16384, 65536):
        raise ValueError("Missing runtime page size")
    return dict(core=core, abi=abi, profile=profile, source_sha=source, device_run_id=run,
                catalog_run_id=catalog, binary_sha256=binary, build_report_sha256=next(iter(hashes)),
                release_fingerprint=job["fingerprint"], page_size=comparison["page_size"],
                state_validation=entry["state_validation"],
                state_validation_limitation=entry.get("state_validation_limitation"),
                performance_acceptance=comparison["performance_acceptance"])


def gh(*args):
    return subprocess.check_output(["gh", *args], text=True)


def trusted_runs(repo, source, workflow):
    path = f"repos/{repo}/actions/workflows/{workflow}/runs?head_sha={source}&status=success&per_page=100"
    pages = json.loads(gh("api", "--paginate", "--slurp", path))
    return {str(r["id"]) for page in pages for r in page["workflow_runs"]
            if r.get("event") == "workflow_dispatch" and r.get("head_branch") == "main"
            and r.get("head_sha") == source and r.get("conclusion") == "success"
            and r.get("head_repository", {}).get("full_name") == repo
            and r.get("repository", {}).get("full_name") == repo
            and r.get("path") == ".github/workflows/" + workflow}


def collect(repo, source, matrix, directory):
    jobs = matrix["include"]
    if not jobs:
        return {}
    candidates = trusted_runs(repo, source, "core-catalog-validation.yml")
    devices = sorted(trusted_runs(repo, source, "core-device-validation.yml"), key=int, reverse=True)
    proofs = {}
    directory.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as temp:
        temp = Path(temp)
        for abi in sorted({job["abi"] for job in jobs}):
            needed = {job["artifact"]: job for job in jobs if job["abi"] == abi}
            for run in devices:
                folder = temp / (run+"-"+abi)
                folder.mkdir()
                try:
                    gh("run", "download", run, "--repo", repo, "-n", "core-device-validation-summary-"+abi, "-D", str(folder))
                    summary = json.loads((folder/"summary.json").read_text())
                except (OSError, ValueError, subprocess.CalledProcessError):
                    continue
                for name, job in list(needed.items()):
                    try:
                        proof = optimized_proof(summary, source, run, job)
                    except (KeyError, TypeError, ValueError):
                        continue
                    if proof["catalog_run_id"] not in candidates:
                        continue
                    if name != artifact_name(job["core"], abi, job["profile"]):
                        raise ValueError("Unexpected planned artifact")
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
                raise ValueError("Missing successful same-commit optimized device evidence: "+", ".join(sorted(needed)))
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
