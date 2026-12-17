#!/usr/bin/env bash
# Vulkan-enabled VLC 4 / JNI build. Isolated from the stable Maven LibVLC artifact.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# Normal builds include all native modules. Explicit experimental CI builds
# remain isolated unless the caller deliberately requests installation.
EXPERIMENTAL_AHB="${VLC_EXPERIMENTAL_AHB:-1}"
[[ "$EXPERIMENTAL_AHB" == 0 || "$EXPERIMENTAL_AHB" == 1 ]] || { echo "Invalid VLC_EXPERIMENTAL_AHB" >&2; exit 1; }
if [[ -v VLC_EXPERIMENTAL_AHB && "$EXPERIMENTAL_AHB" == 1 ]]; then
    INSTALL_APP="${VLC_INSTALL_APP:-0}"
else
    INSTALL_APP="${VLC_INSTALL_APP:-1}"
fi
[[ "$INSTALL_APP" == 0 || "$INSTALL_APP" == 1 ]] || { echo "Invalid VLC_INSTALL_APP" >&2; exit 1; }
# Include pins, build flags and both patch sets in the per-ABI cache identity.
if [[ "${1:-}" == "--hash" ]]; then
    (cd "$ROOT"; sha256sum gradle/external-versions.properties scripts/build_vlc_vulkan.sh scripts/vlc_module_policy.py scripts/vlc_ccache_compiler.sh native/vlc-aar/patches/*.patch native/vlc-aar/jni-patches/*.patch
        sha256sum native/ambientmpv/patches/ffmpeg-image-copy-packed.patch
        sha256sum scripts/prepare_mpv_fel_libplacebo.py
        sha256sum scripts/vlc_runtime_receipt.py scripts/check_elf_page_alignment.py
        # The native module loader seam is patched into the Java bindings.
        sha256sum scripts/patch_vlc_module_loader.py
        bash scripts/prepare_svp_sources.sh --hash vlc
        sha256sum native/vlc-aar/build.gradle.kts native/vlc-aar/settings.gradle.kts native/vlc-aar/consumer-rules.pro gradle/libs.versions.toml gradle/wrapper/gradle-wrapper.properties gradle/wrapper/gradle-wrapper.jar gradle.properties
        if [[ "$EXPERIMENTAL_AHB" == 1 ]]; then
            sha256sum scripts/prepare_vlc_ahb_experimental.sh native/vulkan/ordinary_image_memory.h native/vulkan/sync_file_semaphore.h
            # Native staging consumes headers, C/C++ sources, shaders and patches.
            # Host-only tests/reference documents must not invalidate an AAR.
            find native/vlc-aar/experimental -type f \
                \( -name '*.h' -o -name '*.c' -o -name '*.cpp' -o -name '*.vert' -o -name '*.frag' -o -name '*.patch' \) \
                ! -name 'test_*' ! -name 'export_*' ! -name 'extract_profile7_audit.c' \
                -print0 | sort -z | xargs -0 sha256sum
        fi
    ) | sha256sum | cut -d ' ' -f1
    exit 0
fi
# Build-tool identity is separate from the source fingerprint so emulator
# jobs can validate source provenance without installing a compiler.
if [[ "${1:-}" == "--toolchain-hash" ]]; then
    ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$HOME/Android/Sdk/ndk/30.0.16248370}}"
    (
        uname -srm
        [[ ! -r /etc/os-release ]] || cat /etc/os-release
        [[ ! -r "$ndk/source.properties" ]] || cat "$ndk/source.properties"
        for tool in cc c++ ld ar ranlib cmake ninja meson rustc cargo rustup java python3 pkg-config make autoconf automake autopoint gettext libtool glslc glslangValidator nasm yasm bison flex ccache; do
            printf '%s\n' "$tool"
            if command -v "$tool" >/dev/null; then "$tool" --version 2>&1 || true; else echo missing; fi
        done
        # Include the actual NDK binaries (clang may be a symlink), the
        # NDK shader compiler and SDK package revisions used for packaging.
        for path in "$ndk"/toolchains/llvm/prebuilt/*/bin/{clang,ld.lld,llvm-ar,llvm-strip} "$ndk"/shader-tools/*/glslc; do
            if [[ -f "$path" ]]; then
                printf '%s ' "${path##*/}"
                sha256sum "$path" | cut -d ' ' -f1
            fi
        done
        sdk="${ANDROID_HOME:-${ndk%/ndk/*}}"
        for path in "$sdk"/platforms/android-37*/source.properties "$sdk"/build-tools/37*/source.properties; do
            if [[ -f "$path" ]]; then printf '%s\n' "${path#"$sdk"/}"; cat "$path"; fi
        done
        # These values are hashed locally; do not print their contents into CI.
        for key in CFLAGS CXXFLAGS CPPFLAGS LDFLAGS RUSTFLAGS CARGO_ENCODED_RUSTFLAGS CC CXX AR LD PKG_CONFIG_PATH PKG_CONFIG_LIBDIR SOURCE_DATE_EPOCH; do
            printf '%s=%s\n' "$key" "${!key-}"
        done
        printf 'abi=%s\nexperimental=%s\n' "${VLC_VULKAN_ABIS:-arm64-v8a armeabi-v7a x86 x86_64}" "$EXPERIMENTAL_AHB"
    ) | sha256sum | cut -d ' ' -f1
    exit 0
