#!/usr/bin/env python3
"""Avoid repeated immutable format and occupied FBO slot searches in MPV's libplacebo."""
import argparse
from pathlib import Path


# Exact anchors from the pinned libplacebo renderer.c. Only successful format
# selections are cached; allocation failures and the renderer error gate remain
# authoritative. The per-pass cursor never crosses an available pool slot.
REPLACEMENTS = (
    ("    enum pl_render_error errors;\n", "    enum pl_render_error errors;\n    pl_fmt ambient_fbofmt[2][5]; // renderer-owned normal/low-depth formats\n"),
    ("    bool *fbos_used;\n", "    bool *fbos_used;\n    int ambient_fbo_first_unused;\n"),
    ("        return;\n\n    struct {\n        enum pl_fmt_type type;\n", "        return;\n\n    pl_fmt *cached = rr->ambient_fbofmt[params->force_low_bit_depth_fbos];\n    if (cached[4]) {\n        memcpy(pass->fbofmt, cached, sizeof(pass->fbofmt));\n        return;\n    }\n\n    struct {\n        enum pl_fmt_type type;\n"),
    ("            pass->fbofmt[c] = PL_DEF(pass->fbofmt[c], pass->fbofmt[c+1]);\n        }\n        return;\n", "            pass->fbofmt[c] = PL_DEF(pass->fbofmt[c], pass->fbofmt[c+1]);\n        }\n        memcpy(cached, pass->fbofmt, sizeof(pass->fbofmt));\n        return;\n"),
    ("    for (int i = 0; i < rr->fbos[n].num; i++) {\n        if (pass->fbos_used[i])\n", "    for (int i = pass->ambient_fbo_first_unused; i < rr->fbos[n].num; i++) {\n        if (pass->fbos_used[i])\n"),
    ("            best_idx = i;\n            best_diff = diff;\n", "            best_idx = i;\n            best_diff = diff;\n            // Valid extents give a nonnegative distance; ties keep the first.\n            if (!diff)\n                break;\n"),
    ("    pass->fbos_used[best_idx] = true;\n    return rr->fbos[n].elem[best_idx];\n", "    pass->fbos_used[best_idx] = true;\n    while (pass->ambient_fbo_first_unused < rr->fbos[n].num &&\n           pass->fbos_used[pass->ambient_fbo_first_unused])\n        pass->ambient_fbo_first_unused++;\n    return rr->fbos[n].elem[best_idx];\n"),
    ("    memset(pass->fbos_used, 0, size);\n", "    memset(pass->fbos_used, 0, size);\n    pass->ambient_fbo_first_unused = 0;\n"),
)
MARKER = 'ambient_fbo_first_unused'


def transform(data: str) -> str:
    if MARKER in data or 'ambient_fbofmt' in data:
        if any(data.count(new) != 1 for _, new in REPLACEMENTS):
            raise ValueError('incomplete or duplicated libplacebo FBO cache')
        return data
    for old, new in REPLACEMENTS:
        if data.count(old) != 1:
            raise ValueError(f'libplacebo FBO anchor mismatch: {old!r}')
        data = data.replace(old, new)
    return data


def prepare(source: Path) -> None:
    path = source / 'src/renderer.c'
    data = path.read_text()
    updated = transform(data)
    if updated != data:
        path.write_text(updated)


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
