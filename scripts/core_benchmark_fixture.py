"""Bound and verify the exact fixture tree staged for a diagnostic core run."""
import hashlib
import os
from pathlib import Path
import stat

MAX_ENTRIES = 100_000
MAX_DEPTH = 64
MAX_BYTES = 256 * 1024**3


def identity(st):
    return (st.st_dev, st.st_ino, st.st_mode, st.st_size, st.st_mtime_ns, st.st_ctime_ns)


def regular_digest(path, before):
    # O_NONBLOCK prevents a swapped FIFO from hanging before fstat.
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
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
    if identity(path.lstat()) != identity(before):
        raise ValueError('Fixture file replaced during hashing')
    return digest.hexdigest()


def snapshot_tree(root, *, max_entries=MAX_ENTRIES, max_depth=MAX_DEPTH, max_bytes=MAX_BYTES):
    """Return a deterministic file digest map and directory list, including empty directories."""
    root = Path(root)
    if not stat.S_ISDIR(root.lstat().st_mode):
        raise ValueError('Fixture root must be a real directory')
    files, directories = {}, []
    count, total = 0, 0

    def visit(folder, depth):
        nonlocal count, total
        before = folder.lstat()
        if not stat.S_ISDIR(before.st_mode):
            raise ValueError('Unsafe fixture directory')
        with os.scandir(folder) as entries:
            for entry in entries:
                count += 1
                if count > max_entries or depth >= max_depth:
                    raise ValueError('Fixture tree exceeds entry/depth budget')
                path = Path(entry.path)
                name = path.relative_to(root).as_posix()
                # ADB's text protocol and sha256sum filename escaping must not
                # create ambiguous names. Spaces and non-ASCII UTF-8 are valid.
                name.encode('utf-8', errors='strict')
                if any(ord(ch) < 32 or ord(ch) == 127 or ch == '\\' for ch in name):
                    raise ValueError('Unsafe fixture filename')
                st = entry.stat(follow_symlinks=False)
                if stat.S_ISDIR(st.st_mode):
                    directories.append(name)
                    visit(path, depth + 1)
                elif stat.S_ISREG(st.st_mode):
                    if st.st_size > max_bytes - total:
                        raise ValueError('Fixture tree exceeds byte budget')
                    total += st.st_size
                    files[name] = regular_digest(path, st)
                else:
                    raise ValueError('Fixture contains a symlink or special file')
        if identity(folder.lstat()) != identity(before):
            raise ValueError('Fixture directory changed during scan')

    visit(root, 0)
    return dict(sorted(files.items())), sorted(directories)


def validate_output_location(output, *roots):
    output = Path(output).resolve()
    if any(output.is_relative_to(Path(root).resolve()) for root in roots):
        raise ValueError('Benchmark output must be outside fixture directories')
    return output


def remote_paths(output):
    if not output.endswith('\0'):
        raise ValueError('Malformed remote fixture inventory')
    paths = output[:-1].split('\0')
    if any(not p for p in paths) or len(set(paths)) != len(paths):
        raise ValueError('Duplicate or malformed remote fixture inventory')
    return set(paths)


def verify_remote_tree(shell, root, files, directories):
    """Reject additional, missing, or wrongly typed paths before emulation."""
    expected_files = {root + '/' + name for name in files}
    expected_dirs = {root} | {root + '/' + name for name in directories}
    for kind, expected in ((None, expected_files | expected_dirs), ('d', expected_dirs)):
        args = ['find', root] + (['-type', kind] if kind else []) + ['-print0']
        actual = remote_paths(shell(*args, capture=True))
        if actual != expected:
            raise ValueError('Transferred fixture inventory differs: ' + root)
    # find with -type f produces an empty stream for a valid empty tree.
    output = shell('find', root, '-type', 'f', '-print0', capture=True)
    if (remote_paths(output) if output else set()) != expected_files:
        raise ValueError('Transferred fixture contains non-regular files: ' + root)
    for name, digest in files.items():
        result = shell('sha256sum', root + '/' + name, capture=True).split()
        if not result or result[0] != digest:
            raise ValueError('Transferred content/BIOS digest mismatch: ' + name)
