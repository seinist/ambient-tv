"""Partition a complete incremental build list into bounded Actions matrices."""
import argparse
import hashlib
import json
import math
import os
import re
import stat
import tempfile
from pathlib import Path

MAX_JOBS = 128
# GitHub limits a job's outputs to 1 MiB, approximated in UTF-16.
MAX_OUTPUT_BYTES = 900_000
MAX_SHARDS = 256
# Logical files may be pretty-printed; retain the full 256-shard capacity.
MAX_PLAN_FILE_BYTES = 256 * 1024 * 1024
MAX_PLAN_TOTAL_BYTES = 384 * 1024 * 1024


def encode(jobs):
    return json.dumps({"include": jobs}, separators=(",", ":"), ensure_ascii=True, allow_nan=False)


def validate_json_tree(value):
    """Reject values that would change meaning across JSON/UTF-8 consumers."""
    def visit(item):
        if isinstance(item, str):
            if re.search(r"[\ud800-\udfff]", item):
                raise ValueError("Unpaired surrogate in core plan JSON string")
        elif isinstance(item, dict):
            for key, child in item.items():
                if not isinstance(key, str):
                    raise ValueError("Core plan JSON keys must be strings")
                visit(key)
                visit(child)
        elif isinstance(item, list):
            for child in item:
                visit(child)
        elif item is not None and type(item) not in (bool, int, float):
            raise ValueError("Invalid core plan JSON value type")
    try:
        visit(value)
    except RecursionError as error:
        raise ValueError("Core plan JSON nesting exceeds parser limit") from error


def matrix_jobs(matrix):
    if (not isinstance(matrix, dict) or set(matrix) != {"include"}
            or not isinstance(matrix["include"], list)):
        raise ValueError("Core matrix must contain only an include list")
    return matrix["include"]


def partition(matrix):
    jobs = matrix_jobs(matrix)
    if len(jobs) > MAX_JOBS * MAX_SHARDS:
        raise ValueError("Too many core matrix shards")
    artifacts = []
    for job in jobs:
        if not isinstance(job, dict):
            raise ValueError("Core matrix job must be an object")
        validate_json_tree(job)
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
            if len(shards) >= MAX_SHARDS:
                raise ValueError("Too many core matrix shards")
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
    if not stat.S_ISDIR(output.lstat().st_mode):
        raise ValueError("Non-directory core plan output")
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


def snapshot_identity(attrs):
    return (attrs.st_dev, attrs.st_ino, attrs.st_mode, attrs.st_size,
            attrs.st_mtime_ns, attrs.st_ctime_ns)


def read_plan_file(path, limit=None, *, dir_fd=None, observed=None):
    """Read exactly the observed regular file, without following a final link."""
    if limit is None:
        limit = MAX_PLAN_FILE_BYTES
    try:
        before = os.stat(path, dir_fd=dir_fd, follow_symlinks=False)
        if not stat.S_ISREG(before.st_mode):
            raise ValueError(f"Non-regular core plan file: {path}")
        identity = snapshot_identity(before)
        if observed is not None and observed != identity:
            raise ValueError(f"Core plan file changed before read: {path}")
        if before.st_size > limit:
            raise ValueError(f"Core plan file exceeds byte limit: {path}")
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=dir_fd)
        with os.fdopen(fd, "rb") as stream:
            if snapshot_identity(os.fstat(stream.fileno())) != identity:
                raise ValueError(f"Core plan file changed before read: {path}")
            data = stream.read(before.st_size + 1)
            if len(data) != before.st_size or snapshot_identity(os.fstat(stream.fileno())) != identity:
                raise ValueError(f"Core plan file changed during read: {path}")
        if snapshot_identity(os.stat(path, dir_fd=dir_fd, follow_symlinks=False)) != identity:
            raise ValueError(f"Core plan file changed during read: {path}")
        return data
    except OSError as error:
        raise ValueError(f"Cannot read core plan file: {path}") from error


def strict_plan_json(raw):
    def pairs(items):
        result = {}
        for key, value in items:
            if key in result:
                raise ValueError("Duplicate core plan JSON key")
            result[key] = value
        return result

    def finite(value):
        parsed = float(value)
        if not math.isfinite(parsed):
            raise ValueError("Non-finite core plan JSON number")
        return parsed

    def reject_constant(value):
        raise ValueError("Non-finite core plan JSON number: " + value)

    try:
        value = json.loads(raw.decode("utf-8"), object_pairs_hook=pairs,
                           parse_float=finite, parse_constant=reject_constant)
        validate_json_tree(value)
        return value
    except RecursionError as error:
        raise ValueError("Core plan JSON nesting exceeds parser limit") from error


