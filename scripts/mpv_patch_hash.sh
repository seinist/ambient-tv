#!/usr/bin/env bash
# Invalidate packaged runtimes when a project patch, pinned source or build recipe changes.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
(
    grep -E '^(MPV_|FFMPEG_)' "$root/gradle/external-versions.properties"
    cat "$root/scripts/build_mpv_android.sh" "$root/scripts/build_mpv_vulkan.sh" \
        "$root/scripts/pin_mpv_deps.sh" "$root/scripts/enable_mpv_audio_encoder.sh" \
        "$root/scripts/mpv_runtime_stamp.sh" "$root/scripts/mpv_patch_hash.sh" \
        "$root/scripts/prepare_mpv_build_mode.py" "$root/scripts/mpv_ndk_toolchain.sh" \
        "$root/scripts/verify_mpv_runtime_elf.py" "$root/scripts/check_elf_page_alignment.py"
    cat "$root"/native/ambientmpv/patches/ffmpeg-*.patch "$root"/native/ambientmpv/patches/mpv-*.patch \
    "$root/scripts/prepare_mpv_ffmpeg.sh" "$root/scripts/prepare_mpv_fel_libplacebo.py" "$root/scripts/prepare_mpv_placebo_fbo.py" "$root/scripts/prepare_mpv_placebo_afbc.py" "$root/scripts/prepare_mpv_dovi_mediacodec.py" "$root/scripts/prepare_mpv_weave_vulkan.py" "$root/native/ambientmpv/ambient_dovi_linear.h" "$root/native/ambientmpv/ambient_dovi_tpb_wire.h" "$root/native/ambientmpv/ambient_dovi_tpb_reference.h" "$root/native/ambientmpv/ambient_mc_woven_contract.h" "$root/native/ambientmpv/ambient_mc_woven_cbs.h" "$root/native/ambientmpv/ambient_mpv_dovi_mc.h" "$root/native/ambientmpv/ambient_mpv_hdr10plus_mc.h" \
    "$root/native/vlc-aar/experimental/dovi_rpu_au.h"
) | sha256sum | cut -d ' ' -f1
