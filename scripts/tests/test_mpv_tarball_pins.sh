#!/usr/bin/env bash
# Exercise the exact production prefetch script with local, verified archives.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/project/scripts" "$tmp/project/gradle" "$tmp/build/include" "$tmp/bin" "$tmp/archives" "$tmp/payload/src"
cp "$ROOT/scripts/pin_mpv_deps.sh" "$tmp/project/scripts/"
export TEST_ARCHIVES="$tmp/archives" TEST_DOWNLOADS="$tmp/downloads"
: > "$TEST_DOWNLOADS"
cat > "$tmp/bin/curl" <<'CURL'
#!/usr/bin/env bash
set -euo pipefail
url= out=
while (($#)); do
  case "$1" in
    https://*) url="$1"; shift ;;
    -o) out="$2"; shift 2 ;;
    --retry|--connect-timeout) shift 2 ;;
    *) shift ;;
  esac
done
printf '%s\n' "${url##*/}" >> "$TEST_DOWNLOADS"
cp "$TEST_ARCHIVES/${url##*/}" "$out"
CURL
chmod +x "$tmp/bin/curl"
export PATH="$tmp/bin:$PATH"
cat > "$tmp/build/include/depinfo.sh" <<'PINS'
v_mbedtls=1.2.3
v_fribidi=1.2.3
v_harfbuzz=1.2.3
v_unibreak=1.2.3
v_libxml2=1.2.3
v_fontconfig=1.2.3
v_lua=1.2.3
v_curl=1.2.3
PINS
pins="$tmp/project/gradle/external-versions.properties"
files=(mbedtls-1.2.3.tar.bz2 fribidi-1.2.3.tar.xz harfbuzz-1.2.3.tar.xz libunibreak-1.2.3.tar.gz libxml2-v1.2.3.tar.gz fontconfig-1.2.3.tar.gz lua-1.2.3.tar.gz curl-1.2.3.tar.gz)
dirs=(mbedtls fribidi harfbuzz unibreak libxml2 fontconfig lua curl)
for i in "${!files[@]}"; do
  f="${files[i]}"
  printf 'original %s\n' "${dirs[i]}" > "$tmp/payload/src/source.txt"
  tar -cf "$TEST_ARCHIVES/$f" -C "$tmp/payload" src
  printf 'MPV_DEP_SHA256_%s=%s\n' "$f" "$(sha256sum "$TEST_ARCHIVES/$f" | cut -d ' ' -f1)" >> "$pins"
done
run() { bash "$tmp/project/scripts/pin_mpv_deps.sh" prefetch "$tmp/build"; }
verify() { bash "$tmp/project/scripts/pin_mpv_deps.sh" verify "$tmp/build"; }
expect_failure() { if run > "$tmp/error" 2>&1; then echo 'Unexpected success' >&2; exit 1; fi; }
target="$tmp/build/deps/mbedtls"
mkdir -p "$target"
printf 'stale unmarked\n' > "$target/source.txt"
if verify > "$tmp/error" 2>&1; then echo 'Unexpected offline acceptance' >&2; exit 1; fi
[[ ! -s "$TEST_DOWNLOADS" && "$(<"$target/source.txt")" == 'stale unmarked' ]]
run
verify
[[ "$(wc -l < "$TEST_DOWNLOADS")" == 8 ]]
for i in "${!files[@]}"; do
  d="$tmp/build/deps/${dirs[i]}"
  [[ "$(<"$d/source.txt")" == "original ${dirs[i]}" ]]
  [[ "$(<"$d/.ambient-archive-sha256")" == "$(sha256sum "$TEST_ARCHIVES/${files[i]}" | cut -d ' ' -f1)" ]]
done
printf 'intentional build edit\n' > "$target/source.txt"
run
[[ "$(wc -l < "$TEST_DOWNLOADS")" == 8 && "$(<"$target/source.txt")" == 'intentional build edit' ]]
cp "$pins" "$tmp/pins.good"
# Missing, malformed, duplicate and regex-lookalike pins fail even on a hit.
for mode in missing malformed duplicate lookalike; do
  case "$mode" in
    missing) tail -n +2 "$tmp/pins.good" > "$pins" ;;
    malformed) { printf 'MPV_DEP_SHA256_%s=nope\n' "${files[0]}"; tail -n +2 "$tmp/pins.good"; } > "$pins" ;;
    duplicate) { cat "$tmp/pins.good"; head -n 1 "$tmp/pins.good"; } > "$pins" ;;
    lookalike) sed '1s/1\.2\.3/1x2x3/' "$tmp/pins.good" > "$pins" ;;
  esac
  expect_failure
  if verify > "$tmp/error" 2>&1; then echo 'Invalid offline pin accepted' >&2; exit 1; fi
  [[ "$(<"$target/source.txt")" == 'intentional build edit' ]]
