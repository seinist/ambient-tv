"""Final inventory recheck catches late in-place changes without rehashing."""
import hashlib
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import core_benchmark_fixture as fixture


class FixtureSnapshotConsistencyTest(unittest.TestCase):
    def test_late_same_size_write_with_restored_mtime(self):
        for nested in (False, True):
            with self.subTest(nested=nested), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                parents = [root, root]
                if nested:
                    parents = [root / 'first', root / 'second']
                    for parent in parents:
                        parent.mkdir()
                paths = [parents[0] / 'a', parents[1] / 'b']
                for path in paths:
                    path.write_bytes(b'old')
                seen = []
                real_digest = fixture.regular_digest

                def mutate(path, before, dir_fd=None):
                    result = real_digest(path, before, dir_fd)
                    current = next(p for p in paths if p.name == str(path))
                    if seen:
                        victim = seen[0]
                        original = victim.stat()
                        victim.write_bytes(b'new')
                        os.utime(victim, ns=(original.st_atime_ns, original.st_mtime_ns))
                    seen.append(current)
                    return result

                with patch.object(fixture, 'regular_digest', side_effect=mutate):
                    with self.assertRaisesRegex(ValueError, 'changed after hashing'):
                        fixture.snapshot_tree(root)
                self.assertEqual(len(seen), 2)

    def test_late_nested_inventory_change_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            parents = [root / 'first', root / 'second']
            for parent in parents:
                parent.mkdir()
                (parent / parent.name).write_bytes(b'old')
            real_digest = fixture.regular_digest
            seen = []

            def mutate(path, before, dir_fd=None):
                result = real_digest(path, before, dir_fd)
                if seen:
                    (root / seen[0] / 'extra').touch()
                seen.append(str(path))
                return result

            with patch.object(fixture, 'regular_digest', side_effect=mutate):
                with self.assertRaisesRegex(ValueError, 'changed'):
                    fixture.snapshot_tree(root)
            self.assertEqual(len(seen), 2)

    def test_stable_tree_hashes_each_file_once(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'empty').mkdir()
            (root / 'nested').mkdir()
            (root / 'nested' / 'a').write_bytes(b'abc')
            (root / 'b').write_bytes(b'def')
            with patch.object(fixture, 'regular_digest', wraps=fixture.regular_digest) as digest:
                files, dirs = fixture.snapshot_tree(root, max_entries=4, max_bytes=6)
                self.assertEqual(digest.call_count, 2)
            self.assertEqual(dirs, ['empty', 'nested'])
            self.assertEqual(files, {'b': hashlib.sha256(b'def').hexdigest(),
                                     'nested/a': hashlib.sha256(b'abc').hexdigest()})


if __name__ == '__main__':
    unittest.main()
