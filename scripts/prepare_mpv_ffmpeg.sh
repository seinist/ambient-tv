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
if grep -q "Ambient endpoint inverse mapping" "$BUILD/deps/ffmpeg/libavcodec/dovi_rpudec.c"; then
    git -C "$BUILD/deps/ffmpeg" checkout HEAD -- libavcodec/dovi_rpudec.c
fi
apply_series "$BUILD/deps/ffmpeg" ffmpeg
if grep -q 'AMBIENT_WOVEN_PARSER_FLAG' "$BUILD/deps/ffmpeg/libavcodec/h264_parser.c"; then
    git -C "$BUILD/deps/ffmpeg" checkout HEAD -- libavcodec/h264_parser.c libavcodec/hevc/parser.c libavcodec/hevc/sei.c libavcodec/hevc/sei.h
    if grep -q 'h264_parser cbs_h264"' "$BUILD/deps/ffmpeg/configure"; then
        git -C "$BUILD/deps/ffmpeg" checkout HEAD -- configure
    fi
fi
python3 "$ROOT/scripts/prepare_mpv_dovi_mediacodec.py" "$BUILD/deps/ffmpeg"
if grep -q ambient_half_fields "$BUILD/deps/ffmpeg/libavfilter/vf_interlace_vulkan.c"; then
    git -C "$BUILD/deps/ffmpeg" checkout HEAD -- libavfilter/vf_interlace_vulkan.c libavfilter/vulkan/interlace.comp.glsl
fi
python3 "$ROOT/scripts/prepare_mpv_weave_vulkan.py" "$BUILD/deps/ffmpeg"
apply_series "$BUILD/deps/mpv" mpv

# Keep libplacebo's public metadata struct, FFmpeg conversion helper,
# shader and private GLES vertex cache in lockstep. Both normal and Vulkan
# MPV builds use this stage. Detect generated edits independently so a
# failed earlier stage or a changed patch version can be restored safely.
placebo="$BUILD/deps/libplacebo"
restore_placebo=()
for entry in \
    'src/include/libplacebo/colorspace.h|ambient_nlq_clamp' \
    'src/include/libplacebo/utils/libav_internal.h|out->ambient_tpb' \
    'src/shaders/colorspace.c|ambient_tpb_reshape' \
    'src/opengl/gpu_pass.c|struct vertex_upload_cache' \
    'src/renderer.c|ambient_fbo_first_unused' \
    'src/include/libplacebo/renderer.h|ambient_fragment_fbos' \
    'src/options.c|ambient_fragment_fbos'; do
    file="${entry%%|*}"
    marker="${entry#*|}"
    if grep -Fq -- "$marker" "$placebo/$file"; then
        restore_placebo+=("$file")
    else
        result=$?
        [[ "$result" == 1 ]] || exit "$result"
    fi
done
# Restore only files with our generated markers, never the whole checkout.
if ((${#restore_placebo[@]})); then
    git -C "$placebo" checkout HEAD -- "${restore_placebo[@]}"
fi
python3 "$ROOT/scripts/prepare_mpv_fel_libplacebo.py" "$placebo"
python3 "$ROOT/scripts/prepare_mpv_placebo_fbo.py" "$placebo"
# Opt-in fragment-only FBOs (Arm Mali AFBC); edits the FBO stager's renderer.c output.
python3 "$ROOT/scripts/prepare_mpv_placebo_afbc.py" "$placebo"
