#!/usr/bin/env bash
# Usage: bash scripts/test_core_app_device.sh SERIAL CORE_SO FIXTURE_DIR ROM RENDERER [citra|yabause|none]
# The app and test APK must be built from the same checkout using the command in the docs.
set -euo pipefail
serial="$1"; binary="$(realpath "$2")"; fixture="$(realpath "$3")"
rom="$4"; renderer="$5"; jit="${6:-none}"
[[ "$renderer" =~ ^(gles|vulkan|auto)$ && "$jit" =~ ^(citra|yabause|none)$ ]]
[[ "$rom" =~ ^[a-zA-Z0-9._/-]+$ && "$rom" != /* && "$rom" != *..* ]]
cd "$(dirname "$0")/.."
abi=$(adb -s "$serial" shell getprop ro.product.cpu.abi | tr -d '\r')
case "$abi" in arm64-v8a|armeabi-v7a|x86_64|x86) ;; *) exit 2 ;; esac
pkg=com.ambient.tv.coreaudit
work=$(mktemp -d)
trap 'rm -rf "$work"; adb -s "$serial" shell run-as "$pkg" rm -rf cache/core-audit-input >/dev/null 2>&1 || true' EXIT
[[ -f "$binary" && -d "$fixture/content" && -d "$fixture/bios" && -f "$fixture/options.txt" ]]
[[ -f "$fixture/content/$rom" ]]
if find "$fixture/content" "$fixture/bios" -type l -print -quit | grep -q .; then exit 2; fi
cp "$binary" "$work/core.so"
cp -R "$fixture/content" "$fixture/bios" "$fixture/options.txt" "$work/"
sha=$(sha256sum "$binary" | cut -d ' ' -f1)
adb -s "$serial" install -r "app/build/outputs/apk/debug/app-$abi-debug.apk"
adb -s "$serial" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$serial" shell run-as "$pkg" rm -rf cache/core-audit-input
adb -s "$serial" shell run-as "$pkg" mkdir -p cache/core-audit-input
tar -C "$work" -cf - . | adb -s "$serial" shell -T run-as "$pkg" tar -xf - -C cache/core-audit-input
adb -s "$serial" shell input keyevent KEYCODE_WAKEUP
result=$(adb -s "$serial" shell am instrument -w -e coreDevice true -e coreSha "$sha" -e rom "$rom" \
    -e renderer "$renderer" -e jit "$jit" "$pkg.test/com.ambient.tv.ui.player.PlaybackAuditInstrumentation")
printf '%s\n' "$result"
[[ "$result" == *"CORE APP PROCESS AUDIT PASSED"* && "$result" == *"CORE APP EVIDENCE sha=$sha"* && "$result" != *"FAIL:"* ]]
