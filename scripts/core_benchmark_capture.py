"""Read and validate the exact capture bytes used for performance evidence."""
import csv
from contextlib import ExitStack
import hashlib
import io
import math
import os
import re
from pathlib import Path
import stat

MAX_CAPTURE_BYTES = 256 * 1024**2
MAX_REPORT_BYTES = 16 * 1024**2
MAX_FRAMES = 1_000_000
MAX_THERMAL_SAMPLES = 1_000_000
MAX_TIMESTAMP_NS = (1 << 63) - 1
MAX_CAPTURE_DEPTH = 64
DIGEST_CHUNK = 1024 * 1024
DIRECT = 'AmbientTV:Libretro/retro_run'
MAIN = 'AmbientGame core run'


def _directory_identity(st):
    return st.st_dev, st.st_ino, st.st_mode


def _file_identity(st):
    return (st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns, st.st_ctime_ns, st.st_mode)


def _snapshot(directory, name, limit, retain):
    root = Path(directory).resolve()
    relative = Path(name)
    parts = relative.parts
    if (relative.is_absolute() or not parts or ".." in parts
            or len(parts) > MAX_CAPTURE_DEPTH):
        raise ValueError("Invalid capture path")
    if type(limit) is not int or limit < 0:
        raise ValueError("Invalid capture size limit")

    # Open each component relative to a pinned directory descriptor. Checking
    # resolve() before opening a path is insufficient if an ancestor is swapped.
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    with ExitStack() as stack:
        root_identity = _directory_identity(root.lstat())
        root_fd = os.open(root, flags)
        stack.callback(os.close, root_fd)
        if _directory_identity(os.fstat(root_fd)) != root_identity:
            raise ValueError("Capture root changed before opening")
        parent = root_fd
        ancestors = []
        for component in parts[:-1]:
            expected = _directory_identity(os.stat(component, dir_fd=parent, follow_symlinks=False))
            fd = os.open(component, flags, dir_fd=parent)
            stack.callback(os.close, fd)
            if _directory_identity(os.fstat(fd)) != expected:
                raise ValueError("Capture directory changed before opening")
            ancestors.append((parent, component, expected))
            parent = fd
        leaf = parts[-1]
        expected = os.stat(leaf, dir_fd=parent, follow_symlinks=False)
        if not stat.S_ISREG(expected.st_mode):
            # Preserve the non-following open contract for a symlink.
            if stat.S_ISLNK(expected.st_mode):
                raise OSError("Capture file is a symlink")
            raise ValueError("Invalid or oversized capture file")
        if expected.st_size > limit:
            raise ValueError("Invalid or oversized capture file")
        fd = os.open(leaf, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
        with os.fdopen(fd, "rb") as stream:
            before = os.fstat(stream.fileno())
            if _file_identity(before) != _file_identity(expected):
                raise ValueError("Capture file changed before opening")
            if retain:
                data = stream.read(before.st_size + 1)
                length = len(data)
                digest = hashlib.sha256(data).hexdigest()
            else:
                data = None
                length = 0
                hasher = hashlib.sha256()
                while length <= before.st_size:
                    chunk = stream.read(min(DIGEST_CHUNK, before.st_size + 1 - length))
                    if not chunk:
                        break
                    length += len(chunk)
                    hasher.update(chunk)
                digest = hasher.hexdigest()
            after = os.fstat(stream.fileno())
            if (length != before.st_size or _file_identity(before) != _file_identity(after)
                    or _file_identity(before) != _file_identity(os.stat(leaf, dir_fd=parent, follow_symlinks=False))):
                raise ValueError("Capture file changed during read")
            for owner, component, expected in reversed(ancestors):
                if _directory_identity(os.stat(component, dir_fd=owner, follow_symlinks=False)) != expected:
                    raise ValueError("Capture directory changed during read")
            if _directory_identity(root.lstat()) != root_identity:
                raise ValueError("Capture root changed during read")
            return data, digest


def snapshot(directory, name, limit=MAX_CAPTURE_BYTES):
    return _snapshot(directory, name, limit, True)


def snapshot_digest(directory, name, limit=MAX_CAPTURE_BYTES):
    """Hash a bounded, observed-stable file without retaining its payload."""
    return _snapshot(directory, name, limit, False)[1]


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def parse_jit_counters(data):
    counters = {}
    for line in data.decode("utf-8").splitlines():
        if not re.fullmatch(r"[a-z_]+ [1-9][0-9]{0,19}", line):
            raise ValueError("Malformed JIT counter evidence")
        key, value = line.split()
        count = int(value)
        if count > (1 << 64) - 1:
            raise ValueError("JIT counter exceeds native uint64 range")
        counters[key] = max(counters.get(key, 0), count)
    return counters


def csv_rows(data, required):
    with io.TextIOWrapper(io.BytesIO(data), encoding='utf-8', newline='') as stream:
        reader = csv.DictReader(stream, strict=True)
        fields = reader.fieldnames or []
        if len(set(fields)) != len(fields) or not set(required) <= set(fields):
            raise ValueError('Missing or duplicate capture CSV columns')
        for row in reader:
            if None in row or any(value is None for value in row.values()):
                raise ValueError('Malformed capture CSV row')
            yield row


def frame_window(data, fps, warmup, count, diagnostic=False):
    if type(warmup) is not int or type(count) is not int or warmup < 0 or count < 60 or warmup + count > MAX_FRAMES:
        raise ValueError('Invalid measurement window')
    matching, kinds = [], set()
    ignored = False
    for row in csv_rows(data, ('name', 'ts', 'dur')):
        name = row['name']
        if name not in (MAIN, DIRECT):
            if diagnostic:
                raise ValueError('Unexpected diagnostic trace row')
            ignored = True
            continue
        kinds.add('main' if name == MAIN else 'direct')
        start, duration = int(row['ts']), int(row['dur'])
        timing = bool(row.get('fps')) or bool(row.get('sample_rate'))
        if diagnostic and (name != DIRECT or not timing or start < 0 or duration <= 0):
            raise ValueError('Invalid diagnostic frame sample')
        if duration < 0:
            ignored = True
            continue
        if start < 0 or start > MAX_TIMESTAMP_NS or duration > MAX_TIMESTAMP_NS - start:
            raise ValueError('Invalid frame timestamp or duration')
        rate = float(row['fps']) if timing else fps
        samples = float(row['sample_rate']) if timing else None
        if not math.isfinite(rate) or not 1 <= rate <= 240 or (samples is not None and (not math.isfinite(samples) or not 0 < samples <= 384000)):
            raise ValueError('Invalid dynamic A/V timing')
        if len(matching) >= MAX_FRAMES:
            raise ValueError('Too many capture frames')
        matching.append((start, duration, rate, samples))
    if len(kinds) != 1:
        raise ValueError('Mixed or missing core trace format')
    # Dynamic-timing captures originate from the native runner, even when an
    # older manifest does not explicitly declare diagnostic mode.
    diagnostic = diagnostic or any(row[3] is not None for row in matching)
    if diagnostic:
        if ignored or kinds != {'direct'} or len(matching) != warmup + count or any(row[1] <= 0 or row[3] is None for row in matching):
            raise ValueError('Incomplete diagnostic frame sequence')
    else:
        matching.sort()
    if len(matching) < warmup + count:
        raise ValueError('Not enough complete frame samples')
    checked = matching if diagnostic else matching[warmup:warmup+count]
    if any(a[0] >= b[0] or a[0]+a[1] > b[0] for a, b in zip(checked, checked[1:])):
        raise ValueError('Overlapping or unordered core trace slices')
    return matching[warmup:warmup+count], next(iter(kinds)), diagnostic


def validate_thermal(data, first, last, diagnostic):
    if not 0 <= first < last <= MAX_TIMESTAMP_NS:
        raise ValueError('Invalid thermal measurement window')
    samples = []
    for row in csv_rows(data, ('ts', 'status')):
        if len(samples) >= MAX_THERMAL_SAMPLES:
            raise ValueError('Too many thermal samples')
        samples.append((int(row['ts']), int(row['status'])))
    if diagnostic and any(a[0] >= b[0] for a, b in zip(samples, samples[1:])):
        raise ValueError('Unordered or ambiguous diagnostic thermal evidence')
    samples.sort()
    if any(not 0 <= ts <= MAX_TIMESTAMP_NS or status not in range(7) for ts, status in samples) or any(a[0] == b[0] for a, b in zip(samples, samples[1:])):
        raise ValueError('Invalid or ambiguous thermal evidence')
    cursor = -1
    while cursor+1 < len(samples) and samples[cursor+1][0] <= first:
        cursor += 1
    if cursor < 0 or samples[cursor][1] not in (0, 1) or first-samples[cursor][0] > 5_000_000_000:
        raise ValueError('Missing/stale or throttled thermal evidence')
    previous = samples[cursor][0]
    tail = False
    for ts, status in samples[cursor+1:]:
        if ts > last and not diagnostic:
            break
        if status not in (0, 1) or ts-previous > 5_000_000_000:
            raise ValueError('Missing/stale or throttled thermal evidence')
        previous = ts
        if ts >= last:
            tail = True
            break
    if last-previous > 5_000_000_000 or (diagnostic and not tail):
        raise ValueError('Missing/stale or throttled thermal evidence')
