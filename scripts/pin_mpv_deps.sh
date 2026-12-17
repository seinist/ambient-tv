#!/usr/bin/env bash
# Pins the mpv-android dependencies that upstream include/download-deps.sh takes unpinned.
#
#   pin_mpv_deps.sh prefetch <buildscripts>
#       Before download-deps.sh: downloads the source tarballs its depinfo.sh names and checks
#       their SHA-256 (MPV_DEP_SHA256_<file>). download-deps.sh skips directories that exist.
#   pin_mpv_deps.sh verify <buildscripts>
#       Verify all cached archive receipts without downloading (standalone/offline builds).
#   pin_mpv_deps.sh retain <buildscripts>
#       Make sure every original source archive is kept in source-archives/ (corresponding
#       source of a module release): downloads and checks only the missing ones, without
#       touching the already built dependency trees. Used before ./build.sh full-release.
#   pin_mpv_deps.sh pin <buildscripts>
#       After download-deps.sh: moves the git dependencies it cloned from their default branch
#       (mpv, libplacebo, dav1d, libass) and the freetype2 tag to the pinned commits
#       (MPV_DEP_<NAME>_COMMIT).
#
# Pins live in gradle/external-versions.properties. A missing pin, a checksum mismatch or a
# commit that cannot be checked out stops the build instead of shipping unreviewed code.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
EXTERNAL_VERSIONS="$ROOT/gradle/external-versions.properties"
external_version() {
  # Pin keys contain dots and other literal filename characters, not regexes.
  awk -v key="$1=" 'index($0,key)==1 { value=substr($0,length(key)+1); n++ }
    END { if(n!=1) exit 1; print value }' "$EXTERNAL_VERSIONS"
}
fail() { echo "pin_mpv_deps: $*" >&2; exit 4; }

usage="usage: pin_mpv_deps.sh prefetch|verify|retain|pin <mpv-android buildscripts dir>"
MODE="${1:?$usage}"
BUILDSCRIPTS="${2:?$usage}"
DEPS="$BUILDSCRIPTS/deps"
[[ -f "$EXTERNAL_VERSIONS" ]] || fail "missing $EXTERNAL_VERSIONS"

fetch_tarball() (
  local dir="$1" url="$2" file expected actual target stage installed=0
  file="$(basename "$url")"
  expected="$(external_version "MPV_DEP_SHA256_$file")" || fail "missing or duplicate SHA-256 pin for $file"
  [[ "$expected" =~ ^[0-9a-f]{64}$ ]] || fail "missing or invalid SHA-256 pin for $file"
  target="$DEPS/$dir"
  if [[ "$MODE" == retain ]]; then
    local retained="$BUILDSCRIPTS/source-archives/$file"
    if [[ -f "$retained" && ! -L "$retained" && "$(sha256sum "$retained" | cut -d ' ' -f1)" == "$expected" ]]; then
      return 0
    fi
    mkdir -p "$BUILDSCRIPTS/source-archives"
    echo "Fetching original source archive $file"
    curl -fsSL --retry 6 --retry-delay 5 --retry-all-errors --connect-timeout 20 "$url" -o "$retained.tmp"
    actual="$(sha256sum "$retained.tmp" | cut -d ' ' -f1)"
    if [[ "$actual" != "$expected" ]]; then rm -f -- "$retained.tmp"; fail "checksum mismatch for $file: expected $expected, got $actual"; fi
    mv -f -- "$retained.tmp" "$retained"
    return 0
  fi
  if [[ -L "$target" || ( -e "$target" && ! -d "$target" ) ]]; then
    fail "invalid dependency directory: $target"
  fi
  # A receipt records the verified source archive, not the current contents
  # of the (intentionally patched/built) source tree. Old unmarked trees must
  # be refreshed once; a changed pin must never reuse the previous sources.
  if [[ -f "$target/.ambient-archive-sha256" && ! -L "$target/.ambient-archive-sha256" &&
        "$(<"$target/.ambient-archive-sha256")" == "$expected" ]]; then
    # System-module releases ship the exact original archives as corresponding source.
    if [[ "${MPV_RETAIN_SOURCE_ARCHIVES:-0}" == 1 ]]; then
      local retained="$BUILDSCRIPTS/source-archives/$file"
      [[ -f "$retained" && ! -L "$retained" ]] ||
        fail "missing original source archive for existing $dir; rebuild from a fresh dependency checkout"
      [[ "$(sha256sum "$retained" | cut -d ' ' -f1)" == "$expected" ]] ||
        fail "retained source archive checksum mismatch: $file"
    fi
    return 0
  fi
  [[ "$MODE" != verify ]] || fail "unverified cached archive for $dir; run prefetch first"
  mkdir -p "$DEPS"
  stage="$(mktemp -d "$DEPS/.${dir}.prefetch.XXXXXX")"
  trap 'status=$?; if [[ -d "$stage/previous" && "$installed" == 0 ]]; then
    if [[ -e "$target" || -L "$target" ]] || ! mv "$stage/previous" "$target"; then
      echo "Dependency recovery needed: $stage/previous" >&2; exit 1
    fi
  fi; rm -rf -- "$stage"; exit "$status"' EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  echo "Fetching $file"
  curl -fsSL --retry 6 --retry-delay 5 --retry-all-errors --connect-timeout 20 "$url" -o "$stage/archive"
  actual="$(sha256sum "$stage/archive" | cut -d ' ' -f1)"
  [[ "$actual" == "$expected" ]] || fail "checksum mismatch for $file: expected $expected, got $actual"
  if [[ "${MPV_RETAIN_SOURCE_ARCHIVES:-0}" == 1 ]]; then
    mkdir -p "$BUILDSCRIPTS/source-archives"
    cp -- "$stage/archive" "$BUILDSCRIPTS/source-archives/.$file.tmp"
    mv -f -- "$BUILDSCRIPTS/source-archives/.$file.tmp" "$BUILDSCRIPTS/source-archives/$file"
  fi
  # Verify and extract before moving any previous sources. The receipt is
  # published together with the complete new tree, never before extraction.
  mkdir "$stage/source"
  tar -xf "$stage/archive" -C "$stage/source" --strip-components=1
  rm -f -- "$stage/source/.ambient-archive-sha256"
  printf '%s\n' "$expected" > "$stage/source/.ambient-archive-sha256"
  if [[ -d "$target" ]]; then mv "$target" "$stage/previous"; fi
  mv "$stage/source" "$target"
  installed=1
)

