#!/usr/bin/env bash
# Invalidate packaged runtimes when a project MPV or FFmpeg patch changes.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
cat "$root"/native/ambientmpv/patches/ffmpeg-*.patch "$root"/native/ambientmpv/patches/mpv-*.patch \
    "$root/scripts/prepare_mpv_ffmpeg.sh" "$root/scripts/prepare_mpv_fel_libplacebo.py" "$root/scripts/prepare_mpv_dovi_mediacodec.py" "$root/scripts/prepare_mpv_weave_vulkan.py" "$root/native/ambientmpv/ambient_dovi_linear.h" "$root/native/ambientmpv/ambient_dovi_tpb_wire.h" "$root/native/ambientmpv/ambient_dovi_tpb_reference.h" "$root/native/ambientmpv/ambient_mc_woven_contract.h" "$root/native/ambientmpv/ambient_mc_woven_cbs.h" "$root/native/ambientmpv/ambient_mpv_dovi_mc.h" "$root/native/ambientmpv/ambient_mpv_hdr10plus_mc.h" \
    "$root/native/vlc-aar/experimental/dovi_rpu_au.h" | sha256sum | cut -d ' ' -f1
