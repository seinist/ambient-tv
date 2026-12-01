#!/usr/bin/env bash
# Usage: bash scripts/test_core_app_device.sh SERIAL CORE_SO FIXTURE_DIR ROM RENDERER [citra|yabause|none]
# The non-debuggable coreAudit APK and test APK must be built from the same checkout.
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
remote="/data/local/tmp/ambient-core-app-$(basename "$work" | tr -cd 'a-zA-Z0-9_-').zip"
trap 'rm -rf "$work"; adb -s "$serial" shell rm -f "$remote" >/dev/null 2>&1 || true' EXIT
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
# Guard against fixture mutation while constructing the staged archive.
python3 - "$content" "$bios" "$options" "$input" "$work" <<'PY'
from pathlib import Path
import hashlib,sys
def sha(p):
    with p.open("rb") as stream:
        return hashlib.file_digest(stream,"sha256").hexdigest()
def tree(p):
    return {str(f.relative_to(p)):sha(f) for f in p.rglob("*") if f.is_file()}
content,bios,options,inputs,work=map(Path,sys.argv[1:])
assert tree(content)==tree(work/"content") and tree(bios)==tree(work/"bios")
assert sha(options)==sha(work/"options.txt") and sha(inputs)==sha(work/"input.txt")
PY
rom64=$(printf '%s' "$rom" | base64 -w0)
sha=$(sha256sum "$binary" | cut -d ' ' -f1)
app="app/build/outputs/apk/coreAudit/app-$abi-coreAudit.apk"
test="app/build/outputs/apk/androidTest/coreAudit/app-coreAudit-androidTest.apk"
adb -s "$serial" install -r "$app"
adb -s "$serial" install -r "$test"
# Instrumentation reads a shell-owned, digest-bound ZIP through UiAutomation.
# Unlike run-as this works with a non-debuggable target.
archive="$work/fixture.zip"
(cd "$work" && zip -q -0 -r "$archive" core.so content bios options.txt input.txt)
archive_sha=$(sha256sum "$archive" | cut -d ' ' -f1)
adb -s "$serial" push "$archive" "$remote"
adb -s "$serial" shell chmod 600 "$remote"
adb -s "$serial" shell input keyevent KEYCODE_WAKEUP
result=$(adb -s "$serial" shell am instrument -w -e coreDevice true -e coreSha "$sha" -e rom64 "$rom64" \
    -e renderer "$renderer" -e jit "$jit" -e fixturePath "$remote" -e fixtureArchiveSha "$archive_sha" "$pkg.test/com.ambient.tv.ui.player.PlaybackAuditInstrumentation")
printf '%s\n' "$result"
[[ "$result" == *"CORE APP PROCESS AUDIT PASSED"* && "$result" == *"CORE APP EVIDENCE sha=$sha"* && "$result" != *"FAIL:"* ]]
