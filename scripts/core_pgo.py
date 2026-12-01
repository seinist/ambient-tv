"""Merge and validate Clang instrumentation profiles for one pinned Android core."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import os
import tempfile

from core_artifact_snapshot import snapshot
from core_pgo_training import MAX_PROFILES, MAX_TOTAL_BYTES, SHA, read_json, receipt_inventory, stage_profiles

def digest(path, *, allow_empty=True):
    with snapshot(path, allow_empty=allow_empty) as (stream, size):
        if size > MAX_TOTAL_BYTES:
            raise ValueError("Merged profile exceeds byte budget")
        hasher = hashlib.sha256()
        remaining = size
        while remaining:
            chunk = stream.read(min(remaining, 1024 * 1024))
            if not chunk:
                raise ValueError("Merged profile shrank during hashing")
            hasher.update(chunk)
            remaining -= len(chunk)
        if stream.read(1):
            raise ValueError("Merged profile grew during hashing")
        return hasher.hexdigest()

def recipe_digest(root, core, abi, ndk):
    """Use the per-core release recipe, normalized to the training profile."""
    from core_build_policy import plan
    from core_release_incremental import fingerprint
    catalog = json.loads((root / "cores/cores.json").read_text())
    jobs = plan(catalog, "workflow_dispatch", "refs/heads/main", False,
                cores=core, abis=abi, profile="pgo-generate")["include"]
    if len(jobs) != 1:
        raise ValueError("Expected one PGO build recipe")
    return fingerprint(jobs[0], ndk, root)

def verify(directory, core, abi, commit, ndk, sha256, source_recipe,
           require_training_receipt=False, stage=None):
    if not SHA.fullmatch(sha256):
        raise ValueError("Expected explicit SHA-256 of trained profile")
    data = directory / "ambient.profdata"
    metadata, _ = read_json(directory / "metadata.json")
    if not SHA.fullmatch(source_recipe):
        raise ValueError("Expected source recipe digest")
    expected = {"core": core, "abi": abi, "commit": commit, "ndk": ndk,
                "source_recipe": source_recipe}
    if any(metadata.get(key) != value for key, value in expected.items()):
        raise ValueError("Profile belongs to a different core, ABI, pin or compiler")
    if metadata.get("sha256") != sha256:
        raise ValueError("Profile integrity mismatch")
    if require_training_receipt:
        hashes = metadata.get("training_inputs")
        if (any(not isinstance(metadata.get(key), str) or not SHA.fullmatch(metadata[key])
                for key in ("training_receipt_sha256", "binary_sha256"))
                or not isinstance(hashes, list) or not 1 <= len(hashes) <= MAX_PROFILES
                or any(not isinstance(value, str) or not SHA.fullmatch(value) for value in hashes)):
            raise ValueError("Missing or invalid receipt-bound training provenance")

    def verify_bytes(output=None):
        with snapshot(data) as (stream, size):
            if size > MAX_TOTAL_BYTES:
                raise ValueError("Merged profile exceeds byte budget")
            hasher = hashlib.sha256()
            remaining = size
            while remaining:
                chunk = stream.read(min(remaining, 1024 * 1024))
                if not chunk:
                    raise ValueError("Merged profile shrank during verification")
                hasher.update(chunk)
                if output is not None:
                    output.write(chunk)
                remaining -= len(chunk)
            if stream.read(1) or hasher.hexdigest() != sha256:
                raise ValueError("Profile integrity mismatch")

    if stage is None:
        verify_bytes()
    else:
        # Only the verified private copy is passed to the compiler. Link the
        # complete temporary file without replacing an existing destination.
        fd, temporary = tempfile.mkstemp(prefix=".profdata-", dir=stage.parent)
        try:
            with os.fdopen(fd, "wb") as output:
                verify_bytes(output)
            os.link(temporary, stage)
        finally:
            Path(temporary).unlink(missing_ok=True)
    return metadata

def merge(llvm_profdata, directory, report, inputs, training_receipt=None):
    metadata, report_digest = read_json(report)
    if metadata.get("profile") != "pgo-generate":
        raise ValueError("Training requires an instrumented build report")
    result = {key: metadata[key] for key in ("core", "abi", "commit", "ndk", "binary_sha256", "source_recipe")}
    if any(not isinstance(result[key], str) or not re.fullmatch(r"[0-9a-f]{64}", result[key])
           for key in ("source_recipe", "binary_sha256")):
        raise ValueError("Invalid training source recipe or binary digest")
    expected = None
    if training_receipt is not None:
        receipt, receipt_digest = read_json(training_receipt)
        expected = receipt_inventory(receipt, metadata, report_digest)
        result["training_receipt_sha256"] = receipt_digest
    directory.parent.mkdir(parents=True, exist_ok=True)
    if directory.is_symlink() or (directory.exists() and
            (not directory.is_dir() or any(directory.iterdir()))):
        raise ValueError("Training output directory must be absent or empty")
    with tempfile.TemporaryDirectory(prefix=".pgo-", dir=directory.parent) as temp:
        root = Path(temp)
        staged, hashes = stage_profiles(inputs, root, expected)
        output = root / "result"
        output.mkdir()
        data = output / "ambient.profdata"
        subprocess.run([llvm_profdata, "merge", "-failure-mode=any", "-o", str(data),
                        *map(str, staged)], check=True)
        # Reject unusable output before invoking LLVM's reader and bind its
        # subsequent digest to the same observed regular file.
        with snapshot(data) as (_, size):
            if size > MAX_TOTAL_BYTES:
                raise ValueError("Merged profile exceeds byte budget")
            subprocess.run([llvm_profdata, "show", str(data)], check=True)
            result["sha256"] = digest(data, allow_empty=False)
        result["training_inputs"] = hashes
        (output / "metadata.json").write_text(json.dumps(result, indent=2) + "\n")
        # Publish only a complete pair. On POSIX rename refuses a nonempty target.
        os.rename(output, directory)
    return result

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    p = sub.add_parser("verify")
    p.add_argument("--directory", type=Path, required=True)
    for name in ("core", "abi", "commit", "ndk", "sha256", "source-recipe"):
        p.add_argument("--" + name, required=True)
    p.add_argument("--require-training-receipt", action="store_true")
    p.add_argument("--stage", type=Path)
    p = sub.add_parser("recipe")
    p.add_argument("--root", type=Path, default=Path.cwd())
    p.add_argument("--core", required=True)
    p.add_argument("--abi", required=True)
    p.add_argument("--ndk", required=True)
    p = sub.add_parser("merge")
    p.add_argument("--llvm-profdata", required=True)
    p.add_argument("--directory", type=Path, required=True)
    p.add_argument("--report", type=Path, required=True)
    p.add_argument("--training-receipt", type=Path)
    p.add_argument("inputs", nargs="+", type=Path)
    args = vars(parser.parse_args())
    action = args.pop("action")
    if action == "recipe":
        print(recipe_digest(**args))
    else:
        print(json.dumps((verify if action == "verify" else merge)(**args), indent=2))

if __name__ == "__main__":
    main()
