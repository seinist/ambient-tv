#!/usr/bin/env python3
"""Verify the installed MPV/FFmpeg ELF payload before publishing its receipt."""
import argparse
import os
import pathlib
import re
import struct
import subprocess
import sys

ABIS = {'arm64-v8a': (2, 183), 'armeabi-v7a': (1, 40),
        'x86': (1, 3), 'x86_64': (2, 62)}
REQUIRED = ('libmpv.so', 'libambientmpv.so', 'libavcodec.so', 'libavformat.so',
            'libavfilter.so', 'libavutil.so', 'libswresample.so', 'libswscale.so')
OPTIONAL = ('libavdevice.so', 'libpostproc.so', 'libplacebo.so')

MPV_ENTRYPOINTS = {'mpv_create', 'mpv_initialize', 'mpv_client_api_version'}
JNI_SOURCE = pathlib.Path(__file__).resolve().parents[1] / 'native/ambientmpv/ambientmpv.c'


def required_jni_exports(source: pathlib.Path) -> set[str]:
    names = set(re.findall(r'\bJNIEXPORT\s+\w+\s+JNICALL\s+(Java_\w+)\s*\(',
                           source.read_text()))
    if not names:
        raise ValueError(f'{source}: no JNI export declarations found')
    return names


def dynamic_symbols(path: pathlib.Path, readelf: str) -> tuple[set[str], set[str]]:
    """Defined visible function names and strong undefined symbol references."""
    result = subprocess.run([readelf, '--dyn-syms', '--wide', str(path)],
                            check=True, capture_output=True, text=True,
                            env=dict(os.environ, LC_ALL='C'))
    exports, imports = set(), set()
    for line in result.stdout.splitlines():
        fields = line.split()
        if len(fields) < 8 or not re.fullmatch(r'\d+:', fields[0]):
            continue
        kind, binding, visibility, section, name = fields[3:8]
        if section == 'UND':
            if binding == 'GLOBAL':
                imports.add(name)
        elif (kind in ('FUNC', 'IFUNC', 'GNU_IFUNC') and binding in ('GLOBAL', 'WEAK')
              and visibility in ('DEFAULT', 'PROTECTED')):
            # A default version is usable by both unversioned and versioned
            # callers. A non-default version cannot satisfy an ordinary lookup.
            exports.add(name.replace('@@', '@'))
            if '@@' in name:
                exports.add(name.split('@@', 1)[0])
    return exports, imports


def verify_exports(directory: pathlib.Path, readelf: str, jni_source: pathlib.Path) -> None:
    jni, imports = dynamic_symbols(directory / 'libambientmpv.so', readelf)
    mpv, _ = dynamic_symbols(directory / 'libmpv.so', readelf)
    missing = required_jni_exports(jni_source) - jni
    if missing:
        raise ValueError(f'libambientmpv.so: missing JNI exports: {", ".join(sorted(missing))}')
    mpv_imports = {name for name in imports if name.startswith('mpv_')}
    if not MPV_ENTRYPOINTS <= {name.split('@', 1)[0] for name in mpv_imports}:
        raise ValueError('libambientmpv.so: missing essential MPV API imports')
    missing = mpv_imports - mpv
    if missing:
        raise ValueError(f'libmpv.so: missing imported MPV API exports: {", ".join(sorted(missing))}')


def verify(directory: pathlib.Path, abi: str, readelf: str, jni_source: pathlib.Path = JNI_SOURCE) -> None:
    elf_class, machine = ABIS[abi]
    libraries = [directory / name for name in REQUIRED]
    libraries.extend(directory / name for name in OPTIONAL
                     if (directory / name).exists() or (directory / name).is_symlink())
    for path in libraries:
        with path.open('rb') as binary:
            header = binary.read(64)
        if (len(header) < (64 if elf_class == 2 else 52)
                or header[:7] != b'\x7fELF' + bytes((elf_class, 1, 1))
                or struct.unpack_from('<HHI', header, 16) != (3, machine, 1)):
            raise ValueError(f'{path}: expected little-endian shared ELF for {abi}')
    subprocess.run([sys.executable, '-E', str(pathlib.Path(__file__).with_name('check_elf_page_alignment.py')),
                    readelf, *map(str, libraries)], check=True)
    verify_exports(directory, readelf, jni_source)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=pathlib.Path)
    parser.add_argument('abi', choices=ABIS)
    parser.add_argument('readelf')
    args = parser.parse_args()
    try:
        verify(args.directory, args.abi, args.readelf)
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        parser.exit(1, f'MPV runtime validation failed: {exc}\n')


if __name__ == '__main__':
    main()