fi
SOURCE_HASH="$(VLC_EXPERIMENTAL_AHB="$EXPERIMENTAL_AHB" bash "$0" --hash)"
TOOLCHAIN_HASH="$(VLC_EXPERIMENTAL_AHB="$EXPERIMENTAL_AHB" bash "$0" --toolchain-hash)"
# The output AAR is shared by all VLC build identities, so serialize the
# full build, including explicit VLC_BUILD_ROOT and CI packaging.
mkdir -p "$ROOT/.native"
[[ ! -L "$ROOT/.native/vlc-build.lock" ]] || { echo "Invalid VLC cache lock" >&2; exit 1; }
exec {VLC_CACHE_LOCK_FD}>>"$ROOT/.native/vlc-build.lock"
flock -x "$VLC_CACHE_LOCK_FD"
# A native-link receipt is opt-in and is never an AAR success marker.
if [[ -n "${VLC_NATIVE_LINK_RECEIPT:-}" ]]; then
    [[ "$EXPERIMENTAL_AHB" == 1 ]] || { echo "Native-link receipt requires experimental build" >&2; exit 1; }
    rm -f -- "$VLC_NATIVE_LINK_RECEIPT"
fi
if [[ "$EXPERIMENTAL_AHB" == 1 ]]; then
    JNI="${VLC_BUILD_ROOT:-$ROOT/.native/libvlcjni-ahb-experimental-${SOURCE_HASH:0:16}-${TOOLCHAIN_HASH:0:16}}"
    # Never reuse a legacy build tree; installation is separately controlled.
    if [[ -d "$JNI/vlc/.git" && ! -f "$JNI/vlc/.ambient-ahb-experimental" ]]; then
        echo "Refusing to use unmarked VLC tree for AHB experiment" >&2
        exit 1
    fi
else
    JNI="${VLC_BUILD_ROOT:-$ROOT/.native/libvlcjni-${SOURCE_HASH:0:16}-${TOOLCHAIN_HASH:0:16}}"
    [[ ! -f "$JNI/vlc/.ambient-ahb-experimental" ]] ||
        { echo "Refusing experimental tree for production VLC" >&2; exit 1; }
fi
if [[ -f "$JNI/.ambient-source-hash" && "$(<"$JNI/.ambient-source-hash")" != "$SOURCE_HASH" ]]; then
    echo "VLC build root contains a different source series; use a fresh VLC_BUILD_ROOT" >&2
    exit 1
fi
if [[ -f "$JNI/.ambient-toolchain-hash" && "$(<"$JNI/.ambient-toolchain-hash")" != "$TOOLCHAIN_HASH" ]]; then
    echo "VLC build root contains a different toolchain; use a fresh VLC_BUILD_ROOT" >&2
    exit 1
