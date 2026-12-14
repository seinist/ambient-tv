"""Exercise the isolated updater source-snapshot contract on real files."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import core_update_preflight as preflight


class SourceSnapshotTest(unittest.TestCase):
    def test_profile_copies_are_private_and_independent(self):
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp)
            root, scratch = base / 'source', base / 'scratch'
            root.mkdir()
            scratch.mkdir()
            (scratch / 'optimized').mkdir()
            (scratch / 'optimized' / 'keep').write_text('unrelated')
            (root / 'src').write_bytes(b'pristine')
            os.link(root / 'src', root / 'alias')
            seen = []

            def prepare(target, core, profile):
                seen.append(profile)
                self.assertEqual((target / 'src').read_bytes(), b'pristine')
                self.assertNotEqual((target / 'src').stat().st_ino, (target / 'alias').stat().st_ino)
                (target / 'src').write_text(profile)
                self.assertEqual((target / 'alias').read_bytes(), b'pristine')

            for abis in (['arm64-v8a'], ['x86'], ['armeabi-v7a', 'arm64-v8a']):
                core = {'core': 'test', 'abis': abis}
                seen.clear()
                with patch.object(preflight, 'prepare_public_source', side_effect=prepare):
                    preflight.preflight_public_profiles(root, scratch, core)
                self.assertEqual(seen, list(preflight.public_profiles(core)))
                self.assertEqual((root / 'src').read_bytes(), b'pristine')
                self.assertEqual(list(scratch.iterdir()), [scratch / 'optimized'])
                self.assertEqual((scratch / 'optimized' / 'keep').read_text(), 'unrelated')

    def test_invalid_source_tree_and_budgets_fail_before_patching(self):
        for kind in ('link', 'directory-link', 'fifo', 'file-bytes', 'total-bytes', 'entries', 'depth'):
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as temp:
                base = Path(temp)
                root, scratch = base / 'source', base / 'scratch'
                root.mkdir()
                (root / 'file').write_bytes(b'abc')
                if kind == 'link':
                    (root / 'bad').symlink_to(root / 'file')
                elif kind == 'directory-link':
                    (root / 'bad').symlink_to(base, target_is_directory=True)
                elif kind == 'fifo':
                    os.mkfifo(root / 'bad')
                elif kind == 'total-bytes':
                    (root / 'second').write_bytes(b'abc')
                elif kind == 'depth':
                    (root / 'nested').mkdir()
                    (root / 'nested' / 'file').touch()
                limits = {'file-bytes': ('MAX_SOURCE_FILE_BYTES', 2),
                          'total-bytes': ('MAX_SOURCE_TREE_BYTES', 5),
                          'entries': ('MAX_SOURCE_ENTRIES', 0),
                          'depth': ('MAX_SOURCE_DEPTH', 1)}
                name, value = limits.get(kind, ('MAX_SOURCE_ENTRIES', 8192))
                with patch.object(preflight, name, value), patch.object(preflight, 'prepare_public_source') as prepare:
                    with self.assertRaises(ValueError):
                        preflight.preflight_public_profiles(root, scratch, {'core': 'test'})
                    prepare.assert_not_called()
                self.assertEqual(list(scratch.iterdir()), [])
                self.assertEqual((root / 'file').read_bytes(), b'abc')

    def test_mutation_during_profile_and_between_copies_fails(self):
        for kind in ('rewrite', 'replace', 'add', 'delete'):
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as temp:
                base = Path(temp)
                root, scratch = base / 'source', base / 'scratch'
                root.mkdir()
                path = root / 'file'
                path.write_bytes(b'abc')

                def prepare(*args):
                    if kind == 'rewrite':
                        path.write_bytes(b'xyz')
                    elif kind == 'replace':
                        replacement = root / 'new'
                        replacement.write_bytes(b'abc')
                        os.replace(replacement, path)
                    elif kind == 'add':
                        (root / 'new').touch()
                    else:
                        path.unlink()

                with patch.object(preflight, 'prepare_public_source', side_effect=prepare) as mocked:
                    with self.assertRaises(ValueError):
                        preflight.preflight_public_profiles(root, scratch, {'core': 'test'})
                    self.assertEqual(mocked.call_count, 1)
                self.assertEqual(list(scratch.iterdir()), [])
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp)
            root = base / 'source'
            root.mkdir()
            (root / 'file').write_bytes(b'abc')
            first = preflight.copy_source_tree(root, base / 'first')
            (root / 'file').write_bytes(b'xyz')
            with self.assertRaisesRegex(ValueError, 'between profiles'):
                preflight.copy_source_tree(root, base / 'second', first)

    def test_entrypoint_bounds_and_swapped_files(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            path = root / 'CMakeLists.txt'
            path.write_bytes(b'abc')
            with patch.object(preflight, 'MAX_SOURCE_FILE_BYTES', 3):
                preflight.require_sources(root, {'CMakeLists.txt'})
            with patch.object(preflight, 'MAX_SOURCE_FILE_BYTES', 2):
                with self.assertRaisesRegex(ValueError, 'required upstream file'):
                    preflight.require_sources(root, {'CMakeLists.txt'})
            actual_open = os.open
            for kind in ('file', 'fifo', 'link'):
                with self.subTest(kind=kind):
                    path.unlink(missing_ok=True)
                    path.write_bytes(b'abc')
                    other = root / 'other'
                    other.write_bytes(b'xyz')

                    def swap(name, flags, *args, **kwargs):
                        if name == path:
                            path.unlink()
                            if kind == 'file':
                                path.write_bytes(b'xyz')
                            elif kind == 'fifo':
                                os.mkfifo(path)
                            else:
                                path.symlink_to(other)
                        return actual_open(name, flags, *args, **kwargs)

                    with patch.object(preflight.os, 'open', side_effect=swap):
                        with self.assertRaises((OSError, ValueError)):
                            preflight.read_source_snapshot(path, 3)

    def test_git_index_links_are_checked_before_patching(self):
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp)
            root = base / 'repo'
            root.mkdir()
            def git(*args):
                return subprocess.check_output(['git', '-C', str(root), *args], text=True)
            git('init', '-q')
            (root / 'file').write_bytes(b'fixture')
            (root / 'link with spaces').symlink_to('file')
            git('add', '.')
            preflight.validate_checkout_links(root, git('ls-files', '--stage', '-z'))
            for target in ('../outside', '.git/config', 'loop'):
                with self.subTest(target=target):
                    link = root / 'link with spaces'
                    link.unlink()
                    link.symlink_to(target)
                    if target == 'loop':
                        (root / 'loop').symlink_to(link.name)
                    git('add', '.')
                    with self.assertRaises(ValueError):
                        preflight.validate_checkout_links(root, git('ls-files', '--stage', '-z'))
            with self.assertRaises(ValueError):
                preflight.validate_checkout_links(root, '120000 abc 0\tlink')

    def test_scratch_inside_source_rejected_without_mutation(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'file').touch()
            with self.assertRaises(ValueError):
                preflight.preflight_public_profiles(root, root / 'scratch', {'core': 'test'})
            self.assertEqual(list(root.iterdir()), [root / 'file'])


    def test_stream_copy_preserves_bytes_modes_and_avoids_whole_file_read(self):
        import hashlib
        import stat
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp)
            root, target = base / "source", base / "copy"
            (root / "nested").mkdir(parents=True)
            data = bytes(range(256)) * 3000
            path = root / "nested/file"
            path.write_bytes(data)
            path.chmod(0o751)
            (root / "empty").touch()
            os.link(path, root / "alias")
            with patch.object(preflight, "SOURCE_COPY_CHUNK", 4096), \
                    patch.object(preflight, "read_source_snapshot") as whole:
                observed = preflight.copy_source_tree(root, target)
                whole.assert_not_called()
            self.assertEqual(len(observed), 5)
            for relative in ("nested/file", "alias"):
                self.assertEqual(hashlib.sha256((target / relative).read_bytes()).digest(),
                                 hashlib.sha256(data).digest())
                self.assertEqual(stat.S_IMODE((target / relative).stat().st_mode), 0o751)
            self.assertNotEqual((target / "nested/file").stat().st_ino,
                                (target / "alias").stat().st_ino)
            self.assertEqual((target / "empty").stat().st_size, 0)

    def test_directory_swap_before_open_cannot_redirect_copy(self):
        for kind in ("root", "nested", "leaf"):
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as temp:
                base = Path(temp)
                root, target = base / "source", base / "copy"
                (root / "nested").mkdir(parents=True)
                (root / "nested/file").write_bytes(b"good")
                outside = base / "outside"
                outside.mkdir()
                (outside / "file").write_bytes(b"outside")
                original = os.open
                swapped = False
                def swap(name, flags, *args, **kwargs):
                    nonlocal swapped
                    selected = {"root": root, "nested": "nested", "leaf": "file"}[kind]
                    if name == selected and not swapped:
                        swapped = True
                        path = {"root": root, "nested": root / "nested",
                                "leaf": root / "nested/file"}[kind]
                        path.rename(path.with_name(path.name + "-retired"))
                        path.symlink_to(outside / "file" if kind == "leaf" else outside)
                    return original(name, flags, *args, **kwargs)
                with patch.object(preflight.os, "open", side_effect=swap):
                    with self.assertRaises((ValueError, OSError)):
                        preflight.copy_source_tree(root, target)
                self.assertTrue(swapped)
                self.assertEqual((outside / "file").read_bytes(), b"outside")
                self.assertFalse((target / "nested/file").exists())

    def test_target_collision_and_inside_copy_never_overwrite(self):
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp)
            root, target = base / "source", base / "copy"
            root.mkdir()
            (root / "file").write_bytes(b"source")
            with self.assertRaisesRegex(ValueError, "outside pristine"):
                preflight.copy_source_tree(root, root / "inside")
            self.assertFalse((root / "inside").exists())
            original = os.open
            injected = False
            def collide(name, flags, *args, **kwargs):
                nonlocal injected
                if name == "file" and flags & os.O_CREAT and not injected:
                    injected = True
                    (target / "file").write_bytes(b"foreign")
                return original(name, flags, *args, **kwargs)
            with patch.object(preflight.os, "open", side_effect=collide):
                with self.assertRaises(FileExistsError):
                    preflight.copy_source_tree(root, target)
            self.assertTrue(injected)
            self.assertEqual((target / "file").read_bytes(), b"foreign")
            self.assertEqual((root / "file").read_bytes(), b"source")


    def test_late_destination_mutation_and_unplanned_members_fail(self):
        for kind in ("rewrite", "replace", "add", "delete"):
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as temp:
                base = Path(temp)
                root, target = base / "source", base / "copy"
                root.mkdir()
                for name in ("a", "b"):
                    (root / name).write_bytes(b"source")
                original = preflight.copy_regular_source
                first = None
                def mutate(source_fd, target_fd, name, *args):
                    nonlocal first
                    result = original(source_fd, target_fd, name, *args)
                    if first is None:
                        first = target / name
                    elif kind == "rewrite":
                        before = first.stat()
                        first.write_bytes(b"alter!")
                        os.utime(first, ns=(before.st_atime_ns, before.st_mtime_ns))
                    elif kind == "replace":
                        first.unlink()
                        first.write_bytes(b"source")
                    elif kind == "add":
                        (target / "foreign").write_bytes(b"unexpected")
                    else:
                        first.unlink()
                    return result
                with patch.object(preflight, "copy_regular_source", side_effect=mutate):
                    with self.assertRaises((ValueError, OSError)):
                        preflight.copy_source_tree(root, target)
                self.assertEqual((root / "a").read_bytes(), b"source")
                self.assertEqual((root / "b").read_bytes(), b"source")


if __name__ == '__main__':
    unittest.main()
