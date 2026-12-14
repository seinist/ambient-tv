"""Bound and verify the exact fixture tree staged for a diagnostic core run."""
import hashlib
import os
from pathlib import Path
import re
import shlex
import stat

from core_benchmark_capture import snapshot_digest

MAX_ENTRIES = 100_000
MAX_DEPTH = 64
MAX_BYTES = 256 * 1024**3
MAX_PATH_BYTES = 32 * 1024**2
MAX_HASH_BATCH_BYTES = 32 * 1024
MAX_HASH_BATCH_FILES = 64


def identity(st):
    return (st.st_dev, st.st_ino, st.st_mode, st.st_size, st.st_mtime_ns, st.st_ctime_ns)


def regular_digest(path, before, dir_fd=None):
    # O_NONBLOCK prevents a swapped FIFO from hanging before fstat.
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=dir_fd)
    with os.fdopen(fd, 'rb') as stream:
        opened = os.fstat(stream.fileno())
        if not stat.S_ISREG(opened.st_mode) or identity(opened) != identity(before):
            raise ValueError('Fixture file changed before hashing')
        digest = hashlib.sha256()
        remaining = opened.st_size
        while remaining:
            data = stream.read(min(remaining, 1024 * 1024))
            if not data:
                raise ValueError('Fixture file shrank during hashing')
            digest.update(data)
            remaining -= len(data)
        if stream.read(1) or identity(os.fstat(stream.fileno())) != identity(opened):
            raise ValueError('Fixture file changed during hashing')
    if identity(os.stat(path, dir_fd=dir_fd, follow_symlinks=False)) != identity(before):
        raise ValueError('Fixture file replaced during hashing')
    return digest.hexdigest()


def snapshot_tree(root, *, max_entries=MAX_ENTRIES, max_depth=MAX_DEPTH,
                  max_bytes=MAX_BYTES, max_path_bytes=MAX_PATH_BYTES):
    """Return a deterministic, bounded file digest map and directory list."""
    root = Path(root)
    root_before = root.lstat()
    if not stat.S_ISDIR(root_before.st_mode):
        raise ValueError('Fixture root must be a real directory')
    files, directories = {}, []
    observed = {}
    count, total, path_bytes = 0, 0, 0

    def visit(path, prefix, depth, before, parent_fd=None):
        nonlocal count, total, path_bytes
        # Resolve each component relative to an already verified open directory,
        # never through a mutable pathname containing intermediate components.
        fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW |
                     os.O_NONBLOCK, dir_fd=parent_fd)
        try:
            if identity(os.fstat(fd)) != identity(before):
                raise ValueError('Fixture directory changed before scan')
            with os.scandir(fd) as entries:
                for entry in entries:
                    count += 1
                    if count > max_entries or depth >= max_depth:
                        raise ValueError('Fixture tree exceeds entry/depth budget')
                    name = prefix + entry.name
                    # ADB's text protocol and sha256sum filename escaping must
                    # not create ambiguous names. Spaces and UTF-8 are valid.
                    size = len(name.encode('utf-8', errors='strict'))
                    if any(ord(ch) < 32 or ord(ch) == 127 or ch == chr(92) for ch in entry.name):
                        raise ValueError('Unsafe fixture filename')
                    if size > max_path_bytes - path_bytes:
                        raise ValueError('Fixture tree exceeds path budget')
                    path_bytes += size
                    st = entry.stat(follow_symlinks=False)
                    observed[name] = identity(st)
                    if stat.S_ISDIR(st.st_mode):
                        directories.append(name)
                        visit(entry.name, name + '/', depth + 1, st, fd)
                    elif stat.S_ISREG(st.st_mode):
                        if st.st_size > max_bytes - total:
                            raise ValueError('Fixture tree exceeds byte budget')
                        total += st.st_size
                        files[name] = regular_digest(entry.name, st, fd)
                    else:
                        raise ValueError('Fixture contains a symlink or special file')
            if (identity(os.fstat(fd)) != identity(before) or
                    identity(os.stat(path, dir_fd=parent_fd, follow_symlinks=False)) != identity(before)):
                raise ValueError('Fixture directory changed during scan')
        finally:
            os.close(fd)

    def recheck(path, prefix, before, parent_fd=None):
        # A file changed in place after its hash does not update its parent
        # directory mtime. Re-observe the entire inventory without hashing
        # payloads again. Keep directory traversal descriptor-relative.
        fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW |
                     os.O_NONBLOCK, dir_fd=parent_fd)
        try:
            if identity(os.fstat(fd)) != before:
                raise ValueError('Fixture directory changed before final recheck')
            with os.scandir(fd) as entries:
                for entry in entries:
                    name = prefix + entry.name
                    expected = observed.pop(name, None)
                    if expected is None:
                        raise ValueError('Fixture inventory changed during final recheck')
                    actual = entry.stat(follow_symlinks=False)
                    if identity(actual) != expected:
                        raise ValueError('Fixture entry changed after hashing')
                    if stat.S_ISDIR(actual.st_mode):
                        recheck(entry.name, name + '/', expected, fd)
            if (identity(os.fstat(fd)) != before or
                    identity(os.stat(path, dir_fd=parent_fd, follow_symlinks=False)) != before):
                raise ValueError('Fixture directory changed during final recheck')
        finally:
            os.close(fd)

    visit(root, '', 0, root_before)
    recheck(root, '', identity(root_before))
    if observed:
        raise ValueError('Fixture entries disappeared before final recheck')
    return dict(sorted(files.items())), sorted(directories)


