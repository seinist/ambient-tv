#!/usr/bin/env bash
# Host-only provenance regression, with no Android SDK or device required.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
source "$ROOT/scripts/svp_pgo_metadata.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export ANDROID_NDK_HOME="$tmp/ndk"
mkdir "$ANDROID_NDK_HOME"
printf '%s\n' 'Pkg.Revision = 30.0.16248370' > "$ANDROID_NDK_HOME/source.properties"
printf '%s\n' 'profile data' > "$tmp/profile.profdata"
rustc() { printf '%s\n' "rustc ${TEST_RUSTC:-1.90.0}" 'host: x86_64-unknown-linux-gnu' 'LLVM version: 20.1.0'; }
source_id=0123456789abcdef
base=' -C link-arg=-Wl,-z,max-page-size=16384'
meta() { svp_pgo_metadata "$source_id" arm64-v8a "$tmp/profile.profdata" "$base"; }
first="$(meta)"
[[ "$(meta)" == "$first" ]]
[[ "$first" == format=2$'\n'* ]]
[[ "$(svp_pgo_metadata "$source_id" x86_64 "$tmp/profile.profdata" "$base")" != "$first" ]]
[[ "$(svp_pgo_metadata "$source_id" arm64-v8a "$tmp/profile.profdata" "$base -C opt-level=2")" != "$first" ]]
[[ "$(TEST_RUSTC=1.91.0 meta)" != "$first" ]]
[[ "$(svp_pgo_metadata changed arm64-v8a "$tmp/profile.profdata" "$base")" != "$first" ]]
printf '%s\n' 'Pkg.Revision = 31.0.0' > "$ANDROID_NDK_HOME/source.properties"
[[ "$(meta)" != "$first" ]]
printf '%s\n' 'Pkg.Revision = 30.0.16248370' > "$ANDROID_NDK_HOME/source.properties"
[[ "$(meta)" == "$first" ]]
printf '%s\n' 'changed profile data' > "$tmp/profile.profdata"
[[ "$(meta)" != "$first" ]]
: > "$tmp/profile.profdata"
if meta >/dev/null; then echo 'Empty profile accepted' >&2; exit 1; fi
# Cargo uses encoded flags whenever the variable exists, even if empty.
# Reject both forms before contacting Rust tooling or the device; an unset
# variable must still reach the normal preflight. No real training is run.
mkdir -p "$tmp/bin" "$tmp/home"
cat > "$tmp/bin/rustup" <<'STUB'
#!/usr/bin/env bash
printf 'rustup\n' >> "$CALL_LOG"
printf '%s/rustc\n' "$(dirname "$0")"
STUB
cat > "$tmp/bin/adb" <<'STUB'
#!/usr/bin/env bash
printf 'adb\n' >> "$CALL_LOG"
exit 37
STUB
chmod +x "$tmp/bin/rustup" "$tmp/bin/adb"
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
    for encoded in '' '-Copt-level=3'; do
        : > "$tmp/calls"
        status=0
        env PATH="$tmp/bin:$PATH" HOME="$tmp/home" CALL_LOG="$tmp/calls" \
            CARGO_ENCODED_RUSTFLAGS="$encoded" \
            bash "$ROOT/scripts/profile_svp_android.sh" "$abi" "$tmp/output" \
            > "$tmp/log" 2>&1 || status=$?
        [[ "$status" == 2 && ! -s "$tmp/calls" && ! -e "$tmp/output" ]]
        grep -q 'Profiling requires unencoded RUSTFLAGS' "$tmp/log"
    done
    : > "$tmp/calls"
    status=0
    env -u CARGO_ENCODED_RUSTFLAGS PATH="$tmp/bin:$PATH" HOME="$tmp/home" CALL_LOG="$tmp/calls" \
        bash "$ROOT/scripts/profile_svp_android.sh" "$abi" "$tmp/output" \
        > "$tmp/log" 2>&1 || status=$?
    [[ "$status" == 37 && "$(<"$tmp/calls")" == $'rustup\nadb' && ! -e "$tmp/output" ]]
done
echo 'SVP PGO provenance regression passed'
