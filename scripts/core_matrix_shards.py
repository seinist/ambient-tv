"""Partition a complete incremental build list into bounded Actions matrices."""
import argparse
import hashlib
import json
import re
import stat
import tempfile
from pathlib import Path

MAX_JOBS = 128
# GitHub limits a job's outputs to 1 MiB, approximated in UTF-16.
MAX_OUTPUT_BYTES = 900_000
MAX_SHARDS = 256


def encode(jobs):
    return json.dumps({"include": jobs}, separators=(",", ":"), ensure_ascii=True, allow_nan=False)


def partition(matrix):
    if not isinstance(matrix, dict) or not isinstance(matrix.get("include"), list):
        raise ValueError("Core matrix include must be a list")
    jobs = matrix["include"]
    artifacts = []
    for job in jobs:
        if not isinstance(job, dict):
            raise ValueError("Core matrix job must be an object")
        artifact = job.get("artifact")
        if not isinstance(artifact, str) or not artifact.strip():
            raise ValueError("Core build artifact must be a nonempty string")
        artifacts.append(artifact)
    if len(set(artifacts)) != len(artifacts):
        raise ValueError("Duplicate core build artifact")
    shards, batch = [], []
    # Compact ASCII JSON is additive: the empty envelope, each serialized job,
    # and one comma between adjacent jobs. Each ASCII character is two UTF-16 bytes.
    envelope_bytes = 2 * len(encode([]))
    batch_bytes = envelope_bytes
    for job in jobs:
        job_bytes = 2 * len(json.dumps(job, separators=(",", ":"), ensure_ascii=True, allow_nan=False))
        if envelope_bytes + job_bytes > MAX_OUTPUT_BYTES:
            raise ValueError("Single core recipe exceeds Actions output limit")
        separator_bytes = 2 if batch else 0
        if batch and (len(batch) >= MAX_JOBS or
                      batch_bytes + separator_bytes + job_bytes > MAX_OUTPUT_BYTES):
            shards.append(batch)
            batch = []
            batch_bytes = envelope_bytes
            separator_bytes = 0
        batch.append(job)
        batch_bytes += separator_bytes + job_bytes
    if batch:
        shards.append(batch)
    if len(shards) > MAX_SHARDS:
        raise ValueError("Too many core matrix shards")
    return shards


def write_shards(matrix, output):
    shards = partition(matrix)
    output.mkdir(parents=True, exist_ok=True)
    names = {f"shard-{index}.json" for index in range(len(shards))}
    # The plan artifact also contains matrix.json, reuse.json and repair-index.json.
    # Inspect only the reserved canonical namespace before modifying any files.
    existing = [path for path in output.glob("shard-*.json")
                if re.fullmatch(r"shard-(?:0|[1-9][0-9]*)\.json", path.name)]
    for path in existing:
        if not stat.S_ISREG(path.lstat().st_mode):
            raise ValueError(f"Non-regular core matrix shard: {path.name}")
    # Stage all writes first. Replacing directory entries rather than truncating
    # existing files also prevents hardlink aliases from modifying other plans.
    with tempfile.TemporaryDirectory(prefix=".core-shards-", dir=output) as temp:
        staging = Path(temp)
        for index, batch in enumerate(shards):
            (staging / f"shard-{index}.json").write_text(encode(batch), encoding="utf-8")
        for index in range(len(shards)):
            name = f"shard-{index}.json"
            (staging / name).replace(output / name)
    for path in existing:
        if path.name not in names:
            path.unlink()
    return {"include": [{"shard": index} for index in range(len(shards))]}


PLAN_FILES = ("matrix.json", "reuse.json", "repair-index.json")
PLAN_NAME = re.compile(r"release-plan-([a-z0-9][a-z0-9-]*)-([1-9][0-9]*)-([0-9a-f]{64})")


def read_plan_file(path):
    if not stat.S_ISREG(path.lstat().st_mode):
        raise ValueError(f"Non-regular core plan file: {path.name}")
    return path.read_bytes()


