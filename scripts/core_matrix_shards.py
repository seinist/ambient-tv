"""Partition a complete incremental build list into bounded Actions matrices."""
import argparse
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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--matrix-file", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(write_shards(json.loads(args.matrix_file.read_text()), args.output),
                     separators=(",", ":")))


if __name__ == "__main__":
    main()