done
cp "$tmp/pins.good" "$pins"
[[ "$(wc -l < "$TEST_DOWNLOADS")" == 8 ]]
# A changed pin with a bad download or malformed verified tar preserves old tree.
old_receipt="$(<"$target/.ambient-archive-sha256")"
{ printf 'MPV_DEP_SHA256_%s=%064d\n' "${files[0]}" 0; tail -n +2 "$tmp/pins.good"; } > "$pins"
expect_failure
before="$(wc -l < "$TEST_DOWNLOADS")"
if verify > "$tmp/error" 2>&1; then echo 'Stale offline pin accepted' >&2; exit 1; fi
[[ "$(wc -l < "$TEST_DOWNLOADS")" == "$before" ]]
[[ "$(<"$target/source.txt")" == 'intentional build edit' && "$(<"$target/.ambient-archive-sha256")" == "$old_receipt" ]]
printf 'not a tar archive\n' > "$TEST_ARCHIVES/${files[0]}"
{ printf 'MPV_DEP_SHA256_%s=%s\n' "${files[0]}" "$(sha256sum "$TEST_ARCHIVES/${files[0]}" | cut -d ' ' -f1)"; tail -n +2 "$tmp/pins.good"; } > "$pins"
expect_failure
before="$(wc -l < "$TEST_DOWNLOADS")"
if verify > "$tmp/error" 2>&1; then echo 'Stale offline pin accepted' >&2; exit 1; fi
[[ "$(wc -l < "$TEST_DOWNLOADS")" == "$before" ]]
[[ "$(<"$target/source.txt")" == 'intentional build edit' && "$(<"$target/.ambient-archive-sha256")" == "$old_receipt" ]]
printf 'updated source\n' > "$tmp/payload/src/source.txt"
tar -cf "$TEST_ARCHIVES/${files[0]}" -C "$tmp/payload" src
new_receipt="$(sha256sum "$TEST_ARCHIVES/${files[0]}" | cut -d ' ' -f1)"
{ printf 'MPV_DEP_SHA256_%s=%s\n' "${files[0]}" "$new_receipt"; tail -n +2 "$tmp/pins.good"; } > "$pins"
run
[[ "$(<"$target/source.txt")" == 'updated source' && "$(<"$target/.ambient-archive-sha256")" == "$new_receipt" ]]
# Simulate a failure in the second rename, after the old source was moved.
# The production EXIT trap must restore it and remove incomplete staging.
cat > "$tmp/bin/mv" <<'MOVE'
#!/usr/bin/env bash
set -euo pipefail
if [[ "$1" == */source && "$2" == */mbedtls ]]; then exit 7; fi
exec /bin/mv "$@"
MOVE
chmod +x "$tmp/bin/mv"
printf 'third source\n' > "$tmp/payload/src/source.txt"
tar -cf "$TEST_ARCHIVES/${files[0]}" -C "$tmp/payload" src
{ printf 'MPV_DEP_SHA256_%s=%s\n' "${files[0]}" "$(sha256sum "$TEST_ARCHIVES/${files[0]}" | cut -d ' ' -f1)"; tail -n +2 "$tmp/pins.good"; } > "$pins"
expect_failure
[[ "$(<"$target/source.txt")" == 'updated source' && "$(<"$target/.ambient-archive-sha256")" == "$new_receipt" ]]
[[ -z "$(find "$tmp/build/deps" -maxdepth 1 -name '.*.prefetch.*' -print)" ]]
rm "$tmp/bin/mv"
run
[[ "$(<"$target/source.txt")" == 'third source' ]]
verify
# retain (./build.sh full-release): keeps every original archive without touching built trees.
retain() { bash "$tmp/project/scripts/pin_mpv_deps.sh" retain "$tmp/build"; }
before="$(wc -l < "$TEST_DOWNLOADS")"
rm -rf "$tmp/build/source-archives"
retain
[[ "$(( $(wc -l < "$TEST_DOWNLOADS") - before ))" == 8 && "$(<"$target/source.txt")" == 'third source' ]]
for f in "${files[@]}"; do cmp "$TEST_ARCHIVES/$f" "$tmp/build/source-archives/$f"; done
retain
[[ "$(( $(wc -l < "$TEST_DOWNLOADS") - before ))" == 8 ]]
printf 'damaged\n' > "$tmp/build/source-archives/${files[0]}"
retain
[[ "$(( $(wc -l < "$TEST_DOWNLOADS") - before ))" == 9 ]]
cmp "$TEST_ARCHIVES/${files[0]}" "$tmp/build/source-archives/${files[0]}"
cp "$TEST_ARCHIVES/${files[1]}" "$tmp/wrong" && printf 'x' >> "$TEST_ARCHIVES/${files[1]}"
rm "$tmp/build/source-archives/${files[1]}"
if retain > "$tmp/error" 2>&1; then echo 'Unexpected retain of a changed archive' >&2; exit 1; fi
[[ ! -e "$tmp/build/source-archives/${files[1]}" && ! -e "$tmp/build/source-archives/${files[1]}.tmp" ]]
mv "$tmp/wrong" "$TEST_ARCHIVES/${files[1]}"
echo 'MPV tarball provenance: eight dependencies, cache reuse, four invalid pins, failed verification/extraction/publication and successful replacement and archive retention passed'
