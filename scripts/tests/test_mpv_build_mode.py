"""Run the FFmpeg option switch and inspect actual shell argument expansion."""
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from prepare_mpv_build_mode import prepare
# The exact configure-argument anchor from pinned mpv-android fdf74f68;
# keep unrelated codec and architecture options in the executable fixture.
PREFIX = '\t--enable-{jni,mediacodec,mbedtls,libdav1d,libxml2} '
EXTRA = ' --glslc="$AMBIENT_HOST_GLSLC" --enable-filter=bwdif_vulkan,interlace_vulkan'
SCRIPT = '''#!/usr/bin/env bash
set -euo pipefail
args=(
    --target-os=android --enable-cross-compile
    --cpu=armv7-a --extra-cflags="-I/prefix/include -mfpu=neon"
%s
    --disable-static --enable-shared --enable-{gpl,version3}
    --disable-{muxers,encoders,devices}
    --enable-encoder=mjpeg,png,ac3,snow
    --enable-muxer=mov,matroska,mpegts
)
printf '%%s\\0' "${args[@]}"
'''


class MpvBuildModeTest(unittest.TestCase):
    def test_roundtrip_arguments(self):
        initial = ('--disable-vulkan', '--enable-vulkan',
                   '--disable-vulkan' + EXTRA, '--enable-vulkan' + EXTRA)
        for start in initial:
            with self.subTest(start=start), tempfile.TemporaryDirectory() as td:
                root = pathlib.Path(td)
                script = root / 'scripts/ffmpeg.sh'
                script.parent.mkdir()
                script.write_text(SCRIPT % (PREFIX + start))
                script.chmod(0o751)
                env = dict(os.environ)
                env.pop('AMBIENT_HOST_GLSLC', None)
                baseline = None
                for mode in ('bootstrap', 'bootstrap', 'vulkan', 'vulkan',
                             'bootstrap', 'vulkan', 'bootstrap'):
                    prepare(script, mode)
                    before = script.stat().st_mtime_ns
                    prepare(script, mode)
                    self.assertEqual(script.stat().st_mtime_ns, before)
                    self.assertEqual(script.stat().st_mode & 0o777, 0o751)
                    active_env = dict(env)
                    if mode == 'vulkan':
                        active_env['AMBIENT_HOST_GLSLC'] = '/sdk with spaces/glslang'
                    argv = subprocess.check_output(['bash', str(script)], env=active_env, timeout=5).decode().split('\0')[:-1]
                    mode_args = [arg for arg in argv if arg in ('--disable-vulkan', '--enable-vulkan') or
                                 arg.startswith('--glslc=') or arg.startswith('--enable-filter=')]
                    expected = ['--disable-vulkan'] if mode == 'bootstrap' else [
                        '--enable-vulkan', '--glslc=/sdk with spaces/glslang',
                        '--enable-filter=bwdif_vulkan,interlace_vulkan']
                    self.assertEqual(mode_args, expected)
                    other = [arg for arg in argv if arg not in mode_args]
                    if baseline is None:
                        baseline = other
                    self.assertEqual(other, baseline)
                    self.assertIn('--enable-encoder=mjpeg,png,ac3,snow', other)
                    self.assertIn('--extra-cflags=-I/prefix/include -mfpu=neon', other)

    def test_unknown_recipe_is_not_modified(self):
        invalid = ('', PREFIX + '--disable-vulkan --glslc=other',
                   PREFIX + '--disable-vulkan\n' + PREFIX + '--enable-vulkan',
                   PREFIX + '--disable-vulkan\n    --glslc=other',
                   PREFIX + '--disable-vulkan\n    --enable-filter=scale,bwdif_vulkan',
                   PREFIX + '--disable-vulkan\n    --enable-vulkan')
        with tempfile.TemporaryDirectory() as td:
            root = pathlib.Path(td)
            script = root / 'scripts/ffmpeg.sh'
            script.parent.mkdir()
            for source in invalid:
                for mode in ('bootstrap', 'vulkan'):
                    with self.subTest(source=source, mode=mode):
                        script.write_text(SCRIPT % source)
                        original = script.read_bytes()
                        with self.assertRaises(ValueError):
                            prepare(script, mode)
                        self.assertEqual(script.read_bytes(), original)
                        self.assertEqual(list(script.parent.iterdir()), [script])


if __name__ == '__main__':
    unittest.main()
