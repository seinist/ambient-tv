"""Download catalog proof ZIPs by immutable REST ID, without a second run listing."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

from core_artifact_snapshot import MAX_CATALOG_BYTES, read_snapshot
from core_catalog_artifacts import MAX_PROOF_BYTES, inventory_entries, read_proof_zip
from core_catalog_build_evidence import expected_jobs, strict_json

REPOSITORY = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
WORKERS = 8


def fetch_archive(repository, token, reference, destination):
    """Use the authenticated immutable-ID endpoint and its HTTPS redirect.

    curl does not forward Authorization to another host on redirect unless
    explicitly requested. Pass the header on stdin, not via argv; disable
    user curl config and never allow non-HTTPS redirects.
    """
    size = reference["size_in_bytes"]
    if not 0 < size <= MAX_PROOF_BYTES:
        raise ValueError("Invalid catalog proof download size")
    url = f"https://api.github.com/repos/{repository}/actions/artifacts/{reference['id']}/zip"
    command = [
        "curl", "--disable", "--fail", "--silent", "--show-error", "--location",
        "--proto", "=https", "--proto-redir", "=https",
        "--connect-timeout", "15", "--max-time", "60",
        "--retry", "3", "--retry-max-time", "120", "--retry-connrefused",
        "--max-filesize", str(size), "--header", "@-",
        "--output", str(destination), url,
    ]
    headers = (f"Authorization: Bearer {token}\n"
               "Accept: application/vnd.github+json\n"
               "X-GitHub-Api-Version: 2022-11-28\n")
    try:
        # Never log a redirect URL, response body, or authorization header.
        result = subprocess.run(command, input=headers.encode("ascii"),
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                timeout=185, check=False)
    except subprocess.TimeoutExpired as exc:
        raise ValueError(f"Catalog proof download timed out: {reference['id']}") from exc
    if result.returncode:
        raise ValueError(f"Catalog proof download failed: {reference['id']} (curl {result.returncode})")


def download_proofs(jobs, run, pages, repository, token, directory, fetch=fetch_archive):
    """Validate all expected artifacts, stage verified ZIPs, publish only a complete set."""
    if not isinstance(repository, str) or not REPOSITORY.fullmatch(repository):
        raise ValueError("Invalid GitHub repository")
    if not isinstance(token, str) or not re.fullmatch(r"[A-Za-z0-9_.-]+", token):
        raise ValueError("Invalid GitHub token")
    found = inventory_entries(jobs, run, pages)
    proofs = {name: found[name] for name in sorted(found) if name.startswith("catalog-proof-")}
    if len(proofs) != len(jobs):
        raise ValueError("Incomplete catalog proof selection")
    if any(not 0 < ref["size_in_bytes"] <= MAX_PROOF_BYTES for ref in proofs.values()):
        raise ValueError("Invalid catalog proof download size")
    directory = Path(directory).absolute()
    if os.path.lexists(directory):
        raise ValueError("Catalog proof destination already exists")
    # Keep incomplete or failed downloads outside the final directory. The
    # reconciler independently rechecks every raw ZIP against the REST inventory.
    with tempfile.TemporaryDirectory(prefix=".catalog-download-", dir=directory.parent) as temp:
        staged = Path(temp) / "proofs"
        staged.mkdir()

        def download(item):
            name, reference = item
            folder = staged / name
            folder.mkdir()
            path = folder / "proof.zip"
            fetch(repository, token, reference, path)
            read_proof_zip(path, reference)

        with ThreadPoolExecutor(max_workers=WORKERS) as pool:
            list(pool.map(download, proofs.items()))
        if os.path.lexists(directory):
            raise ValueError("Catalog proof destination appeared during download")
        staged.rename(directory)
    return len(proofs)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog", type=Path, default=Path("cores/cores.json"))
    parser.add_argument("--inventory", type=Path, required=True)
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--directory", type=Path, required=True)
    args = parser.parse_args()
    jobs = expected_jobs(strict_json(read_snapshot(args.catalog, max_bytes=MAX_CATALOG_BYTES).decode("utf-8")))
    pages = strict_json(read_snapshot(args.inventory).decode("utf-8"), object_only=False)
    count = download_proofs(jobs, args.run_id, pages, os.environ.get("GITHUB_REPOSITORY"),
                            os.environ.get("GH_TOKEN"), args.directory)
    print(f"Downloaded and verified {count} immutable catalog proof ZIPs")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, TypeError, KeyError) as error:
        sys.exit(f"Core catalog proof download: {error}")
