#!/usr/bin/env python3
"""Verify the installed MPV/FFmpeg ELF payload before publishing its receipt."""
import argparse
import pathlib
import struct
import subprocess
import sys

ABIS = {'arm64-v8a': (2, 183), 'armeabi-v7a': (1, 40),
        'x86': (1, 3), 'x86_64': (2, 62)}
REQUIRED = ('libmpv.so', 'libambientmpv.so', 'libavcodec.so', 'libavformat.so',
            'libavfilter.so', 'libavutil.so', 'libswresample.so', 'libswscale.so')
OPTIONAL = ('libavdevice.so', 'libpostproc.so', 'libplacebo.so')


def verify(directory: pathlib.Path, abi: str, readelf: str) -> None:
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