prefetch() {
  [[ -f "$BUILDSCRIPTS/include/depinfo.sh" ]] || fail "missing $BUILDSCRIPTS/include/depinfo.sh"
  # The same URLs as upstream download-deps.sh, built from the versions of its pinned depinfo.sh.
  # shellcheck source=/dev/null
  . "$BUILDSCRIPTS/include/depinfo.sh"
  fetch_tarball mbedtls "https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-$v_mbedtls/mbedtls-$v_mbedtls.tar.bz2"
  fetch_tarball fribidi "https://github.com/fribidi/fribidi/releases/download/v$v_fribidi/fribidi-$v_fribidi.tar.xz"
  fetch_tarball harfbuzz "https://github.com/harfbuzz/harfbuzz/releases/download/$v_harfbuzz/harfbuzz-$v_harfbuzz.tar.xz"
  fetch_tarball unibreak "https://github.com/adah1972/libunibreak/releases/download/libunibreak_${v_unibreak//./_}/libunibreak-${v_unibreak}.tar.gz"
  fetch_tarball libxml2 "https://gitlab.gnome.org/GNOME/libxml2/-/archive/v${v_libxml2}/libxml2-v${v_libxml2}.tar.gz"
  fetch_tarball fontconfig "https://gitlab.freedesktop.org/fontconfig/fontconfig/-/archive/${v_fontconfig}/fontconfig-${v_fontconfig}.tar.gz"
  fetch_tarball lua "https://www.lua.org/ftp/lua-$v_lua.tar.gz"
  fetch_tarball curl "https://curl.se/download/curl-$v_curl.tar.gz"
}

pin_git() {
  local dir="$1" key want have
  key="MPV_DEP_$(printf '%s' "$dir" | tr 'a-z' 'A-Z')_COMMIT"
  want="$(external_version "$key")" || fail "missing or duplicate $key in $EXTERNAL_VERSIONS"
  [[ "$want" =~ ^[0-9a-f]{40}$ ]] || fail "missing or invalid $key in $EXTERNAL_VERSIONS"
  [[ -d "$DEPS/$dir/.git" ]] || fail "$DEPS/$dir is not a git checkout (did download-deps.sh run?)"
  have="$(git -C "$DEPS/$dir" rev-parse HEAD)"
  if [[ "$have" != "$want" ]]; then
    echo "Pinning $dir to $want"
    git -C "$DEPS/$dir" cat-file -e "$want^{commit}" 2>/dev/null || git -C "$DEPS/$dir" fetch origin "$want"
    # Our own patches (SVP filter, FFmpeg/meson tweaks) are applied after this step on every
    # build; drop the previous pin's copy first so it cannot block the checkout.
    git -C "$DEPS/$dir" reset --hard --quiet HEAD
    git -C "$DEPS/$dir" checkout --detach --quiet "$want"
    if [[ -f "$DEPS/$dir/.gitmodules" ]]; then git -C "$DEPS/$dir" submodule update --init --recursive; fi
  fi
  [[ "$(git -C "$DEPS/$dir" rev-parse HEAD)" == "$want" ]] || fail "$dir is not at $want"
}

pin() {
  # The ordinary build calls pin even when downloads are explicitly skipped.
  local MODE=verify
  prefetch
  for dir in mpv libplacebo dav1d libass freetype2; do pin_git "$dir"; done
}

case "$MODE" in
  prefetch|verify|retain) prefetch ;;
  pin) pin ;;
  *) echo "$usage" >&2; exit 2 ;;
esac
