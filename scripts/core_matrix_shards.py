"""Partition a complete incremental build list into bounded Actions matrices."""
import argparse
import json
from pathlib import Path

MAX_JOBS = 128
# GitHub limits a job's outputs to 1 MiB, approximated in UTF-16.
MAX_OUTPUT_BYTES = 900_000
MAX_SHARDS = 256


def encode(jobs):
    return json.dumps({"include": jobs}, separators=(",", ":"), ensure_ascii=True)


def partition(matrix):
    jobs = matrix["include"]
    artifacts = [job["artifact"] for job in jobs]
    if len(set(artifacts)) != len(artifacts):
        raise ValueError("Duplicate core build artifact")
    shards, batch = [], []
    for job in jobs:
        proposed = batch + [job]
        if batch and (len(proposed) > MAX_JOBS or
                      len(encode(proposed).encode("utf-16-le")) > MAX_OUTPUT_BYTES):
            shards.append(batch)
            batch = []
        batch.append(job)
        if len(encode(batch).encode("utf-16-le")) > MAX_OUTPUT_BYTES:
            raise ValueError("Single core recipe exceeds Actions output limit")
    if batch:
        shards.append(batch)
    if len(shards) > MAX_SHARDS:
        raise ValueError("Too many core matrix shards")
    return shards


def write_shards(matrix, output):
    output.mkdir(parents=True, exist_ok=True)
    shards = partition(matrix)
    for index, batch in enumerate(shards):
        (output / f"shard-{index}.json").write_text(encode(batch), encoding="utf-8")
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
