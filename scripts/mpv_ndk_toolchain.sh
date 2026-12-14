#!/usr/bin/env bash
# Use the same pinned SDK NDK and LLVM directory as upstream buildall.sh.
mpv_ndk_resolve() {
    local build=$1 api=$2 tag revision ndk installed toolchain arch triple override
    shift 2
    local -a candidates
    tag="$(sed -n 's/^v_ndk=//p' "$build/include/depinfo.sh")" || return 1
    revision="$(sed -n 's/^v_ndk_n=//p' "$build/include/depinfo.sh")" || return 1
    [[ "$tag" =~ ^r[0-9]+[a-z]?$ && "$revision" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$api" =~ ^[0-9]+$ && $# -gt 0 ]] || {
        echo 'Invalid pinned MPV NDK or compiler API/architecture list' >&2; return 1;
    }
    ndk="$(cd "$build/sdk/android-ndk-$tag" && pwd -P)" || {
        echo "Missing pinned MPV NDK $tag; run the upstream SDK download first" >&2; return 1;
    }
    installed="$(sed -n 's/^[[:space:]]*Pkg\.Revision[[:space:]]*=[[:space:]]*\([^[:space:]]*\)[[:space:]]*$/\1/p' "$ndk/source.properties")" || return 1
    [[ "$installed" == "$revision" ]] || {
        echo "MPV NDK revision mismatch: expected $revision, got $installed" >&2; return 1;
    }
    # Upstream expands this glob to one directory. Do not select a different
    # host tag independently (macOS arm64 may use the darwin-x86_64 toolchain).
    candidates=("$ndk/toolchains/llvm/prebuilt/"*)
    [[ ${#candidates[@]} == 1 && -d "${candidates[0]}" && -f "$ndk/build/cmake/android.toolchain.cmake" ]] || {
        echo "Invalid or ambiguous LLVM toolchain in $ndk" >&2; return 1;
    }
    toolchain="${candidates[0]}"
    for arch in "$@"; do
        case "$arch" in
            arm64) triple=aarch64-linux-android ;;
            armv7l) triple=armv7a-linux-androideabi ;;
            x86) triple=i686-linux-android ;;
            x86_64) triple=x86_64-linux-android ;;
            *) echo "Invalid MPV architecture: $arch" >&2; return 1 ;;
        esac
        [[ -x "$toolchain/bin/${triple}${api}-clang" && -x "$toolchain/bin/${triple}${api}-clang++" ]] || {
            echo "Missing NDK compilers for $arch at API $api in $toolchain" >&2; return 1;
        }
    done
    for override in "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_ROOT:-}"; do
        [[ -n "$override" ]] || continue
        if [[ ! -d "$override" || "$(cd "$override" && pwd -P)" != "$ndk" ]]; then
            echo "Using upstream pinned MPV NDK $ndk instead of alternate NDK $override" >&2
        fi
    done
    MPV_NDK_DIR="$ndk"
    MPV_NDK_TOOLCHAIN="$toolchain"
}
