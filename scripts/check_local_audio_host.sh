#!/usr/bin/env bash
# Linux host JNI regression with system FFmpeg development libraries.
# Android ABI/driver validation remains scripts/check_local_audio.sh.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
java_home="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}"
pkg-config --modversion libavcodec libavutil libswresample
read -r -a ffmpeg_cflags <<< "$(pkg-config --cflags libavcodec libavutil libswresample)"
read -r -a ffmpeg_libs <<< "$(pkg-config --libs libavcodec libavutil libswresample)"
"${CC:-cc}" -shared -fPIC -O2 -Wall -Wextra -Werror -Wno-unused-parameter \
  -I"$java_home/include" -I"$java_home/include/linux" "${ffmpeg_cflags[@]}" \
  "$root/native/ambientaudio/local_audio.c" "${ffmpeg_libs[@]}" \
  -Wl,-z,defs -o "$work/libambientaudio.so"
mkdir -p "$work/classes" "$work/androidx/annotation"
cat > "$work/androidx/annotation/Keep.java" <<'JAVA'
package androidx.annotation; public @interface Keep {}
JAVA
javac -d "$work/classes" "$work/androidx/annotation/Keep.java" \
  "$root/app/src/main/java/com/ambient/tv/ui/player/audio/LocalAudioBridge.java" \
  "$root/native/ambientaudio/tests/LocalAudioNativeCheck.java"
bash "$root/scripts/generate_local_audio_fixtures.sh" "$work"
runner=(java -ea "-Djava.library.path=$work" -cp "$work/classes" LocalAudioNativeCheck)
"${runner[@]}" "$work/test.eac3"
"${runner[@]}" "$work/test.thd" "$work/test.sizes"
"${runner[@]}" --rate-switch "$work/test44.eac3" "$work/test44.sizes" "$work/test.eac3" "$work/test48.sizes"
