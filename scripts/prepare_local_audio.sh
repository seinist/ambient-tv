#!/usr/bin/env bash
# Shared preflight for Gradle and build.sh; rebuild matching headers and libraries.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
check_only=0
if [[ "${1:-}" == --check ]]; then check_only=1; shift; fi
build_root="${MPV_BUILD_ROOT:-$root/.native/mpv-android}"
ready() {
  local abi arch header lib ref commit marker pins pinned_ref pinned_commit
  local expected_ref pipeline=0 svp_hash shim_hash patch_hash dir
  pins="$root/gradle/external-versions.properties"
  pinned_ref="$(sed -n 's/^FFMPEG_REF=//p' "$pins")" || return 1
  pinned_commit="$(sed -n 's/^FFMPEG_COMMIT=//p' "$pins")" || return 1
  expected_ref="${MPV_ANDROID_REF:-$(sed -n 's/^MPV_ANDROID_REF=//p' "$pins")}" || return 1
  ref="${FFMPEG_REF:-$pinned_ref}"
  [[ -n "$ref" && -n "$expected_ref" ]] || return 1
  marker="$root/app/src/main/jniLibs/.mpv-version"
  [[ -f "$marker" ]] || return 1
  grep -Fx "mpv_android_ref=$expected_ref" "$marker" >/dev/null || return 1
  grep -Fx "ffmpeg_ref=$ref" "$marker" >/dev/null || return 1
  commit="$(sed -n 's/^ffmpeg_commit=//p' "$marker")" || return 1
  [[ "$commit" =~ ^[0-9a-f]{40}$ ]] || return 1
  if [[ "$ref" == "$pinned_ref" ]]; then
    [[ "$commit" == "$pinned_commit" ]] || return 1
  fi
  if [[ "${MPV_ENABLE_VULKAN:-1}" == 1 ]]; then pipeline=1; fi
  # Direct Gradle builds must respect the same per-ABI publication contract
  # as build.sh, including interrupted installs and changed source recipes.
  source "$root/scripts/mpv_runtime_stamp.sh" || return 1
  svp_hash="$(bash "$root/scripts/prepare_svp_sources.sh" --hash mpv)" || return 1
  shim_hash="$(sha256sum "$root/native/ambientmpv/ambientmpv.c" | cut -d ' ' -f1)" || return 1
  patch_hash="$(bash "$root/scripts/mpv_patch_hash.sh")" || return 1
  [[ "$svp_hash" =~ ^[0-9a-f]{64}$ && "$shim_hash" =~ ^[0-9a-f]{64}$ && "$patch_hash" =~ ^[0-9a-f]{64}$ ]] || return 1
  for abi in "$@"; do
    case "$abi" in
      arm64-v8a) arch=arm64 ;;
      armeabi-v7a) arch=armv7l ;;
      x86|x86_64) arch="$abi" ;;
      *) return 1 ;;
    esac
    dir="$root/app/src/main/jniLibs/$abi"
    mpv_runtime_ready "$dir" "$pipeline" "$expected_ref" "$ref" "$commit" \
      "$svp_hash" "$shim_hash" "$patch_hash" || return 1
    for header in libavcodec/avcodec.h libavutil/avutil.h libavutil/audio_fifo.h libavutil/opt.h libswresample/swresample.h; do
      [[ -s "$build_root/buildscripts/prefix/$arch/include/$header" ]] || return 1
    done
    for lib in avcodec avutil swresample; do
      [[ -s "$dir/lib$lib.so" ]] || return 1
    done
  done
}
if ready "$@"; then exit 0; fi
if (( check_only )); then exit 1; fi
echo 'Missing or outdated local audio dependencies; downloading/building the MPV/FFmpeg runtime.'
if [[ -z "${MPV_ANDROID_ABIS:-}" && $# -gt 0 ]]; then
  # Build only the requested ABIs (MPV naming: arm64, armv7l, x86, x86_64).
  MPV_ANDROID_ABIS="$(for abi in "$@"; do case "$abi" in arm64-v8a) echo arm64;; armeabi-v7a) echo armv7l;; *) echo "$abi";; esac; done | sort -u | tr '\n' ' ')"
  export MPV_ANDROID_ABIS="${MPV_ANDROID_ABIS% }"
fi
bash "$root/scripts/build_mpv_android.sh"
if ! ready "$@"; then
  echo 'MPV build finished without the required local audio headers/libraries.' >&2
  exit 1
fi