fi
# Remember explicit roots that happen to use a managed-looking name, before
# cloning into them. Later default builds must not evict caller-owned trees.
if [[ -n "${VLC_BUILD_ROOT:-}" && ! -L "$ROOT/.native" ]]; then
    python3 "$ROOT/scripts/native_cache.py" protect --root "$ROOT/.native" \
        --active "$JNI" --lock-fd "$VLC_CACHE_LOCK_FD"
fi
# CI may consume native trees after this script returns. Explicit custom
# roots are caller-owned, and are never automatically pruned.
manage_native_cache() {
    [[ -z "${CI:-}" && -z "${VLC_BUILD_ROOT:-}" && "${AMBIENT_NATIVE_CACHE_AUTO:-1}" == 1 ]] || return 0
    [[ ! -L "$JNI" ]] || return 0
    python3 "$ROOT/scripts/native_cache.py" prune --root "$ROOT/.native" \
        --active "$JNI" --lock-fd "$VLC_CACHE_LOCK_FD" ||
        echo "Warning: native cache maintenance skipped" >&2
}
mark_native_cache_used() {
    if [[ -z "${VLC_BUILD_ROOT:-}" && -d "$JNI" && ! -L "$JNI" && ! -L "$JNI/.ambient-cache-last-used" ]]; then
        touch "$JNI/.ambient-cache-last-used" || echo "Warning: cache timestamp not updated" >&2
    fi
}
manage_download_cache() {
    [[ -z "${CI:-}" && -z "${VLC_BUILD_ROOT:-}" && "${AMBIENT_NATIVE_CACHE_AUTO:-1}" == 1 &&
       "${AMBIENT_NATIVE_DOWNLOAD_CACHE:-1}" == 1 && ! -L "$JNI" ]] || return 0
    python3 "$ROOT/scripts/vlc_download_cache.py" "$1" --root "$ROOT/.native" \
        --active "$JNI" --lock-fd "$VLC_CACHE_LOCK_FD" ||
        echo "Warning: verified VLC download cache skipped" >&2
}
mark_native_cache_used
manage_native_cache
export ANDROID_NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-$HOME/Android/Sdk/ndk/30.0.16248370}}"
export MAKEFLAGS="-j${NATIVE_JOBS:-8}"
# Reuse compiler objects between source-keyed local trees. The existing
# wrapper validates the compiler and inputs and bounds each component.
if [[ -z "${CI:-}" && -z "${VLC_BUILD_ROOT:-}" && ! -v AMBIENT_VLC_CCACHE_ROOT &&
      "${AMBIENT_NATIVE_CACHE_AUTO:-1}" == 1 ]] && command -v ccache >/dev/null; then
    export AMBIENT_VLC_CCACHE_ROOT="$ROOT/.native/vlc-ccache"
fi
if [[ -n "${AMBIENT_VLC_CCACHE_ROOT:-}" ]]; then
    command -v ccache >/dev/null
    export AMBIENT_VLC_CCACHE_ROOT="$(mkdir -p "$AMBIENT_VLC_CCACHE_ROOT"; cd "$AMBIENT_VLC_CCACHE_ROOT"; pwd)"
    export AMBIENT_VLC_COMPILER_WRAPPER="$AMBIENT_VLC_CCACHE_ROOT/bin"
    mkdir -p "$AMBIENT_VLC_COMPILER_WRAPPER"
    for name in clang clang++ ndk-ccache; do
        ln -sfn "$ROOT/scripts/vlc_ccache_compiler.sh" "$AMBIENT_VLC_COMPILER_WRAPPER/$name"
    done
    export NDK_CCACHE="$AMBIENT_VLC_COMPILER_WRAPPER/ndk-ccache"
fi
export PKG_CONFIG_IGNORE_CONFLICTS=1
JNI_REF=a8d53a9151d7e4a9a5dfd0a5eb1cd92669afdc21
VLC_REF=c84ef1eda4f14f8b57a5b266b51c843cf51ed28b
if [[ ! -d "$JNI/.git" ]]; then
    git clone --no-checkout https://code.videolan.org/videolan/libvlcjni.git "$JNI"
    git -C "$JNI" checkout --detach "$JNI_REF"
