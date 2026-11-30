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
# Snapshot before copying; reject special files and bound the whole tree.
# The same inventory contract is used by the paired shell runner.
PYTHONPATH="$PWD/scripts" python3 - "$content" "$bios" "$options" "$input" "$binary" "$work" <<'PY'
from pathlib import Path
import shutil
import sys
import zipfile
from core_benchmark_fixture import snapshot_tree, validate_output_location
from run_core_benchmark import sha

content,bios,options,inputs,binary,work=map(Path,sys.argv[1:])
validate_output_location(work, content, bios)
trees = [(content, work/"content"), (bios, work/"bios")]
files = [(binary, work/"core.so"), (options, work/"options.txt"), (inputs, work/"input.txt")]
before = [snapshot_tree(source) for source, _ in trees]
digests = [sha(source) for source, _ in files]
for source, target in trees:
    shutil.copytree(source, target, symlinks=True)
for source, target in files:
    shutil.copyfile(source, target)
for (source, target), expected in zip(trees, before):
    if snapshot_tree(source) != expected or snapshot_tree(target) != expected:
        raise ValueError("App fixture tree changed during staging")
for (source, target), expected in zip(files, digests):
    if sha(source) != expected or sha(target) != expected:
        raise ValueError("App fixture file changed during staging")
# Python ZIP emits the UTF-8 filename flag for non-ASCII names. Use the
# already checked inventory, including empty directories, not a second walk.
with zipfile.ZipFile(work/"fixture.zip", "x", compression=zipfile.ZIP_STORED, strict_timestamps=False) as archive:
    for (_, target), (entries, directories) in zip(trees, before):
        archive.write(target, target.name)
        for name in directories:
            archive.write(target/name, target.name+"/"+name)
        for name in entries:
            archive.write(target/name, target.name+"/"+name)
    for _, target in files:
        archive.write(target, target.name)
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
archive_sha=$(sha256sum "$archive" | cut -d ' ' -f1)
adb -s "$serial" push "$archive" "$remote"
adb -s "$serial" shell chmod 600 "$remote"
adb -s "$serial" shell input keyevent KEYCODE_WAKEUP
result=$(adb -s "$serial" shell am instrument -w -r -e coreDevice true -e coreSha "$sha" -e rom64 "$rom64" \
    -e renderer "$renderer" -e jit "$jit" -e fixturePath "$remote" -e fixtureArchiveSha "$archive_sha" "$pkg.test/com.ambient.tv.ui.player.PlaybackAuditInstrumentation")
printf '%s\n' "$result"
[[ "$result" == *"CORE APP PROCESS AUDIT PASSED"* && "$result" == *"CORE APP EVIDENCE sha=$sha"* && "$result" != *"FAIL:"* ]]
