"""Exercise updater orchestration with real Git and isolated recipe hooks."""
from pathlib import Path
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import core_update_download as download
import update_cores as updater


class UpdateIntegrationGuardTest(unittest.TestCase):
    def test_jit_rejects_escaping_link_before_any_recipe(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / 'source'
            root.mkdir()
            outside = Path(temp) / 'outside'
            outside.write_text('keep')
            def git(*args):
                return subprocess.check_output(['git', '-C', str(root), *args], text=True).strip()
            git('init', '-q')
            git('config', 'user.email', 'test@example.invalid')
            git('config', 'user.name', 'Test')
            (root / 'tracked').write_bytes(b'pristine')
            (root / 'link').symlink_to('tracked')
            git('add', '.')
            git('commit', '-qm', 'valid')
            valid = git('rev-parse', 'HEAD')
            (root / 'link').unlink()
            (root / 'link').symlink_to(outside)
            git('add', '.')
            git('commit', '-qm', 'escaping')
            invalid = git('rev-parse', 'HEAD')
            calls = []
            def public(checkout, core, profile):
                self.assertEqual((checkout / 'tracked').read_bytes(), b'pristine')
                (checkout / 'tracked').write_text(profile)
                calls.append(profile)
            def jit(checkout):
                self.assertEqual((checkout / 'tracked').read_bytes(), b'pristine')
                calls.append('jit')
            def hotpaths(checkout, name):
                self.assertEqual((checkout / 'tracked').read_bytes(), b'pristine')
                calls.append(name)
            modules = {'core_hotpath_patches': SimpleNamespace(
                           prepare_hotpaths=hotpaths, SUPPORTED={'citra2018', 'yabause'}),
                       'core_yabause_arm64': SimpleNamespace(prepare=jit),
                       'core_citra_arm64': SimpleNamespace(prepare=jit),
                       'core_build_policy': SimpleNamespace(prepare_cmake=Mock(), prepare_ndk=Mock(), ndk_flags=Mock())}
            for name in ('citra2018', 'yabause'):
                core = {'core': name, 'repo': str(root), 'jni': '.', 'abis': ['arm64-v8a']}
                with self.subTest(core=name), patch.dict(sys.modules, modules), patch.object(updater, 'github_repo'), \
                        patch.object(updater, 'prepare_public_source', side_effect=public):
                    calls.clear()
                    updater.preflight_jit_core(core, valid)
                    self.assertEqual(calls, ['optimized', 'baseline', 'optimized-a57', name, 'jit'])
                    calls.clear()
                    with self.assertRaises(ValueError):
                        updater.preflight_jit_core(core, invalid)
                    self.assertEqual(calls, [])
                    self.assertEqual(outside.read_text(), 'keep')

    def test_melonds_pair_uses_one_budget_and_exact_revision_paths(self):
        core = {'repo': 'https://github.com/owner/wrapper',
                'melonds_engine': {'repo': 'https://github.com/owner/engine'}}
        wrapper, engine = 'a'*40, 'b'*40
        calls = []
        roots = []
        def observe(label, expected):
            def prepare(root):
                roots.append(root)
                self.assertEqual({p.relative_to(root).as_posix() for p in root.rglob('*') if p.is_file()}, expected)
                calls.append(label)
            return prepare
        modules = {
            'core_melonds_gles': SimpleNamespace(WRAPPER_SOURCES=('common.c',), ENGINE_SOURCES=('engine.c',),
                prepare_core_wrapper_sources=observe('wrapper-gles', {'common.c', 'native.c'}),
                prepare_engine_sources=observe('engine-gles', {'engine.c', 'raster.c'})),
            'core_melonds_vulkan_wrapper': SimpleNamespace(NATIVE_WRAPPER_SOURCES=('common.c', 'native.c'), NATIVE_ENGINE_SOURCES=('engine.c',),
                prepare_native_wrapper=observe('wrapper-native', {'common.c', 'native.c'}),
                prepare_native_engine=observe('engine-native', {'engine.c', 'raster.c'})),
            'core_melonds_vulkan': SimpleNamespace(RASTER_SOURCES=('raster.c',),
                preflight_raster_sources=observe('raster', {'engine.c', 'raster.c'})),
        }
        for limit in (12, 9):
            with self.subTest(limit=limit), patch.dict(sys.modules, modules), patch.object(download, 'MAX_SOURCE_TREE_BYTES', limit), \
                    patch.object(updater, 'get_bytes', return_value=b'abc') as fetch:
                calls.clear()
                roots.clear()
                if limit == 12:
                    updater.preflight_melonds_pair(core, wrapper, engine)
                    self.assertEqual(calls, ['wrapper-gles', 'wrapper-native', 'raster', 'engine-gles', 'engine-native'])
                    self.assertEqual(fetch.call_count, 4)
                else:
                    with self.assertRaisesRegex(ValueError, 'total byte budget'):
                        updater.preflight_melonds_pair(core, wrapper, engine)
                    self.assertEqual(calls, ['wrapper-gles', 'wrapper-native'])
                    self.assertEqual(fetch.call_count, 3)
                self.assertTrue(all(not root.exists() for root in roots))
                self.assertEqual([call.args[0] for call in fetch.call_args_list], [
                    f'https://raw.githubusercontent.com/owner/wrapper/{wrapper}/common.c',
                    f'https://raw.githubusercontent.com/owner/wrapper/{wrapper}/native.c',
                    f'https://raw.githubusercontent.com/owner/engine/{engine}/engine.c',
                    f'https://raw.githubusercontent.com/owner/engine/{engine}/raster.c',
                ][:fetch.call_count])


if __name__ == '__main__':
    unittest.main()