def plan_inventory(fd):
    observed = {}
    with os.scandir(fd) as entries:
        for entry in entries:
            if len(observed) >= len(PLAN_FILES) + MAX_SHARDS:
                raise ValueError("Unexpected core plan file count")
            attrs = entry.stat(follow_symlinks=False)
            if not stat.S_ISREG(attrs.st_mode):
                raise ValueError(f"Non-regular core plan file: {entry.name}")
            if entry.name in PLAN_FILES:
                limit = MAX_PLAN_FILE_BYTES
            elif re.fullmatch(r"shard-(?:0|[1-9][0-9]*)\.json", entry.name):
                limit = MAX_OUTPUT_BYTES // 2
            else:
                raise ValueError("Unexpected core plan file: " + entry.name)
            if attrs.st_size > limit:
                raise ValueError("Core plan file exceeds byte limit: " + entry.name)
            observed[entry.name] = snapshot_identity(attrs)
    return observed


def validate_plan_bundle(output):
    """Bind the logical plan and every worker matrix to the same exact input."""
    try:
        before = snapshot_identity(output.lstat())
        fd = os.open(output, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            if snapshot_identity(os.fstat(fd)) != before:
                raise ValueError("Core plan directory changed before read")
            inventory = plan_inventory(fd)
            if not set(PLAN_FILES) <= inventory.keys():
                raise ValueError("Incomplete core plan files")
            if sum(item[3] for item in inventory.values()) > MAX_PLAN_TOTAL_BYTES:
                raise ValueError("Core plan bundle exceeds total byte limit")
            component_digests = []
            def read_logical(name):
                value = read_plan_file(name, dir_fd=fd, observed=inventory[name])
                component_digests.append(hashlib.sha256(value).digest())
                return strict_plan_json(value)
            matrix, reuse, repair = (read_logical(name) for name in PLAN_FILES)
            if not isinstance(reuse, list) or not (repair is None or isinstance(repair, dict)):
                raise ValueError("Invalid core reuse or repair plan")
            shards = partition(matrix)
            expected = set(PLAN_FILES) | {f"shard-{index}.json" for index in range(len(shards))}
            if inventory.keys() != expected:
                raise ValueError("Incomplete or unexpected core plan files")
            for index, batch in enumerate(shards):
                name = f"shard-{index}.json"
                if read_plan_file(name, MAX_OUTPUT_BYTES // 2, dir_fd=fd,
                                  observed=inventory[name]) != encode(batch).encode("utf-8"):
                    raise ValueError(f"Core matrix shard {index} differs from logical plan")
            # Fixed order, fixed-size component digests; no delimiter ambiguity.
            digest = hashlib.sha256(b"".join(component_digests)).hexdigest()
            try:
                final_inventory = plan_inventory(fd)
            except (OSError, ValueError) as error:
                raise ValueError("Core plan bundle changed during verification") from error
            if (final_inventory != inventory or snapshot_identity(os.fstat(fd)) != before
                    or snapshot_identity(output.lstat()) != before):
                raise ValueError("Core plan bundle changed during verification")
            return digest, shards, matrix, reuse, repair
        finally:
            os.close(fd)
    except OSError as error:
        raise ValueError("Cannot verify core plan bundle") from error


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
    jobs = matrix_jobs(matrix)
    if (not isinstance(reuse, list) or type(count) is not int or type(total) is not int
            or count < 0 or count != len(jobs) or total != count + len(reuse)
            or total <= 0 or total > MAX_JOBS * MAX_SHARDS):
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
        return identity

    def valid_tag(tag):
        # Release tags are opaque Git ref names, not shell options or blank
        # values. Leave signed history and asset validation to the publisher.
        return (isinstance(tag, str) and bool(tag) and not tag.startswith("-")
                and not any(ord(ch) < 33 or ord(ch) == 127 or ch.isspace()
                            for ch in tag))

    for job in jobs:
        core, abi = add_identity(job)
        if job.get("profile") != profile:
            raise ValueError("Core build belongs to another profile")
        prefix = "core" if profile == "baseline" else "candidate-" + profile
        expected_artifact = f"{prefix}-{core}-{abi}"
        if len(expected_artifact) > 255 or job.get("artifact") != expected_artifact:
            raise ValueError("Core build artifact identity mismatch")
    for record in reuse:
        if not isinstance(record, dict) or not valid_tag(record.get("tag")):
            raise ValueError("Invalid core reuse record")
        add_identity(record.get("entry"))
    if repair is not None:
        if not isinstance(repair, dict):
            raise ValueError("Invalid core index repair plan")
        tag = repair.get("tag")
        if jobs or not valid_tag(tag) or any(record.get("tag") != tag for record in reuse):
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
        print(json.dumps(write_shards(strict_plan_json(read_plan_file(args.matrix_file)), args.output),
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