fi
if [[ ! -d "$JNI/vlc/.git" ]]; then
    git clone --no-checkout https://code.videolan.org/videolan/vlc.git "$JNI/vlc"
    git -C "$JNI/vlc" checkout --detach "$VLC_REF"
    if [[ "$EXPERIMENTAL_AHB" == 1 ]]; then touch "$JNI/vlc/.ambient-ahb-experimental"; fi
fi
[[ "$(git -C "$JNI" rev-parse HEAD)" == "$JNI_REF" ]] || { echo "Expected libvlcjni $JNI_REF" >&2; exit 1; }
[[ "$(git -C "$JNI/vlc" rev-parse HEAD)" == "$VLC_REF" ]] || { echo "Expected VLC $VLC_REF" >&2; exit 1; }
# A source-keyed stage is immutable. Verify the complete tracked diff and
# generated source inputs before reusing it; never undo another patch.
stage_signature() {
    (
        git -C "$JNI" diff --binary --ignore-submodules=all HEAD
        git -C "$JNI/vlc" diff --binary HEAD
        cd "$JNI/vlc"
        git ls-files --others --exclude-standard -z -- \
            modules/video_output/libplacebo modules/codec/omxil modules/demux/mp4 \
            modules/video_filter contrib/src/ffmpeg contrib/src/libplacebo |
            sort -z | xargs -0 -r sha256sum
    ) | sha256sum | cut -d ' ' -f1
}
if [[ -f "$JNI/.ambient-stage-signature" ]]; then
    [[ -f "$JNI/.ambient-source-hash" && -f "$JNI/.ambient-toolchain-hash" && "$(<"$JNI/.ambient-stage-signature")" == "$(stage_signature)" ]] ||
        { echo "VLC staged sources changed; use a fresh VLC_BUILD_ROOT" >&2; exit 1; }
else
    git -C "$JNI" diff --quiet --ignore-submodules=all HEAD &&
        git -C "$JNI/vlc" diff --quiet HEAD ||
        { echo "Unverified VLC build tree; use a fresh VLC_BUILD_ROOT" >&2; exit 1; }
