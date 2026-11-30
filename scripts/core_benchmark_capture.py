"""Read and validate the exact capture bytes used for performance evidence."""
import csv
import hashlib
import io
import math
import os
from pathlib import Path
import stat

MAX_CAPTURE_BYTES = 256 * 1024**2
MAX_REPORT_BYTES = 16 * 1024**2
MAX_FRAMES = 1_000_000
MAX_THERMAL_SAMPLES = 1_000_000
DIRECT = 'AmbientTV:Libretro/retro_run'
MAIN = 'AmbientGame core run'


def snapshot(directory, name, limit=MAX_CAPTURE_BYTES):
    root = Path(directory).resolve()
    path = root / name
    if Path(name).is_absolute() or not path.resolve().is_relative_to(root):
        raise ValueError('Capture path escapes report directory')
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, 'rb') as stream:
        before = os.fstat(stream.fileno())
        if not stat.S_ISREG(before.st_mode) or before.st_size > limit:
            raise ValueError('Invalid or oversized capture file')
        data = stream.read(before.st_size + 1)
        after = os.fstat(stream.fileno())
        def identity(st):
            return (st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns, st.st_ctime_ns, st.st_mode)
        if len(data) != before.st_size or identity(before) != identity(after) or identity(before) != identity(path.lstat()):
            raise ValueError('Capture file changed during read')
    return data, hashlib.sha256(data).hexdigest()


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
        if start < 0:
            raise ValueError('Invalid frame timestamp')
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
    samples = []
    for row in csv_rows(data, ('ts', 'status')):
        if len(samples) >= MAX_THERMAL_SAMPLES:
            raise ValueError('Too many thermal samples')
        samples.append((int(row['ts']), int(row['status'])))
    if diagnostic and any(a[0] >= b[0] for a, b in zip(samples, samples[1:])):
        raise ValueError('Unordered or ambiguous diagnostic thermal evidence')
    samples.sort()
    if any(ts < 0 or status not in range(7) for ts, status in samples) or any(a[0] == b[0] for a, b in zip(samples, samples[1:])):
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
