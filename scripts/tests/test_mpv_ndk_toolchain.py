"""Exercise the shared resolver with real directory/symlink and compiler checks."""
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
HELPER = ROOT / 'scripts/mpv_ndk_toolchain.sh'
TRIPLES = ('aarch64-linux-android', 'armv7a-linux-androideabi',
           'i686-linux-android', 'x86_64-linux-android')
ARCHES = ('arm64', 'armv7l', 'x86', 'x86_64')
PINS = 'v_ndk=r30\nv_ndk_n=30.0.16248370\n'


class MpvNdkToolchainTest(unittest.TestCase):
    def test_pinned_resolution(self):
        with tempfile.TemporaryDirectory() as td:
            root = pathlib.Path(td)
            build = root / 'buildscripts'
            (build / 'sdk').mkdir(parents=True)
            (build / 'include').mkdir()
            depinfo = build / 'include/depinfo.sh'
            depinfo.write_text(PINS)
            ndk = root / 'SDK with spaces/ndk/30.0.16248370'
            ndk.mkdir(parents=True)
            props = ndk / 'source.properties'
            props.write_text('Pkg.Desc = Android NDK\nPkg.Revision = 30.0.16248370\n')
            cmake = ndk / 'build/cmake/android.toolchain.cmake'
            cmake.parent.mkdir(parents=True)
            cmake.touch()
            pinned = build / 'sdk/android-ndk-r30'
            pinned.symlink_to(ndk, target_is_directory=True)
            # Older SDK directory and explicit external override must not win.
            (build / 'sdk/android-ndk-r28').mkdir()
            alternate = root / 'another-ndk'
            alternate.mkdir()
            env = dict(os.environ, ANDROID_NDK_HOME=str(alternate), ANDROID_NDK_ROOT=str(pinned))
            program = r'''
set -euo pipefail
. "$1"
shift
mpv_ndk_resolve "$@"
printf '%s\n%s\n' "$MPV_NDK_DIR" "$MPV_NDK_TOOLCHAIN"
'''

            def run(ok, api='29', arches=ARCHES, **override):
                result = subprocess.run(['bash', '-c', program, 'test', str(HELPER), str(build), api, *arches],
                                        env=dict(env, **override), capture_output=True, text=True, timeout=5)
                self.assertEqual(result.returncode == 0, ok, result.stderr)
                if ok:
                    self.assertEqual(result.stdout.splitlines(), [str(ndk), str(toolchain)])
                return result

            for host in ('linux-x86_64', 'darwin-x86_64', 'darwin-arm64'):
                with self.subTest(host=host):
                    toolchain = ndk / 'toolchains/llvm/prebuilt' / host
                    bin_dir = toolchain / 'bin'
                    bin_dir.mkdir(parents=True)
                    for triple in TRIPLES:
                        for api in ('23', '29'):
                            for compiler in ('clang', 'clang++'):
                                path = bin_dir / f'{triple}{api}-{compiler}'
                                path.write_text('#!/bin/sh\nexit 0\n')
                                path.chmod(0o755)
                    self.assertIn('instead of alternate NDK', run(True).stderr)
                    self.assertNotIn('instead of alternate NDK', run(True, ANDROID_NDK_HOME=str(pinned)).stderr)
                    run(True, api='23')
                    for arch in ARCHES:
                        run(True, arches=(arch,))
                    run(False, arches=('unknown',))
                    run(False, arches=())
                    run(False, api='not-an-api')
                    compiler = bin_dir / 'armv7a-linux-androideabi29-clang++'
                    compiler.chmod(0o644)
                    run(False)
                    run(True, arches=('arm64',))
                    compiler.chmod(0o755)
                    extra = toolchain.parent / 'second-toolchain'
                    extra.mkdir()
                    run(False)
                    extra.rmdir()
                    props.write_text('Pkg.Revision = 28.0.0\n')
                    run(False)
                    props.write_text('Pkg.Revision = 30.0.16248370\n')
                    depinfo.write_text(PINS + 'v_ndk=r29\n')
                    run(False)
                    depinfo.write_text('v_ndk=r30\n')
                    run(False)
                    depinfo.write_text(PINS)
                    cmake.unlink()
                    run(False)
                    cmake.touch()
                    pinned.unlink()
                    run(False)
                    pinned.symlink_to(ndk, target_is_directory=True)
                    run(True)
                    shutil.rmtree(toolchain)


if __name__ == '__main__':
    unittest.main()