# Keep JNI return types in sync with this revision's Java wrapper.
for patch in "$ROOT"/native/vlc-aar/jni-patches/*.patch; do
    if git -C "$JNI" apply --check "$patch" 2>/dev/null; then
        git -C "$JNI" apply "$patch"
    else
        git -C "$JNI" apply --reverse --check "$patch"
    fi
done
python3 "$ROOT/scripts/patch_vlc_module_loader.py" "$JNI/libvlc/src/main/java" --jni-root "$JNI/libvlc/jni"
bash "$ROOT/scripts/prepare_svp_sources.sh" vlc "$JNI/vlc"
for patch in "$JNI"/libvlc/patches/*.patch; do
    if git -C "$JNI/vlc" apply --check "$patch" 2>/dev/null; then
        git -C "$JNI/vlc" apply "$patch"
    else
        git -C "$JNI/vlc" apply --reverse --check "$patch"
    fi
done
# Never reset a single file to recover a conflicting patch: multiple patches
# can own the same file. A source-keyed checkout is rebuilt as a whole;
# an explicitly supplied incompatible checkout fails without losing changes.
apply_vlc_patch() {
    local patch=$1
    if git -C "$JNI/vlc" apply --check "$patch" 2>/dev/null; then
        git -C "$JNI/vlc" apply "$patch"
    elif ! git -C "$JNI/vlc" apply --reverse --check "$patch" 2>/dev/null; then
        echo "VLC patch series conflict: $patch; use a fresh VLC_BUILD_ROOT" >&2
        return 1
    fi
}
for patch in "$ROOT"/native/vlc-aar/patches/*.patch; do
    apply_vlc_patch "$patch"
done
if [[ "$EXPERIMENTAL_AHB" == 1 ]]; then
    bash "$ROOT/scripts/prepare_vlc_ahb_experimental.sh" "$JNI/vlc"
    python3 "$ROOT/scripts/prepare_svp_vlc_hdr_bridge.py" "$JNI/vlc"
    for patch in "$ROOT"/native/vlc-aar/experimental/jni-patches/*.patch; do
        if git -C "$JNI" apply --check "$patch" 2>/dev/null; then
            git -C "$JNI" apply "$patch"
        else
            git -C "$JNI" apply --reverse --check "$patch"
        fi
    done
fi
# Use the same pinned FFmpeg commit as MPV (FFMPEG_REF/FFMPEG_COMMIT). The patch selects VLC's native
# Git archive + githash verification path so the source is commit-verified.
ffmpeg_commit="$(sed -n 's/^FFMPEG_COMMIT=//p' "$ROOT/gradle/external-versions.properties")"
[[ "$ffmpeg_commit" =~ ^[0-9a-f]{40}$ ]] || { echo 'Invalid FFmpeg commit' >&2; exit 1; }
sed -i "s/^FFMPEG_HASH=.*/FFMPEG_HASH=$ffmpeg_commit/" "$JNI/vlc/contrib/src/ffmpeg/rules.mak"
# Fetch from the official GitHub mirror like MPV (code.ffmpeg.org has outages); check_githash
# still verifies the pinned commit, so the source is identical.
ffmpeg_giturl="${AMBIENT_FFMPEG_GITURL:-https://github.com/FFmpeg/FFmpeg.git}"
grep -q '^FFMPEG_GITURL := ' "$JNI/vlc/contrib/src/ffmpeg/rules.mak" || { echo 'FFMPEG_GITURL not found in VLC ffmpeg rules' >&2; exit 1; }
sed -i "s|^FFMPEG_GITURL := .*|FFMPEG_GITURL := $ffmpeg_giturl|" "$JNI/vlc/contrib/src/ffmpeg/rules.mak"
# download_git fetches release/<major.minor>; derive it from the pinned tag (n9.1 -> 9.1, rev 0).
ffmpeg_ref="$(sed -n 's/^FFMPEG_REF=//p' "$ROOT/gradle/external-versions.properties")"
[[ "$ffmpeg_ref" =~ ^n([0-9]+\.[0-9]+)(\.([0-9]+))?$ ]] || { echo "Invalid FFmpeg ref: $ffmpeg_ref" >&2; exit 1; }
sed -i -e "s/^FFMPEG_MAJVERSION := .*/FFMPEG_MAJVERSION := ${BASH_REMATCH[1]}/" \
       -e "s/^FFMPEG_REVISION := .*/FFMPEG_REVISION := ${BASH_REMATCH[3]:-0}/" \
       "$JNI/vlc/contrib/src/ffmpeg/rules.mak"
# Both renderers use exactly the same pinned upstream optimization.
cp "$ROOT/native/ambientmpv/patches/ffmpeg-image-copy-packed.patch" "$JNI/vlc/contrib/src/ffmpeg/ambient-image-copy-packed.patch"
python3 - "$JNI/vlc/contrib/src/ffmpeg/rules.mak" <<'PY'
import pathlib, sys
p = pathlib.Path(sys.argv[1])
s = p.read_text()
anchor = "\t$(APPLY) $(SRC)/ffmpeg/0010-restore-v308-v408-v410-decoders.patch\n"
line = "\t$(APPLY) $(SRC)/ffmpeg/ambient-image-copy-packed.patch\n"
if s.count(anchor) != 1 or s.count(line) > 1:
    raise SystemExit("Unexpected pinned FFmpeg contrib patch recipe")
if line not in s:
    p.write_text(s.replace(anchor, anchor + line))
