"""Exercise the MPV ABI gate using actual cross-linked ELF shared objects."""
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from verify_mpv_runtime_elf import REQUIRED, OPTIONAL, required_jni_exports, verify

CLANG = shutil.which('clang')
READELF = shutil.which('llvm-readelf') or shutil.which('readelf')
TRIPLES = {'arm64-v8a': 'aarch64-linux-android29',
           'armeabi-v7a': 'armv7a-linux-androideabi29',
           'x86': 'i686-linux-android29', 'x86_64': 'x86_64-linux-android29'}

JNI = ('Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeVersion',
       'Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeCreate')
API = ('mpv_create', 'mpv_initialize', 'mpv_client_api_version', 'mpv_wait_event')


@unittest.skipUnless(CLANG and shutil.which('ld.lld') and READELF, 'requires clang, lld and readelf')
class MpvRuntimeElfTest(unittest.TestCase):
    def check_payloads(self, selected):
        with tempfile.TemporaryDirectory() as td:
            root = pathlib.Path(td)
            source = root / 'fixture.c'
            source.write_text('int fixture(void) { return 7; }\n')
            binaries = {}
            for abi, triple in TRIPLES.items():
                for alignment in (4096, 16384):
                    out = root / f'{abi}-{alignment}.so'
                    subprocess.run([CLANG, '--target=' + triple, '-fuse-ld=lld', '-nostdlib',
                                    '-shared', '-fPIC', f'-Wl,-z,max-page-size={alignment}',
                                    str(source), '-o', str(out)], check=True, timeout=15)
                    binaries[abi, alignment] = out
            # Actual linked MPV/JNI symbol fixtures, not the player itself.
            jni_source = root / 'ambientmpv.c'
            jni_source.write_text('\n'.join(f'JNIEXPORT jint JNICALL\n{name}(void);' for name in JNI))
            self.assertEqual(required_jni_exports(jni_source), set(JNI))
            dest = root / 'payload'
            dest.mkdir()

            def run(abi, expected, reader=READELF):
                if expected:
                    verify(dest, abi, reader, jni_source)
                else:
                    with self.assertRaises((OSError, ValueError, subprocess.CalledProcessError)):
                        verify(dest, abi, reader, jni_source)

            for abi in selected:
                good = binaries[abi, 16384]
                wrong = next(binaries[other, 16384] for other in TRIPLES if other != abi)
                def link(name, body, *extra):
                    source.write_text(body)
                    out = dest / name
                    subprocess.run([CLANG, '--target=' + TRIPLES[abi], '-fuse-ld=lld', '-nostdlib',
                                    '-shared', '-fPIC', '-Wl,-z,max-page-size=16384',
                                    '-Wl,-soname,' + name, str(source), *extra,
                                    '-o', str(out)], check=True, timeout=15)

                for name in REQUIRED:
                    shutil.copyfile(good, dest / name)
                mpv_source = '\n'.join(f'int {name}(void) {{ return 1; }}' for name in API)
                declarations = '\n'.join(f'extern int {name}(void);' for name in API)
                calls = '+'.join(f'{name}()' for name in API)
                shim_source = declarations + '\n' + '\n'.join(
                    f'int {name}(void) {{ return {calls}; }}' for name in JNI)
                link('libmpv.so', mpv_source)
                link('libambientmpv.so', shim_source, str(dest / 'libmpv.so'), '-Wl,--no-undefined')
                originals = {name: (dest / name).read_bytes() for name in REQUIRED}
                run(abi, True)
                # Alignment alone accepts these wrong payloads. Missing,
                # hidden, and undefined symbols cannot satisfy JNI lookups.
                link('libambientmpv.so', shim_source.replace('int ' + JNI[0],
                     '__attribute__((visibility("hidden"))) int ' + JNI[0]), str(dest / 'libmpv.so'))
                run(abi, False)
                link('libambientmpv.so', declarations + f'\nextern int {JNI[0]}(void);\n'
                     + f'int {JNI[1]}(void) {{ return {calls}+{JNI[0]}(); }}', str(dest / 'libmpv.so'))
                run(abi, False)
                link('libambientmpv.so', '\n'.join(f'int {name}(void) {{ return 0; }}' for name in JNI))
                run(abi, False)
                (dest / 'libambientmpv.so').write_bytes(originals['libambientmpv.so'])
                link('libmpv.so', mpv_source.replace('int mpv_wait_event', 'static int mpv_wait_event'))
                run(abi, False)
                (dest / 'libmpv.so').write_bytes(originals['libmpv.so'])
                run(abi, True)
                # Wrong architecture and missing-file checks fail before readelf.
                for name in REQUIRED:
                    path = dest / name
                    shutil.copyfile(wrong, path)
                    run(abi, False)
                    path.unlink()
                    run(abi, False)
                    path.write_bytes(originals[name])
                # Cover each required library across the four ABIs without
                # repeatedly invoking readelf on an identical valid payload.
                index = list(TRIPLES).index(abi)
                for name in REQUIRED[index::len(TRIPLES)]:
                    path = dest / name
                    shutil.copyfile(binaries[abi, 4096], path)
                    run(abi, False)
                    path.write_bytes(originals[name])
                for name in OPTIONAL[index::len(TRIPLES)]:
                    path = dest / name
                    shutil.copyfile(good, path)
                    run(abi, True)
                    shutil.copyfile(binaries[abi, 4096], path)
                    run(abi, False)
                    path.unlink()
                path = dest / REQUIRED[0]
                path.write_bytes(b'not an ELF')
                run(abi, False)
                path.write_bytes(originals[REQUIRED[0]])
                run(abi, False, str(root / 'missing-readelf'))
                run(abi, True)

    def test_arm(self):
        self.check_payloads(('arm64-v8a', 'armeabi-v7a'))

    def test_x86(self):
        self.check_payloads(('x86', 'x86_64'))


if __name__ == '__main__':
    unittest.main()
