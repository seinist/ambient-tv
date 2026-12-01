"""Bound PGO training transfers and stage the exact verified inputs for llvm-profdata."""
import hashlib
import json
import os
import re

from core_artifact_snapshot import snapshot
from core_benchmark_capture import MAX_REPORT_BYTES, unique_object, snapshot_digest
from core_benchmark_fixture import remote_paths, remote_capture_snapshot

MAX_PROFILES = 1024
MAX_PROFILE_BYTES = 256 * 1024**2
MAX_TOTAL_BYTES = 4 * 1024**3
BATCH = 32
NAME = re.compile(r"training-[A-Za-z0-9_.-]{1,100}\.profraw")
SHA = re.compile(r"[0-9a-f]{64}")


def remote_names(shell, root):
    raw = shell("find", root, "-maxdepth", "1", "-name", "training-*.profraw",
                "-print0", capture=True)
    if not raw or raw.count("\0") > MAX_PROFILES:
        raise ValueError("Missing or excessive training profile inventory")
    paths = remote_paths(raw)
    prefix = root + "/"
    if any(not p.startswith(prefix) for p in paths):
        raise ValueError("Invalid training profile path")
    names = sorted(p[len(prefix):] for p in paths)
    if any(not NAME.fullmatch(name) for name in names):
        raise ValueError("Invalid training profile path")
    return names


def remote_inventory(shell, root, names):
    result = {}
    total = 0
    for start in range(0, len(names), BATCH):
        batch = names[start:start+BATCH]
        for name, (size, digest) in remote_capture_snapshot(
                shell, root, dict.fromkeys(batch, MAX_PROFILE_BYTES), name_pattern=NAME).items():
            total += size
            if total > MAX_TOTAL_BYTES:
                raise ValueError("Training profiles exceed total byte budget")
            result[name] = {"bytes": size, "sha256": digest}
    return result


def pull_training_profiles(shell, cmd, root, out):
    names = remote_names(shell, root)
    expected = remote_inventory(shell, root, names)
    for name, record in expected.items():
        cmd("pull", root + "/" + name, out / name)
        if snapshot_digest(out, name, record["bytes"]) != record["sha256"]:
            raise ValueError("Transferred training profile digest mismatch")
    if remote_names(shell, root) != names or remote_inventory(shell, root, names) != expected:
        raise ValueError("Remote training profiles changed during transfer")
    return expected


def read_json(path):
    with snapshot(path) as (stream, size):
        if size > MAX_REPORT_BYTES:
            raise ValueError("Training metadata exceeds byte budget")
        data = stream.read(size + 1)
        if len(data) != size:
            raise ValueError("Training metadata changed during read")
    value = json.loads(data.decode("utf-8"), object_pairs_hook=unique_object)
    if not isinstance(value, dict):
        raise ValueError("Invalid training metadata object")
    return value, hashlib.sha256(data).hexdigest()


def receipt_inventory(receipt, report, report_digest):
    if (receipt.get("build") != report or receipt.get("build_report_sha256") != report_digest
            or receipt.get("verify_output") is not False):
        raise ValueError("Training receipt does not match instrumented build")
    records = receipt.get("training_profiles")
    if not isinstance(records, dict) or not 1 <= len(records) <= MAX_PROFILES:
        raise ValueError("Missing or excessive training receipt inventory")
    total = 0
    for name, record in records.items():
        if (not NAME.fullmatch(name) or not isinstance(record, dict)
                or set(record) != {"bytes", "sha256"}
                or type(record["bytes"]) is not int or not 1 <= record["bytes"] <= MAX_PROFILE_BYTES
                or not isinstance(record["sha256"], str) or not SHA.fullmatch(record["sha256"])):
            raise ValueError("Invalid training receipt entry")
        total += record["bytes"]
        if total > MAX_TOTAL_BYTES:
            raise ValueError("Training profiles exceed total byte budget")
    return records


def stage_profiles(inputs, destination, expected=None):
    if not 1 <= len(inputs) <= MAX_PROFILES:
        raise ValueError("Missing or excessive training profiles")
    if expected is not None and (len(inputs) != len(expected)
            or {p.name for p in inputs} != set(expected)):
        raise ValueError("Training input inventory differs from receipt")
    seen = set()
    total = 0
    staged, hashes = [], []
    for index, path in enumerate(inputs):
        with snapshot(path) as (stream, size):
            info = os.fstat(stream.fileno())
            key = info.st_dev, info.st_ino
            if key in seen:
                raise ValueError("Duplicate training input file")
            seen.add(key)
            total += size
            if size > MAX_PROFILE_BYTES or total > MAX_TOTAL_BYTES:
                raise ValueError("Training profiles exceed byte budget")
            if expected is not None and size != expected[path.name]["bytes"]:
                raise ValueError("Training input size differs from receipt")
            target = destination / f"{index:04d}.profraw"
            hasher = hashlib.sha256()
            remaining = size
            with target.open("xb") as output:
                while remaining:
                    chunk = stream.read(min(remaining, 1024 * 1024))
                    if not chunk:
                        raise ValueError("Training input shrank during copy")
                    output.write(chunk)
                    hasher.update(chunk)
                    remaining -= len(chunk)
                if stream.read(1):
                    raise ValueError("Training input grew during copy")
            digest = hasher.hexdigest()
            if expected is not None and digest != expected[path.name]["sha256"]:
                raise ValueError("Training input digest differs from receipt")
        staged.append(target)
        hashes.append(digest)
    return staged, hashes
