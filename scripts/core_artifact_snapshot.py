"""Shared regular-file snapshot and identity ledger for core build/device evidence."""
import hashlib
import os
import stat
from contextlib import contextmanager

# Match the existing proof ZIP's uncompressed metadata budget. Native binaries
# use snapshot() directly and remain streaming, without this metadata limit.
MAX_METADATA_BYTES = 128 * 1024 * 1024
MAX_CATALOG_BYTES = 8 * 1024 * 1024
MAX_RUNNER_RECEIPT_BYTES = 64 * 1024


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
def snapshot(path, *, allow_empty=False):
    """Bind all checks to one regular file and reject observable replacement/mutation."""
    before = artifact_stat(path)
    if not stat.S_ISREG(before.st_mode) or (not allow_empty and before.st_size <= 0):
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


def read_snapshot(path, *, max_bytes=MAX_METADATA_BYTES):
    """Read nonempty metadata only, rejecting oversized files before allocation."""
    if type(max_bytes) is not int or not 1 <= max_bytes <= MAX_METADATA_BYTES:
        raise ValueError("Invalid artifact metadata budget")
    with snapshot(path) as (stream, size):
        if size > max_bytes:
            raise ValueError(f"Artifact exceeds metadata budget: {path.name}")
        data = stream.read(size + 1)
        if len(data) != size:
            raise ValueError(f"Artifact size changed during preflight: {path.name}")
        return data


def sha256_snapshot(stream, size):
    """Hash exactly the observed byte extent and reject truncation or growth."""
    if type(size) is not int or size < 0:
        raise ValueError("Invalid artifact size")
    digest = hashlib.sha256()
    remaining = size
    while remaining:
        block = stream.read(min(remaining, 1024 * 1024))
        if not block or len(block) > remaining:
            raise ValueError("Artifact size changed during preflight")
        digest.update(block)
        remaining -= len(block)
    if stream.read(1):
        raise ValueError("Artifact size changed during preflight")
    return digest.hexdigest()
