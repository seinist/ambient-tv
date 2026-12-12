#!/usr/bin/env python3
"""Opt-in fragment-only intermediate FBOs in MPV's libplacebo (keeps Arm Mali AFBC).

libplacebo gives every intermediate FBO storage usage whenever the format allows
it. On Arm Mali VK_IMAGE_USAGE_STORAGE_BIT disables AFBC (lossless framebuffer
compression), so every intermediate image travels uncompressed through memory.
`ambient_fragment_fbos` (render param, mpv: --libplacebo-opts=ambient_fragment_fbos=yes)
creates FBOs without storage usage unless a compute shader writes them: compute
images (_img_tex), user shader hooks and error diffusion still get storage, and
compute-based scalers fall back to fragment shaders (no_compute follows the
target). Off by default: without the option every texture is created exactly as
before. Runs after prepare_mpv_placebo_fbo.py, on its output.
"""
import argparse
from pathlib import Path

MARKER = "ambient_fragment_fbos"

HEADER = (
    ("    bool force_low_bit_depth_fbos;\n",
     "    bool force_low_bit_depth_fbos;\n\n"
     "    // Ambient TV: create intermediate FBOs without storage usage unless a\n"
     "    // compute shader writes them, so tile-based GPUs (Arm Mali: AFBC) keep\n"
     "    // them compressed. Compute-based scalers fall back to fragment shaders.\n"
     "    bool ambient_fragment_fbos;\n"),
)
OPTIONS = (
    ('    OPT_BOOL("force_low_bit_depth_fbos", "Force 8-bit FBOs", params.force_low_bit_depth_fbos),\n',
     '    OPT_BOOL("force_low_bit_depth_fbos", "Force 8-bit FBOs", params.force_low_bit_depth_fbos),\n'
     '    OPT_BOOL("ambient_fragment_fbos", "Fragment-only FBOs (keep framebuffer compression)", params.ambient_fragment_fbos),\n'),
)
RENDERER = (
    ("    bool *fbos_used;\n    int ambient_fbo_first_unused;\n",
     "    bool *fbos_used;\n    int ambient_fbo_first_unused;\n"
     "    bool ambient_storage_fbo; // the next get_fbo() is written by a compute shader\n"),
    ("        .storable   = fmt->caps & PL_FMT_CAP_STORABLE,\n        .debug_tag  = debug_tag,\n",
     "        // ambient_fragment_fbos: storage (which disables AFBC on Mali) only for compute targets.\n"
     "        .storable   = (fmt->caps & PL_FMT_CAP_STORABLE) &&\n"
     "                      (!pass->params->ambient_fragment_fbos || pass->ambient_storage_fbo),\n"
     "        .debug_tag  = debug_tag,\n"),
    ("                   ((rr->fbos[n].elem[i]->params.format != fmt) ? 1000 : 0);\n",
     "                   ((rr->fbos[n].elem[i]->params.format != fmt) ? 1000 : 0) +\n"
     "                   // Keep storage and fragment-only FBOs in their own slots (no per-frame reallocation).\n"
     "                   ((rr->fbos[n].elem[i]->params.storable != params.storable) ? 1000 : 0);\n"),
    ("        fparams.no_compute = !(pass->fbofmt[4]->caps & PL_FMT_CAP_STORABLE);\n",
     "        // ambient_fragment_fbos: a scaler without a target texture renders as a fragment shader.\n"
     "        fparams.no_compute = !(pass->fbofmt[4]->caps & PL_FMT_CAP_STORABLE) ||\n"
     "                             pass->params->ambient_fragment_fbos;\n"),
    ("    pl_tex tex = get_fbo(pass, img->w, img->h, img->fmt, img->comps, tag);\n    img->fmt = NULL;\n",
     "    pass->ambient_storage_fbo = img->sh && pl_shader_is_compute(img->sh);\n"
     "    pl_tex tex = get_fbo(pass, img->w, img->h, img->fmt, img->comps, tag);\n"
     "    pass->ambient_storage_fbo = false;\n    img->fmt = NULL;\n"),
    ("    struct pass_state *pass = priv;\n\n    return get_fbo(pass, width, height, NULL, 4, PL_DEBUG_TAG);\n",
     "    struct pass_state *pass = priv;\n\n"
     "    // User shader hooks may dispatch compute shaders into this texture.\n"
     "    pass->ambient_storage_fbo = true;\n"
     "    pl_tex tex = get_fbo(pass, width, height, NULL, 4, PL_DEBUG_TAG);\n"
     "    pass->ambient_storage_fbo = false;\n    return tex;\n"),
    ("    edpars.input_tex = get_fbo(pass, out_w, out_h, fmt, comps, PL_DEBUG_TAG);\n"
     "    edpars.output_tex = get_fbo(pass, out_w, out_h, fmt, comps, PL_DEBUG_TAG);\n",
     "    pass->ambient_storage_fbo = true; // error diffusion is a compute pass\n"
     "    edpars.input_tex = get_fbo(pass, out_w, out_h, fmt, comps, PL_DEBUG_TAG);\n"
     "    edpars.output_tex = get_fbo(pass, out_w, out_h, fmt, comps, PL_DEBUG_TAG);\n"
     "    pass->ambient_storage_fbo = false;\n"),
)
FILES = (
    ("src/include/libplacebo/renderer.h", HEADER),
    ("src/options.c", OPTIONS),
    ("src/renderer.c", RENDERER),
)


def transform(data: str, replacements) -> str:
    """Apply once; an already complete stage is kept, anything partial is refused."""
    if all(data.count(new) == 1 for _, new in replacements):
        return data
    if MARKER in data or "ambient_storage_fbo" in data:
        raise ValueError("incomplete or duplicated libplacebo fragment-FBO stage")
    for old, new in replacements:
        if data.count(old) != 1:
            raise ValueError(f"libplacebo fragment-FBO anchor mismatch: {old!r}")
        data = data.replace(old, new)
    return data


def prepare(source: Path) -> None:
    # Validate all three files before writing any: a mismatch leaves the tree untouched.
    staged = []
    for name, replacements in FILES:
        path = source / name
        data = path.read_text()
        staged.append((path, data, transform(data, replacements)))
    for path, before, after in staged:
        if after != before:
            path.write_text(after)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    args = parser.parse_args()
    prepare(args.source)


if __name__ == "__main__":
    main()
