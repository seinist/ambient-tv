#!/usr/bin/env bash
# Recover a partially generated MPV checkout before running the SVP stagers.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SOURCE="${1:?MPV source directory required}"
stage_hash="${2:?SVP stage fingerprint required}"
stamp="$SOURCE/.ambient-svp-stage"
# Source-only CI fixtures have no checkout to restore.
[[ -e "$SOURCE/.git" ]] || exit 0

managed=(video/out/gpu/hwdec.h video/out/gpu/hwdec.c video/out/hwdec/hwdec_vulkan.c
    video/decode/vd_lavc.c video/out/vulkan/context.c demux/stheader.h demux/demux_lavf.c filters/f_enhancement_pair.c
    video/mp_image.h video/mp_image.c video/out/vo_gpu_next.c player/command.c)
checks=(
    'video/out/gpu/hwdec.h|bool explicit_only; // SVP'
    'video/out/gpu/hwdec.c|SVP explicit lazy guard'
    'video/out/hwdec/hwdec_vulkan.c|#include "svp_mpv_mediacodec.h"'
    'video/decode/vd_lavc.c|SVP MediaCodec Vulkan import failed'
    'video/decode/vd_lavc.c|Ambient MediaCodec-private routing options'
    'video/out/vulkan/context.c|SVP optional raw YUV storage'
    'video/out/vulkan/context.c|SVP preparation owner registration'
    'video/out/vulkan/context.c|SVP preparation owner retirement'
    'demux/stheader.h|bool ambient_dovi_el;'
    'demux/demux_lavf.c|bl_sh->codec->ambient_dovi_separate=true;'
    'filters/f_enhancement_pair.c|el_sh->codec->ambient_dovi_el = true;'
    'filters/f_enhancement_pair.c|Ambient exact FEL timestamps'
    'video/mp_image.h|SVP FEL private source pair'
    'video/mp_image.h|SVP measured HDR10+'
    'video/mp_image.c|SVP FEL ownership'
    'video/mp_image.c|SVP HDR dummy'
    'video/out/vo_gpu_next.c|SVP FEL renderer cache'
    'video/out/vo_gpu_next.c|SVP HDR spatial cache revision'
    'video/out/vo_gpu_next.c|Ambient EWA LanczosSoft mapping'
    'player/command.c|"ambient-video-frames"'
)
seen=false
complete=true
[[ ! -e "$stamp" ]] || seen=true
for check in "${checks[@]}"; do
    if grep -Fq -- "${check#*|}" "$SOURCE/${check%%|*}"; then
        seen=true
    else
        complete=false
    fi
done
# Fresh checkouts have no generated edits. Their base patch series is applied
# by prepare_mpv_ffmpeg.sh before the first SVP staging pass.
$seen || exit 0
if $complete && [[ -f "$stamp" && "$(cat "$stamp")" == "$stage_hash" ]] &&
    grep -Fq 'MediaCodec vendors use the source cadence' "$SOURCE/video/decode/vd_lavc.c" &&
    grep -Fq 'resize_internal(vo, false);' "$SOURCE/video/out/vo_gpu_next.c"; then
    exit 0
fi

# Save the full tracked diff before changing anything. An incomplete stamp
# makes a failed restore/reapply retryable even if no generated marker remains.
backup="$(mktemp "$SOURCE/.ambient-svp-previous.XXXXXX.patch")"
git -C "$SOURCE" diff HEAD --binary -- "${managed[@]}" > "$backup"
echo "Migrating generated MPV staging; previous diff: $backup" >&2
printf '%s\n' incomplete > "$stamp"
git -C "$SOURCE" restore --source=HEAD --staged --worktree -- "${managed[@]}"
git -C "$SOURCE" apply "$ROOT/native/ambientmpv/patches/mpv-mediacodec-frame-rate.patch"
git -C "$SOURCE" apply --include=video/out/vo_gpu_next.c "$ROOT/native/ambientmpv/patches/mpv-android-surface-resize.patch"
# The caller publishes the new fingerprint only after ALL stagers succeed.
