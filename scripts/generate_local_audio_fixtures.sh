#!/usr/bin/env bash
# Shared deterministic test inputs for host JNI and Android device validation.
set -euo pipefail
work="${1:?fixture output directory required}"
mkdir -p "$work"
ffmpeg -hide_banner -loglevel error -f lavfi -i 'aevalsrc=0.05*sin(2*PI*440*t):s=48000:c=5.1' -t 0.32 -c:a eac3 -b:a 640k "$work/test.eac3"
ffmpeg -hide_banner -loglevel error -f lavfi -i 'aevalsrc=0.05*sin(2*PI*440*t):s=48000:c=7.1' -t 0.32 -c:a truehd -strict -2 "$work/test.thd"
ffprobe -v error -show_entries packet=size -of csv=p=0 "$work/test.thd" > "$work/test.sizes"
ffmpeg -hide_banner -loglevel error -f lavfi -i 'aevalsrc=0.05*sin(2*PI*440*t):s=44100:c=5.1' -frames:a 10 -c:a eac3 -b:a 640k "$work/test44.eac3"
ffprobe -v error -show_entries packet=size -of csv=p=0 "$work/test44.eac3" > "$work/test44.sizes"
ffprobe -v error -show_entries packet=size -of csv=p=0 "$work/test.eac3" > "$work/test48.sizes"
