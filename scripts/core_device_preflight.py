"""Verify downloaded catalog and diagnostic ELF artifacts before Android execution."""
import argparse
import hashlib
import json
import os
import re
import stat
from contextlib import contextmanager
from pathlib import Path
import struct

from check_elf_pages import MIN_ALIGN, stream_load_alignments
from core_device_qualification import JITS, PUBLIC, bind_catalog_builds, decode_json, expected_matrix, profiles_for

MACHINES = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40),
            "x86_64": (2, 62), "x86": (1, 3)}


def artifact_stat(path):
    try:
        return path.lstat()
    except FileNotFoundError as exc:
        raise ValueError(f"Missing artifact: {path.name}") from exc


def stat_identity(info):
    return (info.st_dev, info.st_ino, info.st_mode, info.st_size,
            info.st_mtime_ns, info.st_ctime_ns)


def directory_identity(path):
    info = artifact_stat(path)
    if not stat.S_ISDIR(info.st_mode):
        raise ValueError(f"Invalid artifact directory: {path.name}")
    return stat_identity(info)


def remember_path(observed, path):
    current = stat_identity(artifact_stat(path))
    previous = observed.setdefault(path, current)
    if current != previous:
        raise ValueError(f"Artifact changed during preflight: {path.name}")


def recheck_paths(observed):
    for path in observed:
        remember_path(observed, path)


def unchanged_directory(path, expected):
    if directory_identity(path) != expected:
        raise ValueError(f"Artifact directory changed during preflight: {path.name}")


@contextmanager
def snapshot(path):
    """Bind all checks to one regular file and reject observable replacement/mutation."""
    before = artifact_stat(path)
    if not stat.S_ISREG(before.st_mode) or before.st_size <= 0:
        raise ValueError(f"Missing regular nonempty artifact: {path.name}")
    # O_NONBLOCK also avoids hanging on a FIFO swapped in between lstat and open.
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    try:
        with os.fdopen(fd, "rb", closefd=False) as stream:
            expected = stat_identity(before)
            if stat_identity(os.fstat(fd)) != expected:
                raise ValueError(f"Artifact changed before preflight: {path.name}")
            yield stream, before.st_size
            if stat_identity(os.fstat(fd)) != expected or stat_identity(artifact_stat(path)) != expected:
                raise ValueError(f"Artifact changed during preflight: {path.name}")
    finally:
        os.close(fd)


def read_snapshot(path):
    with snapshot(path) as (stream, size):
        data = stream.read(size + 1)
        if len(data) != size:
            raise ValueError(f"Artifact size changed during preflight: {path.name}")
        return data


def elf_stream(stream, path, abi, executable=False):
    elf_class, machine = MACHINES[abi]
    stream.seek(0)
    header = stream.read(64)
    if (len(header) < (64 if elf_class == 2 else 52)
            or header[:7] != b"\x7fELF" + bytes((elf_class, 1, 1))):
        raise ValueError("Wrong ELF class or encoding")
    kind, actual_machine, version = struct.unpack_from("<HHI", header, 16)
    if actual_machine != machine or version != 1 or kind not in ((2, 3) if executable else (3,)):
        raise ValueError("Wrong ELF machine, version or type")
    alignments = stream_load_alignments(stream, path)
    if not alignments or any(n < MIN_ALIGN or n & (n-1) for n in alignments):
        raise ValueError("Missing 16 KiB ELF load alignment")
    return alignments


def elf(path, abi, executable=False):
    with snapshot(path) as (stream, _):
        return elf_stream(stream, path, abi, executable)


def binary_snapshot(path, abi, executable=False):
    with snapshot(path) as (stream, size):
        alignments = elf_stream(stream, path, abi, executable)
        stream.seek(0)
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
        return digest, size, alignments


def runner_receipt(runner, abi, source, run, attempt):
    if (not isinstance(source, str) or not re.fullmatch(r"[0-9a-f]{40}", source)
            or not isinstance(run, str) or not re.fullmatch(r"[1-9][0-9]*", run)
            or type(attempt) is not int or attempt < 1):
        raise ValueError("Invalid benchmark runner build identity")
    digest, size, alignments = binary_snapshot(runner, abi, executable=True)
    return dict(schema=1, source_sha=source, run_id=run, run_attempt=attempt,
                abi=abi, sha256=digest, bytes=size,
                pt_load_alignments=alignments)


def verify_runner_receipt(runner, receipt, abi, source, run, current_attempt):
    observed = {}
    remember_path(observed, receipt)
    remember_path(observed, runner)
    actual = decode_json(read_snapshot(receipt))
    if not isinstance(actual, dict):
        raise ValueError("Invalid benchmark runner receipt object")
    built_attempt = actual.get("run_attempt")
    if (type(current_attempt) is not int or type(built_attempt) is not int
            or not 1 <= built_attempt <= current_attempt):
        raise ValueError("Invalid benchmark runner build attempt")
    expected = runner_receipt(runner, abi, source, run, built_attempt)
    # Strictly typed JSON integers: bool is an int subclass in Python.
    if (type(actual.get("schema")) is not int or type(actual.get("bytes")) is not int
            or not isinstance(actual.get("pt_load_alignments"), list)
            or any(type(n) is not int for n in actual["pt_load_alignments"])
            or actual != expected):
        raise ValueError("Benchmark runner differs from its trusted build receipt")
    recheck_paths(observed)
    return expected