PY
# Reuse the same bounded GLES vertex-upload cache as MPV in both VLC build modes.
python3 "$ROOT/scripts/prepare_mpv_fel_libplacebo.py" --stage-vlc-vertex-cache "$JNI/vlc/contrib/src/libplacebo"
# The app minimum is API 29. Vulkan's system loader is available from API 24.
sed -i 's/ANDROID_API=21/ANDROID_API=29/' "$JNI"/buildsystem/{compile-libvlc,build-libvlc,build-libvlcjni}.sh
perl -i -pe 's/\[ "\$REL" != 29 \](?: && \[ "\$REL" != 30 \])*/[ "\$REL" != 29 ] && [ "\$REL" != 30 ]/' "$JNI"/buildsystem/{compile-libvlc,build-libvlc,build-libvlcjni}.sh
# Playback-only build: libvlcjni enables some features explicitly after EXTRA_PARAMS.
python3 "$ROOT/scripts/vlc_module_policy.py" rewrite "$JNI/buildsystem"
# Android ships the loader but no pkg-config description. Supply it to contrib + VLC.
if ! grep -qi 'pkgconfig vulkan' "$JNI/buildsystem/build-libvlc.sh"; then
    sed -i '/avlc_gen_pc_file $VLC_CONTRIB_OUT_DIR\/lib\/pkgconfig GLESv2 2/a\avlc_gen_pc_file $VLC_CONTRIB_OUT_DIR/lib/pkgconfig vulkan 1.4.0' "$JNI/buildsystem/build-libvlc.sh"
fi
sed -i 's/PC_LIBS="-lvulkan" avlc_gen_pc_file \(.*\) Vulkan 1.4.0/avlc_gen_pc_file \1 vulkan 1.4.0/' "$JNI/buildsystem/build-libvlc.sh"
# Fontconfig is used for font selection, not translated UI. Avoid a second libintl
# runtime in the static Android link (the VLC Android UI owns translations).
sed -i 's/FONTCONFIG_CONF := --enable-libxml2/FONTCONFIG_CONF := --disable-nls --enable-libxml2/' "$JNI/vlc/contrib/src/fontconfig/rules.mak"
# Android has no V4L capture or pthread cancellation; keep DVB/teletext decoding.
sed -i 's/--disable-dvb --disable-bktr/--disable-v4l --disable-dvb --disable-bktr/' "$JNI/vlc/contrib/src/zvbi/rules.mak"
# API 29 provides both large-file calls. Older FLAC CMake probes mis-detect them
# with NDK 30's 32-bit FILE_OFFSET_BITS redirects and then redefine stdio symbols.
sed -i 's/^FLAC_CONF = \\/FLAC_CONF = -DHAVE_FSEEKO=1 -DHAVE_FTELLO=1 \\/' "$JNI/vlc/contrib/src/flac/rules.mak"
# Existing contrib trees can contain gettext locale wrappers; clean Android
# contrib builds do not need libintl. Link it only when this ABI supplies it.
if ! grep -q 'wildcard.*libintl.a' "$JNI/libvlc/jni/libvlc.mk"; then
    sed -i 's/-lintl //g; s/    -ldl -lm -llog /    $(if $(wildcard $(VLC_CONTRIB)\/lib\/libintl.a),-lintl) -ldl -lm -llog /' "$JNI/libvlc/jni/libvlc.mk"
fi
# Keep the visualizer used by the app (upstream's minimal Android build omits it).
sed -i '/^[[:space:]]*visual$/d' "$JNI/buildsystem/build-libvlc.sh"
# The linked seek audit uses VLC's real headless window/display modules.
# Upstream builds their archives but excludes both from the static Android link.
if [[ "$EXPERIMENTAL_AHB" == 1 ]]; then
    sed -i '/^[[:space:]]*\.dummy[[:space:]]*$/d' "$JNI/buildsystem/build-libvlc.sh"
