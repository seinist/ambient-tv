import copy
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest

from core_benchmark_capture import DIRECT, MAIN, frame_window, snapshot, validate_thermal
from compare_core_profiles import compare
from benchmark_core_matrix import validate_workload


def trace(count=65, duration=10_000_000, native=True):
    return [f'{DIRECT if native else MAIN},{i*16_000_000},{duration}' + (',60,48000' if native else '') for i in range(count)]


def csv_bytes(lines, native=True):
    return ('name,ts,dur' + (',fps,sample_rate' if native else '') + '\n' + '\n'.join(lines) + '\n').encode()


class CaptureTests(unittest.TestCase):
    def test_exact_native_sequences(self):
        for warmup in (0, 1, 5, 60):
            for frames in (60, 61, 120):
                with self.subTest(warmup=warmup, frames=frames):
                    rows = trace(warmup+frames)
                    window, kind, diagnostic = frame_window(csv_bytes(rows), 60, warmup, frames, True)
                    self.assertEqual(len(window), frames)
                    self.assertEqual(window[0][0], warmup*16_000_000)
                    self.assertEqual((kind, diagnostic), ('direct', True))
                    for bad in (rows[:-1], rows+[rows[-1]], [rows[1], rows[0], *rows[2:]],
                                [rows[0].replace(',10000000,', ',-1,'), *rows[1:]],
                                [rows[0].replace(',10000000,', ',0,'), *rows[1:]],
                                [rows[0].replace(',10000000,', ',16000001,'), *rows[1:]],
                                [rows[0].replace(DIRECT, MAIN), *rows[1:]],
                                [rows[0].replace(',60,48000', ',60,NaN'), *rows[1:]],
                                [rows[0].replace(',60,48000', ',,'), *rows[1:]],
                                ['unrelated,0,1,60,48000', *rows]):
                        with self.assertRaises(ValueError):
                            frame_window(csv_bytes(bad), 60, warmup, frames, True)
                    # Historical native manifests infer strict mode from timing columns.
                    with self.assertRaises(ValueError):
                        frame_window(csv_bytes(rows+[rows[-1]]), 60, warmup, frames)

    def test_legacy_and_csv_structure(self):
        rows = trace(70, native=False)
        window, kind, diagnostic = frame_window(csv_bytes(list(reversed(rows)), False), 60, 5, 60)
        self.assertEqual((len(window), kind, diagnostic), (60, 'main', False))
        for raw in (b'name,ts,ts,dur\n', b'name,ts,dur\nmissing,1\n', b'name,ts,dur\nextra,1,2,3\n'):
            with self.assertRaises(ValueError):
                frame_window(raw, 60, 0, 60)

    def test_thermal_coverage(self):
        def thermal(rows):
            return ('ts,status\n'+''.join(f'{ts},{status}\n' for ts,status in rows)).encode()
        first, last = 1_000_000_000, 6_000_000_000
        validate_thermal(thermal([(0,0), (3_000_000_000,1), (last,0)]), first, last, True)
        validate_thermal(thermal([(first,0)]), first, last, False)
        for rows in ([], [(first,0)], [(first,0),(last,0),(last,3)], [(first,0),(last+1,0)],
                     [(first,0),(last,2)], [(first,0),(2_000_000_000,3),(last,0)],
                     [(first,0),(last,0),(-1,0)], [(first,0),(last,0),(last+1,7)]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                validate_thermal(thermal(rows), first, last, True)

    def test_exact_bytes_and_safe_paths(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            data = b'a\r\nb\n\x00'
            (root/'file').write_bytes(data)
            self.assertEqual(snapshot(root, 'file', len(data)), (data, hashlib.sha256(data).hexdigest()))
            with self.assertRaises(ValueError):
                snapshot(root, 'file', len(data)-1)
            (root/'link').symlink_to(root/'file')
            with self.assertRaises(OSError):
                snapshot(root, 'link')
            os.mkfifo(root/'fifo')
            for name in ('fifo', '.', '../outside', str(root/'file')):
                with self.subTest(name=name), self.assertRaises((OSError, ValueError)):
                    snapshot(root, name)

    def test_paired_compare_full_pipeline(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            identity = dict(core='mgba', abi='arm64-v8a', commit='a'*40, ndk='30', device_fingerprint='test',
                            app_commit='b'*64, content_sha256='1'*64, input_sha256='2'*64,
                            settings_sha256='3'*64, renderer='software', fps=60)
            profiles = ['baseline', 'optimized', 'optimized-a57']
            runs = []
            for n in range(1,4):
                for i, profile in enumerate(profiles):
                    name = f'{n}-{profile}'
                    build = dict(identity, profile=profile, binary_sha256=str(i+4)*64)
                    (root/(name+'.json')).write_text(json.dumps(build)+'\r\n')
                    (root/(name+'.csv')).write_bytes(csv_bytes(trace(duration=10_000_000-i*1_000_000)))
                    (root/(name+'-thermal.csv')).write_text('ts,status\n0,0\n1100000000,1\n')
                    runs.append(dict(identity, profile=profile, round=n, binary_sha256=build['binary_sha256'],
                                     build_report=name+'.json', slices=name+'.csv', thermal=name+'-thermal.csv'))
            manifest = dict(identity, profiles=profiles, runs=runs, warmup_frames=5, frames=60, diagnostic_runner=True)
            report = compare(manifest, root)
            self.assertAlmostEqual(report['profiles']['optimized-a57']['median']['p95_ms_delta_pct'], -20)
            for run in runs:
                row = report['profiles'][run['profile']]['runs'][run['round']-1]
                for source, key in (('slices','trace_sha256'), ('thermal','thermal_sha256'), ('build_report','build_report_sha256')):
                    self.assertEqual(row[key], hashlib.sha256((root/run[source]).read_bytes()).hexdigest())
            for source, corrupt in (('slices', lambda data: data+b'unrelated,0,1,60,48000\n'),
                                    ('slices', lambda data: data.replace(b',80000000,8000000,60,48000', b',80000000,8000000,50,48000',1)),
                                    ('thermal', lambda data: data+b'1100000000,3\n'),
                                    ('build_report', lambda data: data+b' ')):
                path = root/runs[-1][source]
                old = path.read_bytes()
                path.write_bytes(corrupt(old))
                with self.assertRaises(ValueError):
                    compare(manifest, root)
                path.write_bytes(old)
            for value in (True, '3', 3.1, -1):
                bad = copy.deepcopy(manifest)
                bad['runs'][-1]['round'] = value
                with self.assertRaises(ValueError):
                    compare(bad, root)

    def test_workload_pair_identity(self):
        base = dict(round=1, profile='baseline', frames=65, warmup_frames=5, measured_frames=60,
                    video_frames=60, fresh_frames=60, duplicate_frames=0, audio_frames=48000,
                    width=320, height=240, hardware=False, av_hash='a'*16, sample_rate=48000,
                    fps=60, state_valid=True, state_hash='b'*16)
        candidate = dict(base, profile='optimized')
        validate_workload([base,candidate],5,60,diagnostic=True)
        for changes in (dict(width=-1), dict(width=True), dict(hardware=0), dict(fps=float('nan')),
                        dict(av_hash=None), dict(sample_rate=0), dict(state_valid=1), dict(state_hash='bad'),
                        dict(round=2), dict(profile='baseline'), dict(video_frames=True), dict(audio_frames=0)):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                validate_workload([base,dict(candidate,**changes)],5,60,diagnostic=True)
        with self.assertRaises(ValueError):
            validate_workload([base,candidate,dict(base,round=2)],5,60,diagnostic=True)


if __name__ == '__main__':
    unittest.main()
