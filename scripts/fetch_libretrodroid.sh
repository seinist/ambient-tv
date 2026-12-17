#!/usr/bin/env bash
# Fetches the pinned LibretroDroid module (Argosy launcher fork) into third_party/libretrodroid
# and applies Ambient TV's patches. Idempotent: an up-to-date checkout with the same patches is kept.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="$ROOT/third_party/libretrodroid"
WORK="$ROOT/third_party/.libretrodroid-src"
PATCHES="$ROOT/scripts/patches/libretrodroid"
EXTERNAL_VERSIONS="$ROOT/gradle/external-versions.properties"

external_version() { sed -n "s/^$1=//p" "$EXTERNAL_VERSIONS" | head -n 1; }
log(){ printf '\n==> %s\n' "$*"; }
fail(){ printf '\nERROR: %s\n' "$*" >&2; exit 1; }

REPO="$(external_version LIBRETRODROID_REPO)"
COMMIT="$(external_version LIBRETRODROID_COMMIT)"
EXCLUDED="$(external_version LIBRETRODROID_EXCLUDED_COMMITS)"
[[ -n "$REPO" && -n "$COMMIT" ]] || fail "LIBRETRODROID_REPO/COMMIT missing in $EXTERNAL_VERSIONS"
command -v git >/dev/null 2>&1 || fail "git is required"
# No background gc/maintenance in the throwaway clone: it would still write while it is removed.
export GIT_CONFIG_COUNT=2 GIT_CONFIG_KEY_0=gc.auto GIT_CONFIG_VALUE_0=0 GIT_CONFIG_KEY_1=maintenance.auto GIT_CONFIG_VALUE_1=false

remove_dir() {
    local dir="$1" attempt
    for attempt in 1 2 3 4 5; do
        rm -rf "$dir" 2>/dev/null && return 0
        sleep 1
    done
    rm -rf "$dir"
}

patch_hash="$( (cd "$PATCHES" && cat ./*.patch 2>/dev/null; cat "$ROOT/native/vulkan/ordinary_image_memory.h" "$ROOT/native/vulkan/sync_file_semaphore.h" "$ROOT/scripts/patch_libretrodroid_module_loader.py" "$ROOT/scripts/instrument_libretro_trace.py" "$ROOT/scripts/prepare_core_app_audit.py" "$ROOT/scripts/native_core_candidates/core_app_replay.h" "$ROOT/scripts/native_core_candidates/core_benchmark_input.h" "$ROOT/scripts/native_libretro_vulkan/librashader.h" "$ROOT/scripts/native_libretro_vulkan/vulkanslangpipeline.h" "$ROOT/scripts/native_libretro_vulkan/vulkanslangpipeline.cpp" "$ROOT/scripts/native_libretro_vulkan/vulkanslanggeometry.h" "$ROOT/scripts/native_libretro_vulkan/vulkanslanggraphbudget.h" "$ROOT/scripts/native_rewind/rewindbuffer.h" "$ROOT/scripts/native_rewind/rewindbuffer.cpp" "$ROOT/scripts/native_rewind/rewindtimeline.h" "$ROOT/scripts/native_rewind/rewindcapture.h") | git hash-object --stdin)"
audit_mode="${CORE_APP_AUDIT:-0}"
[[ "$audit_mode" == 0 || "$audit_mode" == 1 ]] || fail "CORE_APP_AUDIT must be 0 or 1"
marker="$COMMIT excluded=${EXCLUDED:-none} $patch_hash recursive audit=$audit_mode"
if [[ -f "$DEST/.ambient-libretrodroid" && "$(cat "$DEST/.ambient-libretrodroid")" == "$marker" ]] &&
    cmp -s "$ROOT/native/vulkan/ordinary_image_memory.h" "$DEST/src/main/cpp/vulkan/ordinary_image_memory.h" &&
    cmp -s "$ROOT/native/vulkan/sync_file_semaphore.h" "$DEST/src/main/cpp/vulkan/sync_file_semaphore.h"; then
    log "LibretroDroid $COMMIT already prepared"
    exit 0
