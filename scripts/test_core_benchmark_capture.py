import copy
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from core_benchmark_capture import (DIRECT, MAIN, MAX_TIMESTAMP_NS, frame_window,
                                    snapshot, snapshot_digest, validate_thermal, parse_jit_counters)
from compare_core_profiles import compare
from benchmark_core_matrix import matrix_once, validate_workload


def trace(count=65, duration=10_000_000, native=True, start=0):
    return [f'{DIRECT if native else MAIN},{start+i*16_000_000},{duration}' + (',60,48000' if native else '') for i in range(count)]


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
                     [(first,0),(last,0),(-1,0)], [(first,0),(last,0),(last+1,7)], [(last,0),(first,0)]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                validate_thermal(thermal(rows), first, last, True)
        with patch("core_benchmark_capture.MAX_THERMAL_SAMPLES", 1), self.assertRaises(ValueError):
            validate_thermal(thermal([(first,0),(last,0)]), first, last, True)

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

    def test_nested_capture_paths_and_streaming_digest(self):
        with tempfile.TemporaryDirectory() as folder, tempfile.TemporaryDirectory() as outside:
            root, external = Path(folder), Path(outside)
            (root/'nested').mkdir()
            payload = bytes(range(256))*8193
            (root/'nested'/'capture').write_bytes(payload)
            expected = hashlib.sha256(payload).hexdigest()
            self.assertEqual(snapshot(root, 'nested/capture'), (payload, expected))
            self.assertEqual(snapshot_digest(root, 'nested/capture'), expected)
            with self.assertRaises(ValueError):
                snapshot_digest(root, 'nested/capture', len(payload)-1)
            (root/'nested'/'empty').touch()
            self.assertEqual(snapshot_digest(root, 'nested/empty', 0), hashlib.sha256(b'').hexdigest())
            (external/'capture').write_bytes(payload)
            (root/'internal-link').symlink_to(root/'nested', target_is_directory=True)
            (root/'external-link').symlink_to(external, target_is_directory=True)
            for name in ('internal-link/capture', 'external-link/capture', 'nested/../nested/capture'):
                for read in (snapshot, snapshot_digest):
                    with self.subTest(name=name, read=read), self.assertRaises((OSError, ValueError)):
                        read(root, name)

    def test_snapshot_rejects_directory_replacement_during_hash(self):
        for read in (snapshot, snapshot_digest):
            with self.subTest(read=read), tempfile.TemporaryDirectory() as folder:
                root = Path(folder)
                (root/'nested').mkdir()
                (root/'nested'/'capture').write_bytes(b'old')
                sha256 = hashlib.sha256
                def replace_directory(*args, **kwargs):
                    (root/'nested').rename(root/'detached')
                    (root/'nested').mkdir()
                    (root/'nested'/'capture').write_bytes(b'new')
                    return sha256(*args, **kwargs)
                with patch('core_benchmark_capture.hashlib.sha256', side_effect=replace_directory):
                    with self.assertRaisesRegex(ValueError, 'directory changed'):
                        read(root, 'nested/capture')

    def test_snapshot_rejects_replacement_before_open(self):
        for read in (snapshot, snapshot_digest):
            for mode in ('root','directory','file'):
                with self.subTest(read=read,mode=mode), tempfile.TemporaryDirectory() as folder:
                    root = Path(folder)/'root'
                    (root/'nested').mkdir(parents=True)
                    (root/'nested'/'capture').write_bytes(b'old')
                    original_open = os.open
                    def swap(path, flags, *args, **kwargs):
                        if mode == 'root' and path == root:
                            root.rename(root.with_name('old'))
                            (root/'nested').mkdir(parents=True)
                            (root/'nested'/'capture').write_bytes(b'new')
                        elif mode == 'directory' and path == 'nested':
                            (root/'nested').rename(root/'old')
                            (root/'nested').mkdir()
                            (root/'nested'/'capture').write_bytes(b'new')
                        elif mode == 'file' and path == 'capture':
                            (root/'nested'/'capture').rename(root/'nested'/'old')
                            (root/'nested'/'capture').write_bytes(b'new')
                        return original_open(path, flags, *args, **kwargs)
                    with patch('core_benchmark_capture.os.open',side_effect=swap):
                        with self.assertRaisesRegex(ValueError,'changed before opening'):
                            read(root,'nested/capture')

    def test_jit_counter_contract(self):
        self.assertEqual(parse_jit_counters(b'jit_blocks 2\njit_blocks 5\nother 1\n'),
                         {'jit_blocks':5,'other':1})
        self.assertEqual(parse_jit_counters(b'counter 18446744073709551615\n'),
                         {'counter':18446744073709551615})
        for raw in (b'counter 0',b'counter -1',b'counter 01',b'counter 18446744073709551616',
                    b'counter '+b'9'*100,b'bad-key 1',b'counter 1 extra'):
            with self.subTest(raw=raw),self.assertRaises(ValueError):
                parse_jit_counters(raw)

    def test_capture_timestamp_bounds(self):
        start = MAX_TIMESTAMP_NS - 64*16_000_000 - 10_000_000
        frame_window(csv_bytes(trace(count=65,start=start)),60,5,60,True)
        for start in (MAX_TIMESTAMP_NS, MAX_TIMESTAMP_NS-1, MAX_TIMESTAMP_NS+1):
            with self.subTest(start=start), self.assertRaises(ValueError):
                frame_window(csv_bytes(trace(count=65,start=start)),60,5,60,True)
        raw = f'ts,status\n0,0\n{MAX_TIMESTAMP_NS+1},0\n'.encode()
        with self.assertRaises(ValueError):
            validate_thermal(raw,0,1,True)

    def test_paired_compare_full_pipeline(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            identity = dict(core='mgba', abi='arm64-v8a', commit='a'*40, ndk='30', device_fingerprint='test',
                            app_commit='b'*64, content_sha256='1'*64, input_sha256='2'*64,
                            settings_sha256='3'*64, renderer='software', fps=60, page_size=4096)
            profiles = ['baseline', 'optimized', 'optimized-a57']
            runs = []
            for n in range(1,4):
                for i, profile in enumerate(profiles):
                    name = f'{n}-{profile}'
                    build = dict(identity, profile=profile, binary_sha256=str(i+4)*64)
                    (root/(name+'.json')).write_text(json.dumps(build)+'\r\n')
                    start = (n*len(profiles)+i)*2_000_000_000
                    (root/(name+'.csv')).write_bytes(csv_bytes(trace(duration=10_000_000-i*1_000_000, start=start)))
                    (root/(name+'-thermal.csv')).write_text(f'ts,status\n{start},0\n{start+1100000000},1\n')
                    runs.append(dict(identity, profile=profile, round=n, binary_sha256=build['binary_sha256'],
                                     build_report=name+'.json', slices=name+'.csv', thermal=name+'-thermal.csv'))
            manifest = dict(identity, profiles=profiles, runs=runs, warmup_frames=5, frames=60, diagnostic_runner=True)
            report = compare(manifest, root)
            self.assertEqual(report['identity']['page_size'], 4096)
            self.assertAlmostEqual(report['profiles']['optimized-a57']['median']['p95_ms_delta_pct'], -20)
            for run in runs:
                row = report['profiles'][run['profile']]['runs'][run['round']-1]
                for source, key in (('slices','trace_sha256'), ('thermal','thermal_sha256'), ('build_report','build_report_sha256')):
                    self.assertEqual(row[key], hashlib.sha256((root/run[source]).read_bytes()).hexdigest())
            for source, corrupt in (('slices', lambda data: data+b'unrelated,0,1,60,48000\n'),
                                    ('slices', lambda data: b',8000000,50,48000'.join(data.rsplit(b',8000000,60,48000',1))),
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
            # Duplicate a real measured window under a different filename and
            # different textual representation (CRLF). No second run occurred.
            last = root/runs[-1]['slices']
            original = last.read_bytes()
            last.write_bytes((root/runs[2]['slices']).read_bytes().replace(b'\n', b'\r\n'))
            with self.assertRaisesRegex(ValueError, 'Repeated measured capture'):
                compare(manifest, root)
            last.write_bytes(original)
            # Distinct but intersecting native intervals are not independent.
            # Last run originally starts at 22 s; move it into the prior
            # run's measured interval, preserving its own thermal coverage.
            overlapping_start = 20_000_000_000 + 500_000_000
            thermal_path = root/runs[-1]['thermal']
            original_thermal = thermal_path.read_bytes()
            last.write_bytes(csv_bytes(trace(duration=8_000_000, start=overlapping_start)))
            thermal_path.write_text(f'ts,status\n{overlapping_start},0\n{overlapping_start+1100000000},1\n')
            with self.assertRaisesRegex(ValueError, 'Overlapping native measurement windows'):
                compare(manifest, root)
            last.write_bytes(original)
            thermal_path.write_bytes(original_thermal)
            for updates in (dict(fps=True), dict(fps='60'), dict(profiles='baseline'),
                            dict(profiles=['baseline', {}]), dict(runs=runs[:-1]),
                            dict(runs=runs+[runs[0]]), dict(runs=[None]), dict(content_sha256=7),
                            dict(page_size=4096.0), dict(page_size=8192)):
                with self.subTest(updates=updates), patch('compare_core_profiles.snapshot') as read:
                    with self.assertRaises(ValueError):
                        compare(dict(manifest, **updates), root)
                    read.assert_not_called()
            for updates in (dict(binary_sha256=123), dict(slices=[]), dict(fps=True),
                            dict(page_size=16384), dict(page_size=4096.0)):
                invalid = copy.deepcopy(manifest)
                invalid['runs'][-1].update(updates)
                with patch('compare_core_profiles.snapshot') as read:
                    with self.assertRaises(ValueError):
                        compare(invalid, root)
                    read.assert_not_called()
            build_path = root/runs[0]['build_report']
            original_build = build_path.read_bytes()
            build_path.write_bytes(original_build.replace(b'{', b'{"profile":"baseline",', 1))
            with self.assertRaisesRegex(ValueError, 'Duplicate JSON key'):
                compare(manifest, root)
            build_path.write_bytes(original_build)
            bound = copy.deepcopy(manifest)
            for run in bound['runs']:
                run['build_report_sha256'] = hashlib.sha256((root/run['build_report']).read_bytes()).hexdigest()
            for run in bound['runs']:
                run['trace_sha256'] = hashlib.sha256((root/run['slices']).read_bytes()).hexdigest()
                run['thermal_sha256'] = hashlib.sha256((root/run['thermal']).read_bytes()).hexdigest()
            self.assertEqual(compare(bound, root), report)
            for key, file_key, error in (('trace_sha256','slices','Trace changed'),
                                         ('thermal_sha256','thermal','Thermal evidence changed')):
                path = root/bound['runs'][-1][file_key]
                data = path.read_bytes()
                path.write_bytes(data+b'\n')
                with self.assertRaisesRegex(ValueError,error):
                    compare(bound,root)
                path.write_bytes(data)
                incomplete = copy.deepcopy(bound)
                del incomplete['runs'][-1][key]
                with patch('compare_core_profiles.snapshot') as read, self.assertRaises(ValueError):
                    compare(incomplete,root)
                read.assert_not_called()
            build_path.write_bytes(original_build+b' ')
            with self.assertRaisesRegex(ValueError, 'Build report changed after capture'):
                compare(bound, root)
            build_path.write_bytes(original_build)
            del bound['runs'][-1]['build_report_sha256']
            with patch('compare_core_profiles.snapshot') as read, self.assertRaises(ValueError):
                compare(bound, root)
            read.assert_not_called()
            # Legacy traces may contain zero-duration slices, but those are
            # never admissible as measured performance samples.
            legacy = copy.deepcopy(manifest)
            legacy['diagnostic_runner'] = False
            for index, run in enumerate(runs):
                rows = trace(native=False, start=(index+1)*2_000_000_000)
                if index == len(runs)-1:
                    rows[5] = rows[5].rsplit(',', 1)[0]+',0'
                (root/run['slices']).write_bytes(csv_bytes(rows, False))
                start = (index+1)*2_000_000_000
                (root/run['thermal']).write_text(f'ts,status\n{start},0\n')
            with self.assertRaisesRegex(ValueError, 'Nonpositive measured frame duration'):
                compare(legacy, root)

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
        paired = [base, candidate, dict(base,round=2), dict(candidate,round=2)]
        validate_workload(paired,5,60,diagnostic=True)
        for changes in (dict(width=640), dict(hardware=True), dict(av_hash='d'*16),
                        dict(fps=50), dict(sample_rate=44100)):
            with self.subTest(changes=changes), self.assertRaisesRegex(ValueError, 'across workload rounds'):
                validate_workload([base,candidate,dict(base,round=2,**changes),
                                   dict(candidate,round=2,**changes)],5,60,diagnostic=True)
        for changes in (dict(video_frames=30,fresh_frames=30), dict(audio_frames=24000)):
            with self.subTest(changes=changes), self.assertRaisesRegex(ValueError, 'output count differs'):
                validate_workload([base,candidate,dict(base,round=2,**changes),
                                   dict(candidate,round=2,**changes)],5,60,diagnostic=True)
        for changes in (dict(round=True), dict(round=-1), dict(profile=[]), dict(profile=''),
                        dict(frames=65.0), dict(fps=10**1000), dict(sample_rate=True)):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                validate_workload([base,dict(candidate,**changes)],5,60,diagnostic=True)

    def test_matrix_preflight_rejects_coerced_fixture_before_device_work(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            fixture = root/'fixture.json'
            output = root/'output'
            profiles = ['baseline', 'optimized', 'optimized-a57']
            valid = dict(profiles={p:dict(binary=p+'.so',report=p+'.json') for p in profiles},
                         required_profiles=profiles, frames=60, warmup_frames=5)
            args = SimpleNamespace(fixture=fixture,output=output,rounds=3,cooldown=0)
            for updates in (dict(frames='60'), dict(frames=60.0), dict(frames=True),
                            dict(warmup_frames=False), dict(warmup_frames=-1), dict(frames=1000001),
                            dict(verify_output=0), dict(verify_states='false'), dict(verify_rewind=None),
                            dict(require_video_hash=1), dict(required_profiles=['baseline', {}]),
                            dict(profiles=[])):
                with self.subTest(updates=updates), patch('benchmark_core_matrix.run') as run:
                    fixture.write_text(json.dumps(dict(valid,**updates)))
                    with self.assertRaises(ValueError):
                        matrix_once(args)
                    run.assert_not_called()
                    self.assertFalse(output.exists())
            fixture.write_text(json.dumps(valid))
            for changes in (dict(rounds=True),dict(rounds=2),dict(cooldown=float('nan')),
                            dict(cooldown=float('inf')),dict(cooldown=-1),dict(cooldown=10**1000)):
                with self.subTest(changes=changes), patch('benchmark_core_matrix.run') as run:
                    with self.assertRaises(ValueError):
                        matrix_once(SimpleNamespace(**dict(vars(args),**changes)))
                    run.assert_not_called()
                    self.assertFalse(output.exists())
            fixture.write_text('{"profiles":{},"profiles":{}}')
            with self.assertRaisesRegex(ValueError, 'Duplicate JSON key'):
                matrix_once(args)
            self.assertFalse(output.exists())


    def test_matrix_replay_provenance(self):
        profiles = ['baseline', 'optimized', 'optimized-a57']
        for fault in (None, 'baseline-replaced', 'candidate-replaced', 'during-replay',
                      'wrong-state-metadata', 'changed-report', 'short-trace', 'empty-state', 'wrong-window',
                      'wrong-build-object', 'wrong-page-type', 'wrong-meta-window', 'late-report-change',
                      'late-trace-change','late-thermal-change','missing-receipt','post-transfer-summary',
                      'post-transfer-trace','post-transfer-thermal','post-transfer-output','post-transfer-state',
                      'duplicate-output-json','injected-proof','post-transfer-report',
                      'replay-av-timing','restored-av-timing','replay-thermal','replay-overlap','wrong-rewind-flag',
                      'late-replay-output','late-replay-metadata','late-replay-state','late-timed-summary',
                      'cold-workload','cold-av-config'):
            with self.subTest(fault=fault), tempfile.TemporaryDirectory() as folder:
                root = Path(folder)
                config = dict(profiles={p: dict(binary=p+'.so', report=p+'.json') for p in profiles},
                              required_profiles=profiles, content='content', system='bios', runner='runner',
                              input='input', options='options', rom='game.rom', frames=60, warmup_frames=5,
                              verify_states=True, verify_output=True, verify_rewind=True)
                fixture = root/'fixture.json'
                fixture.write_text(json.dumps(config))
                output = root/'results'
                calls = []

                def simulate(args):
                    target = args.output
                    target.mkdir()
                    calls.append(target.name)
                    self.assertEqual(args.serial, None if len(calls) == 1 else 'serial')
                    profile = args.report.stem
                    index = profiles.index(profile)
                    build = dict(core='mgba', abi='arm64-v8a', commit='a'*40, ndk='30', profile=profile,
                                 binary_sha256=str(index+4)*64)
                    state_input = getattr(args, 'state_input', None)
                    state_digest = hashlib.sha256(state_input.read_bytes()).hexdigest() if state_input else None
                    meta = dict(build=build, device_fingerprint='device', device_serial='serial',
                                content_sha256='1'*64, input_sha256='2'*64, settings_sha256='3'*64,
                                runner_sha256='4'*64, runtime_sha256=None, fixture_files={'game.rom':'1'*64},
                                bios_files={}, fixture_directories=[], bios_directories=[],
                                frames=65, warmup_frames=5, measured_frames=60,
                                verify_output=getattr(args,'verify_output',False),
                                verify_rewind=getattr(args,'verify_rewind',False), state_input_sha256=state_digest)
                    summary = dict(frames=65, warmup_frames=5, measured_frames=60, video_frames=60,
                                   fresh_frames=60, duplicate_frames=0, audio_frames=48000, width=320,
                                   height=240, hardware=False, av_hash='a'*16, sample_rate=48000,
                                   fps=60, state_valid=True, state_hash='b'*16, renderer='software', page_size=4096)
                    (target/'build.json').write_text(json.dumps(build))
                    start = len(calls)*2_000_000_000
                    (target/'capture.csv').write_bytes(csv_bytes(trace(duration=10_000_000-index*1_000_000, start=start)))
                    (target/'capture-thermal.csv').write_text(f'ts,status\n{start},0\n{start+1100000000},1\n')
                    if getattr(args,'verify_output',False):
                        proof = dict(audio_hash='c'*16, video_hash='d'*16, state_loaded=state_input is not None,
                                     rewind_checked=4, rewind_history_frames=4)
                        (target/'capture-output.json').write_text(json.dumps(proof))
                    if getattr(args,'export_state',False):
                        (target/'capture-state.bin').write_bytes(profile.encode())
                    if target.name == 'round-01-baseline':
                        if fault == 'wrong-build-object':
                            meta['build'] = dict(build, binary_sha256='0'*64)
                        elif fault == 'wrong-page-type':
                            summary['page_size'] = 4096.0
                        elif fault == 'wrong-meta-window':
                            meta['measured_frames'] = 60.0
                    if target.name == 'round-03-optimized-a57':
                        changed = {'late-report-change':'build.json', 'late-trace-change':'capture.csv',
                                   'late-thermal-change':'capture-thermal.csv'}.get(fault)
                        if changed:
                            path = output/'round-01-baseline'/changed
                            path.write_bytes(path.read_bytes()+b'\n')
                    if target.name == 'verify-optimized':
                        if fault == 'baseline-replaced':
                            (output/'verify-baseline/capture-state.bin').write_bytes(b'changed')
                        elif fault == 'changed-report':
                            (target/'build.json').write_text(json.dumps(build)+' ')
                        elif fault == 'short-trace':
                            (target/'capture.csv').write_bytes(csv_bytes(trace(count=64)))
                        elif fault == 'empty-state':
                            (target/'capture-state.bin').write_bytes(b'')
                        elif fault == 'wrong-window':
                            summary['warmup_frames'] = 4
                    if target.name == 'verify-optimized':
                        if fault == 'replay-av-timing':
                            (target/'capture.csv').write_bytes(csv_bytes(trace(start=start)).replace(b',60,48000', b',50,48000'))
                        elif fault == 'replay-thermal':
                            (target/'capture-thermal.csv').write_text(f'ts,status\n{start},0\n{start+1100000000},3\n')
                        elif fault == 'replay-overlap':
                            previous = start-2_000_000_000
                            (target/'capture.csv').write_bytes(csv_bytes(trace(start=previous)))
                            (target/'capture-thermal.csv').write_text(f'ts,status\n{previous},0\n{previous+1100000000},1\n')
                        elif fault == 'wrong-rewind-flag':
                            meta['verify_rewind'] = False
                    if target.name == 'restore-optimized' and fault == 'restored-av-timing':
                        (target/'capture.csv').write_bytes(csv_bytes(trace(start=start)).replace(b',60,48000', b',50,48000'))
                    if target.name == 'verify-optimized-a57' and fault == 'candidate-replaced':
                        (output/'verify-optimized/capture-state.bin').write_bytes(b'changed')
                    if target.name == 'restore-optimized':
                        if fault == 'during-replay':
                            state_input.write_bytes(b'changed')
                        elif fault == 'wrong-state-metadata':
                            meta['state_input_sha256'] = '0'*64
                    if target.name.startswith('verify-'):
                        if fault == 'cold-workload':
                            summary['audio_frames'] = 32000
                        elif fault == 'cold-av-config':
                            summary['av_hash'] = 'f'*16
                    (target/'capture-summary.json').write_text(json.dumps(summary))
                    if target.name == 'verify-optimized':
                        proof_path = target/'capture-output.json'
                        if fault == 'duplicate-output-json':
                            proof_path.write_bytes(proof_path.read_bytes().replace(b'{',b'{"audio_hash":"bad",',1))
                        elif fault == 'injected-proof':
                            proof_path.write_bytes(proof_path.read_bytes().replace(b'{',b'{"jit_counters":{},',1))
                    names = ['capture.csv','capture-thermal.csv','capture-summary.json']
                    if getattr(args,'verify_output',False): names.append('capture-output.json')
                    if getattr(args,'export_state',False): names.append('capture-state.bin')
                    meta['capture_sha256'] = {name: hashlib.sha256((target/name).read_bytes()).hexdigest()
                                              for name in names}
                    meta['build_report_sha256'] = hashlib.sha256((target/'build.json').read_bytes()).hexdigest()
                    if target.name == 'round-01-baseline':
                        if fault == 'missing-receipt':
                            del meta['capture_sha256']
                        changed = {'post-transfer-summary':'capture-summary.json',
                                   'post-transfer-report':'build.json',
                                   'post-transfer-trace':'capture.csv',
                                   'post-transfer-thermal':'capture-thermal.csv'}.get(fault)
                        if changed:
                            path = target/changed
                            path.write_bytes(path.read_bytes()+b'\n')
                    if target.name == 'verify-optimized':
                        changed = {'post-transfer-output':'capture-output.json',
                                   'post-transfer-state':'capture-state.bin'}.get(fault)
                        if changed:
                            path = target/changed
                            path.write_bytes(path.read_bytes()+b'\n')
                    (target/'metadata.json').write_text(json.dumps(meta))
                    if target.name == 'restore-base-from-optimized-a57':
                        changed = {'late-replay-output':'verify-baseline/capture-output.json',
                                   'late-replay-metadata':'verify-baseline/metadata.json',
                                   'late-replay-state':'verify-baseline/capture-state.bin',
                                   'late-timed-summary':'round-01-baseline/capture-summary.json'}.get(fault)
                        if changed:
                            path = output/changed
                            path.write_bytes(path.read_bytes()+b'\n')

                args = SimpleNamespace(fixture=fixture, output=output, serial=None, rounds=3, cooldown=0)
                with patch('benchmark_core_matrix.run', side_effect=simulate):
                    if fault:
                        with self.assertRaises(ValueError):
                            matrix_once(args)
                        self.assertFalse((output/'comparison.json').exists())
                        continue
                    matrix_once(args)
                result = json.loads((output/'comparison.json').read_text())
                self.assertEqual(len(calls),19)
                self.assertTrue(result['correctness_verified'])
                self.assertEqual(len(result['capture_evidence_sha256']),len(calls))
                for name, receipt in result['capture_evidence_sha256'].items():
                    for file, digest in receipt.items():
                        self.assertEqual(digest,hashlib.sha256((output/name/file).read_bytes()).hexdigest())
                exported = result['output_correctness']
                baseline = exported['baseline']['state_output_sha256']
                self.assertEqual(baseline, hashlib.sha256(b'baseline').hexdigest())
                for profile in profiles:
                    self.assertEqual(result['state_interchange'][profile]['state_input_sha256'],baseline)
                    self.assertEqual(exported[profile]['build_report_sha256'],result['profiles'][profile]['runs'][0]['build_report_sha256'])
                    self.assertEqual(exported[profile]['timing_sha256'], result['measured_timing_sha256'])
                    self.assertEqual(exported[profile]['thermal_sha256'], hashlib.sha256((output/('verify-'+profile)/'capture-thermal.csv').read_bytes()).hexdigest())
                    if profile != 'baseline':
                        expected = exported[profile]['state_output_sha256']
                        reverse = result['reverse_state_interchange'][profile]
                        self.assertEqual(reverse['baseline']['state_input_sha256'],expected)
                        self.assertEqual(reverse[profile]['state_input_sha256'],expected)


if __name__ == '__main__':
    unittest.main()
