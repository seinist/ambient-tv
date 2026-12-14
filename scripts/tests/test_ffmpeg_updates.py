"""FFmpeg tracks a configured branch or the newest upstream release tag."""
import os
import sys
import subprocess
import tempfile
import shutil
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import update_external_libraries as updater


class FFmpegUpdatesTest(unittest.TestCase):
    @patch.object(updater, 'resolve_tag_commit')
    @patch.object(updater.subprocess, 'run')
    def test_tracks_newest_release_tag(self, run, resolve):
        sha = 'a' * 40
        resolve.return_value = sha
        # Offline fixture: no network in unit tests. Dev/rc tags do not match the release form.
        run.return_value = subprocess.CompletedProcess([], 0, stdout="\n".join(
            f"{'0' * 40}\trefs/tags/{tag}" for tag in ('n8.1', 'n9.0', 'n9.0.2', 'n9.1', 'n10.0-dev', 'n7.1.2')
        ) + "\n", stderr='')
        self.assertEqual(updater.ffmpeg_latest('n9.0.2'), {
            'FFMPEG_REF': 'n9.1', 'FFMPEG_COMMIT': sha,
        })
        resolve.assert_called_once_with('FFmpeg/FFmpeg', 'n9.1')

    @patch.object(updater, 'resolve_tag_commit')
    @patch.object(updater.subprocess, 'run')
    def test_tracks_configured_branch_head(self, run, resolve):
        sha = 'a' * 40
        run.return_value = subprocess.CompletedProcess([], 0, stdout=(
            f"{sha}\trefs/heads/release/9.1\n{'b' * 40}\trefs/tags/n10.0\n"
        ))
        for ref in ('release/9.1', 'refs/heads/release/9.1'):
            with self.subTest(ref=ref):
                self.assertEqual(updater.ffmpeg_latest(ref), {
                    'FFMPEG_REF': ref, 'FFMPEG_COMMIT': sha,
                })
                self.assertIn('refs/heads/release/9.1', run.call_args.args[0])
        resolve.assert_not_called()


class FFmpegCacheTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.scripts = self.root / 'scripts'
        self.scripts.mkdir()
        for script in ('prepare_local_audio.sh', 'mpv_runtime_stamp.sh'):
            shutil.copy(Path(__file__).resolve().parents[1] / script, self.scripts)
        (self.scripts / 'prepare_svp_sources.sh').write_text('echo ' + 'b' * 64 + '\n')
        (self.scripts / 'mpv_patch_hash.sh').write_text('echo ' + 'c' * 64 + '\n')
        (self.scripts / 'build_mpv_android.sh').write_text('touch "$0.called"\n')
        shim = self.root / 'native/ambientmpv/ambientmpv.c'
        shim.parent.mkdir(parents=True)
        shim.write_text('fixture')
        (self.root / 'gradle').mkdir()
        (self.root / 'gradle/external-versions.properties').write_text(
            'MPV_ANDROID_REF=mpv-pin\nFFMPEG_REF=n9.0.2\nFFMPEG_COMMIT=' + 'a' * 40 + '\n')
        self.libs = self.root / 'app/src/main/jniLibs'
        self.marker = self.libs / '.mpv-version'
        self.abis = ('arm64-v8a', 'armeabi-v7a')
        for abi, arch in zip(self.abis, ('arm64', 'armv7l')):
            prefix = self.root / '.native/mpv-android/buildscripts/prefix' / arch / 'include'
            for header in ['libavcodec/avcodec.h', 'libavutil/avutil.h',
                           'libavutil/audio_fifo.h', 'libavutil/opt.h', 'libswresample/swresample.h']:
                file = prefix / header
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text('fixture')
            directory = self.libs / abi
            directory.mkdir(parents=True)
            for lib in ['mpv', 'ambientmpv', 'avcodec', 'avutil', 'swresample']:
                (directory / f'lib{lib}.so').write_text('fixture')
        self.env = {k: v for k, v in os.environ.items() if k not in (
            'FFMPEG_REF', 'MPV_BUILD_ROOT', 'MPV_ANDROID_REF', 'MPV_ENABLE_VULKAN')}
        self.publish()

    def publish(self, pipeline='1', ref='n9.0.2', commit='a' * 40):
        self.marker.write_text('mpv_android_ref=mpv-pin\nffmpeg_ref=' + ref +
                               '\nffmpeg_commit=' + commit + '\n')
        for abi in self.abis:
            subprocess.run(['bash', '-ec', 'source "$1/scripts/mpv_runtime_stamp.sh"; '
                            'mpv_runtime_publish "$1" "$2" "$3" mpv-pin "$4" "$5"',
                            'fixture', str(self.root), str(self.libs / abi),
                            pipeline, ref, commit], check=True, env=self.env)

    def check(self, expected, *abis, check_only=True):
        args = ['bash', str(self.scripts / 'prepare_local_audio.sh')]
        if check_only:
            args.append('--check')
        result = subprocess.run(args + list(abis or self.abis), env=self.env,
                                capture_output=True, text=True)
        self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
        if check_only:
            self.assertFalse((self.scripts / 'build_mpv_android.sh.called').exists())

    def test_only_matching_snapshot_reuses_local_audio(self):
        valid = self.marker.read_text()
        for content in ('', valid.replace('a' * 40, 'b' * 40),
                        valid.replace('a' * 40, 'not-a-commit'),
                        valid.replace('mpv-pin', 'wrong-mpv')):
            with self.subTest(marker=content):
                self.marker.write_text(content)
                self.check(1)
        self.marker.write_text(valid)
        self.check(0)

    def test_partial_install_and_stale_recipe_are_rejected(self):
        directory = self.libs / self.abis[1]
        for name in ('.mpv-runtime', '.svp-mpv', '.ambientmpv-src', '.mpv-patches',
                     '.projectm-pcm', 'libavutil.so', 'libambientmpv.so'):
            with self.subTest(missing=name):
                file = directory / name
                saved = file.read_bytes()
                file.unlink()
                self.check(1)
                self.check(0, self.abis[0])
                file.write_bytes(saved)
        for name in ('.svp-mpv', '.ambientmpv-src', '.mpv-patches'):
            with self.subTest(stale=name):
                file = directory / name
                saved = file.read_bytes()
                file.write_text('stale\n')
                self.check(1)
                file.write_bytes(saved)
        header = (self.root / '.native/mpv-android/buildscripts/prefix/armv7l/include'
                  / 'libavutil/avutil.h')
        header.unlink()
        self.check(1)
        header.write_text('fixture')
        self.check(0)

    def test_mode_and_explicit_ffmpeg_override(self):
        self.env['MPV_ENABLE_VULKAN'] = '0'
        self.check(1)
        self.publish(pipeline='0')
        self.check(0)
        self.env['FFMPEG_REF'] = 'custom-ffmpeg'
        self.check(1)
        self.publish(pipeline='0', ref='custom-ffmpeg', commit='d' * 40)
        self.check(0)
        receipt = self.libs / self.abis[1] / '.mpv-runtime'
        receipt.write_text(receipt.read_text().replace('d' * 40, 'e' * 40))
        self.check(1)

    def test_changed_dependency_payload_invalidates_only_its_abi(self):
        for abi in self.abis:
            other = next(item for item in self.abis if item != abi)
            directory = self.libs / abi
            for lib in ('libavcodec.so', 'libavutil.so', 'libswresample.so'):
                with self.subTest(abi=abi, lib=lib):
                    path = directory / lib
                    original = path.read_bytes()
                    path.write_bytes(bytes((original[0] ^ 1,)) + original[1:])
                    self.check(1, abi)
                    self.check(0, other)
                    path.write_bytes(original)
                    self.check(0)
            # Adding a dependency after publication changes the exact payload set.
            optional = directory / 'libplacebo.so'
            optional.write_bytes(b'optional fixture')
            self.check(1, abi)
            self.check(0, other)
            self.publish()
            self.check(0)
            optional.unlink()
            self.check(1, abi)
            self.check(0, other)
            self.publish()
            self.check(0)

    def test_build_must_publish_a_complete_runtime(self):
        (self.libs / self.abis[1] / '.mpv-runtime').unlink()
        self.check(1, check_only=False)
        self.assertTrue((self.scripts / 'build_mpv_android.sh.called').exists())


if __name__ == '__main__':
    unittest.main()