def validate_plan_bundle(output):
    """Bind the logical plan and every worker matrix to the same exact input."""
    raw = [read_plan_file(output / name) for name in PLAN_FILES]
    matrix, reuse, repair = (json.loads(value.decode("utf-8")) for value in raw)
    if not isinstance(reuse, list) or not (repair is None or isinstance(repair, dict)):
        raise ValueError("Invalid core reuse or repair plan")
    shards = partition(matrix)
    expected = set(PLAN_FILES) | {f"shard-{index}.json" for index in range(len(shards))}
    if {path.name for path in output.iterdir()} != expected:
        raise ValueError("Incomplete or unexpected core plan files")
    for index, batch in enumerate(shards):
        if read_plan_file(output / f"shard-{index}.json") != encode(batch).encode("utf-8"):
            raise ValueError(f"Core matrix shard {index} differs from logical plan")
    # Fixed order, fixed-size component digests; no delimiter ambiguity.
    digest = hashlib.sha256(b"".join(hashlib.sha256(value).digest() for value in raw)).hexdigest()
    return digest, shards, matrix, reuse, repair


def plan_artifact_name(output, profile, attempt):
    prefix = f"release-plan-{profile}-{attempt}-"
    if not PLAN_NAME.fullmatch(prefix + "0" * 64):
        raise ValueError("Invalid core plan artifact identity")
    digest, *_ = validate_plan_bundle(output)
    return prefix + digest


def validate_publication_plan(matrix, reuse, repair, profile, count, total):
    """Fail before artifact downloads if the public snapshot is inconsistent."""
    if profile not in {"baseline", "optimized", "optimized-a57"}:
        raise ValueError("Invalid public core plan profile")
    jobs = matrix["include"]
    if count != len(jobs) or total != count + len(reuse) or total <= 0:
        raise ValueError("Core publication plan count mismatch")
    identities = set()

    def add_identity(entry):
        if not isinstance(entry, dict):
            raise ValueError("Invalid core publication entry")
        core, abi = entry.get("core"), entry.get("abi")
        if (not isinstance(core, str) or not re.fullmatch(r"[a-z0-9_]+", core)
                or abi not in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
                or (profile == "optimized-a57" and abi != "arm64-v8a")):
            raise ValueError("Invalid public core/ABI identity")
        identity = core, abi
        if identity in identities:
            raise ValueError("Duplicate core/ABI in publication plan")
        identities.add(identity)

    for job in jobs:
        if job.get("profile") != profile:
            raise ValueError("Core build belongs to another profile")
        add_identity(job)
    for record in reuse:
        if not isinstance(record, dict):
            raise ValueError("Invalid core reuse record")
        add_identity(record.get("entry"))
    if repair is not None:
        tag = repair.get("tag")
        if jobs or not isinstance(tag, str) or not tag or any(record.get("tag") != tag for record in reuse):
            raise ValueError("Invalid core index repair plan")


def verify_plan_bundle(output, artifact, shard=None, publication=None):
    match = PLAN_NAME.fullmatch(artifact)
    if not match:
        raise ValueError("Invalid core plan artifact identity")
    digest, shards, matrix, reuse, repair = validate_plan_bundle(output)
    if digest != match.group(3):
        raise ValueError("Core plan artifact digest mismatch")
    if publication is not None:
        profile, count, total = publication
        if profile != match.group(1) or shard is not None:
            raise ValueError("Invalid core publication plan identity")
        validate_publication_plan(matrix, reuse, repair, profile, count, total)
    if shard is not None:
        if not 0 <= shard < len(shards):
            raise ValueError("Unknown core matrix shard")
        # Return the verified in-memory matrix, not a second file read.
        return encode(shards[shard])
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument("--matrix-file", type=Path)
    modes.add_argument("--name-plan", nargs=2, metavar=("PROFILE", "ATTEMPT"))
    modes.add_argument("--verify-plan", metavar="ARTIFACT")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--shard", type=int)
    parser.add_argument("--publication", nargs=3, metavar=("PROFILE", "COUNT", "TOTAL"))
    args = parser.parse_args()
    if args.shard is not None and args.verify_plan is None:
        parser.error("--shard requires --verify-plan")
    if args.publication is not None and (args.verify_plan is None or args.shard is not None):
        parser.error("--publication requires --verify-plan without --shard")
    if args.matrix_file:
        print(json.dumps(write_shards(json.loads(args.matrix_file.read_text()), args.output),
                         separators=(",", ":")))
    elif args.name_plan:
        print(plan_artifact_name(args.output, *args.name_plan))
    else:
        publication = None if args.publication is None else (
            args.publication[0], int(args.publication[1]), int(args.publication[2]))
        verified = verify_plan_bundle(args.output, args.verify_plan, args.shard, publication)
        if verified is not None:
            print(verified)


if __name__ == "__main__":
    main()
