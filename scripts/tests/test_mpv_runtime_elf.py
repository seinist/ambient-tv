"""Exercise the MPV ABI gate using actual cross-linked ELF shared objects."""
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
from verify_mpv_runtime_elf import REQUIRED, OPTIONAL, verify

CLANG = shutil.which('clang')
READELF = shutil.which('llvm-readelf') or shutil.which('readelf')
TRIPLES = {'arm64-v8a': 'aarch64-linux-android29',
           'armeabi-v7a': 'armv7a-linux-androideabi29',
           'x86': 'i686-linux-android29', 'x86_64': 'x86_64-linux-android29'}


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
            dest = root / 'payload'
            dest.mkdir()

            def run(abi, expected, reader=READELF):
                if expected:
                    verify(dest, abi, reader)
                else:
                    with self.assertRaises((OSError, ValueError, subprocess.CalledProcessError)):
                        verify(dest, abi, reader)

            for abi in selected:
                good = binaries[abi, 16384]
                wrong = next(binaries[other, 16384] for other in TRIPLES if other != abi)
                for name in REQUIRED:
                    shutil.copyfile(good, dest / name)
                run(abi, True)
                # Wrong architecture and missing-file checks fail before readelf.
                for name in REQUIRED:
                    path = dest / name
                    shutil.copyfile(wrong, path)
                    run(abi, False)
                    path.unlink()
                    run(abi, False)
                    shutil.copyfile(good, path)
                # Cover each required library across the four ABIs without
                # repeatedly invoking readelf on an identical valid payload.
                index = list(TRIPLES).index(abi)
                for name in REQUIRED[index::len(TRIPLES)]:
                    path = dest / name
                    shutil.copyfile(binaries[abi, 4096], path)
                    run(abi, False)
                    shutil.copyfile(good, path)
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
                shutil.copyfile(good, path)
                run(abi, False, str(root / 'missing-readelf'))
                run(abi, True)

    def test_arm(self):
        self.check_payloads(('arm64-v8a', 'armeabi-v7a'))

    def test_x86(self):
        self.check_payloads(('x86', 'x86_64'))


if __name__ == '__main__':
    unittest.main()
