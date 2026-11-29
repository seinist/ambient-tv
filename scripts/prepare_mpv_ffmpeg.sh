#!/usr/bin/env bash
# Apply project decoder patches to the pinned FFmpeg and mpv sources, idempotently.
# Patches are a series in glob order and later ones may touch the same file as earlier ones,
# so a previous run is undone newest-first before the whole series is applied again.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="${1:?MPV buildscripts directory required}"

apply_series() {
    local dir="$1" prefix="$2" i
    local patches=("$ROOT"/native/ambientmpv/patches/"$prefix"-*.patch)
    for ((i = ${#patches[@]} - 1; i >= 0; i--)); do
        if git -C "$dir" apply --reverse --check "${patches[i]}" 2>/dev/null; then
            git -C "$dir" apply --reverse "${patches[i]}"
        fi
    done
    # A changed patch (any of the series, not only the first) cannot undo the older version of itself
    # that a previous build applied. Check the whole series in order; if it does not apply cleanly,
    # only the files of this series can differ: restore them from the pinned commit (self-healing).
    if ! git -C "$dir" apply --check "${patches[@]}" 2>/dev/null; then
        local files f
        mapfile -t files < <(sed -n 's#^+++ b/##p' "${patches[@]}" | sort -u)
        echo "$prefix: an older patch series is applied; restoring ${files[*]} from $(git -C "$dir" rev-parse --short HEAD)" >&2
        for f in "${files[@]}"; do
            if git -C "$dir" cat-file -e "HEAD:$f" 2>/dev/null; then
                git -C "$dir" checkout HEAD -- "$f"
            else
                rm -f "$dir/$f" # Added by an older patch version.
            fi
        done
    fi
    for i in "${patches[@]}"; do
        git -C "$dir" apply "$i"
    done
}

if grep -q "Ambient raw Dolby bridge" "$BUILD/deps/ffmpeg/libavcodec/mediacodecdec.c"; then
    git -C "$BUILD/deps/ffmpeg" checkout HEAD -- libavcodec/mediacodecdec.c
fi
apply_series "$BUILD/deps/ffmpeg" ffmpeg
python3 "$ROOT/scripts/prepare_mpv_dovi_mediacodec.py" "$BUILD/deps/ffmpeg"
apply_series "$BUILD/deps/mpv" mpv

# Keep libplacebo's public metadata struct, FFmpeg conversion helper and
# GPU shader in lockstep. Both normal and Vulkan MPV builds use this stage.
python3 - "$BUILD/deps/libplacebo" <<'PY'
from pathlib import Path
import sys
root = Path(sys.argv[1])
edits = {
    "src/include/libplacebo/colorspace.h": [
        ("    bool nlq_active;\n", "    bool nlq_active;\n    bool ambient_nlq_clamp; // ETSI CCM residual bound present\n"),
        ("    } nlq[3];", "        float residual_limit; // normalized VDR input maximum\n    } nlq[3];"),
    ],
    "src/include/libplacebo/utils/libav_internal.h": [
        ("    if (out->nlq_active) {\n", "    out->ambient_nlq_clamp = out->nlq_active;\n    if (out->nlq_active) {\n"),
        ("            dst->deadzone_threshold = coef_scale_d * (T - 0.5 * S);",
         "            dst->deadzone_threshold = coef_scale_d * (T - 0.5 * S);\n"
         "            dst->residual_limit = coef_scale_d * src->vdr_in_max;"),
    ],
    "src/shaders/colorspace.c": [
        ("    float offset[3], slope[3], threshold[3];",
         "    float offset[3], slope[3], threshold[3], limit[3];"),
        ("        threshold[c] = data->nlq[c].deadzone_threshold;",
         "        threshold[c] = data->nlq[c].deadzone_threshold;\n"
         "        limit[c] = data->ambient_nlq_clamp ? data->nlq[c].residual_limit : 65536.0f;"),
        ("    // LINEAR_DZ dequantization.", 
         "    ident_t lim = sh_var(sh, (struct pl_shader_var) {\n"
         "        .var = pl_var_vec3(\"nlq_residual_limit\"),\n"
         "        .data = limit,\n"
         "    });\n\n"
         "    // LINEAR_DZ dequantization."),
        ("color.rgb += sign(el_centered) * (abs(el_centered) * $slp + $thr);",
         "color.rgb += clamp(sign(el_centered) * (abs(el_centered) * $slp + $thr), -$lim, $lim);"),
    ],
}
# Validate every anchor before writing any file; repeat builds are no-ops.
staged = {}
for path, changes in edits.items():
    p = root / path
    s = p.read_text()
    for old, new in changes:
        if s.count(new) == 1:
            continue
        if s.count(old) != 1:
            raise SystemExit("libplacebo NLQ anchor mismatch: " + path + ": " + old)
        s = s.replace(old, new, 1)
    staged[p] = s
for p, s in staged.items():
    if p.read_text() != s:
        p.write_text(s)
PY
