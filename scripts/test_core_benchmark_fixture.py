import hashlib
import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import core_benchmark_fixture as fixture
from run_core_benchmark import fixture_identity, run, sha, publish_metadata


class FixtureTest(unittest.TestCase):
    def test_inventory_and_exact_budgets(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/'empty').mkdir()
            (root/'tracks').mkdir()
            (root/'tracks'/'Spiel ü 1.bin').write_bytes(b'123')
            (root/'rom').write_bytes(b'ab')
            files, dirs = fixture.snapshot_tree(root, max_entries=4, max_depth=2, max_bytes=5)
            self.assertEqual(list(files), ['rom', 'tracks/Spiel ü 1.bin'])
            self.assertEqual(files['rom'], hashlib.sha256(b'ab').hexdigest())
            self.assertEqual(dirs, ['empty', 'tracks'])
            for budget in (dict(max_entries=3), dict(max_depth=1), dict(max_bytes=4)):
                with self.subTest(budget=budget), self.assertRaises(ValueError):
                    fixture.snapshot_tree(root, **budget)

    def test_reject_symlink_special_and_ambiguous_names(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)/'tree'
            root.mkdir()
            external = Path(tmp)/'external'
            external.write_bytes(b'unchanged')
            for name, create in (('link', lambda p: p.symlink_to(external)),
                                 ('dangling', lambda p: p.symlink_to(root/'missing')),
                                 ('fifo', os.mkfifo),
                                 ('line\nbreak', lambda p: p.touch()),
                                 ('back\\slash', lambda p: p.touch())):
                with self.subTest(name=name):
                    path = root/name
                    create(path)
                    with self.assertRaises(ValueError):
                        fixture.snapshot_tree(root)
                    path.unlink()
            alias = Path(tmp)/'alias'
            alias.symlink_to(root, target_is_directory=True)
            with self.assertRaises(ValueError):
                fixture.snapshot_tree(alias)
            self.assertEqual(external.read_bytes(), b'unchanged')

    def test_file_and_directory_mutation(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root/'rom'
            path.write_bytes(b'old')
            before = path.lstat()
            path.write_bytes(b'new!')
            with self.assertRaises(ValueError):
                fixture.regular_digest(path, before)
            original = fixture.regular_digest
            def change_directory(p, st, dir_fd=None):
                result = original(p, st, dir_fd)
                (root/'unexpected').touch()
                return result
            with patch.object(fixture, 'regular_digest', side_effect=change_directory), self.assertRaises(ValueError):
                fixture.snapshot_tree(root)

    def test_cumulative_utf8_path_budget(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/'ü').mkdir()
            (root/'ü'/'a').touch()
            (root/'ü'/'b').touch()
            # 2 bytes for the directory, 4 bytes for each full file path.
            files, dirs = fixture.snapshot_tree(root, max_path_bytes=10)
            self.assertEqual(list(files), ['ü/a', 'ü/b'])
            self.assertEqual(dirs, ['ü'])
            with self.assertRaisesRegex(ValueError, 'path budget'):
                fixture.snapshot_tree(root, max_path_bytes=9)

    def test_root_swap_between_stat_and_open(self):
        with tempfile.TemporaryDirectory() as tmp:
            parent = Path(tmp)
            root = parent/'root'
            root.mkdir()
            (root/'rom').write_bytes(b'original')
            original_open = os.open

            def swap(path, flags, *args, **kwargs):
                if path == root:
                    root.rename(parent/'old')
                    root.mkdir()
                    (root/'rom').write_bytes(b'foreign')
                return original_open(path, flags, *args, **kwargs)

            with patch.object(fixture.os, 'open', side_effect=swap), \
                    patch.object(fixture, 'regular_digest') as digest, \
                    self.assertRaisesRegex(ValueError, 'changed before scan'):
                fixture.snapshot_tree(root)
            digest.assert_not_called()

    def test_directory_swap_before_child_open(self):
        with tempfile.TemporaryDirectory() as tmp:
            parent = Path(tmp)
            root = parent/'root'
            nested = root/'nested'
            nested.mkdir(parents=True)
            external = parent/'external'
            external.mkdir()
            (external/'rom').write_bytes(b'foreign')
            original_open = os.open

            def swap(path, flags, *args, **kwargs):
                if path == 'nested':
                    nested.rename(parent/'old')
                    nested.symlink_to(external, target_is_directory=True)
                return original_open(path, flags, *args, **kwargs)

            with patch.object(fixture.os, 'open', side_effect=swap), \
                    patch.object(fixture, 'regular_digest') as digest, \
                    self.assertRaises(OSError):
                fixture.snapshot_tree(root)
            digest.assert_not_called()

    def test_directory_swap_during_hash_does_not_redirect_read(self):
        with tempfile.TemporaryDirectory() as tmp:
            parent = Path(tmp)
            root = parent/'root'
            nested = root/'nested'
            nested.mkdir(parents=True)
            (nested/'rom').write_bytes(b'original')
            external = parent/'external'
            external.mkdir()
            (external/'rom').write_bytes(b'foreign')
            original_digest = fixture.regular_digest
            observed = []

            def swap(path, st, dir_fd=None):
                nested.rename(parent/'old')
                nested.symlink_to(external, target_is_directory=True)
                observed.append(original_digest(path, st, dir_fd))
                return observed[-1]

            with patch.object(fixture, 'regular_digest', side_effect=swap), \
                    self.assertRaisesRegex(ValueError, 'changed during scan'):
                fixture.snapshot_tree(root)
            self.assertEqual(observed, [hashlib.sha256(b'original').hexdigest()])
            self.assertEqual((external/'rom').read_bytes(), b'foreign')

    def test_output_must_be_outside_both_trees(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for name in ('content', 'bios'):
                (root/name).mkdir()
            alias = root/'alias'
            alias.symlink_to(root/'content', target_is_directory=True)
            for out in (root/'content', root/'content'/'nested', root/'bios'/'output', alias/'output'):
                with self.assertRaises(ValueError):
                    fixture.validate_output_location(out, root/'content', root/'bios')
            self.assertEqual(fixture.validate_output_location(root/'out', root/'content', root/'bios'), root/'out')

    def test_exact_remote_inventory_using_real_find_and_sha256sum(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root/'dir').mkdir()
            (root/'rom ü').write_bytes(b'rom')
            files, dirs = fixture.snapshot_tree(root)
            def shell(*args, capture):
                return subprocess.check_output(args, text=True)
            fixture.verify_remote_tree(shell, str(root), files, dirs)
            extra = root/'extra'
            extra.touch()
            with self.assertRaises(ValueError):
                fixture.verify_remote_tree(shell, str(root), files, dirs)
            extra.unlink()
            (root/'dir').rmdir()
            with self.assertRaises(ValueError):
                fixture.verify_remote_tree(shell, str(root), files, dirs)
            (root/'dir').mkdir()
            (root/'rom ü').write_bytes(b'bad')
            with self.assertRaisesRegex(ValueError, 'digest mismatch'):
                fixture.verify_remote_tree(shell, str(root), files, dirs)
            (root/'rom ü').unlink()
            (root/'rom ü').symlink_to(root/'dir')
            with self.assertRaises(ValueError):
                fixture.verify_remote_tree(shell, str(root), files, dirs)
            (root/'rom ü').unlink()
            fixture.verify_remote_tree(shell, str(root), {}, dirs)
            for output in ('', 'path', 'path\0path\0', '\0', 'path\0\0'):
                with self.assertRaises(ValueError):
                    fixture.remote_paths(output)


    def test_batched_hashes_real_files_and_exact_response_binding(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for i in range(150):
                (root/f'{i:03}.rom').write_bytes(str(i).encode())
            for name in ("quote's.rom", 'unicode\u2028separator.rom', 'z trailing '):
                (root/name).write_bytes(name.encode())
            files, dirs = fixture.snapshot_tree(root)
            calls = []

            def shell(*args, capture):
                if args[0] == 'sha256sum':
                    calls.append(args)
                return subprocess.check_output(args, text=True)

            fixture.verify_remote_tree(shell, str(root), files, dirs)
            self.assertEqual([len(args)-1 for args in calls], [64, 64, 25])
            for args in calls:
                self.assertLessEqual(len(shlex.join(args).encode()), fixture.MAX_HASH_BATCH_BYTES)

            def corrupt(mode):
                def query(*args, capture):
                    lines = subprocess.check_output(args, text=True).removesuffix('\n').split('\n')
                    if mode == 'missing':
                        lines.pop()
                    elif mode == 'extra':
                        lines.append(lines[-1])
                    elif mode == 'reordered':
                        lines[0], lines[1] = lines[1], lines[0]
                    elif mode == 'wrong-path':
                        lines[0] = lines[0].split(maxsplit=1)[0] + '  /foreign'
                    return '\n'.join(lines)
                return query

            for mode in ('missing', 'extra', 'reordered', 'wrong-path'):
                with self.subTest(mode=mode), self.assertRaises(ValueError):
                    fixture.verify_remote_hashes(corrupt(mode), str(root), files)
            trailing = {'z trailing ': files['z trailing ']}
            with self.assertRaisesRegex(ValueError, 'digest mismatch'):
                fixture.verify_remote_hashes(
                    lambda *args, **kwargs: subprocess.check_output(args, text=True).strip(),
                    str(root), trailing)

    def test_hash_batches_count_and_quoted_byte_limits(self):
        root = '/root'
        files = {"'"*200+str(i): '0'*64 for i in range(100)}
        batches = list(fixture.hash_batches(root, files))
        self.assertEqual([path for batch in batches for path, _ in batch],
                         [root+'/'+name for name in files])
        for batch in batches:
            args = ['sha256sum', *(path for path, _ in batch)]
            self.assertLessEqual(len(shlex.join(args).encode()), fixture.MAX_HASH_BATCH_BYTES)
            self.assertLessEqual(len(batch), fixture.MAX_HASH_BATCH_FILES)
        self.assertGreater(len(batches), 2)
        with self.assertRaisesRegex(ValueError, 'byte budget'):
            list(fixture.hash_batches(root, {"'"*fixture.MAX_HASH_BATCH_BYTES: '0'*64}))
        with self.assertRaisesRegex(ValueError, 'count differs'):
            fixture.remote_paths('one\0two\0', 1)


class RunnerIntegrationTest(unittest.TestCase):
    def test_metadata_completion_is_atomic_on_write_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            with self.assertRaises(TypeError):
                publish_metadata(out, {"bad": object()})
            self.assertEqual(list(out.iterdir()), [])
            publish_metadata(out, {"verified": True})
            self.assertEqual(json.loads((out/"metadata.json").read_text()), {"verified": True})
            self.assertEqual([path.name for path in out.iterdir()], ["metadata.json"])

    def test_runner_full_preflight_capture_and_revalidation(self):
        # Only ADB and the emulator process are simulated. File transfer, find,
        # SHA-256, local fixture scan and report publication use real files.
        real_run = subprocess.run
        for mode in ('ok', 'extra-file', 'missing-dir', 'wrong-type', 'digest',
                     'device', 'abi', 'serial', 'local-dir', 'report', 'nested-output',
                     'capture-symlink', 'empty-capture', 'oversized-capture', 'bad-pull', 'remote-change',
                     'wrong-input-hash-path', 'duplicate-report'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                args = SimpleNamespace(**{key: root/key for key in ('runner', 'binary', 'report', 'content', 'system', 'input', 'options', 'output', 'runtime')},
                                       rom='game ü.rom', frames=60, serial=None, training=False)
                args.content.mkdir()
                args.system.mkdir()
                (args.system/'bios trailing ').write_bytes(b'bios')
                (args.content/'empty').mkdir()
                (args.content/args.rom).write_bytes(b'rom')
                for path in (args.runner, args.binary, args.options, args.runtime):
                    path.write_bytes(b'file')
                args.input.write_text('0\n'*60)
                raw_report = json.dumps(dict(binary_sha256=sha(args.binary), profile='baseline', abi='arm64-v8a'), indent=2).replace('\n', '\r\n').encode()+b'\r\n'
                if mode == 'duplicate-report':
                    raw_report = raw_report.replace(b'{', b'{"profile":"baseline",', 1)
                args.report.write_bytes(raw_report)
                initial = fixture_identity(args, args.content, args.system, args.content/args.rom)
                self.assertEqual(initial['fixture_directories'], ['empty'])
                remote = root/'remote'
                remote.mkdir()
                executed = False
                calls = []
                def local(path):
                    return remote/path.removeprefix('/data/local/tmp/')
                def adb(command, **kwargs):
                    nonlocal executed
                    calls.append(command)
                    items = command[3:] if command[1:2] == ['-s'] else command[1:]
                    action, *rest = items
                    def response(stdout=''):
                        return subprocess.CompletedProcess(command, 0, stdout, '')
                    if action == 'get-serialno':
                        return response('other' if executed and mode == 'serial' else 'device')
                    if action == 'push':
                        src, dst = Path(rest[0]), local(rest[1])
                        if src.is_dir():
                            shutil.copytree(src, dst, dirs_exist_ok=True)
                            if src == args.content:
                                if mode == 'extra-file': (dst/'extra').touch()
                                if mode == 'missing-dir': (dst/'empty').rmdir()
                                if mode == 'wrong-type':
                                    (dst/args.rom).unlink()
                                    (dst/args.rom).mkdir()
                                if mode == 'digest': (dst/args.rom).write_bytes(b'bad')
                        else:
                            shutil.copyfile(src, dst)
                        return response()
                    if action == 'pull':
                        source = local(rest[0])
                        shutil.copyfile(source, rest[1])
                        if source.name == 'capture.csv':
                            if mode == 'bad-pull': Path(rest[1]).write_bytes(b'corrupt')
                            if mode == 'remote-change': source.write_bytes(b'changed')
                        return response()
                    self.assertEqual(action, 'shell')
                    op, *values = shlex.split(rest[0])
                    if op == 'getprop':
                        if values[0] == 'ro.build.fingerprint':
                            return response('changed' if executed and mode == 'device' else 'fingerprint')
                        return response('arm64-v8a,x86' if executed and mode == 'abi' else 'arm64-v8a')
                    if op == 'env':
                        executed = True
                        prefix = local(values[-2])
                        for suffix in ('.csv', '-thermal.csv', '-summary.json'):
                            Path(str(prefix)+suffix).write_text('capture')
                        capture = Path(str(prefix)+'.csv')
                        if mode == 'capture-symlink':
                            capture.unlink()
                            capture.symlink_to(Path(str(prefix)+'-thermal.csv'))
                        if mode == 'empty-capture': capture.write_bytes(b'')
                        if mode == 'oversized-capture':
                            with capture.open('wb') as stream:
                                stream.truncate(256*1024**2+1)
                        if mode == 'local-dir': (args.content/'new-dir').mkdir()
                        if mode == 'report': args.report.write_bytes(raw_report.replace(b'\r\n', b'\n'))
                        return response()
                    mapped = [str(local(v)) if v.startswith('/data/local/tmp/') else v for v in values]
                    result = real_run([op, *mapped], check=True, text=True, capture_output=True)
                    stdout = result.stdout
                    if op in ('find', 'sha256sum'):
                        stdout = stdout.replace(str(remote)+'/', '/data/local/tmp/')
                    if mode == 'wrong-input-hash-path' and op == 'sha256sum' and any(v.endswith('/core.so') for v in values):
                        stdout = stdout.replace('/core.so', '/foreign.so')
                    return response(stdout)
                if mode == 'nested-output': args.output = args.content/'output'
                with patch('run_core_benchmark.subprocess.run', side_effect=adb):
                    if mode == 'ok':
                        run(args)
                        self.assertEqual((args.output/'build.json').read_bytes(), raw_report)
                        meta = json.loads((args.output/'metadata.json').read_text())
                        self.assertEqual(meta['fixture_directories'], ['empty'])
                        self.assertEqual(meta['build_report_sha256'], hashlib.sha256(raw_report).hexdigest())
                        self.assertEqual(meta['capture_sha256'], {
                            name: hashlib.sha256(b'capture').hexdigest() for name in
                            ('capture.csv','capture-thermal.csv','capture-summary.json')})
                        self.assertTrue(executed)
                    else:
                        with self.assertRaises(ValueError): run(args)
                        self.assertFalse((args.output/'metadata.json').exists())
                        if mode in ('extra-file', 'missing-dir', 'wrong-type', 'digest', 'nested-output',
                                    'wrong-input-hash-path', 'duplicate-report'):
                            self.assertFalse(executed)
                        if mode in ('nested-output', 'duplicate-report'): self.assertEqual(calls, [])
                        if mode in ('capture-symlink','empty-capture','oversized-capture'):
                            self.assertFalse(any('pull' in command for command in calls))
                self.assertEqual(list(remote.iterdir()), [])


class AppStageIntegrationTest(unittest.TestCase):
    def test_real_app_staging_block_and_zip_inventory(self):
        import zipfile
        scripts = Path(__file__).resolve().parent
        source = (scripts/'test_core_app_device.sh').read_text()
        block = source.split(" <<'PY'\n", 1)[1].split('\nPY\n', 1)[0]
        for mode in ('ok', 'symlink', 'fifo', 'nested-work'):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                content, bios, work = root/'content', root/'bios', root/'work'
                for folder in (content, bios, work): folder.mkdir()
                (content/'empty').mkdir()
                (content/'game ü.rom').write_bytes(b'game')
                os.utime(content/'game ü.rom', (0, 0))
                (bios/'empty').mkdir()
                options, inputs, binary = root/'options', root/'input', root/'binary'
                for path in (options, inputs, binary): path.write_bytes(b'file')
                if mode == 'symlink': (content/'bad').symlink_to(binary)
                if mode == 'fifo': os.mkfifo(bios/'bad')
                if mode == 'nested-work':
                    work = content/'nested'
                    work.mkdir()
                result = subprocess.run(['python3', '-', *map(str, (content,bios,options,inputs,binary,work))],
                                        input=block, text=True, capture_output=True, timeout=10,
                                        env=dict(os.environ, PYTHONPATH=str(scripts)))
                if mode != 'ok':
                    self.assertNotEqual(result.returncode, 0)
                    self.assertEqual(list(work.iterdir()), [])
                    continue
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(fixture.snapshot_tree(content), fixture.snapshot_tree(work/'content'))
                self.assertEqual(fixture.snapshot_tree(bios), fixture.snapshot_tree(work/'bios'))
                archive = work/'fixture.zip'
                with zipfile.ZipFile(archive) as staged:
                    self.assertEqual(set(staged.namelist()), {'core.so', 'content/', 'content/empty/', 'content/game ü.rom', 'bios/', 'bios/empty/', 'options.txt', 'input.txt'})
                    self.assertEqual(staged.read('core.so'), binary.read_bytes())
                    self.assertTrue(staged.getinfo('content/game ü.rom').flag_bits & 0x800)
                    self.assertEqual(staged.getinfo('content/game ü.rom').date_time[0], 1980)


if __name__ == '__main__':
    unittest.main()
