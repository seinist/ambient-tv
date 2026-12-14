#!/usr/bin/env bash
# Shared per-ABI publication contract. Source this file; it performs no work on load.
mpv_runtime_invalidate() {
    rm -f "$1/.mpv-runtime"
}

# Hash the actual installed bytes, using fixed relative names for a portable
# receipt. This is cache integrity, not a substitute for ELF/ABI validation.
mpv_runtime_receipt() {
    local dir=$1 pipeline=$2 mpv_ref=$3 ffmpeg_ref=$4 ffmpeg_commit=$5 payload lib
    local -a files=(libmpv.so libambientmpv.so)
    payload=$(
        cd "$dir" || exit 1
        # Fresh publication verifies the required ELF set first. Bind every
        # verified dependency, including optional libraries, to the receipt.
        for lib in libavcodec.so libavformat.so libavfilter.so libavutil.so \
                   libswresample.so libswscale.so libavdevice.so libpostproc.so libplacebo.so; do
            if [[ -e "$lib" || -L "$lib" ]]; then
                [[ -s "$lib" ]] || exit 1
                files+=("$lib")
            fi
        done
        sha256sum -- "${files[@]}"
    ) || return 1
    printf 'vulkan_pipeline=%s\nmpv_android_ref=%s\nffmpeg_ref=%s\nffmpeg_commit=%s\n%s\n' \
        "$pipeline" "$mpv_ref" "$ffmpeg_ref" "$ffmpeg_commit" "$payload"
}

mpv_runtime_publish() {
    local root=$1 dir=$2 pipeline=$3 mpv_ref=$4 ffmpeg_ref=$5 ffmpeg_commit=$6 tmp
    [[ "$pipeline" == 0 || "$pipeline" == 1 ]] || return 1
    [[ "$ffmpeg_commit" =~ ^[0-9a-f]{40}$ ]] || return 1
    [[ -s "$dir/libmpv.so" && -s "$dir/libambientmpv.so" ]] || return 1
    # A missing marker is deliberately not recoverable by inspecting old libraries.
    mpv_runtime_invalidate "$dir" || return 1
    bash "$root/scripts/prepare_svp_sources.sh" --hash mpv > "$dir/.svp-mpv" || return 1
    sha256sum "$root/native/ambientmpv/ambientmpv.c" | cut -d ' ' -f1 > "$dir/.ambientmpv-src" || return 1
    bash "$root/scripts/mpv_patch_hash.sh" > "$dir/.mpv-patches" || return 1
    touch "$dir/.projectm-pcm" || return 1
    tmp=$(mktemp "$dir/.mpv-runtime.XXXXXX") || return 1
    if mpv_runtime_receipt "$dir" "$pipeline" "$mpv_ref" "$ffmpeg_ref" "$ffmpeg_commit" > "$tmp" &&
        mv -f "$tmp" "$dir/.mpv-runtime"; then
        return 0
    fi
    rm -f "$tmp"
    return 1
}

mpv_runtime_ready() {
    local dir=$1 pipeline=$2 mpv_ref=$3 ffmpeg_ref=$4 ffmpeg_commit=$5 svp_hash=$6 shim_hash=$7 patch_hash=$8 expected
    [[ -s "$dir/libmpv.so" && -s "$dir/libambientmpv.so" && -f "$dir/.mpv-runtime" ]] || return 1
    [[ -f "$dir/.projectm-pcm" ]] || return 1
    [[ -f "$dir/.svp-mpv" && "$(<"$dir/.svp-mpv")" == "$svp_hash" ]] || return 1
    [[ -f "$dir/.ambientmpv-src" && "$(<"$dir/.ambientmpv-src")" == "$shim_hash" ]] || return 1
    [[ -f "$dir/.mpv-patches" && "$(<"$dir/.mpv-patches")" == "$patch_hash" ]] || return 1
    expected=$(mpv_runtime_receipt "$dir" "$pipeline" "$mpv_ref" "$ffmpeg_ref" "$ffmpeg_commit") || return 1
    [[ "$(<"$dir/.mpv-runtime")" == "$expected" ]]
}