def validate_output_location(output, *roots):
    output = Path(output).resolve()
    if any(output.is_relative_to(Path(root).resolve()) for root in roots):
        raise ValueError('Benchmark output must be outside fixture directories')
    return output


def remote_paths(output, expected_count=None):
    if not output.endswith('\0'):
        raise ValueError('Malformed remote fixture inventory')
    if expected_count is not None and output.count('\0') != expected_count:
        raise ValueError('Transferred fixture inventory count differs')
    paths = output[:-1].split('\0')
    if any(not p for p in paths) or len(set(paths)) != len(paths):
        raise ValueError('Duplicate or malformed remote fixture inventory')
    return set(paths)


def hash_batches(root, files):
    """Bound each ADB shell command by quoted UTF-8 bytes and argument count."""
    batch, size = [], len('sha256sum')
    for name, digest in files.items():
        path = root + '/' + name
        cost = 1 + len(shlex.quote(path).encode('utf-8'))
        if cost + len('sha256sum') > MAX_HASH_BATCH_BYTES:
            raise ValueError('Fixture hash command exceeds byte budget')
        if batch and (len(batch) == MAX_HASH_BATCH_FILES or
                      size + cost > MAX_HASH_BATCH_BYTES):
            yield batch
            batch, size = [], len('sha256sum')
        batch.append((path, digest))
        size += cost
    if batch:
        yield batch


def verify_remote_hashes(shell, root, files):
    for batch in hash_batches(root, files):
        output = shell('sha256sum', *(path for path, _ in batch), capture=True)
        # Only LF separates records; Unicode line separators can occur in names.
        lines = output.removesuffix('\n').split('\n')
        if len(lines) != len(batch):
            raise ValueError('Transferred fixture digest count differs')
        for line, (path, digest) in zip(lines, batch):
            fields = line.split(maxsplit=1)
            if len(fields) != 2 or fields[0] != digest or fields[1] != path:
                raise ValueError('Transferred content/BIOS digest mismatch: ' + path)


def verify_remote_tree(shell, root, files, directories):
    """Reject additional, missing, or wrongly typed paths before emulation."""
    expected_files = {root + '/' + name for name in files}
    expected_dirs = {root} | {root + '/' + name for name in directories}
    for kind, expected in ((None, expected_files | expected_dirs), ('d', expected_dirs)):
        args = ['find', root] + (['-type', kind] if kind else []) + ['-print0']
        actual = remote_paths(shell(*args, capture=True), len(expected))
        if actual != expected:
            raise ValueError('Transferred fixture inventory differs: ' + root)
    # find with -type f produces an empty stream for a valid empty tree.
    output = shell('find', root, '-type', 'f', '-print0', capture=True)
    if (remote_paths(output, len(expected_files)) if output else set()) != expected_files:
        raise ValueError('Transferred fixture contains non-regular files: ' + root)
    verify_remote_hashes(shell, root, files)


def remote_capture_snapshot(shell, root, limits, *, name_pattern=None):
    """Observe regular capture files, bounded lengths and exact SHA-256 rows."""
    if name_pattern is None:
        name_pattern = re.compile(r"[a-z0-9][a-z0-9.-]{0,127}")
    if not limits or any(not isinstance(name, str) or not name_pattern.fullmatch(name)
                         or type(limit) is not int or limit <= 0 for name, limit in limits.items()):
        raise ValueError("Invalid capture transfer inventory")
    paths = [root + "/" + name for name in limits]
    actual = remote_paths(shell("find", *paths, "-maxdepth", "0", "-type", "f", "-print0",
                                capture=True), len(paths))
    if actual != set(paths):
        raise ValueError("Remote capture inventory differs")
    sizes = shell("stat", "-c", "%s", *paths, capture=True).removesuffix("\n").split("\n")
    if len(sizes) != len(paths):
        raise ValueError("Remote capture size count differs")
    lengths = {}
    for (name, limit), size in zip(limits.items(), sizes):
        if not re.fullmatch(r"[1-9][0-9]{0,18}", size) or int(size) > limit:
            raise ValueError("Empty, invalid or oversized remote capture: " + name)
        lengths[name] = int(size)
    lines = shell("sha256sum", *paths, capture=True).removesuffix("\n").split("\n")
    if len(lines) != len(paths):
        raise ValueError("Remote capture digest count differs")
    result = {}
    for name, path, line in zip(limits, paths, lines):
        fields = line.split(maxsplit=1)
        if len(fields) != 2 or not re.fullmatch(r"[0-9a-f]{64}", fields[0]) or fields[1] != path:
            raise ValueError("Invalid remote capture digest row: " + name)
        result[name] = (lengths[name], fields[0])
    return result


def pull_verified_captures(shell, cmd, root, out, limits):
    """Bind the transfer to the observed remote bytes before and after ADB pull."""
    expected = remote_capture_snapshot(shell, root, limits)
    for name, (size, digest) in expected.items():
        cmd("pull", root + "/" + name, out / name)
        if snapshot_digest(out, name, size) != digest:
            raise ValueError("Transferred capture digest mismatch: " + name)
    if remote_capture_snapshot(shell, root, limits) != expected:
        raise ValueError("Remote capture changed during transfer")
    return expected