fi
# Upstream's probe used `which` as a standalone command under set -e.
perl -0777 -i -pe 's/which autopoint >\/dev\/null\nif \[ ! \$\? -eq 0 \];then/if ! command -v autopoint >\/dev\/null; then/' "$JNI/buildsystem/build-libvlc.sh"
perl -i -pe 's/find \$1 -name \x27\$2\x27/find "\$1" -name "\$2"/' "$JNI/buildsystem/build-libvlc.sh"
# Route direct NDK clang paths through opt-in per-library compiler caches.
# Leave upstream tool names and flags unchanged when no cache is configured.
python3 - "$JNI/buildsystem/build-libvlc.sh" <<'PY'
import pathlib, sys
p = pathlib.Path(sys.argv[1])
s = p.read_text()
anchor = 'CROSS_CLANG=${NDK_TOOLCHAIN_PATH}/${CLANG_PREFIX}${ANDROID_API}-clang\n'
assert s.count(anchor) == 1
p.write_text(s.replace(anchor, anchor + '''
if [ -n "${AMBIENT_VLC_COMPILER_WRAPPER:-}" ]; then
    export AMBIENT_VLC_REAL_CLANG="$CROSS_CLANG"
    CROSS_CLANG="$AMBIENT_VLC_COMPILER_WRAPPER/clang"
fi
'''))
PY
    stage_signature > "$JNI/.ambient-stage-signature"
    printf '%s\n' "$SOURCE_HASH" > "$JNI/.ambient-source-hash"
    printf '%s\n' "$TOOLCHAIN_HASH" > "$JNI/.ambient-toolchain-hash"
fi
# Seed only after staging the exact pinned contrib checksum manifests.
manage_download_cache seed
# Playback-only LibVLC: no stream output/encoders/Chromecast, Lua, discovery, SMB/NFS/SFTP,
# archives, DVD/Blu-ray or RIST (see scripts/vlc_module_policy.py). Checked after linking.
vlc_disabled_features="$(python3 "$ROOT/scripts/vlc_module_policy.py" flags)"
[[ -n "$vlc_disabled_features" ]] || { echo "Missing VLC feature policy" >&2; exit 1; }
export EXTRA_PARAMS="--enable-vulkan --enable-libplacebo $vlc_disabled_features"
export PATH="$JNI/vlc/extras/tools/build/bin:$PATH"
# Some distributions install gettext without autopoint. Only its generated shell
# scripts/data are needed; avoid building an unrelated host gettext runtime.
if ! command -v autopoint >/dev/null; then
    (cd "$JNI/vlc/extras/tools"; ./bootstrap; make gettext)
    (cd "$JNI/vlc/extras/tools/gettext"; ./configure --prefix="$JNI/vlc/extras/tools/build" --disable-java --disable-csharp)
    make -C "$JNI/vlc/extras/tools/gettext/gettext-tools/misc" install-exec-am install-data-am
fi
for abi in ${VLC_VULKAN_ABIS:-arm64-v8a armeabi-v7a x86 x86_64}; do
    env -u DEBUG "$JNI/buildsystem/compile-libvlc.sh" -a "$abi" --release