fi

# Parse every patch before downloading the pinned upstream tree. This catches
# malformed headers and hunk counts independently of source context; the real
# git apply below remains the authoritative source-compatibility check.
for patch in "$PATCHES"/*.patch; do
    [[ -f "$patch" ]] || continue
    (cd "$PATCHES" && git apply --numstat "$patch" >/dev/null) \
        || fail "Malformed patch $(basename "$patch")"
done

log "Fetching LibretroDroid $COMMIT"
remove_dir "$WORK"
mkdir -p "$WORK"
git -C "$WORK" init -q
git -C "$WORK" remote add origin "$REPO"
git -C "$WORK" sparse-checkout set --no-cone /.gitmodules /libretrodroid/
git -C "$WORK" fetch -q --depth 1 origin "$COMMIT"
git -C "$WORK" checkout -q FETCH_HEAD
[[ "$(git -C "$WORK" rev-parse HEAD)" == "$COMMIT" ]] || fail "Fetched commit does not match the pin"
# Upstream features Ambient TV does not ship are taken out again (newest first), before any
# Ambient TV patch: each is fetched with its parent and its module diff applied in reverse.
# Submodule gitlinks they add (glslang, SPIRV-Cross) are never initialised.
IFS=',' read -r -a excluded_commits <<< "$EXCLUDED"
for excluded in "${excluded_commits[@]}"; do
    [[ "$excluded" =~ ^[0-9a-f]{40}$ ]] || fail "LIBRETRODROID_EXCLUDED_COMMITS needs full commit hashes: $excluded"
    log "Excluding upstream LibretroDroid commit ${excluded:0:9}"
    git -C "$WORK" fetch -q --depth 2 origin "$excluded"
    git -C "$WORK" diff --ignore-submodules=all --binary "$excluded^" "$excluded" -- libretrodroid/ \
        | git -C "$WORK" apply -R --whitespace=nowarn \
        || fail "Upstream commit ${excluded:0:9} cannot be excluded from $COMMIT (a later commit builds on it)"
    # Their submodule folders stay empty; drop them so nothing reads them as sources.
    git -C "$WORK" diff --name-only --diff-filter=A "$excluded^" "$excluded" -- libretrodroid/ | while read -r added; do
        if [[ -d "$WORK/$added" && -z "$(ls -A "$WORK/$added")" ]]; then rmdir "$WORK/$added"; fi
    done
done
# Only the module's own submodules, at the commit's gitlinks.
git -C "$WORK" submodule update --init --recursive --depth 1 \
    libretrodroid/src/main/cpp/rcheevos libretrodroid/src/main/cpp/libadrenotools
# About shows the rcheevos pin; keep it true to what is built.
rcheevos_actual="$(git -C "$WORK" rev-parse HEAD:libretrodroid/src/main/cpp/rcheevos)"
[[ "$rcheevos_actual" == "$(external_version LIBRETRODROID_RCHEEVOS_COMMIT)" ]] \
    || fail "rcheevos is at $rcheevos_actual; update LIBRETRODROID_RCHEEVOS_COMMIT/_VERSION in $EXTERNAL_VERSIONS"

remove_dir "$DEST"
mkdir -p "$(dirname "$DEST")"
cp -a "$WORK/libretrodroid" "$DEST"
remove_dir "$WORK"
find "$DEST" -name .git -prune -exec rm -rf {} +

for patch in "$PATCHES"/*.patch; do
    [[ -f "$patch" ]] || continue
    log "Applying $(basename "$patch")"
    # Ceiling dir: inside the app repo, git apply would otherwise silently skip every path.
    (cd "$DEST" && GIT_CEILING_DIRECTORIES="$(dirname "$DEST")" git apply --whitespace=nowarn "$patch") \
        || fail "Patch $(basename "$patch") does not apply"
done
python3 "$ROOT/scripts/patch_libretrodroid_module_loader.py" "$DEST/src/main/java/com/swordfish/libretrodroid/LibretroDroid.java" \
    || fail "LibretroDroid module loader patch failed"
# Match core-call boundaries after all source patches, independent of neighboring hunks.
python3 -E "$ROOT/scripts/instrument_libretro_trace.py" "$DEST/src/main/cpp/libretrodroid.cpp" \
    || fail "Native core tracing layout changed"
if [[ "$audit_mode" == 1 ]]; then
    cp "$ROOT/scripts/native_core_candidates/core_app_replay.h" "$DEST/src/main/cpp/core_app_replay.h"
    cp "$ROOT/scripts/native_core_candidates/core_benchmark_input.h" "$DEST/src/main/cpp/core_benchmark_input.h"
    python3 -E "$ROOT/scripts/prepare_core_app_audit.py" "$DEST/src/main/cpp" || fail "Native app audit layout changed"
fi
# The Vulkan Slang helper is authored in this repository, separate from the pinned
# upstream frontend sources. Copy AFTER applying the pinned patches so CMake sees the
# exact audited header and C++ implementation with matching ABI and GPL licensing.
# Shared ordinary-memory selector used by VLC and the gaming Vulkan normalizer.
cp "$ROOT/native/vulkan/ordinary_image_memory.h" "$DEST/src/main/cpp/vulkan/ordinary_image_memory.h"
cp "$ROOT/native/vulkan/sync_file_semaphore.h" "$DEST/src/main/cpp/vulkan/sync_file_semaphore.h"
cp "$ROOT/scripts/native_libretro_vulkan/librashader.h" "$DEST/src/main/cpp/vulkan/librashader.h"
cp "$ROOT/scripts/native_libretro_vulkan/vulkanslangpipeline.h" "$DEST/src/main/cpp/vulkan/vulkanslangpipeline.h"
cp "$ROOT/scripts/native_libretro_vulkan/vulkanslangpipeline.cpp" "$DEST/src/main/cpp/vulkan/vulkanslangpipeline.cpp"
cp "$ROOT/scripts/native_libretro_vulkan/vulkanslanggeometry.h" "$DEST/src/main/cpp/vulkan/vulkanslanggeometry.h"
cp "$ROOT/scripts/native_libretro_vulkan/vulkanslanggraphbudget.h" "$DEST/src/main/cpp/vulkan/vulkanslanggraphbudget.h"
# Keep the host-tested compressed history implementation identical to Android's.
# This replaces the upstream full-state ring without another runtime dependency.
cp "$ROOT/scripts/native_rewind/rewindbuffer.h" "$DEST/src/main/cpp/rewindbuffer.h"
cp "$ROOT/scripts/native_rewind/rewindbuffer.cpp" "$DEST/src/main/cpp/rewindbuffer.cpp"
cp "$ROOT/scripts/native_rewind/rewindtimeline.h" "$DEST/src/main/cpp/rewindtimeline.h"
cp "$ROOT/scripts/native_rewind/rewindcapture.h" "$DEST/src/main/cpp/rewindcapture.h"

grep -q "RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:" "$DEST/src/main/cpp/environment.cpp" \
    || fail "Core options patch missing after apply"
# Libretro's implicit source format is 0RGB1555, not RGB565. Verify both
# initial and post-core reset defaults before marking the patched source ready.
grep -Fxq '    int pixelFormat = RETRO_PIXEL_FORMAT_0RGB1555;' "$DEST/src/main/cpp/environment.h" || fail "Libretro implicit pixel format must be 0RGB1555"
grep -Fxq '    pixelFormat = RETRO_PIXEL_FORMAT_0RGB1555;' "$DEST/src/main/cpp/environment.cpp" || fail "Libretro pixel format reset must restore 0RGB1555"
echo "$marker" > "$DEST/.ambient-libretrodroid"
log "LibretroDroid ready in third_party/libretrodroid"
