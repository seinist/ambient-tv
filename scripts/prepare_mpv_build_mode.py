#!/usr/bin/env python3
"""Normalize the pinned mpv-android FFmpeg build mode without stale flags."""
import argparse
import os
import pathlib
import re
import stat
import tempfile


BOOTSTRAP = '--disable-vulkan'
VULKAN_EXTRA = ' --glslc="$AMBIENT_HOST_GLSLC" --enable-filter=bwdif_vulkan,interlace_vulkan'
VULKAN = '--enable-vulkan' + VULKAN_EXTRA
ANCHOR = re.compile(
    r'^([ \t]*--enable-\{jni,mediacodec,mbedtls,libdav1d,libxml2\}[ \t]+)'
    r'--(?:enable|disable)-vulkan(?:' + re.escape(VULKAN_EXTRA) + r')?([ \t]*)$',
    re.MULTILINE,
)


def prepare(path: pathlib.Path, mode: str) -> None:
    original = path.read_text()
    matches = list(ANCHOR.finditer(original))
    # Reject unexpected upstream recipe changes rather than leaving an extra
    # Vulkan option or silently producing a misconfigured binary.
    if len(matches) != 1:
        raise ValueError(f'{path}: expected exactly one known FFmpeg Vulkan option bundle')
    match = matches[0]
    remaining = original[:match.start()] + original[match.end():]
    if re.search(r'(?<!\S)--(?:enable|disable)-vulkan\b|(?<!\S)--glslc(?:=|\s)|'
                 r'(?<!\S)--enable-filter=[^\s]*\b(?:bwdif_vulkan|interlace_vulkan)\b', remaining):
        raise ValueError(f'{path}: unexpected additional Vulkan options')
    flags = VULKAN if mode == 'vulkan' else BOOTSTRAP
    updated = original[:match.start()] + match[1] + flags + match[2] + original[match.end():]
    if updated == original:
        return
    # Preserve executable permissions; never leave a partially written recipe.
    tmp = None
    try:
        with tempfile.NamedTemporaryFile(mode='w', dir=path.parent, delete=False) as out:
            tmp = pathlib.Path(out.name)
            out.write(updated)
        os.chmod(tmp, stat.S_IMODE(path.stat().st_mode))
        os.replace(tmp, path)
    finally:
        if tmp is not None and tmp.exists():
            tmp.unlink()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('buildscripts', type=pathlib.Path)
    parser.add_argument('mode', choices=('bootstrap', 'vulkan'))
    args = parser.parse_args()
    try:
        prepare(args.buildscripts / 'scripts/ffmpeg.sh', args.mode)
    except (OSError, ValueError) as exc:
        parser.exit(1, f'{exc}\n')


if __name__ == '__main__':
    main()