done
# libvlcjni links every plugin archive of the install tree: verify the linked set.
shopt -s nullglob
vlc_plugin_dirs=("$JNI"/vlc/build-android-*/install/lib/vlc/plugins)
shopt -u nullglob
(( ${#vlc_plugin_dirs[@]} > 0 )) || { echo "No VLC plugin install tree under $JNI/vlc" >&2; exit 1; }
python3 "$ROOT/scripts/vlc_module_policy.py" check "${vlc_plugin_dirs[@]}"
# Record native linkage only after every requested ABI has succeeded.
if [[ -n "${VLC_NATIVE_LINK_RECEIPT:-}" ]]; then
    receipt_tmp="$(mktemp)"
    {
        printf 'source_hash=%s\ntoolchain_hash=%s\n' "$SOURCE_HASH" "$TOOLCHAIN_HASH"
        printf 'ambient_head=%s\n' "$(git -C "$ROOT" rev-parse HEAD)"
        printf 'jni_ref=%s\nvlc_ref=%s\n' "$JNI_REF" "$VLC_REF"
        for abi in ${VLC_VULKAN_ABIS:-arm64-v8a armeabi-v7a x86 x86_64}; do
            (
                cd "$JNI/libvlc/jni/libs/$abi"
                test -s libvlc.so && test -s libvlcjni.so || exit 1
                printf 'abi=%s\n' "$abi"
                sha256sum libvlc.so libvlcjni.so
            ) || { rm -f "$receipt_tmp"; exit 1; }
        done
    } > "$receipt_tmp"
    mkdir -p "$(dirname "$VLC_NATIVE_LINK_RECEIPT")"
    mv "$receipt_tmp" "$VLC_NATIVE_LINK_RECEIPT"
fi
# Build the Java wrapper from this exact JNI revision, never mix VLC 3 Java with VLC 4 JNI.
# A transient repository rate limit must not discard a completed native build.
# Retry only explicit HTTP 429/503 responses, never compiler/configuration failures.
package_log="$(mktemp)"
package_status=0
for attempt in 1 2 3 4; do
    if env -u ANDROID_SDK_ROOT ANDROID_HOME="${ANDROID_NDK%/ndk/*}" "$ROOT/gradlew" -p "$ROOT/native/vlc-aar" assembleRelease -PVLC_SOURCE="$JNI" --console=plain 2>&1 | tee "$package_log"; then
        package_status=0
        break
    else
        package_status=${PIPESTATUS[0]}
        [[ "$package_status" != 0 ]] || package_status=1
    fi
    if [[ "$attempt" == 4 ]] || ! grep -Eq 'Received status code (429|503)( |:|$)' "$package_log"; then
        break
    fi
    delay=$((attempt * 30))
    echo "Temporary Maven rate limit/service failure; retrying AAR packaging in ${delay}s (attempt $((attempt+1))/4)" >&2
    sleep "$delay"
done
rm -f "$package_log"
if [[ "$package_status" != 0 ]]; then
    exit "$package_status"
fi
aar="$ROOT/native/vlc-aar/build/outputs/aar/libvlc-vulkan-release.aar"
if [[ "$EXPERIMENTAL_AHB" == 1 ]]; then
    # Embed an artifact capability marker. Old or Maven AARs must never
    # advertise native options that are not compiled into their libraries.
    python3 - "$aar" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "a", compression=zipfile.ZIP_DEFLATED) as z:
    name = "assets/ambient-vlc-extended-v1"
    if name not in z.namelist():
        z.writestr(name, "AHB DOVI FEL HDR10PLUS\n")
    svp = "assets/ambient-vlc-svp-hdr-v1"
    if svp not in z.namelist():
        z.writestr(svp, "SVP HDR10PLUS FEL SCENE 1\n")
PY
    mkdir -p "$ROOT/native/vlc-aar/build/experimental"
    cp "$aar" "$ROOT/native/vlc-aar/build/experimental/libvlc-vulkan-ahb-experimental.aar"
    if [[ -n "${VLC_NATIVE_LINK_RECEIPT:-}" ]]; then
        printf 'aar_sha256=%s\n' "$(sha256sum "$aar" | cut -d ' ' -f1)" >> "$VLC_NATIVE_LINK_RECEIPT"
    fi
fi
if [[ "$INSTALL_APP" == 1 ]]; then
    # Verify exact linked ELF payloads and publish the digest receipt last.
    svp_hash="$(bash "$ROOT/scripts/prepare_svp_sources.sh" --hash vlc)"
    read -r -a requested_abis <<< "${VLC_VULKAN_ABIS:-arm64-v8a armeabi-v7a x86 x86_64}"
    python3 "$ROOT/scripts/vlc_runtime_receipt.py" publish "$ROOT/app/libs" \
        "$SOURCE_HASH" "$TOOLCHAIN_HASH" "$svp_hash" "$EXPERIMENTAL_AHB" "${requested_abis[@]}" \
        --aar "$aar" --linked "$JNI/libvlc/jni/libs"
    echo "Installed Vulkan-enabled LibVLC AAR (extended=$EXPERIMENTAL_AHB)"
else
    echo "Built isolated experimental AHB AAR; app/libs unchanged"
fi

manage_download_cache publish
mark_native_cache_used
manage_native_cache
