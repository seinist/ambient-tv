#!/usr/bin/env bash
# Usage: bash scripts/test_core_app_device.sh SERIAL CORE_SO FIXTURE_DIR ROM RENDERER [citra|yabause|none]
# The app and test APK must be built from the same checkout using the command in the docs.
set -euo pipefail
serial="$1"; binary="$(realpath "$2")"; fixture="$(realpath "$3")"
rom="$4"; renderer="$5"; jit="${6:-none}"
[[ "$renderer" =~ ^(gles|vulkan|auto)$ && "$jit" =~ ^(citra|yabause|none)$ ]]
[[ -n "$rom" && "$rom" != /* && "$rom" != *..* ]]
cd "$(dirname "$0")/.."
abi=$(adb -s "$serial" shell getprop ro.product.cpu.abi | tr -d '\r')
case "$abi" in arm64-v8a|armeabi-v7a|x86_64|x86) ;; *) exit 2 ;; esac
pkg=com.ambient.tv.coreaudit
work=$(mktemp -d)
trap 'rm -rf "$work"; adb -s "$serial" shell run-as "$pkg" rm -rf cache/core-audit-input >/dev/null 2>&1 || true' EXIT
content="${CORE_AUDIT_CONTENT:-$fixture/content}"
bios="${CORE_AUDIT_BIOS:-$fixture/bios}"
options="${CORE_AUDIT_OPTIONS:-$fixture/options.txt}"
input="${CORE_AUDIT_INPUT:-$fixture/input.txt}"
[[ -f "$binary" && -d "$content" && -d "$bios" && -f "$options" && -f "$input" && -f "$content/$rom" ]]
if find "$content" "$bios" -type l -print -quit | grep -q .; then exit 2; fi
cp "$binary" "$work/core.so"
cp -R "$content" "$work/content"
cp -R "$bios" "$work/bios"
cp "$options" "$work/options.txt"
cp "$input" "$work/input.txt"
rom64=$(printf '%s' "$rom" | base64 -w0)
sha=$(sha256sum "$binary" | cut -d ' ' -f1)
adb -s "$serial" install -r "app/build/outputs/apk/debug/app-$abi-debug.apk"
adb -s "$serial" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$serial" shell run-as "$pkg" rm -rf cache/core-audit-input
adb -s "$serial" shell run-as "$pkg" mkdir -p cache/core-audit-input
tar -C "$work" -cf - . | adb -s "$serial" shell -T run-as "$pkg" tar -xf - -C cache/core-audit-input
# Compare every transferred file before loading executable code or content.
while IFS= read -r -d '' file; do
    relative="${file#"$work/"}"
    expected=$(sha256sum "$file" | cut -d ' ' -f1)
    # Pass arbitrary names as shell-escaped arguments, not executable fragments.
    quoted=$(python3 -c 'import shlex,sys; print(shlex.quote(sys.argv[1]))' "cache/core-audit-input/$relative")
    actual=$(adb -s "$serial" shell "run-as $pkg sha256sum $quoted" | cut -d ' ' -f1)
    [[ "$expected" == "$actual" ]]
done < <(find "$work" -type f -print0)
adb -s "$serial" shell input keyevent KEYCODE_WAKEUP
result=$(adb -s "$serial" shell am instrument -w -e coreDevice true -e coreSha "$sha" -e rom64 "$rom64" \
    -e renderer "$renderer" -e jit "$jit" "$pkg.test/com.ambient.tv.ui.player.PlaybackAuditInstrumentation")
printf '%s\n' "$result"
[[ "$result" == *"CORE APP PROCESS AUDIT PASSED"* && "$result" == *"CORE APP EVIDENCE sha=$sha"* && "$result" != *"FAIL:"* ]]
