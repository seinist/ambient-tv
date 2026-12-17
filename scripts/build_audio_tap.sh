#!/usr/bin/env bash
# libambientaudiotap.so: the native players' in-process PCM tap, part of every APK (Full and
# Modular). VLC/MPV write to it, projectM and Shadertoy read from it; no module links it.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="$1"
OUT="$2"
shift 2
case "$(uname -s)" in Linux) host=linux-x86_64 ;; Darwin) host=darwin-x86_64 ;; *) exit 1 ;; esac
for abi in "$@"; do
    case "$abi" in
        arm64-v8a) triple=aarch64-linux-android ;;
        armeabi-v7a) triple=armv7a-linux-androideabi ;;
        x86) triple=i686-linux-android ;;
        x86_64) triple=x86_64-linux-android ;;
        *) exit 1 ;;
    esac
    mkdir -p "$OUT/$abi"
    "$NDK/toolchains/llvm/prebuilt/$host/bin/${triple}29-clang++" \
        -std=c++17 -shared -fPIC -O2 -Wall -Wextra -Werror -static-libstdc++ \
        "$ROOT/native/ambientaudiotap/ambient_audio_tap.cpp" \
        -Wl,-z,defs,-z,max-page-size=16384 -Wl,-soname,libambientaudiotap.so \
        -o "$OUT/$abi/libambientaudiotap.so"
done
