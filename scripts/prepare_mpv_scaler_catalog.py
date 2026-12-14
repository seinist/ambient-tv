#!/usr/bin/env python3
"""Preserve the existing MPV LanczosSoft preset on gpu-next/libplacebo."""
import argparse
from pathlib import Path


OLD = '''    if ((preset = pl_find_filter_preset(kernel_name))) {
        par->config = *preset->filter;
    } else if ((fpreset = pl_find_filter_function_preset(kernel_name))) {'''
NEW = '''    if ((preset = pl_find_filter_preset(kernel_name))) {
        par->config = *preset->filter;
    } else if (strcmp(kernel_name, "ewa_lanczossoft") == 0) {
        // Ambient EWA LanczosSoft mapping: the pinned libplacebo lacks this
        // MPV preset. Preserve the legacy Jinc-Jinc kernel and blur instead
        // of silently falling back to bilinear. Common overrides follow.
        par->config = pl_filter_ewa_lanczos;
        par->config.name = "ewa_lanczossoft";
        par->config.description = "Softened Jinc";
        par->config.blur = 1.0164667662867047;
    } else if ((fpreset = pl_find_filter_function_preset(kernel_name))) {'''
MARKER = 'Ambient EWA LanczosSoft mapping'


def prepare(source: Path) -> None:
    path = source / 'video/out/vo_gpu_next.c'
    data = path.read_text()
    if MARKER in data:
        if data.count(NEW) != 1 or data.count(MARKER) != 1 or OLD in data:
            raise ValueError(f'{path}: incomplete or duplicate LanczosSoft mapping')
        return
    if data.count(OLD) != 1:
        raise ValueError(f'{path}: LanczosSoft mapping anchor mismatch')
    path.write_text(data.replace(OLD, NEW))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    args = parser.parse_args()
    try:
        prepare(args.source)
    except (OSError, ValueError) as exc:
        parser.exit(1, f'{exc}\n')


if __name__ == '__main__':
    main()