def verify_downloads(catalog_bytes, evidence_bytes, source, run, attempt, ndk, abi,
                     cores, include_jit, directory, runner, observed=None):
    # The CLI retains this ledger through the runner-receipt check as well.
    if observed is None:
        observed = {}
    if (not isinstance(source, str) or not re.fullmatch(r"[0-9a-f]{40}", source)
            or not isinstance(run, str) or not re.fullmatch(r"[1-9][0-9]*", run)
            or type(attempt) is not int or attempt < 1):
        raise ValueError("Invalid catalog build identity")
    catalog, evidence = decode_json(catalog_bytes), decode_json(evidence_bytes)
    if not isinstance(catalog, dict) or not isinstance(evidence, dict):
        raise ValueError("Invalid catalog or build evidence object")
    pins, cells = expected_matrix(catalog)
    eligible = {core for core, target_abi, _ in cells if target_abi == abi}
    requested = cores.split(",") if cores else sorted(eligible)
    if not requested or len(set(requested)) != len(requested) or not set(requested) <= eligible:
        raise ValueError("Invalid requested device core set")
    if include_jit and abi != "arm64-v8a":
        raise ValueError("JIT candidates require ARM64")
    report = {"source_sha": source, "catalog_run_id": run, "binaries": [],
              "ndk_by_abi": {abi: ndk}}
    bind_catalog_builds(report, catalog, evidence, hashlib.sha256(catalog_bytes).hexdigest(),
                        hashlib.sha256(evidence_bytes).hexdigest(), attempt)
    expected = {}
    for core in requested:
        profiles = list(profiles_for(abi))
        if include_jit and core in JITS:
            profiles.append(JITS[core])
        for profile in profiles:
            name = ("core" if profile == "baseline" else "candidate-" + profile) + f"-{core}-{abi}"
            expected[name] = (core, profile)
    remember_path(observed, directory)
    root_identity = directory_identity(directory)
    if {p.name for p in directory.iterdir()} != expected.keys():
        raise ValueError("Downloaded artifact set differs from requested profiles")
    for name, (core, profile) in expected.items():
        folder = directory / name
        unchanged_directory(directory, root_identity)
        remember_path(observed, folder)
        folder_identity = directory_identity(folder)
        binary, build = folder / (core + "_libretro_android.so"), folder / "build.json"
        remember_path(observed, build)
        remember_path(observed, binary)
        raw = read_snapshot(build)
        info = decode_json(raw)
        if not isinstance(info, dict):
            raise ValueError("Invalid downloaded build report object")
        identity = dict(core=core, abi=abi, commit=pins[core], profile=profile, ndk=ndk)
        if any(info.get(k) != v for k, v in identity.items()):
            raise ValueError("Downloaded build identity mismatch")
        actual, size, alignments = binary_snapshot(binary, abi)
        if info.get("binary_sha256") != actual or type(info.get("binary_bytes")) is not int or info["binary_bytes"] != size:
            raise ValueError("Downloaded core differs from its build report")
        if profile in PUBLIC:
            proof = evidence["builds"][name]
            if (proof["binary_sha256"] != actual or proof["binary_bytes"] != size
                    or proof["report_sha256"] != hashlib.sha256(raw).hexdigest()
                    or proof["pt_load_alignments"] != alignments):
                raise ValueError("Downloaded core differs from independently reconciled catalog evidence")
        unchanged_directory(folder, folder_identity)
    unchanged_directory(directory, root_identity)
    remember_path(observed, runner)
    elf(runner, abi, executable=True)
    recheck_paths(observed)
    return len(expected)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--abi", choices=MACHINES, required=True)
    parser.add_argument("--elf-executable", type=Path)
    parser.add_argument("--catalog", type=Path)
    parser.add_argument("--evidence", type=Path)
    parser.add_argument("--source")
    parser.add_argument("--run-id")
    parser.add_argument("--attempt", type=int)
    parser.add_argument("--ndk", default="30.0.16248370")
    parser.add_argument("--cores", default="")
    parser.add_argument("--include-jit", action="store_true")
    parser.add_argument("--directory", type=Path)
    parser.add_argument("--runner", type=Path)
    parser.add_argument("--write-runner-receipt", type=Path)
    parser.add_argument("--runner-receipt", type=Path)
    parser.add_argument("--runner-run-id")
    parser.add_argument("--runner-run-attempt", type=int)
    args = parser.parse_args()
    if args.elf_executable:
        elf(args.elf_executable, args.abi, executable=True)
        return
    if args.write_runner_receipt:
        if not args.runner:
            parser.error("Runner binary required to generate receipt")
        receipt = runner_receipt(args.runner, args.abi, args.source, args.run_id, args.attempt)
        with args.write_runner_receipt.open("x", encoding="utf-8") as stream:
            json.dump(receipt, stream, indent=2)
            stream.write("\n")
        return
    if not all((args.catalog, args.evidence, args.source, args.run_id, args.attempt,
                args.directory, args.runner, args.runner_receipt, args.runner_run_id,
                args.runner_run_attempt)):
        parser.error("Catalog evidence, run identity, downloads and runner required")
    observed = {}
    for path in (args.catalog, args.evidence, args.runner_receipt):
        remember_path(observed, path)
    count = verify_downloads(read_snapshot(args.catalog), read_snapshot(args.evidence),
                             args.source, args.run_id, args.attempt, args.ndk, args.abi,
                             args.cores, args.include_jit, args.directory, args.runner, observed)
    verify_runner_receipt(args.runner, args.runner_receipt, args.abi, args.source,
                          args.runner_run_id, args.runner_run_attempt)
    recheck_paths(observed)
    print(f"Verified {count} downloaded core artifacts and benchmark runner before execution")


if __name__ == "__main__":
    main()
